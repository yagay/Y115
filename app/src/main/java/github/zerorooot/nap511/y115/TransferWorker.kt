package github.zerorooot.nap511.y115

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.UUID

@HiltWorker
class TransferWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val repo: FileRepository, private val settings: SettingsRepository
) : CoroutineWorker(context,params) {
    private val title = inputData.getString("name") ?: "文件"
    private val type = inputData.getString("type").orEmpty()
    private val notificationId = 30000 + (id.hashCode() and 0x3fffffff)
    private var lastProgress = 0L
    private fun info(received: Long = 0, total: Long = -1, text: String = "正在传输"): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("y115_transfer","Y115 文件传输",NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(applicationContext,notificationId,
            Intent(applicationContext,TransferActivity::class.java).putExtra("center",true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val percent = if(total > 0) (received.toDouble()/total*100).toInt().coerceIn(0,100) else 0
        val notification = NotificationCompat.Builder(applicationContext,"y115_transfer")
            .setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title).setContentText(text)
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
            .setProgress(100,percent,total <= 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel,"取消",WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)).build()
        return if(Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else ForegroundInfo(notificationId,notification)
    }
    override suspend fun getForegroundInfo() = info()
    private fun failure(reason: String):Result {
        DiagnosticReport.event(applicationContext,"transfer","failed")
        return Result.failure(workDataOf("message" to reason.take(500)))
    }
    override suspend fun doWork(): Result = transferMutex.withLock {
        github.zerorooot.nap511.y115.UnifiedLog.event("transfer","worker_start",code=runAttemptCount)
        performTransfer() }
    private suspend fun performTransfer(): Result {
        if(!AccountRuntime.awaitReady()) return Result.retry()
        if (isStopped) return failure("任务已取消")
        val account = inputData.getString("account").orEmpty()
        val uri = inputData.getString("uri")?.let(Uri::parse) ?: return failure("文件位置缺失")
        val cfg = settings.settingUiStateFlow.first { it.isLoaded }
        if (cfg.uid != account || account.isBlank() || cfg.cookie.isBlank()) return failure("账号已退出或切换")
        if (UserSessionManager.uid != account) delay(1000)
        if (UserSessionManager.uid != account) return failure("账号尚未准备好")
        try { setForeground(info()) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            return if (runAttemptCount < 2) Result.retry() else failure("系统不允许启动后台传输")
        }
        return try {
            if (type == "download") {
                val size = inputData.getLong("size",-1)
                val pick = inputData.getString("pick").orEmpty()
                val fid = inputData.getString("fid").orEmpty()
                check(pick.isNotBlank() && fid.isNotBlank()) { "文件信息缺失" }
                val count = ResumableDownload(applicationContext,repo).download(uri,account,pick,fid,size,
                    TransferCheckpoint(applicationContext,inputData.getString("recovery") ?: id.toString())) { bytes,total,attempt ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if(now-lastProgress >= 1000 || bytes == total) {
                        lastProgress = now
                        setProgressAsync(workDataOf("bytes" to bytes,"total" to total,"message" to "下载 · 连接 $attempt"))
                        setForegroundAsync(info(bytes,total,"下载 ${bytes/1048576} MiB"))
                    }
                }
                DiagnosticReport.event(applicationContext,"transfer","download_complete")
                Result.success(workDataOf("message" to "下载完成","bytes" to count))
            } else if (type == "upload") {
                // A killed upload may already have succeeded remotely. Never silently resubmit it.
                val marker = applicationContext.getSharedPreferences("y115_upload_attempts",0)
                val verification=UploadVerification(applicationContext,repo)
                if(marker.getBoolean(id.toString(),false)) {
                    val receipt=verification.read(id.toString(),account)
                    if(receipt!=null && verification.tryExists(receipt)) {
                        DiagnosticReport.event(applicationContext,"transfer","upload_verified")
                        return Result.success(workDataOf("message" to "已核实目标目录存在同名同内容文件","bytes" to receipt.fingerprint.size))
                    }
                    return failure("上次上传结果未知，请在任务中心核实网盘文件；不会自动重复上传")
                }
                val resolver=applicationContext.contentResolver
                val declared=withContext(Dispatchers.IO) {
                    resolver.query(uri,arrayOf(android.provider.OpenableColumns.SIZE),null,null,null)?.use {
                        if(it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
                    } ?: -1L
                }
                // Known-size SAF sources are streamed directly; only unknown size needs local staging.
                val tmp=if(declared<0) withContext(Dispatchers.IO){File.createTempFile("y115-transfer-", ".tmp",applicationContext.cacheDir)} else null
                try {
                    if(tmp!=null) {
                        setProgress(workDataOf("message" to "正在确定本地文件大小"))
                        withContext(Dispatchers.IO) {
                            resolver.openInputStream(uri)?.use { src -> tmp.outputStream().use { out ->
                                val buffer=ByteArray(65536)
                                while(true){ensureActive();val n=src.read(buffer);if(n<0)break;out.write(buffer,0,n)}
                            } } ?: error("无法读取本地文件")
                        }
                    }
                    val total=tmp?.length() ?: declared
                    check(UserSessionManager.uid==account){"账号已切换"}
                    val cid=inputData.getString("cid") ?: "0"
                    val source={if(tmp!=null)tmp.inputStream() else resolver.openInputStream(uri) ?: error("无法读取本地文件")}
                    setProgress(workDataOf("message" to "正在计算文件指纹","bytes" to 0L,"total" to total))
                    val fingerprint=withContext(Dispatchers.IO) {
                        val job=currentCoroutineContext()[Job]
                        UploadFingerprint.read(source(),total,{job?.ensureActive();check(UserSessionManager.uid==account)}) { bytes,size ->
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now-lastProgress>=1000 || bytes==size) {
                                lastProgress=now
                                setProgressAsync(workDataOf("bytes" to bytes,"total" to size,"message" to "计算文件指纹"))
                                setForegroundAsync(info(bytes,size,"计算文件指纹"))
                            }
                        }
                    }
                    val receipt=UploadReceipt(account,cid,title,fingerprint)
                    verification.save(id.toString(),receipt)
                    if(!inputData.getBoolean("openInstant",false) && inputData.getBoolean("skipIdentical",false) && verification.tryExists(receipt)) {
                        DiagnosticReport.event(applicationContext,"transfer","upload_skipped")
                        return Result.success(workDataOf("message" to "目标目录已有同名同内容文件，已跳过上传","bytes" to total))
                    }
                    check(UserSessionManager.uid==account && !AccountRuntime.switching.get())
                    check(marker.edit().putBoolean(id.toString(),true).commit())
                    if(inputData.getBoolean("openInstant",false)){
                        setProgress(workDataOf("message" to "正在请求开放平台秒传","bytes" to 0L,"total" to total))
                        val completed=try{OpenPlatform(applicationContext).instant(account,cid,title,fingerprint,source)}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                if(verification.tryExists(receipt)) {
                                    DiagnosticReport.event(applicationContext,"transfer","upload_verified")
                                    return Result.success(workDataOf("message" to "已核实存在同名同内容文件；秒传响应未确认","bytes" to total))
                                }
                                return failure((e.message ?: "开放平台秒传异常")+"；请先检查网盘，不会自动重传")
                            }
                        if(!completed)return failure("服务器未命中秒传，需要普通上传；请核实目标目录后手动选择普通上传")
                        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(cid)
                        DiagnosticReport.event(applicationContext,"transfer","instant_complete")
                        return Result.success(workDataOf("message" to "115开放平台确认秒传成功","bytes" to total))
                    }
                    setProgress(workDataOf("message" to "正在上传","bytes" to 0L,"total" to total))
                    val result=try { repo.uploadStream(total,cid,title,resolver.getType(uri) ?: "application/octet-stream",
                        { VerifiedUploadSource(source(),fingerprint) }) { bytes,size ->
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-lastProgress>=1000 || bytes==size) {
                            lastProgress=now
                            val label=if(bytes==size) "等待115确认上传" else "上传 ${bytes/1048576} MiB"
                            setProgressAsync(workDataOf("bytes" to bytes,"total" to size,"message" to label))
                            setForegroundAsync(info(bytes,size,label))
                        }
                    }
                    } catch(e:CancellationException){throw e} catch(e:Exception){
                        if(verification.tryExists(receipt)) {
                            DiagnosticReport.event(applicationContext,"transfer","upload_verified")
                            return Result.success(workDataOf("message" to "上传响应异常，但已核实目标目录存在同名同内容文件","bytes" to total))
                        }
                        throw e
                    }
                    if(!result.state && verification.tryExists(receipt)) {
                        DiagnosticReport.event(applicationContext,"transfer","upload_verified")
                        return Result.success(workDataOf("message" to "已核实目标目录存在同名同内容文件","bytes" to total))
                    }
                    check(result.state){result.message.ifBlank{"上传失败，请检查网盘"}}
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(cid)
                    DiagnosticReport.event(applicationContext,"transfer","upload_complete")
                    Result.success(workDataOf("message" to "上传完成","bytes" to total))
                } finally {tmp?.delete()}
            } else failure("未知任务")
        } catch(e: CancellationException) { throw e }
        catch(e: IOException) { if(type=="download" && runAttemptCount<2 && !e.message.orEmpty().contains("重新选择保存位置")) Result.retry() else failure(e.message ?: "传输失败") }
        catch(e: Exception) { failure(e.message ?: "传输失败") }
    }
    companion object {
        const val TAG = "y115-transfer"
        private val transferMutex=Mutex()
        fun enqueue(context: Context, data: Data, label: String): UUID {
            check(AccountRuntime.ready.value && !AccountRuntime.switching.get() && !AccountRuntime.startupError.value){"账号初始化或切换中"}
            check(data.getString("account")==UserSessionManager.uid){"账号已切换"}
            val key=if(data.getString("type")=="download") data.getString("recovery") ?: UUID.randomUUID().toString() else null
            val actual=if(key!=null) Data.Builder().putAll(data).putString("recovery",key).build() else data
            val builder=OneTimeWorkRequestBuilder<TransferWorker>().setInputData(actual)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(TAG).addTag("account:${data.getString("account").orEmpty()}").addTag("label:$label")
            if(key!=null) builder.addTag("recovery:$key")
            val request=builder.build()
            if(key!=null) {
                TransferRecovery(context).save(RecoverableDownload(key,data.getString("account").orEmpty(),
                    data.getString("uri").orEmpty(),label,data.getString("pick").orEmpty(),data.getString("fid").orEmpty(),
                    data.getLong("size",-1),request.id.toString()))
            }
            WorkManager.getInstance(context).enqueue(request)
            return request.id
        }
    }
}
