package github.zerorooot.nap511.ui.activity

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.dialog.CreateSelectTorrentFileDialog
import github.zerorooot.nap511.ui.theme.Nap511Theme
import github.zerorooot.nap511.util.formatFileSize
import github.zerorooot.nap511.y115.CloudDirectoryManager
import github.zerorooot.nap511.y115.CloudFolder
import github.zerorooot.nap511.y115.PreviewStore
import github.zerorooot.nap511.y115.cloudLayout
import github.zerorooot.nap511.y115.offlineDirectory
import github.zerorooot.nap511.y115.label
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class TorrentTaskActivity : ComponentActivity() {
    @Inject lateinit var fileRepository: FileRepository
    @Inject lateinit var settingsRepository: SettingsRepository
    private var busy by mutableStateOf(false)
    private var status by mutableStateOf("上传种子后由115解析；提交任务之前可选择文件。")
    private var torrent by mutableStateOf<TorrentFileBean?>(null)
    private var account = ""
    private var cid = "0"
    private var job: Job? = null
    private var uploaded = false
    private var uploadedHash = ""
    private val source: Uri? get() = intent.data

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        github.zerorooot.nap511.y115.PreviewUse.screenOpened()
        if (intent.action != Intent.ACTION_VIEW || source == null) { finish(); return }
        setContent { github.zerorooot.nap511.y115.Y115Theme(settingsRepository) {
            val cfg by settingsRepository.settingUiStateFlow.collectAsState()
            androidx.compose.ui.window.Dialog(onDismissRequest = { finish() },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxWidth(0.92f), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("BT 种子解析", style = MaterialTheme.typography.titleLarge)
                        Text(status)
                        Text("下载目录："+(intent.getStringExtra("targetPath")?.takeIf{it.isNotBlank()}
                            ?:if(intent.hasExtra("targetCid"))"已指定目录，提交时核验" else cfg.offlineDirectory().label("BT")),
                            style=MaterialTheme.typography.bodySmall)
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (!busy && torrent == null && !uploaded) Button(onClick = { source?.let(::parse) }) { Text("上传并解析") }
                        if (!busy && torrent == null && uploadedHash.isNotBlank()) TextButton(onClick = { retryParse() }) { Text("重新读取文件清单") }
                        TextButton(onClick = { job?.cancel(); finish() }) { Text("关闭") }
                    }
                }
            }
            torrent?.let { bean ->
                CreateSelectTorrentFileDialog(bean) { hash, path, wanted ->
                    torrent = null
                    if (wanted.isBlank()) { status = "已取消；已上传种子保留在网盘" }
                    else submit(hash, path, wanted,bean)
                }
            }
        } }
    }

    override fun onDestroy() {
        github.zerorooot.nap511.y115.PreviewUse.screenClosed()
        super.onDestroy()
    }

    private fun runTask(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        job = lifecycleScope.launch {
            try {
                check(github.zerorooot.nap511.y115.AccountRuntime.awaitReady()){"账号初始化或切换中"}
                block()
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "种子处理失败" }
            finally { busy = false }
        }
    }

    private fun parse(uri: Uri) = runTask {
        val cfg = settingsRepository.settingUiStateFlow.first { it.isLoaded }
        account = cfg.uid
        if (UserSessionManager.uid != account) delay(1000)
        check(account.isNotBlank() && UserSessionManager.uid == account && UserSessionManager.cookie.isNotBlank()) { "请先登录115" }
        cid=CloudDirectoryManager(fileRepository,PreviewStore(this@TorrentTaskActivity)).resolve(account,cfg.cloudLayout(),CloudFolder.SEEDS).cid
        val tmp = File.createTempFile("y115-torrent-", ".torrent", cacheDir)
        try {
            val name = withContext(Dispatchers.IO) {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() } ?: "seed.torrent"
            }
            val sha = withContext(Dispatchers.IO) {
                val digest = MessageDigest.getInstance("SHA-1")
                var total = 0L
                contentResolver.openInputStream(uri)?.use { src -> tmp.outputStream().use { dst ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        ensureActive()
                        val n = src.read(buffer); if (n < 0) break
                        total += n
                        check(total <= 32L * 1024 * 1024) { "种子超过32 MiB" }
                        digest.update(buffer, 0, n); dst.write(buffer, 0, n)
                    }
                } } ?: error("无法读取种子")
                check(total > 0) { "空种子文件" }
                digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            }
            val localHash = withContext(Dispatchers.IO) { github.zerorooot.nap511.y115.TorrentInfoHash.read(tmp.readBytes()) }
            val expected = intent.getStringExtra("expectedHash")
            check(expected.isNullOrBlank() || expected.equals(localHash,true)) { "种子与磁力不匹配，未上传" }
            check(UserSessionManager.uid == account)
            status = "正在上传种子"
            val result = fileRepository.uploadFile(tmp, cid, name, "application/x-bittorrent")
            check(result.state) { result.message.ifBlank { "种子上传失败" } }
            uploaded = true
            uploadedHash = localHash
            github.zerorooot.nap511.y115.SeedIndex(this@TorrentTaskActivity).put(account,localHash,sha)
            status = "正在请求115解析"
            check(UserSessionManager.uid == account)
            val sign = fileRepository.getOfflineSign().sign
            val bean = fileRepository.getOfflineTorrentTaskList(sha, sign, account)
            check(!bean.state || bean.infoHash.equals(localHash,true)) { "115 返回的种子标识与本地不一致" }
            check(bean.state && bean.torrentFileListWeb.isNotEmpty()) { bean.errorMessage.ifBlank { "115尚未返回种子文件列表，请从网盘打开已上传种子重试" } }
            torrent = bean.copy(fileSizeString = bean.fileSize.formatFileSize(), torrentFileListWeb = bean.torrentFileListWeb.map { it.copy(sizeString = it.size.formatFileSize()) })
            status = "请选择需要离线的文件"
        } finally { tmp.delete() }
    }

    private fun retryParse() = runTask {
        torrent = github.zerorooot.nap511.y115.SeedIndex(this@TorrentTaskActivity).resolve(fileRepository,account,uploadedHash)
        check(torrent != null) { "115尚未返回清单，请稍后重新读取或从网盘打开种子" }
        status = "请选择需要离线的文件"
    }

    private fun submit(hash: String, path: String, wanted: String,bean:TorrentFileBean) = runTask {
        check(account.isNotBlank() && UserSessionManager.uid == account) { "账号已切换" }
        check(hash.isNotBlank() && wanted.isNotBlank())
        val cfg=settingsRepository.settingUiStateFlow.first{it.isLoaded}
        val target=github.zerorooot.nap511.y115.resolveOfflineDestination(applicationContext,fileRepository,account,cfg,"BT",intent.getStringExtra("targetCid"),bean.torrentName,bean.fileSize)
        val sign=fileRepository.getOfflineSign().sign
        val result = if(target.isBlank())fileRepository.addOfflineTorrentTask(hash,wanted,path,account,sign) else fileRepository.addManagedOfflineTorrentTask(hash,wanted,path,account,sign,target)
        check(result.state) { result.errorMsg.ifBlank { result.message } }
        uploadedHash = ""
        status = "已提交所选文件，请在离线任务核实实际保存位置"
    }
}
