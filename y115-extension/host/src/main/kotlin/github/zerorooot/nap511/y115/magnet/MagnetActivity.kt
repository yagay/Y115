package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.officialVideoLabel

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import androidx.work.WorkInfo
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.activity.VideoActivity
import github.zerorooot.nap511.ui.navigation.extractSubtitles
import github.zerorooot.nap511.ui.theme.Nap511Theme
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.util.handleText
import github.zerorooot.nap511.util.copy
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import javax.inject.Inject

@AndroidEntryPoint
class MagnetActivity : ComponentActivity() {
    @Inject lateinit var repo: FileRepository
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var auth: github.zerorooot.nap511.data.repository.AuthRepository
    private lateinit var store: PreviewStore
    private lateinit var service: PreviewRepository
    private lateinit var cloud: CloudDirectoryManager
    private var cloudLayout by mutableStateOf(CloudDirectoryLayout())
    private var account by mutableStateOf("")
    private var dest by mutableStateOf("0")
    private var playedFolder by mutableStateOf<PlayedRoot?>(null)
    private var playedPending by mutableIntStateOf(0)
    private var archiveJob:Job?=null
    private var input by mutableStateOf("")
    private var autoParse by mutableStateOf(true)
    private var cloudFirst by mutableStateOf(true)
    private var autoConfirm by mutableStateOf(false)
    private var historyPages by mutableIntStateOf(MagnetRoutePolicy.DEFAULT_HISTORY_PAGES)
    private var automaticCheckBlocked=false
    private var configReady by mutableStateOf(false)
    private val externalMode by lazy { intent.getBooleanExtra("external", false) }
    private var resumed by mutableStateOf(false)
    private var pendingNewLinks by mutableStateOf(emptyList<String>())
    private val parseQueue by lazy{MagnetParseQueue(applicationContext)}
    private var ed2kHistoryTab by mutableStateOf(false)
    private var draftLinks by mutableStateOf("")
    private var draftOpen by mutableStateOf(false)
    private var draftCid by mutableStateOf("")
    private var draftPath by mutableStateOf("")
    private var draftDirect by mutableStateOf(false)
    private val draftModePrefs by lazy {
        applicationContext.getSharedPreferences("y115_offline_draft_mode", MODE_PRIVATE)
    }
    private var draftDelay by mutableStateOf("0")
    private var draftTokens=mutableListOf<Intent>()
    private var urlResource by mutableStateOf<OfflineTaskResource?>(null)
    private var urlResourceRow by mutableStateOf<OfflineUrlItem?>(null)
    private var locatingUrl by mutableStateOf(false)
    private var urlMessage by mutableStateOf("")
    private var directOffline by mutableStateOf(false)
    private var queueVersion by mutableStateOf(0L)
    private fun refreshQueueView(){queueVersion=MagnetParseQueue.changes.value}
    private val cleanupConfirmation=CleanupConfirmation()
    private var selectedQueueId by mutableStateOf<String?>(null)
    private var pendingOverlayItem by mutableStateOf<String?>(null)
    private var overlayDetail by mutableStateOf(false)
    private var overlayAllowed by mutableStateOf(false)
    private var requestFloatOnResume=false
    private var archiveObserved = false
    private var autoInputArmed by mutableStateOf(false)
    private var records by mutableStateOf(emptyList<PreviewRecord>())
    private var record by mutableStateOf<PreviewRecord?>(null)
    private var existingResource by mutableStateOf<PreviewTaskState?>(null)
    private var indexedHash by mutableStateOf<String?>(null)
    private var unresolvedLink by mutableStateOf<String?>(null)
    private var lookupSucceeded by mutableStateOf(false)
    private var localConflict by mutableStateOf(false)
    private var downloadLocations by mutableStateOf<MagnetDownloadLocations?>(null)
    private var locationHash by mutableStateOf("")
    private var confirmCloud by mutableStateOf<String?>(null)
    private var confirmRetry by mutableStateOf<String?>(null)
    private var retryLink by mutableStateOf<String?>(null)
    private var activeScanIncomplete by mutableStateOf(false)
    private var entries by mutableStateOf(emptyList<PreviewEntry>())
    private var selected by mutableStateOf(setOf<String>())
    private var overrides = mutableMapOf<String, Boolean>()
    private var busy by mutableStateOf(false)
    private var cloudState by mutableStateOf<PreviewTaskState?>(null)
    private var autoRefresh by mutableStateOf(true)
    private var fileSearch by mutableStateOf("")
    private var selectedOnly by mutableStateOf(false)
    private var lastTaskCheck = 0L
    private var message by mutableStateOf("正在读取账号")
    private var videoOnly by mutableStateOf(true)
    private var minMiB by mutableIntStateOf(100)
    private var showSave by mutableStateOf(false)
    private var forgetRecord by mutableStateOf<PreviewRecord?>(null)
    private var job: Job? = null
    private val prefs by lazy { FilterPreferences(this) }
    private var expectedSeedHash = ""
    private var dhtConsentLink by mutableStateOf<String?>(null)
    private var localMetadata by mutableStateOf<LocalMagnetMetadata?>(null)
    private var metadataBusy by mutableStateOf(false)
    private var cachedTorrent by mutableStateOf<TorrentFileBean?>(null)
    private var matchingTasks by mutableStateOf(emptyList<PreviewTaskState>())
    private var showMatches by mutableStateOf(false)
    private val seedPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null && expectedSeedHash.isNotBlank()) {
            startActivity(Intent(this,github.zerorooot.nap511.ui.activity.TorrentTaskActivity::class.java)
                .setAction(Intent.ACTION_VIEW).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra("expectedHash",expectedSeedHash).putExtra("targetCid",dest))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (externalMode) setTheme(github.zerorooot.nap511.R.style.Theme_TransparentNoAnimation)
        super.onCreate(savedInstanceState)
        directOffline=intent.getBooleanExtra("directOffline",false)
        ed2kHistoryTab=savedInstanceState?.getBoolean("ed2kHistoryTab")?:false
        draftLinks=savedInstanceState?.getString("draftLinks").orEmpty()
        draftOpen=savedInstanceState?.getBoolean("draftOpen")?:false
        draftDirect=savedInstanceState?.getBoolean("draftDirect")?:directOffline
        draftDelay=savedInstanceState?.getString("draftDelay")?:"0"
        draftCid=savedInstanceState?.getString("draftCid")?:""
        draftPath=savedInstanceState?.getString("draftPath").orEmpty()
        overlayDetail=externalMode&&intent.getBooleanExtra("overlayDetail",false)
        pendingOverlayItem=savedInstanceState?.getString("selectedQueueId")?:intent.getStringExtra("queueItem")
        PreviewUse.screenOpened()
        store = PreviewStore(this); service = PreviewRepository(repo, store); cloud=CloudDirectoryManager(repo,store)
        val options=prefs.read()
        videoOnly=options.videoOnly;minMiB=options.minMiB
        expectedSeedHash = savedInstanceState?.getString("expectedSeedHash").orEmpty()
        val initialLinks=MagnetImportPayload.read(this,intent)
        input = if(externalMode&&MagnetImportPayload.hasStaged(this,intent))initialLinks.joinToString("\n")
            else savedInstanceState?.getString("input") ?: initialLinks.joinToString("\n")
        autoInputArmed=!externalMode&&savedInstanceState==null&&input.isNotBlank()
        if (externalMode) message = "正在初始化磁力解析…"
        setContent { Y115Theme(settings) {
            if (externalMode) {
                androidx.compose.ui.window.Dialog(onDismissRequest = { finish() },
                    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                    Surface(Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.90f), shape = MaterialTheme.shapes.extraLarge) { Screen() }
                }
            } else Screen()
        } }
        lifecycleScope.launch {
            if(!AccountRuntime.awaitReady()){message="账号初始化失败或正在切换，请关闭后重试";configReady=true;return@launch}
            val state = settings.settingUiStateFlow.first { it.isLoaded }
            autoParse=state.magnetAutoParse
            cloudFirst=state.magnetCloudFirst
            autoConfirm=state.magnetAutoConfirm
            historyPages=state.magnetHistoryPages
            account = state.uid
            dest = intent.getStringExtra("cid")?.ifBlank { null } ?: state.offlineDirectory().takeIf{it.independent}?.configured("MAGNET")?.cid?:"0"
            if (account.isNotBlank() && UserSessionManager.uid != account) {
                withTimeoutOrNull(5000) { snapshotFlow { UserSessionManager.uid }.first { it == account } }
            }
            cloudLayout=state.cloudLayout();service.layout=cloudLayout
            // Defer workbench history and archive observation until after quick entry.
            if (!externalMode || savedInstanceState?.getString("recordCid") != null) updateRecords()
            if(externalMode&&account.isNotBlank()&&UserSessionManager.uid==account){
                val incoming=(input.handleText()+pendingNewLinks).toList()
                pendingNewLinks=emptyList();input=""
                configReady=true
                if(incoming.isNotEmpty()){
                    stageDraft(incoming,intent.getStringExtra("cid"),directOffline,intent)
                }
            }
            message = when {
                account.isBlank() || UserSessionManager.uid != account -> "请先在主界面登录115"
                externalMode -> "离线任务列表"
                else -> "输入磁力，或恢复之前的临时目录"
            }
            val restored = records.firstOrNull { it.cid == savedInstanceState?.getString("recordCid") }
            if (!externalMode&&restored != null && UserSessionManager.uid == account) {
                openRecord(restored)
                val keys = savedInstanceState?.getStringArrayList("overrideKeys").orEmpty()
                val values = savedInstanceState?.getBooleanArray("overrideValues") ?: booleanArrayOf()
                keys.forEachIndexed { i, key -> if (i < values.size) overrides[key] = values[i] }
                autoInputArmed=false
                runTask { load(restored) }
            }
            configReady=true
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("ed2kHistoryTab",ed2kHistoryTab)
        outState.putString("draftLinks",draftLinks.take(50000))
        outState.putBoolean("draftOpen",draftOpen)
        outState.putBoolean("draftDirect",draftDirect)
        outState.putString("draftCid",draftCid)
        outState.putString("draftPath",draftPath)
        outState.putString("draftDelay",draftDelay)
        outState.putString("selectedQueueId",selectedQueueId?:pendingOverlayItem)
        outState.putString("expectedSeedHash",expectedSeedHash)
        outState.putString("input", input.take(50000))
        outState.putString("recordCid", record?.cid)
        val pairs = overrides.entries.take(5000)
        outState.putStringArrayList("overrideKeys", ArrayList(pairs.map { it.key }))
        outState.putBooleanArray("overrideValues", pairs.map { it.value }.toBooleanArray())
        super.onSaveInstanceState(outState)
    }
    override fun onResume(){
        super.onResume()
        resumed = true
        overlayAllowed=MagnetFloatService.hasPermission(this)
        if(externalMode){MagnetPopupSession.set(this,false);cancelPopupNotification();MagnetFloatService.setListVisible(true,overlayDetail)}
        if(requestFloatOnResume){
            requestFloatOnResume=false
            if(overlayAllowed)MagnetFloatService.show(this)
        }
        archiveJob?.cancel()
        archiveJob=lifecycleScope.launch{
            // VideoActivity may not have finished releasing its player when this screen resumes.
            repeat(20){
                if(configReady&&account.isNotBlank()&&!PreviewUse.videoBusy()&&!busy&&(!externalMode||!autoInputArmed||!autoParse||record!=null)){
                    updateRecords()
                    if(playedPending>0&&settings.settingUiStateFlow.value.magnetAutoArchivePlayed)PlayedArchiveWorker.schedule(applicationContext,account)
                    return@launch
                }
                delay(350)
            }
        }
    }
    override fun onPause() {
        resumed = false
        if(externalMode){MagnetFloatService.setListVisible(false);MagnetPopupSession.set(this,true)}
        super.onPause()
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        if(!externalMode){
            if(intent.getBooleanExtra("external",false))startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
            return
        }
        directOffline=intent.getBooleanExtra("directOffline",false)
        val incomingLinks=MagnetImportPayload.read(this,intent)
        if(intent.getBooleanExtra("overlayDetail",false)){
            if(intent.getStringExtra("queueAccount")!=UserSessionManager.uid)return
            setIntent(intent);overlayDetail=true
            MagnetFloatService.setListVisible(true,true)
            pendingOverlayItem=intent.getStringExtra("queueItem")
        }else if(incomingLinks.isEmpty()){
            if(!busy){overlayDetail=false;pendingOverlayItem=null;returnToQueue();MagnetFloatService.setListVisible(true)}
        }
        val incoming=incomingLinks.filter{OfflineLink.parse(it)!=null}
        if(incoming.isEmpty())return
        val existing=input.handleText().mapNotNull{OfflineLink.parse(it)?.key}.toSet()
        val additions=incoming.filter{OfflineLink.parse(it)?.key !in existing}
        if(configReady&&account.isNotBlank()&&UserSessionManager.uid==account){
            lifecycleScope.launch{
                stageDraft(incoming,intent.getStringExtra("cid"),directOffline,intent)
            }
        }else if(additions.isNotEmpty())pendingNewLinks=(pendingNewLinks+additions).distinctBy{OfflineLink.parse(it)?.key}
    }
    private fun stageDraft(links:List<String>,targetCid:String?,direct:Boolean,source:Intent?=null){
        if(!draftOpen){
            draftCid=targetCid?.takeIf(DirectoryScope::validId).orEmpty();draftPath=""
            // A dedicated caller action may explicitly request a mode. Ordinary
            // shares and the local New Task button use the last confirmed choice.
            val requested=source?.takeIf{it.hasExtra("directOffline")}?.getBooleanExtra("directOffline",direct)
            val previous=draftModePrefs.getBoolean(account,false)
            draftDirect=MagnetRoutePolicy.draftDirectMode(requested,previous)
            draftDelay="0"
        }
        draftLinks=(draftLinks.handleText()+links).mapNotNull(OfflineLink::parse).distinctBy{it.key}.joinToString("\n"){it.original}
        source?.let{draftTokens.add(it)}
        if(selectedQueueId!=null&&!busy)returnToQueue()
        draftOpen=true;ed2kHistoryTab=false
    }
    private fun clearDraft(){
        draftTokens.forEach{MagnetImportPayload.consume(this,it)}
        draftTokens.clear();draftLinks="";draftOpen=false
        intent.removeExtra("magnets");MagnetImportPayload.consume(this,intent)
    }
    private suspend fun enqueueExternal(links:List<String>,targetCid:String?=null,delayMinutes:Long=0,direct:Boolean=false):Boolean{
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        if(cfg.uid!=account||account.isBlank()||UserSessionManager.uid!=account)return false
        val explicit=targetCid?.takeIf(DirectoryScope::validId)
        val uid=account
        val existingUrls=withContext(Dispatchers.IO){OfflineUrlQueue(applicationContext).items(uid).map{it.key}.toSet()}
        val uniqueLinks=withContext(Dispatchers.IO){links.filter{link->
            val parsed=OfflineLink.parse(link)?:return@filter false
            parsed.key !in existingUrls&&(parsed.protocol!=OfflineProtocol.MAGNET||parseQueue.findHash(uid,MagnetIdentity.hash(link))==null)
        }}
        val other=uniqueLinks.filter{OfflineLink.parse(it)?.protocol?.let{p->p!=OfflineProtocol.MAGNET||(direct&&!cfg.effectiveLtxOnly)}==true}
        directOffline=false
        // Resolve each protocol independently before saving any task. Persist the selected CID
        // so subsequent preference changes do not redirect existing queued downloads.
        val grouped=other.groupBy{OfflineLink.parse(it)!!.protocol.name}
        val targets=grouped.keys.associateWith{resolveOfflineDestination(applicationContext,repo,uid,cfg,it,explicit)}
        val magnets=uniqueLinks.filterNot{it in other}
        val magnetTarget=if(magnets.isNotEmpty())resolveOfflineDestination(applicationContext,repo,uid,cfg,"MAGNET",explicit).ifBlank{"0"} else "0"
        if(other.isNotEmpty()){
            val added=withContext(Dispatchers.IO){
                check(UserSessionManager.uid==uid&&!AccountRuntime.switching.get()){"账号已切换"}
                grouped.entries.sumOf{(protocol,items)->OfflineUrlQueue(applicationContext).enqueue(uid,items,targets.getValue(protocol),delayMinutes,explicit!=null)}
            }
            ed2kHistoryTab=false
            OfflineUrlQueue.schedule(applicationContext,uid)
            message="已加入 $added 条离线任务"
        }
        val count=withContext(Dispatchers.IO){
            check(UserSessionManager.uid==uid&&!AccountRuntime.switching.get()){"账号已切换"}
            parseQueue.enqueue(uid,magnets,magnetTarget,cfg.magnetAutoParse,explicit!=null,selectionOnly=true)
        }
        if(account!=uid||UserSessionManager.uid!=uid)return true
        refreshQueueView()
        if(selectedQueueId==null&&other.isEmpty())message=if(count>0)"已加入 $count 条磁力任务" else "离线任务列表"
        if(parseQueue.hasPending(account)||parseQueue.hasWaitingLogin(account)||parseQueue.hasScheduledRetry(account)||parseQueue.hasRefresh(account)){
            try{MagnetParseQueue.schedule(applicationContext,account)}
            catch(e:CancellationException){throw e}catch(e:Exception){message="队列已保存，后台调度失败，请重试";UnifiedLog.event("magnet_queue","schedule_failed",error=e)}
        }
        return true
    }
    private fun backToTaskList(){
        overlayDetail=false
        MagnetFloatService.setListVisible(true)
        returnToQueue()
    }
    /** Clear the local task only. No deletion, cancellation, or index mutation on 115. */
    private fun requestClearViewed(expectedId:String?=selectedQueueId,expectedHash:String?=null){
        val item=parseQueue.find(account,expectedId)?:return
        val hash=expectedHash?:item.hash
        cleanupConfirmation.request("清除当前磁力任务？",MagnetQueuePresentation.title(item)+"\n仅移除本地任务，不删除网盘文件或下载历史。"){
            clearViewedMagnet(item.id,hash)
        }
    }
    private fun clearViewedMagnet(expectedId:String?=selectedQueueId,expectedHash:String?=null){
        if(busy||account.isBlank()||UserSessionManager.uid!=account||expectedId==null||selectedQueueId!=expectedId)return
        val hash=expectedHash?:MagnetIdentity.hash(input)
        if(hash.isBlank())return
        try{
            if(!parseQueue.dismissViewed(account,expectedId,hash)){
                message="任务正在解析，请结束后清除"
                return
            }
        }catch(e:Exception){
            message="清除任务失败，请重试"
            UnifiedLog.event("magnet_queue","dismiss_viewed_failed",error=e)
            return
        }
        UnifiedLog.event("magnet_queue","dismiss_viewed")
        autoInputArmed=false;pendingOverlayItem=null
        refreshQueueView()
        backToTaskList()
        if(!isFinishing)message="已清除当前磁力任务，网盘文件及下载记录保留"
    }
    private fun returnToQueue(){
        closeResource();selectedQueueId=null;dest=intent.getStringExtra("cid")?: "0";input="";retryLink=null;unresolvedLink=null
        cachedTorrent=null;localMetadata=null;showMatches=false;matchingTasks=emptyList()
        confirmCloud=null;confirmRetry=null;dhtConsentLink=null
        downloadLocations=null;locationHash=""
        message="离线任务列表"
        refreshQueueView()
    }
    private fun openQueueItem(item:MagnetQueueItem){
        if(busy||item.pending)return
        if(item.state==MagnetQueueState.WAITING_LOGIN){
            runTask {
                message="正在重新验证当前账号"
                try{
                    AccountLoginGate.verify(auth,account,maxAgeMillis=0L)
                    parseQueue.resumeLogin(account)
                    refreshQueueView()
                    MagnetParseQueue.schedule(applicationContext,account)
                    message="账号验证成功，已恢复任务"
                }catch(e:CancellationException){throw e}
                catch(e:LoginRequiredException){
                    message="115账号验证失败，请在网盘设置中重新登录"
                    startActivity(Intent(this@MagnetActivity,github.zerorooot.nap511.MainActivity::class.java))
                }
            }
            return
        }
        if(MagnetQueuePresentation.canRestart(item)){
            parseQueue.start(account,item.id);refreshQueueView()
            lifecycleScope.launch{try{MagnetParseQueue.schedule(applicationContext,account)}catch(e:CancellationException){throw e}catch(e:Exception){message="后台调度失败，请重试"}}
            return
        }
        returnToQueue()
        selectedQueueId=item.id;input=item.link;retryLink=item.link;autoInputArmed=false
        runTask{
            val cfg=settings.settingUiStateFlow.first{it.isLoaded}
            cloudLayout=cfg.cloudLayout();service.layout=cloudLayout
            dest=item.dest;cloudFirst=cfg.magnetCloudFirst;autoConfirm=cfg.magnetAutoConfirm;historyPages=cfg.magnetHistoryPages
            message=if(item.state==MagnetQueueState.ACTION)MagnetQueuePresentation.label(item) else item.detail
            when(item.state){
                MagnetQueueState.MANAGED->{
                    val current=store.records(account).firstOrNull{it.cid==item.recordCid&&it.hash==item.hash}
                    if(current==null||!service.owned(current)){unresolvedLink=item.link;localConflict=true;message="原任务目录已变化，请重新查询"}
                    else{openRecord(current);load(current)}
                }
                MagnetQueueState.INDEXED->if(!openIndexed(item.hash)){unresolvedLink=item.link;message="索引文件已变化，请重新查询"}
                MagnetQueueState.CLOUD->{
                    val converted=store.activeRecords(account).firstOrNull{it.hash==item.hash&&it.key.startsWith("batch:")&&it.completedProof}
                    if(converted!=null){openRecord(converted);load(converted);return@runTask}
                    val receipt=store.batchReceipt(account,item.hash)
                    if(receipt!=null&&receipt.outcome!=BatchSubmitOutcome.REJECTED){
                        val matches=service.batchHistory(account,setOf(item.hash),maxOf(1,historyPages),includeFailed=true)[item.hash].orEmpty()
                            .filter{it.task.wpPathId==receipt.root}
                        if(matches.any{it.type!=OfflineTaskType.FailedList})showExistingCloud(matches.filter{it.type!=OfflineTaskType.FailedList})
                        else{unresolvedLink=item.link;localConflict=true;message=if(matches.isEmpty())"批量提交等待云端确认" else "批量云下载失败";refreshDownloadLocations(item.link)}
                    }else showExistingCloud(item.cloudTasks.orEmpty())
                }
                MagnetQueueState.SEED->cachedTorrent=item.seed
                MagnetQueueState.LOCAL->{
                    localMetadata=MagnetMetadataResolver(this@MagnetActivity,repo).cached(account,item.hash)
                    if(localMetadata==null){unresolvedLink=item.link;message="本地元数据已过期，请重新解析"}
                }
                MagnetQueueState.LOCAL_EXISTING->{
                    unresolvedLink=item.link;lookupSucceeded=false;localConflict=true
                    message="本地已有下载历史 · 未重复解析或下载；可手动检查文件位置"
                }
                MagnetQueueState.ACTION->{
                    unresolvedLink=item.link;lookupSucceeded=item.cloudChecked;localConflict=item.localConflict
                    refreshDownloadLocations(item.link)
                }
                else->Unit
            }
        }
    }
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Composable private fun ColumnScope.QueueList(){
        val cleanupScope=rememberCoroutineScope()
        val cfg by settings.settingUiStateFlow.collectAsState()
        val ltxEnabled=cfg.offlineClassificationEnabled&&cfg.magnetLtxEnabled
        val urlQueue=remember{OfflineUrlQueue(this@MagnetActivity)}
        val urlVersion by OfflineUrlQueue.changes.collectAsState()
        val urlRows=remember(account,urlVersion){urlQueue.items(account)}
        var protocol by remember(account){mutableStateOf<String?>(null)}
        val protocolRows=urlRows.filter{protocol==null||it.protocolLabel==protocol}
        val showMagnet=protocol==null||protocol=="MAGNET"
        fun urlCategory(row:OfflineUrlItem)=when(row.state){
            OfflineUrlState.QUEUED->MagnetQueueFilter.PARSING
            OfflineUrlState.VERIFY->MagnetQueueFilter.ACTION
            OfflineUrlState.DOWNLOADING->MagnetQueueFilter.DOWNLOADING
            OfflineUrlState.COMPLETED->MagnetQueueFilter.CLOUD
            OfflineUrlState.FAILED->MagnetQueueFilter.FAILED
        }
        val historyVersion by Ed2kHistory.changes.collectAsState()
        val downloaded by produceState(emptySet<String>(),account,historyVersion){
            value=withContext(Dispatchers.IO){Ed2kHistory.get(this@MagnetActivity).indexRows(account).map{it.identity}.toSet()}
        }
        LaunchedEffect(account){
            while(account.isNotBlank()&&UserSessionManager.uid==account){
                if(urlQueue.items(account).any{it.state in listOf(OfflineUrlState.QUEUED,OfflineUrlState.VERIFY,OfflineUrlState.DOWNLOADING)||it.classificationPending})
                    OfflineUrlQueue.schedule(applicationContext,account)
                delay(30_000)
            }
        }
        val pending=remember(account,queueVersion){parseQueue.activeCount(account)}+urlRows.count{it.state in listOf(OfflineUrlState.QUEUED,OfflineUrlState.VERIFY,OfflineUrlState.DOWNLOADING)}
        var filter by remember(account){mutableStateOf(MagnetQueueFilter.read(this@MagnetActivity,account))}
        var protocolMenu by remember{mutableStateOf(false)}
        var directoryEdit by remember(account){mutableStateOf<OfflineUrlItem?>(null)}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box{
                TextButton(onClick={protocolMenu=true}){Text("协议："+(protocol?:"全部"))}
                DropdownMenu(protocolMenu,{protocolMenu=false}){
                    (listOf<String?>(null)+offlineDirectoryProtocols).forEach{p->
                        DropdownMenuItem(text={Text(p?:"全部协议")},onClick={protocol=p;filter=MagnetQueueFilter.ALL;protocolMenu=false})
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick={OfflineUrlQueue.schedule(applicationContext,account);parseQueue.resetRefresh(account);lifecycleScope.launch{enqueueExternal(emptyList())}}){Text("刷新")}
        }
        LaunchedEffect(ltxEnabled,filter){if(!ltxEnabled&&filter==MagnetQueueFilter.LTX_UNVERIFIED)filter=MagnetQueueFilter.ALL}
        var visibleLimit by remember(account,filter,protocol){mutableIntStateOf(100)}
        val magnetCounts=remember(account,queueVersion){parseQueue.counts(account)}
        val counts=MagnetQueueFilter.entries.associateWith{f->
            (if(showMagnet)magnetCounts[f]?:0 else 0)+protocolRows.count{f==MagnetQueueFilter.ALL||urlCategory(it)==f}
        }
        val shown=if(showMagnet)remember(account,queueVersion,filter,visibleLimit){parseQueue.page(account,filter,visibleLimit,newest=true)} else emptyList()
        val urlShown=protocolRows.filter{filter==MagnetQueueFilter.ALL||urlCategory(it)==filter}.sortedByDescending{maxOf(it.createdAt,it.submittedAt)}.take(visibleLimit)
        val combined=(shown.map{Pair<MagnetQueueItem?,OfflineUrlItem?>(it,null)}+urlShown.map{Pair<MagnetQueueItem?,OfflineUrlItem?>(null,it)}).sortedByDescending{(magnet,url)->
            magnet?.createdAt?:url?.let{maxOf(it.createdAt,it.submittedAt)}?:0L
        }.take(visibleLimit)
        val total=counts[MagnetQueueFilter.ALL]?:0
        val matching=counts[filter]?:0
        Text("显示 "+combined.size+"/"+matching+" 个 · 共 "+total+" 个任务 · "+pending+" 个处理中")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            MagnetQueueFilter.entries.filter{(it!=MagnetQueueFilter.LTX_UNVERIFIED||ltxEnabled)&&(showMagnet||it in setOf(MagnetQueueFilter.ALL,MagnetQueueFilter.ACTION,MagnetQueueFilter.DOWNLOADING,MagnetQueueFilter.PARSING,MagnetQueueFilter.CLOUD,MagnetQueueFilter.FAILED))}.forEach{option->
                val active=option==filter
                Surface(shape=MaterialTheme.shapes.small,
                    color=if(active)MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant){
                    Text(option.label+" ("+(counts[option]?:0)+")",style=MaterialTheme.typography.labelLarge,
                        modifier=Modifier.semantics{this.selected=active}.combinedClickable(
                            onClick={
                                filter=option
                                MagnetQueueFilter.save(this@MagnetActivity,account,option)
                            },
                            onLongClickLabel="清理${option.label}磁力任务",
                            onLongClick=if(protocol=="MAGNET") ({
                                parseQueue.requestCleanup(this@MagnetActivity,cleanupScope,account,option){title,detail,action->
                                    cleanupConfirmation.request(title,detail,"清理",action)
                                }
                            }) else null
                        ).padding(horizontal=12.dp,vertical=10.dp))
                }
            }
        }
        if(total==0)Text("选择新建离线任务，或从其他应用分享链接")
        else if(shown.isEmpty()&&urlShown.isEmpty())Text("当前筛选没有任务",style=MaterialTheme.typography.bodySmall)
        key(filter){
        LazyColumn(Modifier.fillMaxWidth().weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){
            items(combined,key={ (magnet,url)->url?.let{"url:"+it.key}?: "magnet:"+magnet!!.id }){(magnet,url)->
            if(url!=null){
                val row=url
                val uid=account
                OfflineUrlTaskCard(row,cfg.offlineClassificationEnabled,row.key in downloaded,
                    onOpen={locateUrl(row)},onCopy={row.link.copy(this@MagnetActivity)},
                    onRecheck={if(UserSessionManager.uid==uid&&urlQueue.recheck(uid,row))OfflineUrlQueue.schedule(applicationContext,uid)},
                    onRetry={cleanupConfirmation.request("重新提交离线任务？","已有云端任务可能返回10008，不会删除原有文件。"){
                        if(UserSessionManager.uid==uid&&urlQueue.retry(uid,row))OfflineUrlQueue.schedule(applicationContext,uid)
                    }},
                    onRemove={cleanupConfirmation.request("移除本地任务？","保留网盘文件及永久历史。"){
                        if(UserSessionManager.uid==uid)urlQueue.remove(uid,row)
                    }},onChangeTarget={directoryEdit=row})
            }else if(magnet!=null){
                val item=magnet
                Card(modifier=Modifier.fillMaxWidth()){
                    Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable(enabled=!item.pending&&!busy){openQueueItem(item)}){
                            Text(MagnetQueuePresentation.title(item),style=MaterialTheme.typography.titleSmall,maxLines=2)
                            Text("MAGNET · "+(if(!ltxEnabled&&item.state==MagnetQueueState.LTX_UNVERIFIED)"待重新解析" else MagnetQueuePresentation.label(item)),style=MaterialTheme.typography.bodySmall,
                                color=androidx.compose.ui.graphics.Color(MagnetQueuePresentation.color(
                                    MagnetQueuePresentation.tone(item),androidx.compose.foundation.isSystemInDarkTheme())))
                            if(item.state==MagnetQueueState.RUNNING||item.waitingCloud){
                                val percent=item.downloadPercent
                                if(percent==null)LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=4.dp))
                                else LinearProgressIndicator(progress={percent/100f},modifier=Modifier.fillMaxWidth().padding(top=4.dp))
                            }
                        }
                        var menu by remember(item.id,account){mutableStateOf(false)}
                        Box{
                            TextButton(onClick={menu=true}){Text("⋮",style=MaterialTheme.typography.titleLarge)}
                            DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                                MagnetQueuePresentation.actions(item).forEach{action->
                                    DropdownMenuItem(text={Text(action.title)},onClick={
                                        menu=false
                                        val uid=account
                                        if(uid.isNotBlank()&&UserSessionManager.uid==uid){
                                            val current=parseQueue.find(uid,item.id)
                                            if(current!=null&&current.hash==item.hash&&action in MagnetQueuePresentation.actions(current)){
                                                if(!MagnetQueueActionSupport.perform(this@MagnetActivity,current,action)){
                                                    when(action){
                                                        MagnetQueueAction.RESTART,MagnetQueueAction.OPEN->openQueueItem(current)
                                                        MagnetQueueAction.REMOVE->cleanupConfirmation.request("移除磁力任务？",MagnetQueuePresentation.title(current)+"\n仅移除本地任务记录，不删除网盘文件。"){
                                                            if(account==uid&&UserSessionManager.uid==uid){parseQueue.remove(uid,current.id);refreshQueueView()}
                                                        }
                                                        else->Unit
                                                    }
                                                }
                                            }
                                        }
                                    })
                                }
                            }
                        }
                    }
                }
            }
            }
            if(combined.size<matching)item(key="load_more"){
                TextButton(onClick={visibleLimit+=100},modifier=Modifier.fillMaxWidth()){Text("加载更多（剩余 ${matching-combined.size} 条）")}
            }
        }
        }
        Row{
            TextButton(onClick={OfflineUrlQueue.schedule(applicationContext,account);parseQueue.resetRefresh(account);lifecycleScope.launch{MagnetParseQueue.schedule(applicationContext,account)}}){Text("刷新任务")}
            TextButton(onClick={minimizePopup()}){Text("折叠")}
        }
        Row{
            TextButton(onClick={enableFloatingIcon()}){Text(if(overlayAllowed)"显示悬浮图标" else "授权悬浮窗")}
            if(overlayAllowed)TextButton(onClick={MagnetFloatService.hide(this@MagnetActivity)}){Text("隐藏图标")}
            TextButton(onClick={startActivity(MagnetActivity.intent(this@MagnetActivity,emptyList()))}){Text("磁力历史与工具")}
        }
        directoryEdit?.let{row->
            val uid=account
            ScopedRootPicker(uid,emptyMap(),onDismiss={directoryEdit=null},onSave={chosen->
                chosen.keys.firstOrNull()?.let{cid->
                    if(UserSessionManager.uid==uid&&urlQueue.changeDestination(uid,row,cid)){
                        if(row.state==OfflineUrlState.QUEUED)OfflineUrlQueue.schedule(applicationContext,uid)
                    }else message="任务已变化，请重新选择"
                }
                directoryEdit=null
            },single=true,allowCreate=true)
        }
    }
    @Composable private fun NewOfflineTaskDialog(){
        val cfg by settings.settingUiStateFlow.collectAsState()
        val links=remember(draftLinks){draftLinks.handleText().mapNotNull(OfflineLink::parse)}
        val magnets=links.count{it.protocol==OfflineProtocol.MAGNET}
        val directCount=links.size-magnets+if(draftDirect&&!cfg.effectiveLtxOnly)magnets else 0
        var submitting by remember{mutableStateOf(false)}
        var error by remember{mutableStateOf("")}
        var picker by remember{mutableStateOf(false)}
        val scope=rememberCoroutineScope()
        val torrentPicker=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null)startActivity(Intent(this@MagnetActivity,github.zerorooot.nap511.ui.activity.TorrentTaskActivity::class.java)
                .setAction(Intent.ACTION_VIEW).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply{if(draftCid.isNotBlank()){putExtra("targetCid",draftCid);putExtra("targetPath",draftPath)}})
        }
        AlertDialog(onDismissRequest={if(!submitting)clearDraft()},title={Text("新建离线任务")},text={
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(draftLinks,{draftLinks=it},label={Text("粘贴离线链接")},minLines=2,maxLines=4,modifier=Modifier.fillMaxWidth(),enabled=!submitting)
                if(links.isEmpty())Text("支持 Magnet、ED2K、HTTP、HTTPS、FTP；BT 种子文件另选。")
                else Text(links.groupingBy{it.protocol}.eachCount().entries.joinToString(" · "){it.key.name+" "+it.value+" 条"})
                if(magnets>0){
                    Text("磁力处理方式")
                    if(!cfg.effectiveLtxOnly)Text("加入任务台后自动记住本次选择",style=MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        RadioButton(!draftDirect||cfg.effectiveLtxOnly,{draftDirect=false},enabled=!submitting);Text("解析并选择文件")
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        RadioButton(draftDirect&&!cfg.effectiveLtxOnly,{draftDirect=true},enabled=!cfg.effectiveLtxOnly&&!submitting);Text("完整离线（不解析种子）")
                    }
                }
                if(links.any{it.protocol==OfflineProtocol.ED2K})Text("电驴：单文件离线 · 不需要 BT 文件选择。完成后可核实、打开、播放或下载。")
                if(directCount>0){
                    Text("直接离线将在选定目录提交；启用的自动分类规则可能调整目标。")
                    OutlinedTextField(draftDelay,{draftDelay=it},label={Text("延迟提交（分钟，0立即）")},singleLine=true,enabled=!submitting)
                }
                Text("下载目录",style=MaterialTheme.typography.titleSmall)
                if(draftCid.isNotBlank())Text(draftPath.ifBlank{"已指定目录 · 提交时核实"})
                else (links.map{it.protocol.name}.distinct().ifEmpty{listOf("BT")}).forEach{protocol->
                    Text("$protocol： "+cfg.offlineDirectory().label(protocol),style=MaterialTheme.typography.bodySmall)
                }
                Row{
                    TextButton(enabled=!submitting,onClick={draftCid="";draftPath=""}){Text("按协议默认目录")}
                    TextButton(enabled=!submitting,onClick={picker=true}){Text("选择网盘目录")}
                }
                TextButton(enabled=!submitting,onClick={torrentPicker.launch(arrayOf("application/x-bittorrent","application/octet-stream"))}){Text("选择 BT 种子文件")}
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            TextButton(enabled=!submitting&&links.isNotEmpty()&&(draftCid.isBlank()||DirectoryScope.validId(draftCid))&&
                (directCount==0||(draftDelay.toLongOrNull()?.let{it in 0L..1440L}==true))&&account.isNotBlank()&&UserSessionManager.uid==account,onClick={
                submitting=true
                val uid=account
                val selectedDirect=draftDirect
                val rememberMode=magnets>0&&!cfg.effectiveLtxOnly
                scope.launch{
                    try{
                        val session=SessionGuard.capture(uid)
                        session.requireValid()
                        if(enqueueExternal(links.map{it.original},draftCid.ifBlank{null},draftDelay.toLongOrNull()?:0,selectedDirect)){
                            // Do not overwrite Magnet preferences from ED2K/BT-only,
                            // cancelled drafts, another account or a forced LTX route.
                            val latest=settings.settingUiStateFlow.value
                            if(rememberMode&&session.valid()&&latest.uid==uid&&!latest.effectiveLtxOnly){
                                draftModePrefs.edit().putBoolean(uid,selectedDirect).apply()
                            }
                            clearDraft();message="已加入离线任务台"
                        }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){error="无法加入任务，请确认账号及目标目录";UnifiedLog.event("offline","draft_enqueue_failed",error=e)}
                    finally{submitting=false}
                }
            }){Text(if(submitting)"正在确认…" else "加入任务台")}
        },dismissButton={TextButton(enabled=!submitting,onClick={clearDraft()}){Text("取消")}})
        if(picker)ScopedRootPicker(account,emptyMap(),onDismiss={picker=false},onSave={chosen->
            chosen.entries.firstOrNull()?.let{draftCid=it.key;draftPath=it.value};picker=false
        },single=true,allowCreate=true)
    }
    private fun locateUrl(row:OfflineUrlItem){
        if(account.isBlank()||UserSessionManager.uid!=account||locatingUrl)return
        urlResourceRow=row;urlResource=null;urlMessage="正在核实云端文件…";locatingUrl=true
        val uid=account
        lifecycleScope.launch{
            try{
                urlResource=withContext(Dispatchers.IO){resolveOfflineTaskResource(this@MagnetActivity,repo,uid,row)}
                urlMessage=if(urlResource==null)"尚未核实到准确文件；历史完成记录已保留。可以重新核实云端任务。" else if(urlResource?.exactBinding==false)"已核实任务目录；目录内文件未建立准确身份绑定" else "已核实资源"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){urlMessage="核实未完成，请重试";UnifiedLog.event("offline","resource_locate_failed",error=e)}
            finally{locatingUrl=false}
        }
    }
    @Composable private fun OfflineResourceDialog(row:OfflineUrlItem){
        val scope=rememberCoroutineScope()
        val uid=account
        AlertDialog(onDismissRequest={if(!locatingUrl)urlResourceRow=null},title={Text(row.title)},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(urlMessage)
                if(locatingUrl)LinearProgressIndicator(Modifier.fillMaxWidth())
                urlResource?.let{resource->
                    Text(resource.file?.name?:"已核实任务文件夹")
                    TextButton(onClick={if(UserSessionManager.uid==uid)openDownloadLocation(resource.directory)}){Text("打开网盘所在目录")}
                    resource.file?.let{file->
                        if(file.pickCode.isNotBlank()){
                            Button(onClick={if(UserSessionManager.uid==uid)startActivity(TransferActivity.downloadIntent(this@MagnetActivity,file))}){Text("下载到手机")}
                            if(MagnetFilter.isVideo(file.name,file.isVideo==1))TextButton(onClick={
                                scope.launch{
                                    try{
                                        val session=SessionGuard.capture(uid)
                                        val cfg=settings.settingUiStateFlow.first{it.isLoaded&&it.uid==uid}
                                        val video=PlaybackResolver(repo).resolve(VideoBean(pickCode=file.pickCode,fileId=file.fileId,name=file.name),0,forceTranscode=cfg.videoLinkMode)
                                            .copy(parentId=resource.directory,fileSize=file.size)
                                        val params=LaunchVideoParams(video,VideoAttributeBean(isAutoRotate=cfg.autoRotateEnabled,videoLinkMode=cfg.videoLinkMode,
                                            autoJumpRetry=cfg.autoJumpRetry,hideLoading=cfg.hideLoadingView,positionAfterAt=cfg.positionAfterAt,automaticSubtitle=cfg.automaticSubtitle,
                                            videoRepeatMode=cfg.videoRepeatMode,holdSpeedEnabled=cfg.holdSpeedEnabled,seekSeconds=cfg.seekSeconds,controlHideSeconds=cfg.controlHideSeconds),
                                            emptyList(),listOf(file.toPlaybackItem(resource.directory)),resource.directory)
                                        session.requireValid()
                                        startActivity(Intent(this@MagnetActivity,VideoActivity::class.java).putExtra("bean",Gson().toJson(params)))
                                    }catch(e:CancellationException){throw e}
                                    catch(e:Exception){urlMessage="打开播放器失败";UnifiedLog.event("offline","resource_play_failed",error=e)}
                                }
                            }){Text("播放")}
                        }
                    }
                }
                if(!locatingUrl&&urlResource==null)TextButton(onClick={
                    if(UserSessionManager.uid==uid&&OfflineUrlQueue(this@MagnetActivity).recheck(uid,row))OfflineUrlQueue.schedule(applicationContext,uid)
                    urlResourceRow=null
                }){Text("重新核实云端任务")}
            }
        },confirmButton={TextButton(enabled=!locatingUrl,onClick={urlResourceRow=null}){Text("关闭")}})
    }
    private fun enableFloatingIcon(){
        if(MagnetFloatService.hasPermission(this)){MagnetFloatService.show(this);message="悬浮图标将在任务窗口关闭后显示"}
        else{
            requestFloatOnResume=true
            try{startActivity(MagnetFloatService.permissionIntent(this))}
            catch(e:Exception){requestFloatOnResume=false;message="请在系统设置中允许Y115显示在其他应用上层"}
        }
    }
    private fun minimizePopup(){
        if(!externalMode||!isTaskRoot){message="当前窗口不能独立折叠";return}
        MagnetPopupSession.set(this,true)
        MagnetFloatService.clearReturnToOverlayList()
        MagnetFloatService.show(this)
        if(moveTaskToBack(true)){MagnetFloatService.setListVisible(false)}
        else{MagnetPopupSession.set(this,false);message="暂时无法折叠窗口"}
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun showPopupNotification(){
        val manager=getSystemService(android.app.NotificationManager::class.java)?:return
        if(!manager.areNotificationsEnabled())return
        runCatching{
            manager.createNotificationChannel(android.app.NotificationChannel(POPUP_CHANNEL,"磁力窗口",android.app.NotificationManager.IMPORTANCE_LOW))
            val restore=MagnetFloatService.entryIntent(this)
            val pending=android.app.PendingIntent.getActivity(this,POPUP_NOTIFICATION,restore,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val notification=androidx.core.app.NotificationCompat.Builder(this,POPUP_CHANNEL)
                .setSmallIcon(github.zerorooot.nap511.R.mipmap.ic_launcher)
                .setContentTitle("115 磁力窗口已折叠")
                .setContentText("点击恢复文件选择窗口")
                .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true).build()
            manager.notify(POPUP_NOTIFICATION,notification)
        }
    }
    private fun cancelPopupNotification(){
        getSystemService(android.app.NotificationManager::class.java)?.cancel(POPUP_NOTIFICATION)
    }
    override fun onDestroy() {
        if(externalMode&&isFinishing){
            MagnetFloatService.setListVisible(false)
            MagnetPopupSession.set(this,account.isNotBlank()&&(parseQueue.count(account)>0||OfflineUrlQueue(this).items(account).isNotEmpty()))
            cancelPopupNotification()
        }
        PreviewUse.screenClosed()
        TempCategoryWorker.schedule(applicationContext,immediate=true)
        super.onDestroy()
    }
    private fun observeArchive() {
        if (archiveObserved || account.isBlank() || UserSessionManager.uid != account) return
        archiveObserved = true
        WorkManager.getInstance(applicationContext).getWorkInfosForUniqueWorkLiveData(PlayedArchiveWorker.name(account))
            .observe(this) { infos ->
                val before = playedPending
                updateRecords()
                if (before > playedPending && infos.any { it.state == WorkInfo.State.SUCCEEDED } && !busy) {
                    message = "已播放归档已更新，剩余待归档 $playedPending 个"
                }
            }
    }
    private fun updateRecords() {
        records=store.records(account)
        playedFolder=runCatching{store.playedRoot(account)}.getOrNull()
        playedPending=runCatching{store.pendingPlayed(account).size}.getOrDefault(0)
    }
    private fun archivePlayed()=runTask{
        check(!PreviewUse.videoBusy()&&!TransferGuard.active(this,account)){"请先结束播放及传输任务"}
        cloudLayout=settings.settingUiStateFlow.first{it.isLoaded}.cloudLayout();service.layout=cloudLayout
        val count=service.archivePlayed(account)
        updateRecords()
        record?.let{load(it)}
        message="已归档 $count 个实际播放视频；待归档 $playedPending 个（等待任务完成或核实文件）"
    }
    private fun openManagedFolder(folder:CloudFolder)=runTask{
        cloudLayout=settings.settingUiStateFlow.first{it.isLoaded}.cloudLayout();service.layout=cloudLayout
        val cid=service.existingManagedFolder(account,folder)
        if(cid==null){message="网盘尚未找到 /"+cloudLayout.root+"/"+cloudLayout.name(folder);return@runTask}
        startActivity(Intent(this@MagnetActivity,github.zerorooot.nap511.MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse("nap511://detail/jump?param="+cid)))
    }
    private fun openPlayedFolder()=runTask{
        cloudLayout=settings.settingUiStateFlow.first{it.isLoaded}.cloudLayout();service.layout=cloudLayout
        val root=service.openPlayedRoot(account)
        updateRecords()
        startActivity(Intent(this@MagnetActivity,github.zerorooot.nap511.MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse("nap511://detail/jump?param="+root.cid)))
    }
    private fun savePrefs()=prefs.write(videoOnly,minMiB)
    private fun PreviewEntry.selectable()=SelectableFile(file.fileId,file.name,file.size.toLongOrNull()?:-1,file.isVideo==1,file.fileId.isNotBlank())
    private fun applySelection(){
        selected=SelectionPolicy.defaults(entries.map{it.selectable()},minMiB,videoOnly,overrides)
    }
    private fun runTask(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        job = lifecycleScope.launch {
            try { check(AccountRuntime.awaitReady()){"账号初始化或切换中"};block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "操作失败" }
            finally { busy = false; updateRecords() }
        }
    }
    private fun retryMagnet(item:PreviewRecord):String="magnet:?xt=urn:btih:"+item.hash+
        (item.magnetName?.takeIf{it.isNotBlank()}?.let{"&dn="+java.net.URLEncoder.encode(it,"UTF-8")}.orEmpty())
    private fun openRecord(item: PreviewRecord) {
        (parseQueue.find(account,selectedQueueId)?:parseQueue.findHash(account,item.hash))?.takeIf{it.hash==item.hash&&it.recordCid!=item.cid}?.let{entry->
            parseQueue.update(account,entry.copy(state=MagnetQueueState.MANAGED,recordCid=item.cid,cloudTasks=null,stage=MagnetTaskStage.CLOUD_PENDING,detail="等待云端文件",lastRefresh=0,refreshChecks=0));refreshQueueView()
        }
        if(retryLink?.let{MagnetIdentity.hash(it)}!=item.hash)retryLink=retryMagnet(item)
        existingResource=null;indexedHash=null
        activeScanIncomplete=false
        unresolvedLink=null
        record = item; entries = emptyList(); selected = emptySet(); overrides.clear()
        cloudState = null; lastTaskCheck = 0L
        fileSearch = ""; selectedOnly = false
    }
    private fun updateQueueName(hash:String,cloudName:String?=null,seedName:String?=null,storedName:String?=null,
        files:List<PreviewEntry> = emptyList(),detail:String?=null,stage:MagnetTaskStage?=null){
        if(account.isBlank())return
        parseQueue.findHash(account,hash)?.takeIf{it.hash==hash&&(!externalMode||it.id==selectedQueueId)}?.let{entry->
            val named=entry.named(cloudName,seedName,storedName,files)
            val task=cloudState?.takeIf{it.task.infoHash.equals(hash,true)&&it.type==OfflineTaskType.DownloadingList}
            val percent=task?.task?.percentDone?.takeIf{it.isFinite()&&it>=0}?.coerceIn(0.0,100.0)?.toInt()
            parseQueue.update(account,if(detail!=null)named.copy(detail=detail,progressPercent=percent,stage=stage?:named.stage)else named,expected=entry)
        }
    }
    private fun updateQueueDetail(item:PreviewRecord,detail:String,stage:MagnetTaskStage){
        updateQueueName(item.hash,cloudName=cloudState?.task?.name,storedName=(store.latest(item)?:item).magnetName,files=entries,detail=detail,stage=stage)
    }
    private suspend fun load(original: PreviewRecord, fastFirst:Boolean=false) {
        val item=store.latest(original)?:original
        if(record?.key==item.key)record=item
        val scan = service.scan(item,stopWhen=if(fastFirst) { entry ->
            val f=entry.file
            f.pickCode.isNotBlank() && MagnetFilter.isVideo(f.name,f.isVideo==1) &&
                SelectionPolicy.selected(entry.selectable(),minMiB,videoOnly,overrides[f.fileId])
        } else null)
        activeScanIncomplete=scan.truncated
        entries = scan.files
        applySelection()
        if(fastFirst && item.oldCleanupKeys.orEmpty().isEmpty() && (!cloudLayout.classifyTemp||item.classificationVerified) && entries.any { it.file.fileId in selected && it.file.pickCode.isNotBlank() &&
                MagnetFilter.isVideo(it.file.name,it.file.isVideo==1) }) {
            updateQueueDetail(item,"已取得文件 · 点击查看",MagnetTaskStage.CLOUD_READY)
            message="已发现可播放的选中文件，可立即尝试播放；完整清单与任务状态将在后续刷新"
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastTaskCheck == 0L || now - lastTaskCheck >= 15000) {
            lastTaskCheck = now
            try {
                val previousType = cloudState?.type
                cloudState = service.taskState(item,maxPages=1)
                if (cloudState?.type == OfflineTaskType.CompletedList && previousType != OfflineTaskType.CompletedList) {
                    val finalScan = service.scan(item)
                    activeScanIncomplete=finalScan.truncated
                    entries = finalScan.files
                    applySelection()
                }
                if (!item.submitted && cloudState != null) {
                    record = item.copy(submitted = true, touched = System.currentTimeMillis()).also(store::put)
                }
                val completed=cloudState
                if(completed?.type==OfflineTaskType.CompletedList&&cloudLayout.classifyTemp){
                    try{
                        record=service.reconcileCompletedCategory(item,completed,PreviewScan(entries,activeScanIncomplete),allowMove={
                            settings.settingUiStateFlow.value.cloudLayout()==cloudLayout&&!TransferGuard.active(this@MagnetActivity,account)&&!PreviewUse.videoBusy()
                        })
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){UnifiedLog.event("magnet","temp_category_recheck_failed",error=e)}
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { cloudState = null }
        }
        var recycled=0
        if(cloudState?.type==OfflineTaskType.CompletedList&&item.oldCleanupKeys.orEmpty().isNotEmpty()){
            try{
                recycled=service.cleanupReplaced(record?:item,allowDelete={
                    settings.settingUiStateFlow.value.cloudLayout()==cloudLayout&&!TransferGuard.active(this@MagnetActivity,account)&&!PreviewUse.videoBusy()
                })
                record=store.latest(record?:item)?:record
            }catch(e:CancellationException){throw e}
            catch(e:Exception){UnifiedLog.event("magnet","redownload_old_cleanup_failed",error=e)}
        }
        val task = cloudState
        updateQueueDetail(record?:item,when{
            task?.type==OfflineTaskType.DownloadingList->if(entries.any{it.file.pickCode.isNotBlank()})"云下载中 · 已取得文件" else "云下载中"
            entries.any{it.file.fileId.isNotBlank()&&it.file.pickCode.isNotBlank()}->"已取得文件 · 点击查看"
            task?.type==OfflineTaskType.FailedList->"云下载失败 · 点击查看"
            task?.type==OfflineTaskType.CompletedList->"云任务完成，等待文件同步"
            else->"等待云端文件"
        },when{
            task?.type==OfflineTaskType.DownloadingList->MagnetTaskStage.CLOUD_PENDING
            entries.any{it.file.fileId.isNotBlank()&&it.file.pickCode.isNotBlank()}->MagnetTaskStage.CLOUD_READY
            task?.type==OfflineTaskType.FailedList->MagnetTaskStage.CLOUD_FAILED
            else->MagnetTaskStage.CLOUD_PENDING
        })
        val status = when (task?.type) {
            OfflineTaskType.CompletedList -> "云下载完成"
            OfflineTaskType.FailedList -> "云下载失败，请检查离线任务"
            OfflineTaskType.DownloadingList -> "云下载 ${task.task.percentDone.coerceIn(0.0,100.0).toInt()}%"
            null -> "云任务状态尚未确认"
        }
        message = "$status · 已发现 ${entries.size} 个文件" +
            (if (activeScanIncomplete) "（清单不完整，可刷新）" else "")+
            (if(recycled>0)" · 已将 $recycled 个旧临时目录移入回收站" else "")+
            (if(record?.oldCleanupKeys.orEmpty().isNotEmpty())" · 旧文件待核实清理" else "")
    }
    private fun fetchMetadata(link:String) = runTask {
        val uid=account
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        metadataBusy=true
        message="DHT解析中：只获取种子元数据，不提交115离线任务"
        MagnetParsePriority.enter(uid)
        try {
            localMetadata=MagnetMetadataResolver(this@MagnetActivity,repo).fetch(link,DhtMetadataPolicy(cfg.magnetDhtTimeout,cfg.magnetDhtRetries),uid)
            updateQueueName(MagnetIdentity.hash(link),seedName=localMetadata?.name)
            message="已验证磁力元数据，等待确认上传种子"
            DiagnosticReport.event(this@MagnetActivity,"magnet","dht_hit")
        } catch(e:CancellationException) { message="已取消解析";throw e }
        catch(e:Exception) {
            message=e.message ?: "DHT解析失败"
            DiagnosticReport.event(this@MagnetActivity,"magnet","dht_failed")
        } finally {metadataBusy=false;MagnetParsePriority.leave(uid)}
    }
    private fun uploadMetadata(metadata:LocalMagnetMetadata) = runTask {
        AccountLoginGate.verify(auth,account,maxAgeMillis=0L)
        localMetadata=null
        message="上传已验证种子并读取115文件清单"
        val seedDir=cloud.resolve(account,settings.settingUiStateFlow.first{it.isLoaded}.cloudLayout(),CloudFolder.SEEDS)
        cachedTorrent=MagnetMetadataResolver(this@MagnetActivity,repo).uploadAndResolve(metadata,account,seedDir.cid)
        updateQueueName(metadata.hash,seedName=cachedTorrent?.torrentName)
        message="请选择需要离线的文件"
    }
    private fun inspectMagnet(link:String) {
        if(busy)return
        autoInputArmed=false
        runTask {
        UnifiedLog.event("magnet","lookup_start")
        unresolvedLink=null;lookupSucceeded=false;localConflict=false;matchingTasks=emptyList()
        retryLink=link;confirmRetry=null
        automaticCheckBlocked=false
        showMatches=false;cachedTorrent=null;localMetadata=null;confirmCloud=null
        // Read the current persisted settings before choosing a route.
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        autoParse=cfg.magnetAutoParse;cloudFirst=cfg.magnetCloudFirst;autoConfirm=cfg.magnetAutoConfirm;historyPages=cfg.magnetHistoryPages
        val hash=MagnetIdentity.hash(link)
        if(hash.isNotBlank()&&parseQueue.findHash(account,hash)==null){
            val explicit=intent.getStringExtra("cid")?.takeIf{it!="0"}
            val target=resolveOfflineDestination(applicationContext,repo,account,cfg,"MAGNET",explicit)
            withContext(Dispatchers.IO){parseQueue.enqueue(account,listOf(link),target.ifBlank{"0"},true,explicit!=null,selectionOnly=true)}
            MagnetParseQueue.schedule(applicationContext,account)
            startActivity(resumeIntent(this@MagnetActivity))
            message="解析任务已加入离线工作台"
            return@runTask
        }
        cloudLayout=cfg.cloudLayout();service.layout=cloudLayout
        message="正在查询已有资源"
        if(blockKnownHistory(link))return@runTask
        if(openIndexed(MagnetIdentity.hash(link)))return@runTask
        if(!allowLtx(link,cfg.effectiveLtxOnly))return@runTask
        UnifiedLog.event("magnet","route_cloud_first",code=if(cloudFirst)1 else 0)
        UnifiedLog.event("magnet","route_auto_confirm",code=if(autoConfirm)1 else 0)
        if(externalMode&&MagnetRoutePolicy.directCloud(cloudFirst,autoConfirm,parseQueue.findHash(account,MagnetIdentity.hash(link))?.selectionOnly==true)){
            runDirectCloud(link)
            return@runTask
        }
        when(val result=MagnetLookup(this@MagnetActivity,repo,store,service).find(account,link,dest,cloudFirst&&parseQueue.findHash(account,hash)?.selectionOnly!=true,historyPages)){
            is MagnetLookupResult.Managed -> {
                val item=result.record.copy(touched=System.currentTimeMillis()).also(store::put)
                openRecord(item);load(item,fastFirst=true)
                DiagnosticReport.event(this@MagnetActivity,"magnet","managed_hit")
            }
            is MagnetLookupResult.Cloud -> showExistingCloud(result.tasks)
            is MagnetLookupResult.Seed -> {
                cachedTorrent=result.bean
                updateQueueName(MagnetIdentity.hash(link),seedName=result.bean.torrentName)
                message="已取得匹配种子清单，可在离线前过滤"
                DiagnosticReport.event(this@MagnetActivity,"magnet","seed_hit")
            }
            is MagnetLookupResult.Local -> {
                localMetadata=result.metadata
                updateQueueName(MagnetIdentity.hash(link),seedName=result.metadata.name)
                message="已复用本机验证过的种子元数据，无需重新连接DHT"
            }
            is MagnetLookupResult.Unresolved -> {
                unresolvedLink=link;lookupSucceeded=result.cloudChecked;localConflict=result.localConflict
                message=if(result.localConflict)"历史目录未能确认，请先检查网盘；不会自动重复提交"
                    else if(result.cloudChecked && historyPages==0)"已跳过云端历史检查，可解析种子或提交云下载"
                    else if(result.cloudChecked)"本次有限查询未找到已有资源，可解析种子或明确提交云下载"
                    else "云任务查询未完成；请重试查询，或选择种子解析"
                DiagnosticReport.event(this@MagnetActivity,"magnet","metadata_unavailable")
                if(MagnetRoutePolicy.preferCloud(cloudFirst,lookupSucceeded,localConflict)){
                    requestCloud(link)
                }
            }
        }
        }
    }
    private suspend fun showExistingCloud(tasks:List<PreviewTaskState>){
        matchingTasks=tasks
        val candidate=tasks.firstOrNull{MagnetRoutePolicy.readableTask(it.type==OfflineTaskType.CompletedList,it.task.status,it.task.fileId)}
        if(candidate!=null){
            try {openExisting(candidate);return}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                UnifiedLog.event("magnet","existing_resource_read_failed",error=e)
                existingResource=null;entries=emptyList();selected=emptySet()
                if(store.batchReceipt(account,candidate.task.infoHash)!=null&&openIndexed(candidate.task.infoHash))return
            }
        }
        showMatches=true
        message=if(candidate!=null)"已有任务记录，但文件目录无法读取；可查看网盘或重新下载" else "找到已有离线任务，无需重复提交"
        DiagnosticReport.event(this@MagnetActivity,"magnet","existing_task")
    }
    private fun blockKnownHistory(link:String):Boolean{
        val hash=MagnetIdentity.hash(link)
        if(hash.isBlank()||store.activeRecords(account).any{it.hash==hash})return false
        if(!service.hasLocalCloudHistory(account,hash))return false
        UnifiedLog.event("magnet","local_history_hit_before_metadata")
        unresolvedLink=link;retryLink=link;lookupSucceeded=false;localConflict=true
        message="本地已有磁力记录 · 无需重复解析，可查看位置或明确重新下载"
        if(service.hasLocalCloudHistory(account,hash)){
            parseQueue.findHash(account,hash)?.takeIf{it.hash==hash&&!it.pending&&!it.waitingCloud}?.let{item->
                parseQueue.update(account,item.asLocalExisting(store.index.localCompletedName(account,hash)),expected=item)
                refreshQueueView()
            }
        }
        return true
    }
    private suspend fun allowLtx(link:String,enabled:Boolean,seed:github.zerorooot.nap511.data.model.TorrentFileBean?=null):Boolean{
        if(!enabled)return true
        message="正在对比本地磁力记录 / 验证 LTX"
        val revision=UserSessionManager.revision.value
        val uid=account
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        var failure:String?=null
        var resolvedName:String?=null
        MagnetParsePriority.enter(uid)
        val decision=try{
            AccountLoginGate.verify(auth,account)
            MagnetLtxGate.evaluate(this,repo,uid,link,seed,DhtMetadataPolicy(cfg.magnetDhtTimeout,cfg.magnetDhtRetries),onUnavailable={failure=it},onName={resolvedName=it},keywords=cfg.magnetLtxKeywords).also{
                if(it==LtxDecision.UNKNOWN)AccountLoginGate.verify(auth,account,maxAgeMillis=15_000L)
            }
        }catch(e:CancellationException){throw e}catch(e:Exception){
            if(AccountLoginGate.isRejection(e)){
                parseQueue.findHash(account,MagnetIdentity.hash(link))?.takeIf{!it.pending&&!it.waitingCloud}?.let{item->
                    parseQueue.update(account,item.copy(state=MagnetQueueState.WAITING_LOGIN,detail="等待登录115 · 登录后重新确认",resumeAfterLogin=false),expected=item)
                    refreshQueueView()
                }
                message="115账号未登录或已失效，请重新登录";return false
            }
            UnifiedLog.event("magnet_ltx","manual_verification_unavailable",error=e)
            LtxDecision.UNKNOWN
        }finally{MagnetParsePriority.leave(uid)}
        if(decision==LtxDecision.ALLOW)return true
        val decisionDetail=if(decision==LtxDecision.UNKNOWN&&failure!=null)"待验证 LTX · "+failure+" · 点击重试" else decision.message
        val hash=MagnetIdentity.hash(link)
        parseQueue.findHash(account,hash)?.takeIf{it.hash==hash&&!it.waitingCloud&&!it.pending}?.let{item->
            parseQueue.update(account,item.named(seedName=resolvedName).copy(state=decision.blockedState(),detail=decisionDetail,actionReason=null),expected=item)
            refreshQueueView()
        }
        unresolvedLink=null;retryLink=link.takeIf{decision==LtxDecision.UNKNOWN};confirmCloud=null;confirmRetry=null;cachedTorrent=null;localMetadata=null
        message=decisionDetail
        return false
    }
    private suspend fun runDirectCloud(link:String){
        val ltxOnly=settings.settingUiStateFlow.first{it.isLoaded}.effectiveLtxOnly
        if(!allowLtx(link,ltxOnly))return
        UnifiedLog.event("magnet","direct_cloud_start")
        val budget=historyPages
        message=if(budget==0)"已关闭历史检查，准备自动云下载" else "正在检查已有云任务，完成后自动下载并过滤"
        var mutationAnnounced=false
        val result=try{
            service.prepareAutomatic(account,link,dest,maxPages=budget,explicitDestination=parseQueue.find(account,selectedQueueId)?.explicitDestination==true,classificationRules=activeOfflineRules(),onProgress={page,total->
                message="检查已有任务 第 $page 页 / "+(if(total>0)minOf(total,budget) else budget)+"（每类）"
            },beforeMutation={
                val cfg=settings.settingUiStateFlow.first{it.isLoaded}
                check(cfg.magnetCloudFirst&&cfg.magnetAutoConfirm){"自动云下载已关闭，未提交"}
                check(cfg.magnetHistoryPages==budget&&cfg.cloudLayout()==cloudLayout&&cfg.effectiveLtxOnly==ltxOnly){"历史检查、LTX 过滤或目录设置已变更，请重新解析"}
                check(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)){"页面已离开，未自动提交"}
                if(!mutationAnnounced){
                    UnifiedLog.event("magnet","auto_cloud_confirm")
                    mutationAnnounced=true
                }
                message="正在自动提交云下载，随后过滤文件"
            })
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            UnifiedLog.event("magnet","direct_cloud_failed",error=e)
            throw e
        }
        when(result){
            is AutoCloudResult.Existing->showExistingCloud(result.tasks)
            is AutoCloudResult.NeedsConfirmation->{unresolvedLink=link;localConflict=true;message=result.reason}
            is AutoCloudResult.Managed->{
                if(result.newlySubmitted)UnifiedLog.event("magnet","direct_cloud_submitted")
                else DiagnosticReport.event(this@MagnetActivity,"magnet","managed_hit")
                waitForFiles(result.record)
            }
        }
    }
    /** The same confirmation policy is used for the default route and explicit cloud button. */
    private suspend fun requestCloud(link:String){
        check(unresolvedLink==link&&MagnetRoutePolicy.maySubmit(lookupSucceeded,localConflict)){"请先完成已有资源查询"}
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        autoConfirm=cfg.magnetAutoConfirm
        if(!externalMode||parseQueue.findHash(account,MagnetIdentity.hash(link))?.selectionOnly==true||automaticCheckBlocked||!MagnetRoutePolicy.autoConfirm(autoConfirm,lookupSucceeded,localConflict)){
            confirmCloud=link
            return
        }
        // Respect the configured history budget; actual network/pagination errors still block submission.
        submitInternal(link,automatic=true)
    }
    private suspend fun openIndexed(hash:String):Boolean {
        if(hash.isBlank())return false
        // An explicit new download must not be shadowed by old archived/indexed copies.
        val fresh=store.activeRecords(account).firstOrNull{it.hash==hash&&it.freshDownload&&it.submitted}
        if(fresh!=null){
            val owned=try{service.owned(fresh)}catch(e:CancellationException){throw e}catch(_:Exception){false}
            if(owned)return false
        }
        val files=service.scanIndexed(account,hash)
        if(files.isEmpty())return false
        val same=indexedHash==hash
        record=null;existingResource=null;indexedHash=hash;cloudState=null
        if(!same){overrides.clear();fileSearch="";selectedOnly=false}
        entries=files;activeScanIncomplete=false;applySelection()
        updateQueueName(hash,files=files)
        showMatches=false;message="已有索引资源 · 只读列表 · ${entries.size} 个文件"
        UnifiedLog.event("magnet","indexed_resource_hit")
        return true
    }
    private suspend fun openExisting(item:PreviewTaskState){
        val converted=store.activeRecords(account).firstOrNull{it.hash.equals(item.task.infoHash,true)&&it.key.startsWith("batch:")&&it.completedProof}
        if(converted!=null){openRecord(converted);load(converted);return}
        val scan=service.scanExisting(account,item)
        check(scan.files.any{it.file.fileId.isNotBlank()&&it.file.pickCode.isNotBlank()}){"已有任务目录未返回可读取文件"}
        val sameResource=existingResource?.task?.let{it.infoHash==item.task.infoHash&&it.fileId==item.task.fileId}==true
        record=null;existingResource=item;indexedHash=null;cloudState=null
        if(!sameResource){overrides.clear();fileSearch="";selectedOnly=false}
        activeScanIncomplete=scan.truncated;entries=scan.files;applySelection()
        updateQueueName(item.task.infoHash,cloudName=item.task.name,files=entries)
        showMatches=false
        message=(if(store.batchReceipt(account,item.task.infoHash)?.root==item.task.wpPathId)"批量云资源 · 按任务读取" else "已有云资源 · 只读列表")+" · ${entries.size} 个文件"+if(scan.truncated)"（清单不完整）" else ""
        DiagnosticReport.event(this@MagnetActivity,"magnet","existing_playable")
    }
    private fun closeResource(){
        record=null;existingResource=null;indexedHash=null;entries=emptyList();selected=emptySet();overrides.clear()
        cloudState=null;activeScanIncomplete=false;updateRecords()
    }
    private fun submitCachedTorrent(hash:String,path:String,wanted:String,bean:github.zerorooot.nap511.data.model.TorrentFileBean) = runTask {
        val ltxOnly=settings.settingUiStateFlow.first{it.isLoaded}.effectiveLtxOnly
        if(!allowLtx("magnet:?xt=urn:btih:$hash",ltxOnly,bean))return@runTask
        val session=SessionGuard.capture(account)
        check(hash.isNotBlank() && wanted.matches(Regex("[0-9]+(,[0-9]+)*"))) { "账号或选择无效" }
        val sign=repo.getOfflineSign().sign
        session.requireValid()
        val sourceTask=parseQueue.find(account,selectedQueueId)?:parseQueue.findHash(account,hash)
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        val explicit=sourceTask?.takeIf{it.explicitDestination}?.dest?:intent.getStringExtra("cid")?.takeIf{sourceTask==null&&it!="0"}
        val ruleTarget=if(explicit==null&&cfg.offlineClassificationEnabled)offlineRules(cfg.offlineRulesJson)
            .firstOrNull{it.valid()&&it.routeOnSubmit&&it.matches(bean.torrentName,bean.fileSize)}?.targetCid else null
        val inherited=sourceTask?.dest?.takeIf{it.isNotBlank()&&it!="0"}
        val target=resolveOfflineDestination(applicationContext,repo,account,cfg,"BT",explicit?:ruleTarget?:inherited,bean.torrentName,bean.fileSize)
        check(settings.settingUiStateFlow.first{it.isLoaded}.effectiveLtxOnly==ltxOnly){"LTX 过滤设置已变更，请重新解析"}
        val result=if(target.isBlank())repo.addOfflineTorrentTask(hash,wanted,path,account,sign) else repo.addManagedOfflineTorrentTask(hash,wanted,path,account,sign,target)
        session.requireValid()
        check(result.state){result.errorMsg.ifBlank{result.message}}
        message="已提交选中的种子文件，请在离线任务核实实际保存位置"
        DiagnosticReport.event(this@MagnetActivity,"magnet","selected_submit")
    }
    private fun activeOfflineRules():List<OfflineClassificationRule>{
        val cfg=settings.settingUiStateFlow.value
        return if(cfg.offlineClassificationEnabled)offlineRules(cfg.offlineRulesJson) else emptyList()
    }
    private fun submit(link:String)=runTask{submitInternal(link,automatic=false)}
    private suspend fun submitInternal(link:String,automatic:Boolean) {
        check(unresolvedLink==link && MagnetRoutePolicy.maySubmit(lookupSucceeded,localConflict)){"请先完成已有资源查询"}
        submitRecovered(link,automatic,false)
    }
    private suspend fun submitRecovered(link:String,automatic:Boolean,force:Boolean,deleteOld:Boolean=false,allowHistoryOnce:Boolean=false){
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        val configuredChecks=MagnetRoutePolicy.RedownloadChecks(cfg.redownloadPreflight,cfg.redownloadDuplicateCheck,cfg.redownloadHistoryPages)
        val checks=if(force&&allowHistoryOnce)configuredChecks.copy(preflight=configuredChecks.preflightPages>0,duplicate=true,pages=configuredChecks.pages.takeIf{it>0}?:10)else configuredChecks
        val budget=cfg.magnetHistoryPages
        val displayBudget=if(force)maxOf(checks.preflightPages,checks.duplicatePages)else budget
        historyPages=budget;cloudLayout=cfg.cloudLayout();service.layout=cloudLayout
        if(force&&checks.preflightPages==0)message="已跳过重新下载历史检查，准备提交"
        if(!force&&blockKnownHistory(link))return
        if(!force&&openIndexed(MagnetIdentity.hash(link)))return
        if(!allowLtx(link,cfg.effectiveLtxOnly))return
        val result=service.prepareAutomatic(account,link,dest,maxPages=budget,explicitDestination=parseQueue.find(account,selectedQueueId)?.explicitDestination==true,classificationRules=activeOfflineRules(),force=force,deleteOld=deleteOld,redownloadChecks=checks,
            resolvedName=cachedTorrent?.takeIf{it.infoHash.equals(MagnetIdentity.hash(link),true)}?.torrentName,onProgress={page,total->
            message="检查云任务 第 $page 页 / "+(if(total>0)minOf(total,displayBudget)else displayBudget)+"（每类）"
        },beforeMutation={
            val latest=settings.settingUiStateFlow.first{it.isLoaded}
            check(latest.cloudLayout()==cloudLayout&&(if(force)MagnetRoutePolicy.RedownloadChecks(latest.redownloadPreflight,latest.redownloadDuplicateCheck,latest.redownloadHistoryPages)==configuredChecks else latest.magnetHistoryPages==budget)){"目录或历史检查设置已变更，请重新查询"}
            check(!automatic||latest.magnetAutoConfirm){"自动确认已关闭"}
            check(latest.effectiveLtxOnly==cfg.effectiveLtxOnly){"LTX 过滤设置已变更，请重新解析"}
            check(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)){"页面已离开，未提交"}
            message=if(deleteOld)"提交云下载；新任务完成后核实并清理旧临时文件" else "提交云下载；不会删除原有网盘文件"
        })
        when(result){
            is AutoCloudResult.Existing->showExistingCloud(result.tasks)
            is AutoCloudResult.NeedsConfirmation->{unresolvedLink=link;localConflict=true;message=result.reason}
            is AutoCloudResult.Managed->{unresolvedLink=null;waitForFiles(result.record)}
        }
    }
    private fun retryDownload(link:String,deleteOld:Boolean,allowHistoryOnce:Boolean=false)=runTask{
        retryLink=link
        message="正在提交重新下载"
        try{submitRecovered(link,false,true,deleteOld,allowHistoryOnce)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){
            message=e.message?:"重新下载失败"
            UnifiedLog.event("magnet","redownload_ui_failed",error=e)
            android.widget.Toast.makeText(this@MagnetActivity,message,android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private suspend fun waitForFiles(item:PreviewRecord){
        openRecord(item); updateRecords()
        if (!item.submitted) {
            load(item)
            if (record?.submitted != true) message = "上次提交状态未知，已恢复目录，不会自动重复提交。请检查离线任务。"
            return
        }
        repeat(8) { attempt ->
            try { load(record ?: item,fastFirst=true) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "网络暂时不可用，正在重试读取文件（${attempt+1}/8）" }
            if (cloudState?.type == OfflineTaskType.FailedList || cloudState?.type == OfflineTaskType.CompletedList ||
                entries.any { it.file.fileId in selected && it.file.pickCode.isNotBlank() && MagnetFilter.isVideo(it.file.name, it.file.isVideo == 1) }) return
            delay(15000)
        }
        message = "仍在等待云下载，可关闭并从记录恢复，或手动刷新。"
    }
    private fun resume(item: PreviewRecord) = runTask {
        val link=retryMagnet(item)
        retryLink=link
        val owned=try{service.owned(item)}catch(e:CancellationException){throw e}catch(_:Exception){false}
        if(!owned){
            if(openIndexed(item.hash))return@runTask
            unresolvedLink=link;localConflict=true;message="历史目录已移动或无法确认；可重新检查或重新下载"
            return@runTask
        }
        openRecord(item.copy(touched = System.currentTimeMillis()).also(store::put))
        load(record!!)
    }
    private fun refresh() {
        indexedHash?.let{hash->runTask{if(!openIndexed(hash)){closeResource();message="索引文件已不存在，请重新解析"}};return}
        existingResource?.let{item->runTask{openExisting(item)};return}
        record?.let { item -> runTask {
        val touched = item.copy(touched = System.currentTimeMillis()).also(store::put)
        record = touched
        load(touched)
    } } }
    private fun play(startId: String? = null) = runTask {
        UnifiedLog.event("magnet","play_request")
        val item = record
        check(item!=null || existingResource!=null || indexedHash!=null){"没有活动文件列表"}
        val session=SessionGuard.capture(account)
        val chosen = entries.filter { (it.file.fileId in selected || it.file.fileId == startId) && it.file.pickCode.isNotBlank() && MagnetFilter.isVideo(it.file.name, it.file.isVideo == 1) }
        check(chosen.isNotEmpty()) { "没有可播放的已选视频" }
        val requestedIndex = chosen.indexOfFirst { it.file.fileId == startId }.coerceAtLeast(0)
        val queue = if(requestedIndex >= 500) chosen.drop(requestedIndex).take(500) else chosen.take(500)
        val index = queue.indexOfFirst { it.file.fileId == startId }.coerceAtLeast(0)
        val first = queue[index]
        val cfg = settings.settingUiStateFlow.first { it.isLoaded }
        val video = PlaybackResolver(repo).resolve(
            VideoBean(pickCode = first.file.pickCode, fileId = first.file.fileId, name = first.file.name),
            index, forceTranscode = cfg.videoLinkMode).copy(parentId = first.parent, fileSize = first.file.size)
        val batchKey=existingResource?.task?.let{task->store.batchReceipts(account).lastOrNull{
            it.hash.equals(task.infoHash,true)&&it.root==task.wpPathId&&it.resourceId==task.fileId&&it.outcome==BatchSubmitOutcome.ACCEPTED
        }?.playbackKey}
        val archiveKey=item?.key?:batchKey
        val params = LaunchVideoParams(video, VideoAttributeBean(isAutoRotate = cfg.autoRotateEnabled,
            videoLinkMode = cfg.videoLinkMode, autoJumpRetry = cfg.autoJumpRetry, hideLoading = cfg.hideLoadingView,
            positionAfterAt = cfg.positionAfterAt, automaticSubtitle = cfg.automaticSubtitle, videoRepeatMode = cfg.videoRepeatMode,
            holdSpeedEnabled = cfg.holdSpeedEnabled, seekSeconds = cfg.seekSeconds, controlHideSeconds = cfg.controlHideSeconds),
            extractSubtitles(entries.filter { it.parent == first.parent }.map { it.file }),
            queue.map { it.file.toPlaybackItem(it.parent) }, first.parent,
            previewRecordKey=archiveKey,previewAccount=account.takeIf{archiveKey!=null})
        session.requireValid()
        item?.let{store.put(it.copy(touched = System.currentTimeMillis()))}
        startActivity(Intent(this, VideoActivity::class.java).putExtra("bean", Gson().toJson(params)))
        message = if (chosen.size > 500) "播放队列上限500项" else "已打开播放器"
    }
    private fun save() = runTask {
        val item = record ?: return@runTask
        val session=SessionGuard.capture(account)
        check(service.owned(item)) { "临时目录已变更" }
        val fresh = service.scan(item)
        check(!fresh.truncated) { "文件清单不完整，不能确认选中文件的归属；请使用网盘文件管理" }
        val chosen = fresh.files.filter { it.file.fileId in selected }
        check(chosen.isNotEmpty() && chosen.size == selected.size && item.parent != item.cid) { "文件列表已变更，请刷新后重试" }
        session.requireValid()
        check(!PreviewUse.videoBusy()){"请先关闭播放器"}
        cloudLayout=settings.settingUiStateFlow.first{it.isLoaded}.cloudLayout();service.layout=cloudLayout
        val target=cloud.manual(account,cloudLayout,intent.getStringExtra("cid"),item.cid)
        check(target!=item.cid){"不能保存到临时任务自身"}
        session.requireValid()
        val result = repo.removeAllFile(target, chosen.map { it.file })
        session.requireValid()
        check(result.state) { result.errorMsg.ifBlank { result.message } }
        service.recordSaved(item,target,chosen.map{it.file})
        store.clearPlayed(account,chosen.map{it.file.fileId}.toSet())
        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target)
        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(item.cid)
        val touched = item.copy(touched = System.currentTimeMillis()).also(store::put)
        record = touched
        overrides.clear(); load(touched)
        message = "已提交选中文件移动，未选文件留在临时目录。"
    }
    private fun requestTempCleanup(){
        if(busy)return
        val target=record?:return
        if(target.account!=account||UserSessionManager.uid!=account)return
        val name=MagnetTitlePolicy.valid(target.hash,cloudState?.takeIf{it.task.infoHash.equals(target.hash,true)}?.task?.name)
            ?:MagnetTitlePolicy.valid(target.hash,target.magnetName)
            ?:MagnetTitlePolicy.valid(target.hash,parseQueue.find(account,selectedQueueId)?.takeIf{it.hash.equals(target.hash,true)}?.title)
            ?:MagnetTitlePolicy.detailLabel(MagnetTitlePolicy.choose(target.hash))
        val confirmedLayout=cloudLayout
        val count=entries.size
        cleanupConfirmation.request("确认清理临时文件？",
            "磁力："+name+"\n临时目录："+target.name+"\nCID："+target.cid+
                "\n当前已读取 "+count+" 个文件（可能不是完整清单）。"+
                "\n将整个独立临时目录及全部文件移入115回收站，包括未勾选的文件。已播放归档和手动保存目录不在清理范围内。",
            confirmLabel="确认清理"){
            if(!busy&&account==target.account&&record?.let{it.key==target.key&&it.cid==target.cid&&it.hash==target.hash}==true){
                cleanup(target,confirmedLayout)
            }else message="当前任务已变化，请重新确认"
        }
    }
    private fun cleanup(item:PreviewRecord,confirmedLayout:CloudDirectoryLayout) = runTask {
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        check(cfg.uid==item.account&&cfg.cloudLayout()==confirmedLayout){"账号或临时目录设置已变化，请重新确认"}
        check(!TransferGuard.active(this,item.account)) { "仍有传输任务，暂不清理" }
        service.layout=confirmedLayout
        check(service.cleanup(item)) { "未确认任务完成或目录归属，已跳过清理" }
        if(record?.let{it.key==item.key&&it.cid==item.cid}==true)closeResource()
        message = "已将临时目录移入回收站"
    }
    private suspend fun refreshDownloadLocations(link:String){
        val hash=MagnetIdentity.hash(link)
        if(hash.isBlank())return
        val uid=account
        locationHash=hash;downloadLocations=null
        val result=MagnetDownloadLocationLookup(repo,store,service).find(uid,hash,historyPages)
        if(account!=uid||UserSessionManager.uid!=uid||locationHash!=hash)return
        downloadLocations=result
        val selectedId=selectedQueueId
        val current=parseQueue.find(uid,selectedId)?.takeIf{it.hash==hash&&it.state==MagnetQueueState.ACTION}?:return
        // A location or old task record alone is not proof of a readable resource.
        // Reuse the existing identity-verified read-only resource paths.
        val recovered=withTimeoutOrNull(15000L){
            try{
                if(openIndexed(hash)){
                    unresolvedLink=null;localConflict=false
                    parseQueue.find(uid,selectedId)?.takeIf{it.hash==hash&&it.state==MagnetQueueState.ACTION}?.let{latest->
                        parseQueue.update(uid,latest.copy(state=MagnetQueueState.INDEXED,detail="已有索引资源 · 点击查看",
                            recordCid=null,cloudTasks=null,actionReason=null,localConflict=false,cloudChecked=true),expected=latest)
                    }
                    refreshQueueView()
                    return@withTimeoutOrNull true
                }
            }catch(e:CancellationException){throw e}catch(e:Exception){
                UnifiedLog.event("magnet_location","indexed_recheck_failed",error=e)
            }
            for(task in result.tasks.filter{MagnetRoutePolicy.readableTask(it.type==OfflineTaskType.CompletedList,it.task.status,it.task.fileId)}.take(3)){
                try{
                    openExisting(task)
                    unresolvedLink=null;localConflict=false
                    parseQueue.find(uid,selectedId)?.takeIf{it.hash==hash&&it.state==MagnetQueueState.ACTION}?.let{latest->
                        parseQueue.update(uid,latest.copy(state=MagnetQueueState.CLOUD,stage=MagnetTaskStage.CLOUD_READY,detail="已有云资源 · 点击查看",
                            recordCid=null,cloudTasks=listOf(task),actionReason=null,localConflict=false,cloudChecked=true),expected=latest)
                    }
                    refreshQueueView()
                    return@withTimeoutOrNull true
                }catch(e:CancellationException){throw e}catch(e:Exception){
                    UnifiedLog.event("magnet_location","cloud_recheck_failed",error=e)
                }
            }
            false
        }?:false
        if(recovered)return
        if(account!=uid||UserSessionManager.uid!=uid||locationHash!=hash)return
        // Preserve the original blocking reason unless new evidence makes it more precise.
        val reason=when{
            result.tasks.any{it.type==OfflineTaskType.DownloadingList}->MagnetActionReason.ACTIVE_CLOUD
            result.unverified>0||result.tasks.any{it.type==OfflineTaskType.CompletedList}->MagnetActionReason.HISTORY_LOCATION
            result.historyQueryFailed->MagnetActionReason.HISTORY_QUERY
            else->MagnetQueuePresentation.reason(current)
        }
        parseQueue.find(uid,selectedId)?.takeIf{it.hash==hash&&it.state==MagnetQueueState.ACTION}?.let{latest->
            parseQueue.update(uid,latest.copy(actionReason=reason,detail=MagnetQueuePresentation.actionLabel(reason)),expected=latest)
        }
        refreshQueueView()
        message=MagnetQueuePresentation.actionLabel(reason)
    }
    private fun openDownloadLocation(cid:String){
        if(account.isBlank()||UserSessionManager.uid!=account||!DirectoryScope.validId(cid))return
        startActivity(Intent(this@MagnetActivity,github.zerorooot.nap511.MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse("nap511://detail/jump?param="+cid)))
    }
    @Composable private fun MagnetNameHeader(hash:String,task:MagnetQueueItem?=null,link:String?=null){
        if(hash.isBlank())return
        val uid=account
        if(uid.isBlank()||UserSessionManager.uid!=uid)return
        val queueItem=task?.takeIf{it.hash.equals(hash,true)}
        val localRecord=record?.takeIf{it.account==uid&&it.hash.equals(hash,true)}
            ?:records.filter{it.account==uid&&it.hash.equals(hash,true)}
                .sortedByDescending{it.touched}.firstOrNull{MagnetTitlePolicy.valid(hash,it.magnetName)!=null}
        val cloudNames=listOfNotNull(existingResource,cloudState)+matchingTasks+
            downloadLocations.takeIf{locationHash.equals(hash,true)}?.tasks.orEmpty()
        val cloudName=cloudNames.firstNotNullOfOrNull{
            if(it.task.infoHash.equals(hash,true))MagnetTitlePolicy.valid(hash,it.task.name) else null
        }
        val seedName=cachedTorrent?.takeIf{it.infoHash.equals(hash,true)}?.torrentName
            ?:localMetadata?.takeIf{it.hash.equals(hash,true)}?.name
        val linkName=link?.takeIf{MagnetIdentity.hash(it).equals(hash,true)}?.let(MagnetIdentity::displayName)
        var historyName by remember(uid,hash){mutableStateOf<String?>(null)}
        LaunchedEffect(uid,hash,queueVersion,downloadLocations){
            historyName=withContext(Dispatchers.IO){
                try{store.index.localCompletedName(uid,hash)}
                catch(e:CancellationException){throw e}catch(e:Exception){null}
            }
        }
        val title=MagnetTitlePolicy.choose(hash,queueItem?.titleEvidence,
            cloud=cloudName?:historyName,seed=seedName,
            link=MagnetTitlePolicy.valid(hash,localRecord?.magnetName)?:linkName)
        Text(MagnetTitlePolicy.detailLabel(title),modifier=Modifier.fillMaxWidth(),
            style=MaterialTheme.typography.titleSmall)
    }
    @Composable private fun DownloadLocationCard(link:String){
        val hash=MagnetIdentity.hash(link)
        val report=downloadLocations.takeIf{locationHash==hash}
        Card(Modifier.fillMaxWidth()){
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text("已有下载位置",style=MaterialTheme.typography.titleMedium)
                if(report==null){
                    Text("尚未核实网盘位置",style=MaterialTheme.typography.bodySmall)
                }else{
                    if(report.locations.isEmpty())Text("本次未找到可核实的文件位置，不代表网盘没有旧文件。",style=MaterialTheme.typography.bodySmall)
                    report.locations.forEach{location->
                        Text(location.path,style=MaterialTheme.typography.bodyMedium)
                        Text(location.status,style=MaterialTheme.typography.bodySmall)
                        location.files.forEach{file->Text(file,style=MaterialTheme.typography.bodySmall)}
                        TextButton(enabled=!busy,onClick={openDownloadLocation(location.cid)}){Text("打开所在文件夹")}
                        HorizontalDivider()
                    }
                    if(report.unverified>0)Text("另有 ${report.unverified} 条历史目录或索引位置无法核实。",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    if(report.limited)Text("仅展示本次有限查询结果，可能还有其他文件位置。",style=MaterialTheme.typography.bodySmall)
                    if(report.historyDisabled)Text("云端历史任务检查已关闭。",style=MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled=!busy,onClick={runTask{refreshDownloadLocations(link)}}){Text("重新检查已有位置")}
            }
        }
    }
    @Composable private fun ResolveActions() {
                    unresolvedLink?.let{link->DownloadLocationCard(link)}
                    retryLink?.let{link->
                        OutlinedButton(enabled=!busy,onClick={confirmRetry=link},modifier=Modifier.fillMaxWidth()){Text("忽略旧记录，重新下载")}
                    }
                    unresolvedLink?.let{link->
                        Card(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                Text("选择下一步",style=MaterialTheme.typography.titleMedium)
                                OutlinedButton(enabled=!busy,onClick={dhtConsentLink=link},modifier=Modifier.fillMaxWidth()){Text("DHT解析 · 提交前过滤")}
                                OutlinedButton(enabled=!busy,onClick={
                                    expectedSeedHash=MagnetIdentity.hash(link)
                                    seedPicker.launch(arrayOf("application/x-bittorrent","application/octet-stream"))
                                },modifier=Modifier.fillMaxWidth()){Text("选择匹配的本地种子")}
                                OutlinedButton(enabled=!busy&&MagnetRoutePolicy.maySubmit(lookupSucceeded,localConflict),
                                    onClick={runTask{requestCloud(link)}},modifier=Modifier.fillMaxWidth()){Text("云下载后过滤")}
                                if(!lookupSucceeded||localConflict)Text("自动提交受阻，可重新查询或使用上方手动重新下载。",style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen() {
        LaunchedEffect(configReady,account,busy,pendingOverlayItem,resumed){
            if(externalMode&&overlayDetail&&configReady&&resumed&&!busy){
                val id=pendingOverlayItem?:return@LaunchedEffect
                pendingOverlayItem=null
                if(intent.getStringExtra("queueAccount")!=account){message="账号已切换";return@LaunchedEffect}
                if(selectedQueueId!=id){
                    val item=parseQueue.find(account,id)
                    if(item==null){message="该磁力任务已移除";backToTaskList()}
                    else openQueueItem(item)
                }
            }
        }
        LaunchedEffect(externalMode){
            if(externalMode){
                var last=MagnetFloatService.collapseRequests.value
                MagnetFloatService.collapseRequests.collect{value->
                    if(value!=last){last=value;if(resumed&&overlayDetail)minimizePopup()}
                }
            }
        }
        LaunchedEffect(externalMode,configReady,account,resumed){
            if(externalMode&&configReady&&account.isNotBlank()&&resumed){
                parseQueue.reconcileLocalHistory(account)
                MagnetParseQueue.changes.collect{refreshQueueView()}
            }
        }
        val links = remember(input) { input.handleText().filter { it.startsWith("magnet:", true) }
            .distinctBy { MagnetIdentity.hash(it).ifBlank { it } } }
        LaunchedEffect(input,account,configReady,autoInputArmed,busy,autoParse,resumed,UserSessionManager.uid){
            if(!resumed||!configReady||busy||account.isBlank()||UserSessionManager.uid!=account||record!=null||existingResource!=null||indexedHash!=null)return@LaunchedEffect
            val link=MagnetRoutePolicy.autoLink(links,autoParse,autoInputArmed)?:return@LaunchedEffect
            // External intents contain complete input; only debounce workbench typing.
            if (!externalMode) delay(700)
            if(!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))return@LaunchedEffect
            autoInputArmed=false
            UnifiedLog.event("magnet","auto_parse")
            inspectMagnet(link)
        }
        LaunchedEffect(configReady, busy, autoInputArmed, autoParse, links.size, resumed, UserSessionManager.uid) {
            if (configReady && resumed && !busy && (!externalMode || MagnetRoutePolicy.autoLink(links, autoParse, autoInputArmed) == null)) {
                observeArchive()
            }
        }
        LaunchedEffect(record?.cid, autoRefresh) {
            if (record == null || !autoRefresh) return@LaunchedEffect
            while (true) {
                delay(15000)
                val current = record ?: break
                if (cloudState?.type == OfflineTaskType.FailedList || cloudState?.type == OfflineTaskType.CompletedList&&entries.any{it.file.fileId.isNotBlank()&&it.file.pickCode.isNotBlank()}) break
                if (!busy && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    runTask { load(current) }
                }
            }
        }
        val viewing=record!=null || existingResource!=null || indexedHash!=null
        val selectedTask=remember(account,queueVersion,selectedQueueId){parseQueue.find(account,selectedQueueId)}
        val taskCount=remember(account,queueVersion){parseQueue.count(account)}
        val localExisting=externalMode&&selectedTask?.state==MagnetQueueState.LOCAL_EXISTING
        Y115Page(if(externalMode&&selectedQueueId==null) "离线任务台" else if(localExisting&&!viewing) "本地已有" else if(externalMode) "选择文件" else if(!viewing) "磁力工作台" else if(existingResource!=null||indexedHash!=null) "已有资源 · 只读" else "选择文件",onBack={
            if(externalMode&&selectedQueueId!=null&&!busy)backToTaskList()
            else if(externalMode&&selectedQueueId==null)minimizePopup()
            else if(!externalMode&&viewing && !busy) closeResource()
            else finish()
        },dialog=externalMode,actions={
            if(externalMode&&selectedQueueId!=null)TextButton(
                enabled=!busy&&account.isNotBlank()&&UserSessionManager.uid==account&&selectedTask?.pending!=true,
                onClick={requestClearViewed()}){Text("清除任务")}
            if(externalMode)TextButton(onClick={minimizePopup()}){Text("折叠")}
        }) {
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if(viewing||selectedTask!=null||unresolvedLink!=null||showMatches){
                    val detailHash=record?.hash?:existingResource?.task?.infoHash?:indexedHash?:selectedTask?.hash
                        ?:unresolvedLink?.let(MagnetIdentity::hash)?:retryLink?.let(MagnetIdentity::hash)
                    if(!detailHash.isNullOrBlank()){
                        val detailLink=listOfNotNull(retryLink,unresolvedLink,selectedTask?.link,links.singleOrNull())
                            .firstOrNull{MagnetIdentity.hash(it).equals(detailHash,true)}
                        MagnetNameHeader(detailHash,selectedTask,detailLink)
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(externalMode&&selectedQueueId!=null&&taskCount>0)Text("任务列表 · "+taskCount+" 个任务",style=MaterialTheme.typography.bodySmall)
                if(externalMode&&!configReady&&pendingNewLinks.isNotEmpty()){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("还有 ${pendingNewLinks.size} 条新链接",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!busy,onClick={
                            input=(input.handleText()+pendingNewLinks).distinctBy{OfflineLink.parse(it)?.key}.joinToString("\n")
                            pendingNewLinks=emptyList();closeResource();autoInputArmed=false;retryLink=null;unresolvedLink=null
                        }){Text("切换链接")}
                    }
                }
                if (metadataBusy) TextButton(onClick={job?.cancel()}){Text("取消DHT解析")}
                if(externalMode&&selectedQueueId==null&&configReady&&account.isNotBlank()&&UserSessionManager.uid==account){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        Button(onClick={stageDraft(emptyList(),null,false)},modifier=Modifier.weight(1f)){Text("新建离线任务")}
                        TextButton(onClick={ed2kHistoryTab=!ed2kHistoryTab}){Text(if(ed2kHistoryTab)"返回任务" else "电驴历史")}
                    }
                    if(ed2kHistoryTab) key(account){Ed2kHistoryPanel(account,repo,Modifier.weight(1f),::openDownloadLocation)}
                    else QueueList()
                }else if (externalMode && !viewing) {
                    // Keep one chooser surface throughout initialization, lookup and failure.
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Text(if (links.size == 1) "磁力文件" else "共 ${links.size} 条磁力链接",
                                style = MaterialTheme.typography.titleMedium)
                            Text("仅保留" + (if (videoOnly) "视频" else "符合条件的文件") + " · 最小 $minMiB MiB",
                                style = MaterialTheme.typography.bodySmall)
                            if (!configReady || busy || (MagnetRoutePolicy.autoLink(links, autoParse, autoInputArmed) != null && account.isNotBlank() && UserSessionManager.uid == account)) {
                                Text("获取文件后将自动显示并过滤，可关闭窗口。",
                                    style = MaterialTheme.typography.bodySmall)
                            } else if (account.isBlank() || UserSessionManager.uid != account) {
                                TextButton(onClick = {
                                    startActivity(Intent(this@MagnetActivity, github.zerorooot.nap511.MainActivity::class.java))
                                    finish()
                                }) { Text("打开网盘登录") }
                                if(links.size==1)OutlinedButton(onClick={dhtConsentLink=links.first()}){Text("仅解析元数据（无需登录）")}
                            } else if (links.isEmpty()) {
                                Text("未找到有效磁力链接")
                            }
                            if (configReady && !busy && account.isNotBlank() && UserSessionManager.uid == account) {
                                if(localExisting){
                                    Text("来自已同步的115下载历史，不代表文件仍在网盘。",style=MaterialTheme.typography.bodySmall)
                                    unresolvedLink?.let{DownloadLocationCard(it)}
                                    retryLink?.let{link->OutlinedButton(onClick={confirmRetry=link},modifier=Modifier.fillMaxWidth()){Text("忽略旧记录，重新下载")}}
                                }else ResolveActions()
                            }
                        }
                        items(links, key = { it }) { link ->
                            if (!localExisting&&(links.size > 1 || (configReady && !busy && (!autoInputArmed || MagnetIdentity.hash(link).isBlank())) || !autoParse)) {
                                Column {
                                    if (links.size > 1) Text(link.take(90), style = MaterialTheme.typography.bodySmall)
                                    OutlinedButton(
                                        enabled = configReady && !busy && account.isNotBlank() && UserSessionManager.uid == account && MagnetIdentity.hash(link).isNotBlank(),
                                        onClick = { inspectMagnet(link) }, modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (links.size > 1) "解析此链接" else "解析 / 重试") }
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (busy) TextButton(onClick = { job?.cancel(); message = "已停止本地等待；已提交的云下载可能继续" }) { Text("停止等待") }
                        TextButton(enabled=!busy,onClick = { if(selectedQueueId!=null)backToTaskList()else finish() }) { Text(if(selectedQueueId!=null)"返回任务列表" else "关闭") }
                    }
                } else if (!viewing) {
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    item { Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Row{
                        TextButton(onClick={startActivity(resumeIntent(this@MagnetActivity))}){Text("打开离线任务台")}
                        TextButton(onClick={enableFloatingIcon()}){Text(if(overlayAllowed)"显示悬浮图标" else "授权悬浮窗")}
                    }
                    OutlinedTextField(value = input, onValueChange = { input = it;autoInputArmed=true;retryLink=null;confirmRetry=null;unresolvedLink=null;lookupSucceeded=false;localConflict=false;confirmCloud=null }, label = { Text("磁力链接（可粘贴多个）") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 4, enabled = !busy)
                    Text("磁力默认离线目录："+settings.settingUiStateFlow.value.offlineDirectory().label("MAGNET"))
                     Text("自动解析："+(if(autoParse)"开启" else "关闭")+" · 自动确认云下载："+(if(autoConfirm)"开启（可能消耗离线配额）" else "关闭"),style=MaterialTheme.typography.bodySmall)
                    Text(if(historyPages==0)"云端历史任务检查：关闭（可能重复下载）" else "云端历史任务检查：每类最多 $historyPages 页",style=MaterialTheme.typography.bodySmall)
                    Text("只归档实际播放的视频；未播放资源保持原位。",style=MaterialTheme.typography.bodySmall)
                    Text("已播放归档：/${cloudLayout.root}/${cloudLayout.played}",style=MaterialTheme.typography.bodySmall)
                    Row{
                        TextButton(enabled=!busy&&account.isNotBlank(),onClick={openManagedFolder(CloudFolder.TEMP)}){Text("打开临时下载")}
                        TextButton(enabled=!busy&&account.isNotBlank(),onClick={openManagedFolder(CloudFolder.SAVED)}){Text("打开手动保存")}
                    }
                    Row{
                        TextButton(enabled=!busy&&account.isNotBlank()&&UserSessionManager.uid==account,onClick={openPlayedFolder()}){Text(if(playedFolder==null)"创建并打开已播放" else "打开已播放")}
                        TextButton(enabled=!busy&&playedPending>0,onClick={archivePlayed()}){Text("归档待处理 ($playedPending)")}
                    }
                    if (account.isBlank() || UserSessionManager.uid != account) TextButton(onClick = {
                        startActivity(Intent(this@MagnetActivity, github.zerorooot.nap511.MainActivity::class.java)); finish()
                    }) { Text("打开网盘登录") }
                    TextButton(enabled = !busy, onClick = {
                        startActivity(Intent(this@MagnetActivity, github.zerorooot.nap511.MainActivity::class.java).apply {
                            action = Intent.ACTION_VIEW; data = android.net.Uri.parse("nap511://detail/check")
                        })
                    }) { Text("账号验证") }
                    if (links.size == 1) {
                        Button(onClick={inspectMagnet(links.first())},enabled=!busy&&account.isNotBlank()&&MagnetIdentity.hash(links.first()).isNotBlank(),
                            modifier=Modifier.fillMaxWidth()){Text("解析磁力 / 查找可播放资源")}
                        OutlinedButton(onClick={dhtConsentLink=links.first()},enabled=!busy&&MagnetIdentity.hash(links.first()).isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("仅解析元数据")}
                    }
                    if(links.size>1)Text("共 ${links.size} 条链接，请逐条解析")
                    ResolveActions()
                    } }
                        if (links.size > 1) items(links) { link ->
                            Column {
                                Text(link.take(90),style=MaterialTheme.typography.bodySmall)
                                TextButton(enabled=!busy&&account.isNotBlank()&&MagnetIdentity.hash(link).isNotBlank(),
                                    onClick={inspectMagnet(link)}){Text("解析此链接")}
                            }
                        }
                        item { Text("历史临时目录", style = MaterialTheme.typography.titleMedium) }
                        items(records, key = { it.cid }) { item ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(enabled = !busy, onClick = { resume(item) }, modifier = Modifier.weight(1f)) {
                                    Text(item.name + if(item.superseded) "（旧记录）" else if(item.submitted) "" else "（提交状态未知）")
                                }
                                TextButton(enabled = !busy, onClick = { forgetRecord = item }) { Text("移除记录") }
                            }
                        }
                    }
                } else {
                    val visibleEntries=remember(entries,selected,selectedOnly,fileSearch){
                        SelectionPolicy.selectedFirst(entries.filter{
                            (!selectedOnly || it.file.fileId in selected) && it.path.contains(fileSearch,true)
                        }){it.file.fileId in selected}
                    }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    item { Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = videoOnly, onCheckedChange = { videoOnly = it; overrides.clear(); applySelection(); savePrefs() }, enabled = !busy)
                        Text("仅保留视频 · 最小 $minMiB MiB")
                    }
                    Slider(value = minMiB.toFloat(), onValueChange = { minMiB = it.toInt(); overrides.clear(); applySelection() },
                        onValueChangeFinished = ::savePrefs, valueRange = 0f..500f, enabled = !busy)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !busy, onClick = { overrides.clear(); applySelection() }) { Text("智能过滤") }
                        TextButton(enabled = !busy, onClick = { entries.forEach { overrides[it.file.fileId] = true }; applySelection() }) { Text("全选") }
                        TextButton(enabled = !busy, onClick = { entries.forEach { overrides[it.file.fileId] = it.file.fileId !in selected }; applySelection() }) { Text("反选") }
                        TextButton(enabled = !busy, onClick = { refresh() }) { Text("刷新") }
                    }
                    if(record!=null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = autoRefresh, onCheckedChange = { autoRefresh = it })
                        Text("自动刷新")
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { refresh() }, enabled = !busy) { Text("立即刷新") }
                    }
                    if(cloudState?.type!=OfflineTaskType.DownloadingList)retryLink?.let{link->
                        OutlinedButton(enabled=!busy,onClick={confirmRetry=link},modifier=Modifier.fillMaxWidth()){Text("完全重新下载")}
                    }
                    cloudState?.takeIf { it.type == OfflineTaskType.DownloadingList }?.let {
                        LinearProgressIndicator(progress = { (it.task.percentDone / 100.0).toFloat().coerceIn(0f,1f) }, modifier = Modifier.fillMaxWidth())
                    }
                    Text("已选 ${selected.size}/${entries.size} · ${entries.filter { it.file.fileId in selected }.sumOf { it.file.size.toLongOrNull()?.coerceAtLeast(0) ?: 0L } / 1048576} MiB")
                    OutlinedTextField(value=fileSearch,onValueChange={fileSearch=it},label={Text("搜索文件")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked=selectedOnly,onCheckedChange={selectedOnly=it})
                        Text("仅显示已选")
                        Spacer(Modifier.weight(1f))
                        TextButton(enabled=!busy && selected.isNotEmpty(),onClick={
                            val files=entries.filter{it.file.fileId in selected}.map{it.file}.filter{it.pickCode.isNotBlank()}
                            if(files.size in 1..100) startActivity(TransferActivity.batchIntent(this@MagnetActivity,files))
                            else message="请选择1–100个可下载文件"
                        }) { Text("下载所选") }
                    }
                    } }
                        items(visibleEntries, key = { it.file.fileId }) { entry ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = entry.file.fileId in selected, enabled = !busy, onCheckedChange = {
                                    overrides[entry.file.fileId] = it; applySelection()
                                })
                                val file=entry.file
                                val video=MagnetFilter.isVideo(file.name,file.isVideo==1)
                                github.zerorooot.nap511.ui.components.item.FileThumbnail(
                                    iconRes=if(video)github.zerorooot.nap511.R.drawable.ic_episode_video else file.fileIco,
                                    modifier=Modifier.width(76.dp).height(48.dp),
                                    thumbUrl=file.photoThumb,cacheKey=file.fileId,
                                    pickCode=file.pickCode,parentCid=entry.parent,
                                    isVideo=video,isStar=file.isStar,videoQualityLabel=file.officialVideoLabel,
                                    videoDuration=file.playLongString.ifBlank{file.playLong.toLong().takeIf{it>0}?.let{ThumbnailPresentation.clock(it)}.orEmpty()},
                                    playProgress=ThumbnailPresentation.progress(file.currentPlayTime.toLong(),file.playLong.toLong()))
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) { Text(entry.path); Text("${(entry.file.size.toLongOrNull() ?: 0) / 1048576} MiB", style = MaterialTheme.typography.bodySmall) }
                                if(entry.file.pickCode.isNotBlank() && MagnetFilter.isVideo(entry.file.name,entry.file.isVideo==1))
                                    TextButton(enabled=!busy,onClick={play(entry.file.fileId)}) { Text("播放") }
                            }
                            HorizontalDivider()
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy && entries.any{it.file.fileId in selected && it.file.pickCode.isNotBlank() && MagnetFilter.isVideo(it.file.name,it.file.isVideo==1)}, onClick = { play() }, modifier = Modifier.weight(1f)) { Text("直接播放") }
                        if(record!=null) OutlinedButton(enabled = !busy && selected.isNotEmpty(), onClick = { showSave = true }, modifier = Modifier.weight(1f)) { Text("保存所选") }
                    }
                    Row {
                        TextButton(enabled = (externalMode && links.size == 1) || !busy, onClick = {
                            if (externalMode) { if(!busy)backToTaskList() } else closeResource()
                        }) { Text(if (externalMode) "返回任务列表" else "返回记录") }
                        if(playedPending>0)TextButton(enabled=!busy,onClick={archivePlayed()}){Text("待归档 ($playedPending)")}
                        if(record!=null) TextButton(enabled = !busy, onClick = { requestTempCleanup() }) { Text("清理临时文件",color=MaterialTheme.colorScheme.error) }
                        if (busy) TextButton(onClick = { job?.cancel(); message = "已停止本地等待；云下载可能继续" }) { Text("停止等待") }
                    }
                }
            }
        }
        if(draftOpen&&configReady)NewOfflineTaskDialog()
        urlResourceRow?.let{OfflineResourceDialog(it)}
        forgetRecord?.let { item -> AlertDialog(onDismissRequest = { forgetRecord = null },
            title = { Text("移除本地记录？") },
            text = { Text("不会删除网盘目录或取消云下载。再次提交同一磁力可能消耗配额，请先检查现有任务。") },
            confirmButton = { TextButton(onClick = {
                if(store.pendingPlayed(account).any{it.recordKey==item.key}) message="该记录仍有已播放视频待归档，请先处理"
                else {store.remove(item);updateRecords()}
                forgetRecord=null
            }) { Text("移除记录") } },
            dismissButton = { TextButton(onClick = { forgetRecord = null }) { Text("取消") } }) }
        confirmRetry?.let{link->
            var deleteOld by remember(link){mutableStateOf(true)}
            var allowHistoryOnce by remember(link){mutableStateOf(false)}
            AlertDialog(onDismissRequest={confirmRetry=null},
                title={Text("完全重新下载？")},
                text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    MagnetNameHeader(MagnetIdentity.hash(link),selectedTask,link)
                    Text("新建独立临时目录。遇到重复任务时优先使用本地完成凭证，仅核实当前下载列表；默认不扫描已完成历史。可能再次消耗配额。")
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(checked=allowHistoryOnce,onCheckedChange={allowHistoryOnce=it})
                        Text("本次允许历史补查（仅本地无凭证时，按设置页数，未设置则10页）")
                    }
                    downloadLocations?.takeIf{locationHash==MagnetIdentity.hash(link)}?.let{report->
                        if(report.locations.isNotEmpty())Text("已核实的位置：\n"+report.locations.take(3).joinToString("\n"){it.path},style=MaterialTheme.typography.bodySmall)
                        else Text("尚未核实旧文件位置。",style=MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(checked=deleteOld,onCheckedChange={deleteOld=it})
                        Text("删除原来的临时文件（默认开启）")
                    }
                    Text("勾选后，在新下载完成且核对文件无误后，将同一磁力的旧临时目录移入回收站。取消勾选可保留旧文件。已播放归档、手动保存及无法确认的文件不删除。",style=MaterialTheme.typography.bodySmall)
                }},
                confirmButton={TextButton(onClick={
                    val remove=deleteOld
                    val history=allowHistoryOnce
                    confirmRetry=null
                    if(remove)cleanupConfirmation.request("确认重新下载并清理旧文件？","新下载完成并核实文件一致后，旧临时目录将移入回收站。已播放归档、手动保存及无法确认的文件不会删除。"){
                        retryDownload(link,true,history)
                    }else retryDownload(link,false,history)
                }){Text("重新下载")}},
                dismissButton={TextButton(onClick={confirmRetry=null}){Text("取消")}})
        }
        confirmCloud?.let{link->AlertDialog(onDismissRequest={confirmCloud=null},
            title={Text("新建115云下载任务？")},
            text={Text((if(historyPages==0)"已关闭云端历史检查，可能重复下载。" else "提交前每类最多检查 $historyPages 页，更早任务可能未被发现。")+"可能消耗离线配额。普通磁力需等云端出现视频文件才能尝试播放；不会自动删除原有资源。")},
            confirmButton={TextButton(onClick={confirmCloud=null;submit(link)}){Text("确认云下载")}},
            dismissButton={TextButton(onClick={confirmCloud=null}){Text("取消")}})}
        dhtConsentLink?.let { link ->
            AlertDialog(onDismissRequest={dhtConsentLink=null},title={Text("连接BT网络解析磁力？")},
                text={Text("会连接DHT及对等节点，你的公网IP可能被其他节点看到。只获取元数据，不下载媒体、不提交115离线任务。每次等待时间及重试次数由设置控制。仅使用你有权访问的资源。")},
                confirmButton={TextButton(onClick={dhtConsentLink=null;fetchMetadata(link)}){Text("开始解析")}},
                dismissButton={TextButton(onClick={dhtConsentLink=null}){Text("取消")}})
        }
        localMetadata?.let { metadata ->
            AlertDialog(onDismissRequest={localMetadata=null},title={Text("已获取并验证种子")},
                text={Text("共 ${metadata.files} 个文件 · ${metadata.size/1048576} MiB。上传种子需要登录115，不会直接提交离线任务。")},
                confirmButton={TextButton(enabled=!busy&&account.isNotBlank()&&UserSessionManager.uid==account&&UserSessionManager.cookie.isNotBlank(),onClick={uploadMetadata(metadata)}){Text("上传并选择文件")}},
                dismissButton={Row{
                    if(externalMode&&selectedQueueId!=null)TextButton(enabled=!busy,onClick={requestClearViewed(expectedHash=metadata.hash)}){Text("清除任务")}
                    TextButton(onClick={localMetadata=null}){Text("取消")}
                }})
        }
        cachedTorrent?.let { bean ->
            val viewedId=selectedQueueId
            val clearAction:(()->Unit)?=if(externalMode&&viewedId!=null&&!busy) {
                { requestClearViewed(viewedId,bean.infoHash.lowercase(java.util.Locale.ROOT)) }
            }else null
            github.zerorooot.nap511.ui.dialog.CreateSelectTorrentFileDialog(bean,clearAction) { hash,path,wanted ->
                cachedTorrent=null
                if(wanted.isNotBlank()) submitCachedTorrent(hash,path,wanted,bean)
            }
        }
        if(showMatches) AlertDialog(onDismissRequest={showMatches=false},
            title={Text("已有115离线任务")},
            text={Column {
                Text("仅查询，不会自动移动或清理原有文件。")
                matchingTasks.take(10).forEach { item ->
                    val task=item.task
                    Text(task.name,style=MaterialTheme.typography.bodyMedium)
                    val batchRoot=store.batchReceipts(account).firstOrNull{it.hash.equals(task.infoHash,true)&&it.root==task.wpPathId}?.root
                    val cid=(batchRoot?:task.fileId).takeIf{it.matches(Regex("[0-9]{1,32}")) && it!="0"}
                    Text(if(item.type==OfflineTaskType.CompletedList) "已完成" else "下载中 ${task.percentDone.toInt()}%")
                    if(MagnetRoutePolicy.readableTask(item.type==OfflineTaskType.CompletedList,task.status,task.fileId))
                        TextButton(enabled=!busy,onClick={showMatches=false;runTask{openExisting(item)}}){Text("读取文件并播放")}
                    if(cid!=null) TextButton(onClick={
                        showMatches=false
                        startActivity(Intent(this@MagnetActivity,github.zerorooot.nap511.MainActivity::class.java)
                            .setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse("nap511://detail/jump?param=$cid")))
                    }) {Text("打开已有资源目录")}
                }
            }},
            confirmButton={TextButton(onClick={showMatches=false}){Text("关闭")}},
            dismissButton={Row{
                if(externalMode&&selectedQueueId!=null)TextButton(enabled=!busy,onClick={requestClearViewed()}){Text("清除任务")}
                if(matchingTasks.none{it.type==OfflineTaskType.DownloadingList})retryLink?.let{link->TextButton(onClick={showMatches=false;confirmRetry=link}){Text("重新下载")}}
            }})
        if (showSave) AlertDialog(onDismissRequest = { showSave = false }, title = { Text("保存选中文件？") },
            text = { Text("移动到指定手动保存目录（默认 /${cloudLayout.root}/${cloudLayout.saved}），不保留子目录结构。未选文件仍留在临时目录，不会移动到根目录。") },
            confirmButton = { TextButton(onClick = { showSave = false; save() }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { showSave = false }) { Text("取消") } })
        cleanupConfirmation.Dialog()
    }
    companion object {
        private const val POPUP_CHANNEL="magnet_popup_restore"
        private const val POPUP_NOTIFICATION=71045
        fun resumeIntent(context:Context)=intent(context,emptyList(),external=true)
        fun queueItemIntent(context:Context,account:String,id:String)=resumeIntent(context)
            .putExtra("overlayDetail",true).putExtra("queueAccount",account).putExtra("queueItem",id)
        fun intent(context: Context, links: List<String>, cid: String? = null, external: Boolean = false) = Intent(context, MagnetActivity::class.java)
            .putExtra("external", external)
            .apply {
                MagnetImportPayload.put(context,this,links)
                if (cid != null) putExtra("cid", cid)
                if(external)addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
    }
}
