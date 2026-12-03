package github.zerorooot.nap511.y115

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.theme.Nap511Theme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import javax.inject.Inject

@AndroidEntryPoint
class TransferActivity : ComponentActivity() {
    @Inject lateinit var repo: FileRepository
    @Inject lateinit var settings: SettingsRepository
    private var status by mutableStateOf("选择文件")
    private var busy by mutableStateOf(false)
    private var progress by mutableStateOf(0f)
    private var known by mutableStateOf(false)
    private var job: Job? = null
    private val upload = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) uploadFiles(uris)
    }
    private val download = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) downloadFile(uri)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Nap511Theme {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(if (intent.hasExtra("cid")) "上传文件" else "下载文件", style = MaterialTheme.typography.headlineSmall)
                    Text(status)
                    if (busy) { if (known) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (!busy) Button(onClick = {
                        if (intent.hasExtra("cid")) upload.launch(arrayOf("*/*"))
                        else download.launch(intent.getStringExtra("name") ?: "download")
                    }) { Text("选择文件 / 保存位置") }
                    TextButton(onClick = { if (busy) job?.cancel() else finish() }) { Text(if (busy) "取消任务" else "返回") }
                    Text("前台传输；上传使用系统文件选择器，下载保存至你选择的位置。关闭应用可能中断任务。", style = MaterialTheme.typography.bodySmall)
                }
            }
        } }
    }
    private suspend fun checkLogin(): String {
        val state = settings.settingUiStateFlow.first { it.isLoaded }
        if (UserSessionManager.uid != state.uid) delay(1000)
        check(state.uid.isNotBlank() && UserSessionManager.uid == state.uid && UserSessionManager.cookie.isNotBlank()) { "请先登录115" }
        return state.uid
    }
    private fun name(uri: Uri): String {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() } ?: "upload"
    }
    private fun runTransfer(block: suspend () -> Unit) {
        if (busy) return
        busy = true; known = false; progress = 0f
        job = lifecycleScope.launch {
            try { block() }
            catch (e: CancellationException) { status = "已取消，检查目标位置是否有部分文件"; throw e }
            catch (e: Exception) { status = e.message ?: "传输失败" }
            finally { busy = false }
        }
    }
    private fun uploadFiles(uris: List<Uri>) = runTransfer {
        val account = checkLogin()
        val cid = intent.getStringExtra("cid") ?: "0"
        var success = 0
        for ((i, uri) in uris.withIndex()) {
            check(UserSessionManager.uid == account) { "账号已切换" }
            val filename = withContext(Dispatchers.IO) { name(uri) }
            status = "准备 ${i+1}/${uris.size}：$filename"
            val tmp = File.createTempFile("y115-upload-", ".tmp", cacheDir)
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { src ->
                        tmp.outputStream().use { dst ->
                            val buffer = ByteArray(65536)
                            while (true) { ensureActive(); val n = src.read(buffer); if(n < 0) break; dst.write(buffer,0,n) }
                        }
                    } ?: error("无法打开本地文件")
                }
                check(UserSessionManager.uid == account)
                status = "正在上传 ${i+1}/${uris.size}：$filename"
                val result = repo.uploadFile(tmp, cid, filename, contentResolver.getType(uri) ?: "application/octet-stream")
                check(result.state) { result.message.ifBlank { "上传失败：$filename" } }
                success++
                github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(cid)
            } finally { tmp.delete() }
        }
        status = "上传完成 $success/${uris.size}"
    }
    private fun downloadFile(uri: Uri) = runTransfer {
        val account = checkLogin()
        val pick = intent.getStringExtra("pick").orEmpty(); val fid = intent.getStringExtra("fid").orEmpty()
        val total = intent.getLongExtra("size", -1)
        check(pick.isNotBlank() && fid.isNotBlank()) { "文件信息缺失" }
        status = "正在下载 ${intent.getStringExtra("name")}"
        known = total > 0
        var bytes = 0L
        withContext(Dispatchers.IO) {
            repo.getDownloadInputStream(pick, fid)?.use { src ->
                contentResolver.openOutputStream(uri, "wt")?.use { dst ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        ensureActive(); check(UserSessionManager.uid == account)
                        val n = src.read(buffer); if (n < 0) break
                        dst.write(buffer,0,n); bytes += n
                        if (total > 0) progress = (bytes.toDouble()/total).toFloat().coerceIn(0f,1f)
                    }
                } ?: error("无法打开保存位置")
            } ?: error("无法获取下载地址")
        }
        check(total <= 0 || total == bytes) { "下载长度不符，目标文件可能不完整" }
        status = "下载完成：$bytes 字节"
    }
    companion object {
        fun uploadIntent(context: Context, cid: String) = Intent(context, TransferActivity::class.java).putExtra("cid",cid)
        fun downloadIntent(context: Context, f: FileBean) = Intent(context, TransferActivity::class.java)
            .putExtra("pick",f.pickCode).putExtra("fid",f.fileId).putExtra("name",f.name).putExtra("size",f.size.toLongOrNull() ?: -1L)
    }
}
