package github.zerorooot.nap511.y115

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Foreground, bounded retry; only resume an entity whose strong ETag and byte range match. */
class ResumableDownload(private val context: Context, private val repo: FileRepository) {
    private val client = OkHttpClient.Builder().addInterceptor(github.zerorooot.nap511.y115.UnifiedLog.network("download")).connectTimeout(30,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val r = chain.request()
            val trusted = r.url.isHttps && (r.url.host == "115.com" || r.url.host.endsWith(".115.com"))
            chain.proceed(if (trusted) r else r.newBuilder().removeHeader("Cookie").build())
        }.build()
    suspend fun download(uri: Uri, account: String, pick: String, fid: String, expected: Long,
        checkpoint: TransferCheckpoint? = null,
        onProgress: (Long, Long, Int) -> Unit): Long = withContext(Dispatchers.IO) {
        val saved = checkpoint?.read()
        var bytes = saved?.bytes ?: 0L
        var validator: String? = saved?.tag
        var knownTotal = saved?.total ?: expected
        val pfd = context.contentResolver.openFileDescriptor(uri,"rw") ?: error("无法打开保存位置")
        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
            val fd = pfd.fileDescriptor
            val actual = try { Os.fstat(fd).st_size } catch (_: Exception) { throw IOException("无法读取本地文件长度") }
            checkpoint?.completedBytes()?.let { complete ->
                if (actual == complete && (expected < 0 || expected == complete)) return@withContext complete
                throw IOException("已完成的本地文件已变化，请重新选择保存位置")
            }
            if (saved != null && actual != bytes) throw IOException("本地部分文件已变化，请重新选择保存位置")
            if (saved == null && actual > 0)
                throw IOException("本地文件缺少有效断点，请重新选择保存位置")
            val seekable = try { Os.lseek(fd,bytes,OsConstants.SEEK_SET); true } catch (_: Exception) { false }
            if (!seekable) throw IOException("此文件提供器不支持可定位写入，请选择本地存储")
            if (saved == null) { checkpoint?.markStarted(); Os.ftruncate(fd,0); checkpoint?.clear() }
            var lastFailure: IOException? = null
            for (attempt in 1..3) {
                ensureActive()
                check(UserSessionManager.uid == account) { "账号已切换" }
                try {
                    val raw = repo.getDownloadUrl(pick,fid) ?: throw IOException("无法获取下载地址")
                    val url = raw.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw IOException("未获得安全 HTTPS 下载地址")
                    val resume = bytes > 0 && validator != null
                    if (!resume) { Os.lseek(fd,0,OsConstants.SEEK_SET); Os.ftruncate(fd,0); bytes = 0L; checkpoint?.clear() }
                    val request = Request.Builder().url(url).header("User-Agent",ConfigKeyUtil.USER_AGENT)
                        .header("Accept-Encoding","identity")
                    if (url.host == "115.com" || url.host.endsWith(".115.com")) request.header("Cookie",UserSessionManager.cookie)
                    if (resume) request.header("Range","bytes=$bytes-").header("If-Range",validator!!)
                    client.newCall(request.build()).execute().use { res ->
                        if (!res.isSuccessful) throw IOException("下载 HTTP ${res.code}")
                        if (!res.header("Content-Encoding").orEmpty().let { it.isBlank() || it.equals("identity",true) })
                            throw IOException("服务器未返回原始字节流")
                        val etag = DownloadRangePolicy.strongTag(res.header("ETag"))
                        if (res.code == 206) {
                            val total = DownloadRangePolicy.validatedTotal(res.header("Content-Range"),bytes,validator,etag,knownTotal,res.body.contentLength())
                            if (!resume || total == null) {
                                throw IOException("断点文件已变化，请重新选择保存位置")
                            }
                            knownTotal = total
                            Os.lseek(fd,bytes,OsConstants.SEEK_SET)
                        } else if (res.code == 200) {
                            if (resume) throw IOException("服务器不接受原断点，请重新选择保存位置")
                            Os.lseek(fd,0,OsConstants.SEEK_SET); Os.ftruncate(fd,0); bytes = 0L
                            val size = res.body.contentLength()
                            if (expected >= 0 && size >= 0 && expected != size) throw IOException("下载文件大小不匹配")
                            knownTotal = if (expected >= 0) expected else size
                            validator = etag
                            checkpoint?.clear()
                        } else throw IOException("不支持的响应 HTTP ${res.code}")
                        res.body.byteStream().use { src ->
                            val buffer = ByteArray(65536)
                            var lastProgress = 0L
                            while (true) {
                                ensureActive()
                                check(UserSessionManager.uid == account) { "账号已切换" }
                                val n = src.read(buffer); if (n < 0) break
                                if (knownTotal >= 0 && bytes + n > knownTotal) throw IOException("文件超出预期大小")
                                out.write(buffer,0,n); bytes += n
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now-lastProgress > 1000) {
                                    if (checkpoint != null && validator != null) {
                                        out.flush()
                                        out.fd.sync()
                                        checkpoint.write(bytes,validator!!,knownTotal)
                                    }
                                    onProgress(bytes,knownTotal,attempt); lastProgress = now
                                }
                            }
                        }
                        if (knownTotal >= 0 && bytes != knownTotal) throw IOException("下载中断，长度不完整")
                        out.flush()
                        if (checkpoint != null) {
                            out.fd.sync()
                            checkpoint.complete(bytes)
                        }
                        onProgress(bytes,knownTotal,attempt)
                        return@withContext bytes
                    }
                } catch (e: CancellationException) {
                    if (checkpoint != null && validator != null && bytes > 0) {
                        out.flush(); out.fd.sync(); checkpoint.write(bytes,validator!!,knownTotal)
                    }
                    throw e
                } catch (e: IOException) {
                    if (checkpoint != null && validator != null && bytes > 0) {
                        out.flush(); out.fd.sync(); checkpoint.write(bytes,validator!!,knownTotal)
                    } else checkpoint?.clear()
                    if (e.message.orEmpty().contains("重新选择保存位置")) throw e
                    lastFailure = e
                    if (attempt < 3) { onProgress(bytes,knownTotal,attempt); delay(attempt * 1000L) }
                }
            }
            throw IOException("下载未完成，目标可能包含部分文件：${lastFailure?.message.orEmpty()}")
        }
    }
}
