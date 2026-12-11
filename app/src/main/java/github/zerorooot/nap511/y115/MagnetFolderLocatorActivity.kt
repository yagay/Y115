package github.zerorooot.nap511.y115

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.ResultReceiver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.MainActivity
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.*
import javax.inject.Inject

/** Private, read-only destination for the authenticated companion capability. */
@AndroidEntryPoint
class MagnetFolderLocatorActivity: ComponentActivity() {
    @Inject lateinit var repo: FileRepository
    @Inject lateinit var settings: SettingsRepository
    private var busy by mutableStateOf(true)
    private var message by mutableStateOf("正在核实文件位置…")
    private var results by mutableStateOf(emptyList<MagnetDownloadLocation>())
    private var guard: SessionGuard? = null
    private var acknowledged = false
    private var launchTicket: String? = null
    private var request: MagnetFolderLaunchTicket.Request? = null
    @Suppress("DEPRECATION")
    private fun receipt(): ResultReceiver? = if(Build.VERSION.SDK_INT>=33)
        intent.getParcelableExtra("receipt",ResultReceiver::class.java)
        else intent.getParcelableExtra<ResultReceiver>("receipt")

    override fun onResume() {
        super.onResume()
        if(!acknowledged){
            acknowledged=true
            UnifiedLog.event("magnet_location","companion_locator_resumed")
            launchTicket?.let{MagnetFolderLaunchTicket.mark(it,"resumed")}
            if(launchTicket==null)runCatching{receipt()?.send(1,null)}
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The exported entry accepts only a one-shot token minted by the authorized provider.
        // Legacy private PendingIntent requests no longer accept raw hash extras here.
        launchTicket=intent.getStringExtra("locator_ticket")
        request=launchTicket?.let{MagnetFolderLaunchTicket.consume(it)}
        if(request==null){
            UnifiedLog.event("magnet_location","companion_ticket_rejected")
            finish()
            return
        }
        UnifiedLog.event("magnet_location","companion_locator_created")
        setContent { Y115Theme(settings) { LocatorScreen() } }
        locate()
    }

    private fun locate() {
        lifecycleScope.launch {
            busy = true
            try {
                val req=checkNotNull(request)
                val hash=req.hash
                val issuedAt=req.issuedAt
                check(hash.matches(Regex("[0-9a-f]{40}")) && System.currentTimeMillis()-issuedAt in 0..120_000L) { "定位请求已过期，请重新点击115标记" }
                check(withTimeoutOrNull(8000L) { AccountRuntime.awaitReady() } == true) { "Y115尚未登录或账号未准备好" }
                val account = UserSessionManager.uid
                val issued = req.account
                check(account.isNotBlank() && UserSessionManager.cookie.isNotBlank()) { "请先登录Y115" }
                check(issued.isEmpty() || issued == account) { "账号已变化，请重新点击115标记" }
                val session = SessionGuard.capture(account)
                guard = session
                val store = PreviewStore(applicationContext)
                check(store.index.enabled()) { "请启用Y115磁力索引联动" }
                val report = withContext(Dispatchers.IO) {
                    MagnetDownloadLocationLookup(repo,store,PreviewRepository(repo,store))
                        .find(account,hash,historyPages=0,strictLocation=true)
                }
                session.requireValid()
                check(store.index.enabled()) { "磁力索引联动已关闭" }
                results = report.locations.filter { it.verified && DirectoryScope.validId(it.cid) && it.cid != "0" }.distinctBy { it.cid }
                message = if(results.isEmpty()) "暂时无法核实对应文件夹。可能文件已删除、移动或仅保留下载历史。不会重新下载。" else "选择对应文件夹"
                launchTicket?.let{MagnetFolderLaunchTicket.mark(it,if(results.isEmpty())"not_found" else "located")}
                if(results.size==1) open(results.single())
                UnifiedLog.event("magnet_location","companion_lookup",code=results.size)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                message = if(UserSessionManager.uid.isBlank() || UserSessionManager.cookie.isBlank()) "请先登录Y115，再重新点击115标记"
                    else "无法核实文件位置，请返回后重试或更新磁力索引。"
                launchTicket?.let{MagnetFolderLaunchTicket.mark(it,"lookup_failed")}
                UnifiedLog.event("magnet_location","companion_lookup_failed",error=e)
            } finally { busy=false }
        }
    }

    private fun open(location:MagnetDownloadLocation) {
        if(guard?.valid()!=true || !MagnetIndex.get(this).enabled()){
            message="账号或联动设置已变化，请重新定位"
            results=emptyList()
            return
        }
        if(!location.verified || !DirectoryScope.validId(location.cid) || location.cid=="0")return
        try {
            startActivity(Intent(this,MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("nap511://detail/jump?param="+location.cid))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            launchTicket?.let{MagnetFolderLaunchTicket.mark(it,"directory_requested")}
            UnifiedLog.event("magnet_location","companion_directory_launch_requested")
            finish()
        } catch(e:Exception) {
            message="无法打开文件目录，请重试"
            UnifiedLog.event("magnet_location","companion_directory_launch_failed",error=e)
        }
    }

    @Composable private fun LocatorScreen(){
        Y115Page("定位磁力文件夹",onBack={finish()}){
            Column(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(message,style=MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.weight(1f)){
                    items(results,key={it.cid}){location->
                        ListItem(headlineContent={Text(location.path)},
                            supportingContent={Text(location.status+"\n"+location.files.joinToString("\n"))},
                            trailingContent={TextButton(onClick={open(location)}){Text("打开")}})
                    }
                }
                TextButton(onClick={finish()}){Text("返回")}
            }
        }
    }
}
