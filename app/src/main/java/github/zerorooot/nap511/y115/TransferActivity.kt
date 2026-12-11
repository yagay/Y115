package github.zerorooot.nap511.y115

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.work.*
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.theme.Nap511Theme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class TransferActivity : ComponentActivity() {
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var fileRepository: github.zerorooot.nap511.data.repository.FileRepository
    private val verification by lazy {UploadVerification(this,fileRepository)}
    private var skipIdentical by mutableStateOf(false)
    private var openInstant by mutableStateOf(false)
    private var openLinked by mutableStateOf(false)
    private var verifiedJobs by mutableStateOf(emptySet<String>())
    private var status by mutableStateOf("请选择本地文件或保存位置")
    private var account by mutableStateOf("")
    private var jobs by mutableStateOf(emptyList<WorkInfo>())
    private val manager by lazy { WorkManager.getInstance(this) }
    private val recovery by lazy { TransferRecovery(this) }
    private var filter by mutableStateOf("全部")
    private var acting by mutableStateOf(false)
    private val cleanupConfirmation=CleanupConfirmation()
    private val choices by lazy {
        try { Gson().fromJson<List<BatchFile>>(intent.getStringExtra("batch"),object:TypeToken<List<BatchFile>>(){}.type) ?: emptyList() }
        catch(_:Exception) { emptyList<BatchFile>() }
    }
    private val batchDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if(uri != null) lifecycleScope.launch {
            var queued=0
            try {
                check(account.isNotBlank())
                contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val parent=DocumentsContract.buildDocumentUriUsingTree(uri,DocumentsContract.getTreeDocumentId(uri))
                for(file in choices) {
                    val target=withContext(Dispatchers.IO) {
                        DocumentsContract.createDocument(contentResolver,parent,"application/octet-stream",file.name.substringAfterLast('/').substringAfterLast('\\'))
                    } ?: error("无法创建目标文件")
                    TransferWorker.enqueue(this@TransferActivity,workDataOf("type" to "download","account" to account,"uri" to target.toString(),"name" to file.name,"pick" to file.pick,"fid" to file.fid,"size" to file.size),file.name)
                    queued++
                }
                status="已加入 $queued 个下载任务"
            } catch(e:CancellationException){throw e} catch(_:Exception){status="已加入 $queued 个任务，剩余文件创建失败"}
        }
    }
    private val upload = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) lifecycleScope.launch {
            var queued=0
            for(uri in uris) {
                try {
                    check(account.isNotBlank()) { "请先登录115" }
                    contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val name = withContext(Dispatchers.IO) { displayName(uri) }
                    TransferWorker.enqueue(this@TransferActivity,workDataOf("type" to "upload","account" to account,"uri" to uri.toString(),
                        "cid" to (intent.getStringExtra("cid") ?: "0"),"name" to name,"skipIdentical" to skipIdentical,"openInstant" to openInstant),name)
                    queued++
                } catch(e: CancellationException) { throw e } catch(e: Exception) { status = "部分文件无法加入队列：${e.message.orEmpty()}" }
            }
            if(queued>0) status = "已加入 $queued/${uris.size} 个上传任务"
        }
    }
    private val download = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if(uri != null) lifecycleScope.launch {
            try {
                check(account.isNotBlank()) { "请先登录115" }
                contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val name = intent.getStringExtra("name") ?: "download"
                TransferWorker.enqueue(this@TransferActivity,workDataOf("type" to "download","account" to account,"uri" to uri.toString(),
                    "name" to name,"pick" to intent.getStringExtra("pick"),"fid" to intent.getStringExtra("fid"),
                    "size" to intent.getLongExtra("size",-1)),name)
                status = "已加入下载队列"
            } catch(e:CancellationException) { throw e } catch(e:Exception) { status = "无法建立后台任务：${e.message.orEmpty()}" }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            if(!AccountRuntime.awaitReady()){status="账号初始化或切换中";return@launch}
            account = settings.settingUiStateFlow.first { it.isLoaded }.uid
            openLinked=withContext(Dispatchers.IO){runCatching{AccountVault(this@TransferActivity).openGrant(account)?.let{!it.refreshPending}==true}.getOrDefault(false)}
            manager.getWorkInfosByTagLiveData(TransferWorker.TAG).observe(this@TransferActivity) { list ->
                jobs = list.orEmpty().filter { account.isNotBlank() && "account:$account" in it.tags && recovery.visible(it) }
            }
        }
        setContent { Y115Theme(settings) {
            cleanupConfirmation.Dialog()
            Y115Page("本地传输任务",onBack={finish()}) {
                Column(Modifier.fillMaxSize().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row { Text(status,Modifier.weight(1f)); TextButton(onClick={
                        DiagnosticReport.share(this@TransferActivity,"transfer",jobs.groupingBy{it.state.name}.eachCount().mapValues{it.value.toString()})
                    }) { Text("诊断摘要") } }
                    if(intent.hasExtra("cid")) Row {
                        Checkbox(checked=skipIdentical,enabled=!openInstant,onCheckedChange={skipIdentical=it})
                        Text("跳过目标目录中同名、同大小、SHA-1相同的文件",modifier=Modifier.padding(top=12.dp))
                    }
                    if(intent.hasExtra("cid")&&openLinked) Row {
                        Checkbox(checked=openInstant,onCheckedChange={openInstant=it;if(it)skipIdentical=false})
                        Text("开放平台秒传试验（未命中则停止，不自动普通上传）",modifier=Modifier.padding(top=12.dp))
                    }
                    if(!intent.getBooleanExtra("center",false)) Button(enabled=account.isNotBlank(),onClick={
                        if(intent.hasExtra("cid")) upload.launch(arrayOf("*/*"))
                        else if(choices.isNotEmpty()) batchDirectory.launch(null)
                        else download.launch(intent.getStringExtra("name") ?: "download")
                    }) { Text(if(intent.hasExtra("cid")) "选择上传文件" else if(choices.isNotEmpty()) "批量下载 ${choices.size} 个文件" else "选择保存位置") }
                    Text("上传实时显示进度；已知大小的本地文件直接流式传输。下载可安全续传，上传结果未知时不会自动重复提交。",style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf("全部","进行中","完成","失败").forEach { mode ->
                            FilterChip(selected=filter==mode,onClick={filter=mode},label={Text(mode)})
                        }
                    }
                    val visible=jobs.filter { when(filter) {
                        "进行中" -> !it.state.isFinished
                        "完成" -> it.state==WorkInfo.State.SUCCEEDED
                        "失败" -> it.state==WorkInfo.State.FAILED || it.state==WorkInfo.State.CANCELLED
                        else -> true
                    } }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(visible.isEmpty()) item { Text("当前没有符合条件的传输任务",style=MaterialTheme.typography.bodyMedium,modifier=Modifier.padding(16.dp)) }
                        items(visible.sortedBy { if(it.state.isFinished) 1 else 0 },key={it.id.toString()}) { work ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                    Text(work.tags.firstOrNull { it.startsWith("label:") }?.removePrefix("label:") ?: "文件")
                                    Text(when(work.state) {
                                        WorkInfo.State.ENQUEUED -> "等待网络或重试"
                                        WorkInfo.State.RUNNING -> "传输中"
                                        WorkInfo.State.SUCCEEDED -> "已完成"
                                        WorkInfo.State.FAILED -> "失败"
                                        WorkInfo.State.CANCELLED -> "已取消"
                                        else -> "等待"
                                    })
                                    val detail = work.outputData.getString("message") ?: work.progress.getString("message")
                                    if(!detail.isNullOrBlank()) Text(detail,style=MaterialTheme.typography.bodySmall)
                                    if(work.state==WorkInfo.State.RUNNING) {
                                        val total=work.progress.getLong("total",-1); val bytes=work.progress.getLong("bytes",0)
                                        if(total>0) LinearProgressIndicator(progress={ (bytes.toDouble()/total).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                                    }
                                    if(work.id.toString() in verifiedJobs) Text("已核实：网盘目标目录存在同名同内容文件",color=MaterialTheme.colorScheme.primary)
                                    Row {
                                        if(work.state in listOf(WorkInfo.State.FAILED,WorkInfo.State.CANCELLED) &&
                                            verification.read(work.id.toString(),account)!=null) TextButton(enabled=!acting,onClick={
                                            acting=true
                                            lifecycleScope.launch {
                                                try {
                                                    val receipt=verification.read(work.id.toString(),account)
                                                    if(receipt!=null && verification.exists(receipt)) {
                                                        verifiedJobs=verifiedJobs+work.id.toString()
                                                        status="已核实目标目录存在同名同内容文件"
                                                    } else status="未在查询范围内确认文件；请检查网盘，不会自动重传"
                                                } catch(e:CancellationException){throw e} catch(_:Exception){status="核实失败，请检查网络"}
                                                finally{acting=false}
                                            }
                                        }) {Text("核实上传结果")}
                                        if(!work.state.isFinished) TextButton(onClick={cleanupConfirmation.request("取消传输任务？","正在进行的上传或下载将停止。"){manager.cancelWorkById(work.id)}}) { Text("取消任务") }
                                        if(work.state in listOf(WorkInfo.State.FAILED,WorkInfo.State.CANCELLED) &&
                                            recovery.forWork(work,account)!=null) TextButton(enabled=!acting,onClick={
                                            acting=true
                                            lifecycleScope.launch {
                                                try { recovery.retry(work,account); status="已重新排队，将验证原断点" }
                                                catch(e:CancellationException){throw e} catch(_:Exception){status="无法恢复该任务"}
                                                finally{acting=false}
                                            }
                                        }) { Text("继续下载") }
                                        if(work.state.isFinished) TextButton(enabled=!acting,onClick={
                                            cleanupConfirmation.request("移除传输记录？","将移除本地传输记录及相关恢复断点，不删除网盘文件。"){
                                            acting=true
                                            lifecycleScope.launch {
                                                try { recovery.remove(work,account); verification.remove(work.id.toString(),account); jobs=jobs.filterNot{it.id==work.id}; status="已移除本地记录" }
                                                catch(e:CancellationException){throw e} catch(_:Exception){status="任务尚未结束或无法移除"}
                                                finally{acting=false}
                                            }
                                            }
                                        }) { Text("移除记录") }
                                    }
                                }
                            }
                        }
                    }
                 }
            }
        } }
    }
    private fun displayName(uri: Uri):String = contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst()) it.getString(0) else null
    }?.substringAfterLast('/')?.substringAfterLast('\\')?.take(200)?.ifBlank { "upload" } ?: "upload"
    data class BatchFile(val pick:String,val fid:String,val name:String,val size:Long)
    companion object {
        fun batchIntent(context:Context,files:List<FileBean>)=Intent(context,TransferActivity::class.java).putExtra("batch",Gson().toJson(files.filter{!it.isFolder&&it.fileId.isNotBlank()&&it.pickCode.isNotBlank()}.take(100).map{BatchFile(it.pickCode,it.fileId,it.name,it.size.toLongOrNull()?:-1L)}))
        fun centerIntent(context:Context)=Intent(context,TransferActivity::class.java).putExtra("center",true)
        fun uploadIntent(context:Context,cid:String)=Intent(context,TransferActivity::class.java).putExtra("cid",cid)
        fun downloadIntent(context:Context,f:FileBean)=Intent(context,TransferActivity::class.java)
            .putExtra("pick",f.pickCode).putExtra("fid",f.fileId).putExtra("name",f.name).putExtra("size",f.size.toLongOrNull() ?: -1L)
    }
}
