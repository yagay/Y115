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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.first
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
    private var account by mutableStateOf("")
    private var job:Job?=null
    private var scopeProgress by mutableStateOf<MagnetIndexProgress?>(null)
    private var history by mutableStateOf(emptyList<String>())
    private var showHistory by mutableStateOf(false)
    private var picker by mutableStateOf(false)
    private var confirmManual by mutableStateOf<String?>(null)
    private var manualLocation by mutableStateOf<MagnetDownloadLocation?>(null)
    private var lastFailure by mutableStateOf(0L)
    private val scopePrefs by lazy{getSharedPreferences("y115_cloud_history_settings",0)}
    private val repairStore get()=MagnetLocationRepairStore(applicationContext,account)
    private fun hash()=checkNotNull(request).hash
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

    private fun locate(useHistory:Boolean=false,scanScope:Boolean=false) {
        if(job?.isActive==true)return
        job=lifecycleScope.launch {
            busy = true
            try {
                val req=checkNotNull(request)
                val hash=req.hash
                val issuedAt=req.issuedAt
                check(hash.matches(Regex("[0-9a-f]{40}")) && (guard!=null||System.currentTimeMillis()-issuedAt in 0..120_000L)) { "定位请求已过期，请重新点击115标记" }
                check(withTimeoutOrNull(8000L) { AccountRuntime.awaitReady() } == true) { "Y115尚未登录或账号未准备好" }
                val uid = UserSessionManager.uid
                check(account.isBlank()||account==uid){"账号已变化，请重新点击115标记"}
                account=uid
                val issued = req.account
                check(account.isNotBlank() && UserSessionManager.cookie.isNotBlank()) { "请先登录Y115" }
                check(issued.isEmpty() || issued == account) { "账号已变化，请重新点击115标记" }
                val session = SessionGuard.capture(account)
                guard = session
                val store = PreviewStore(applicationContext)
                check(store.index.enabled()) { "请启用Y115磁力索引联动" }
                val cfg=settings.settingUiStateFlow.first{it.isLoaded}
                val previews=PreviewRepository(repo,store).apply{layout=cfg.cloudLayout()}
                val local=repairStore
                lastFailure=local.lastFailure(hash)
                scopeProgress=null
                results=emptyList();manualLocation=null
                message=if(scanScope)"正在修复指定目录…" else "正在重新核实文件位置…"
                if(scanScope){
                    val roots=scopePrefs.getString("scope_"+account,"").orEmpty()
                    check(roots.split(",").any{DirectoryScope.validId(it)&&it!="0"}){"请先在索引设置选择同步目录"}
                    check(!scopePrefs.getBoolean("scope_paused_"+account,false)){"指定目录同步已暂停，请先在索引设置恢复"}
                    check(scopePrefs.getBoolean("scope_repair_"+account,true)){"请先启用指定目录自动修复"}
                    withContext(Dispatchers.IO){
                        val progress=ScopedMagnetSync(applicationContext,repo,store.index,account,roots).run(true){p->
                            withContext(Dispatchers.Main){scopeProgress=p}
                        }
                        withContext(Dispatchers.Main){scopeProgress=progress}
                    }
                }
                val report = withContext(Dispatchers.IO) {
                    MagnetDownloadLocationLookup(repo,store,previews)
                        .find(account,hash,historyPages=if(useHistory)cfg.magnetHistoryPages.coerceIn(1,10) else 0,strictLocation=true)
                }
                session.requireValid()
                check(store.index.enabled()) { "磁力索引联动已关闭" }
                results = report.locations.filter { it.verified && DirectoryScope.validId(it.cid) && it.cid != "0" }.distinctBy { it.cid }
                if(results.isEmpty()){
                    manualLocation=withContext(Dispatchers.IO){local.manualCid(hash)?.let{readManual(it,session)}}
                    history=withContext(Dispatchers.IO){
                        store.index.cloudHistory(account,hash=hash,completedOnly=true).take(30).map{
                            val task=it.task
                            task.name+" · 原目录 "+task.fileId.ifBlank{"未知"}
                        }
                    }
                    local.record(hash,manualLocation!=null)
                    lastFailure=local.lastFailure(hash)
                }else{local.record(hash,true);lastFailure=0L}
                message = if(results.isEmpty()) "暂未核实自动关联。可以重试、修复指定目录或手动关联。不会重新下载。" else "选择对应文件夹"
                launchTicket?.let{MagnetFolderLaunchTicket.mark(it,if(results.isEmpty())"not_found" else "located")}
                if(results.size==1) open(results.single())
                UnifiedLog.event("magnet_location","companion_lookup",code=results.size)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                message = if(UserSessionManager.uid.isBlank() || UserSessionManager.cookie.isBlank()) "请先登录Y115，再重新点击115标记"
                    else if(DirectoryRequestGuard.stop(e)) "目录接口暂时限流或达到请求预算，请稍后重试。"
                    else if(e is ScopedSyncPaused) "指定目录同步已暂停"
                    else "无法核实文件位置，请检查网络、同步目录和账号设置。"
                if(account.isNotBlank()&&guard?.valid()==true){repairStore.record(hash(),false);lastFailure=repairStore.lastFailure(hash())}
                launchTicket?.let{MagnetFolderLaunchTicket.mark(it,"lookup_failed")}
                UnifiedLog.event("magnet_location","companion_lookup_failed",error=e)
            } finally { busy=false }
        }
    }

    private suspend fun readManual(cid:String,session:SessionGuard):MagnetDownloadLocation?{
        if(!DirectoryScope.validId(cid)||cid=="0")return null
        val page=repo.getFiles(cid=cid,limit=1,fcMix=1)
        session.requireValid()
        if(!page.isSuccess||!DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)||page.count<=0)return null
        val path=page.path.filter{it.cid!="0"}.joinToString("/") {it.name}
        if(path.isBlank())return null
        return MagnetDownloadLocation(cid,"/"+path,"手动关联 · 目录存在，内容由你确认",emptyList(),verified=false)
    }
    private fun saveManual(cid:String){
        if(job?.isActive==true)return
        job=lifecycleScope.launch{
            busy=true
            try{
                val session=checkNotNull(guard)
                session.requireValid()
                val location=withContext(Dispatchers.IO){readManual(cid,session)}
                session.requireValid()
                check(MagnetIndex.get(this@MagnetFolderLocatorActivity).enabled())
                checkNotNull(location){"目录为空或无法核实"}
                repairStore.saveManual(hash(),cid)
                repairStore.record(hash(),true)
                lastFailure=0L;manualLocation=location;message="手动关联已保存；下次将重新检查目录。"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message="手动关联失败：目录不存在、为空或账号已变化"}
            finally{busy=false}
        }
    }
    private fun open(location:MagnetDownloadLocation,manual:Boolean=false) {
        if(guard?.valid()!=true || !MagnetIndex.get(this).enabled()){
            message="账号或联动设置已变化，请重新定位"
            results=emptyList()
            return
        }
        if((!location.verified && !(manual&&manualLocation?.cid==location.cid&&repairStore.manualCid(hash())==location.cid)) || !DirectoryScope.validId(location.cid) || location.cid=="0")return
        try {
            startActivity(Intent(this,MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("nap511://detail/jump?param="+location.cid))
                .putExtra(CompanionFolderReturn.EXTRA_ROOT,location.cid))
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
                scopeProgress?.let{p->
                    Text(p.stage+" · 已读取 "+p.done+" 页 · 待处理 "+p.pending+" · 修复 "+p.recovered,
                        style=MaterialTheme.typography.bodySmall)
                }
                if(lastFailure>0)Text("上次未定位："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(lastFailure)),style=MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f)){
                    if(results.isEmpty()&&account.isNotBlank()&&!busy){
                        item{
                            Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
                                manualLocation?.let{location->
                                    Text(location.path,style=MaterialTheme.typography.titleSmall)
                                    Text(location.status,style=MaterialTheme.typography.bodySmall)
                                    Row{
                                        TextButton(onClick={open(location,true)}){Text("打开手动关联")}
                                        TextButton(onClick={repairStore.clearManual(hash());manualLocation=null}){Text("取消关联")}
                                    }
                                }
                                Button(onClick={locate()},modifier=Modifier.fillMaxWidth()){Text("重新核实 / 修复CID")}
                                OutlinedButton(onClick={locate(useHistory=true)},modifier=Modifier.fillMaxWidth()){Text("补查云下载历史（最多10页）")}
                                OutlinedButton(onClick={locate(scanScope=true)},modifier=Modifier.fillMaxWidth()){Text("修复指定目录 / 继续断点")}
                                OutlinedButton(onClick={picker=true},modifier=Modifier.fillMaxWidth()){Text("手动关联文件夹")}
                                TextButton(onClick={showHistory=true}){Text("查看本地下载历史")}
                            }
                        }
                    }
                    items(results,key={it.cid}){location->
                        ListItem(headlineContent={Text(location.path)},
                            supportingContent={Text(location.status+"\n"+location.files.joinToString("\n"))},
                            trailingContent={TextButton(onClick={open(location)}){Text("打开")}})
                    }
                }
                Row{
                    if(busy)TextButton(onClick={job?.cancel();message="已停止本次核实；指定目录同步保留已保存断点"}){Text("停止")}
                    TextButton(onClick={finish()}){Text("返回")}
                }
            }
        }
        if(picker&&account.isNotBlank())ScopedRootPicker(account,emptyMap(),onDismiss={picker=false},
            onSave={chosen->picker=false;confirmManual=chosen.keys.singleOrNull()},single=true)
        confirmManual?.let{cid->
            AlertDialog(onDismissRequest={confirmManual=null},title={Text("确认手动关联？")},
                text={Text("请确认所选目录确实属于这条磁力。只保存本机目录关联，不移动文件，也不会将它标为自动核实。")},
                confirmButton={TextButton(onClick={confirmManual=null;saveManual(cid)}){Text("确认关联")}},
                dismissButton={TextButton(onClick={confirmManual=null}){Text("取消")}})
        }
        if(showHistory)AlertDialog(onDismissRequest={showHistory=false},title={Text("本地下载历史")},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                if(history.isEmpty())Text("没有本地任务快照，可能只有历史完成标记。")
                history.forEach{Text(it,Modifier.padding(vertical=4.dp));HorizontalDivider()}
            }},confirmButton={TextButton(onClick={showHistory=false}){Text("关闭")}})
    }
}
