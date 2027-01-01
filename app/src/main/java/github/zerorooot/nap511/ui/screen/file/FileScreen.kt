package github.zerorooot.nap511.ui.screen.file

import github.zerorooot.nap511.y115.cloudLayout
import github.zerorooot.nap511.y115.PreviewStore
import github.zerorooot.nap511.y115.PreviewRepository
import github.zerorooot.nap511.y115.TempCategoryPolicy
import github.zerorooot.nap511.y115.TransferGuard
import github.zerorooot.nap511.y115.DirectoryRequestGuard
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.content.Intent
import android.content.res.Configuration
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.elvishew.xlog.XLog
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.ForceOpenType
import github.zerorooot.nap511.data.model.uniqueId
import github.zerorooot.nap511.platform.LocalToastProvider
import github.zerorooot.nap511.ui.components.bar.TopBarAction
import github.zerorooot.nap511.ui.components.common.AppBarAction
import github.zerorooot.nap511.ui.components.common.MenuItemAction
import github.zerorooot.nap511.ui.dialog.ForceOpenDialog
import github.zerorooot.nap511.ui.model.FileBannerActions
import github.zerorooot.nap511.ui.model.FileBannerState
import github.zerorooot.nap511.ui.model.FileContentActions
import github.zerorooot.nap511.ui.model.FileDisplayConfig
import github.zerorooot.nap511.ui.model.FileItemActions
import github.zerorooot.nap511.ui.model.FileItemUiModel
import github.zerorooot.nap511.ui.model.FileListDataState
import github.zerorooot.nap511.ui.model.FileListScrollState
import github.zerorooot.nap511.ui.model.FileListSource
import github.zerorooot.nap511.ui.model.FilePathActions
import github.zerorooot.nap511.ui.model.FileScaffoldActions
import github.zerorooot.nap511.ui.model.FileScaffoldState
import github.zerorooot.nap511.ui.model.SettingUiState
import github.zerorooot.nap511.ui.navigation.FileOpener
import github.zerorooot.nap511.ui.navigation.Route
import github.zerorooot.nap511.ui.system.SystemBarsVisibility
import github.zerorooot.nap511.ui.viewmodel.AudioViewModel
import github.zerorooot.nap511.ui.viewmodel.FileViewModel
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.util.asScrollState
import github.zerorooot.nap511.util.copy
import github.zerorooot.nap511.util.isNotificationEnabled
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(
    ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalCoilApi::class
)
@Composable
fun FileScreen(
    fileViewModel: FileViewModel,
    settingUiState: SettingUiState,
    audioViewModel: AudioViewModel,
    isGridScreen: Boolean,
    gridCellMinSize: Dp,
    onNav: (Route) -> Unit,
    openDrawer: () -> Unit,
    drawerState: () -> Boolean,
    fileOpener: FileOpener
) {
    val cleanupConfirmation=remember{github.zerorooot.nap511.y115.CleanupConfirmation()}
    cleanupConfirmation.Dialog()
    val fabPosition = when (settingUiState.fabPosition) {
        "Start" -> FabPosition.Start
        "Center" -> FabPosition.Center
        "End" -> FabPosition.End
        "EndOverlay" -> FabPosition.EndOverlay
        else -> FabPosition.End
    }
    var pendingStateScrollToIndex by remember { mutableIntStateOf(-1) }
    var manualFilterPageBusy by remember{mutableStateOf(false)}
    val contentState by fileViewModel.contentState.collectAsStateWithLifecycle()
    val filterQueryActive by fileViewModel.filterQueryActive.collectAsStateWithLifecycle()
    val scanPaused by fileViewModel.scanPaused.collectAsStateWithLifecycle()
    val companionReturn = github.zerorooot.nap511.y115.LocalCompanionFolderReturn.current
    val fileBeanList = remember(contentState.fileBeanList,contentState.fileFilter,contentState.source,contentState.localOrder,contentState.fcMix){contentState.visibleFileBeanList}
    val refreshing = contentState.isRefreshing
    // Direct children only. The unfiltered paging total includes folders and files.
    val countSource=contentState.source as? FileListSource.Folder
    val countCid=countSource?.cid
    val countTotal=contentState.totalCount
    val loadedCounts=remember(contentState.fileBeanList){
        val rows=contentState.fileBeanList.distinctBy{it.uniqueId}
        rows.count{it.isFolder} to rows.count{!it.isFolder}
    }
    val countReady=countCid!=null&&countCid==contentState.currentCid&&!contentState.isLoadingFolder&&!refreshing
    val countComplete=countReady&&countTotal==loadedCounts.first+loadedCounts.second
    var serverFileCount by remember(settingUiState.uid,countCid,countTotal,refreshing,contentState.isLoadingFolder){mutableStateOf<Int?>(null)}
    LaunchedEffect(settingUiState.uid,countCid,countTotal,refreshing,contentState.isLoadingFolder,countComplete){
        if(!countReady||countComplete||countTotal<=0||settingUiState.uid.isBlank()||countCid==null)return@LaunchedEffect
        try{
            // No paging loop, no recursive listing. One guarded metadata query only.
            val files=fileViewModel.fileRepository.getDirectFileCount(countCid)
            val state=fileViewModel.contentState.value
            if(state.source is FileListSource.Folder&&state.currentCid==countCid&&state.totalCount==countTotal&&
                fileViewModel.settingUiStateFlow.value.uid==settingUiState.uid&&files!=null&&files in 0..countTotal){
                serverFileCount=files
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){/* Fall back to explicitly labeled loaded counts. */}
    }
    val validFileCount=serverFileCount?.takeIf{it>=loadedCounts.second&&countTotal-it>=loadedCounts.first}
    val folderCountLabel=when{
        countComplete->"文件夹 ${loadedCounts.first} · 文件 ${loadedCounts.second} · 共 $countTotal 项"
        validFileCount!=null->"文件夹 ${countTotal-validFileCount} · 文件 $validFileCount · 共 $countTotal 项"
        else->"已加载：文件夹 ${loadedCounts.first} · 文件 ${loadedCounts.second} · 共 $countTotal 项"
    }
    val context = LocalContext.current
    val toastProvider = LocalToastProvider.current
    var showForceOpenDialogBean by remember { mutableStateOf<FileBean?>(null) }

    /**
     * 是否开启图片瀑布流模式
     * null: 使用自动判断逻辑(isAutoImagePreview)
     * true: 手动强制开启
     * false: 手动强制关闭
     */
    var isImagePreviewMode by rememberSaveable { mutableStateOf<Boolean?>(null) }

    // 用 derivedStateOf 解决翻页闪烁问题
    // 在翻页追加数据（Load More）的过程中，fileBeanList 包含的是“第一页 + 新加载页”的总列表，其中的图片数量是单调递增的（例如 15 张 -> 30 张）。
    // 只要初始第一页满足阈值（> threshold），在下滑翻页期间 isAutoImagePreview 的计算结果就会持续保持为 true，绝不会中途临时变为 false，
    // 从而彻底杜绝了退出重入的问题。
    val isAutoImagePreview by remember(
        contentState.source,
        fileBeanList,
        settingUiState.autoImagePreviewCount
    ) {
        derivedStateOf {
            val threshold = settingUiState.autoImagePreviewCount.toIntOrNull() ?: 0
            threshold > 0 && fileBeanList.count { it.photoThumb.isNotEmpty() } > threshold
        }
    }

    LaunchedEffect(contentState.source) {
        isImagePreviewMode = null
    }

    val isPreviewActive by rememberUpdatedState(isImagePreviewMode ?: isAutoImagePreview)

    // 优化：异步获取通知开关状态，首帧默认置为 true，避免主线程初次组合时执行 Binder IPC 跨进程查询
    var isNotificationEnabled by remember {
        mutableStateOf(true)
    }
    LaunchedEffect(Unit) {
        isNotificationEnabled = context.isNotificationEnabled()
    }

    var isNotificationBannerDismissed by rememberSaveable { mutableStateOf(false) }

    val notificationSettingLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isNotificationEnabled = context.isNotificationEnabled()
    }

    val isIgnoringBatteryOptimizations by fileViewModel.isIgnoringBatteryOptimizations.collectAsStateWithLifecycle()
    val isBatteryBannerDismissed = settingUiState.hideBatteryBanner

    val batterySettingLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        fileViewModel.refreshBatteryOptimizations()
    }

    val listLocation = fileViewModel.getListLocation(contentState.source.paginationKey)
    val listState = key(contentState.source.paginationKey) {
        rememberLazyListState(
            listLocation.firstVisibleItemIndex, listLocation.firstVisibleItemScrollOffset
        )
    }
    val gridState = key(contentState.source.paginationKey) {
        rememberLazyGridState(
            listLocation.firstVisibleItemIndex, listLocation.firstVisibleItemScrollOffset
        )
    }
    val staggeredGrid = key(contentState.source.paginationKey) {
        rememberLazyStaggeredGridState(
            listLocation.firstVisibleItemIndex, listLocation.firstVisibleItemScrollOffset
        )
    }

    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboard.current
    val imageLoader = context.imageLoader

    val density = LocalDensity.current
    // 1. 设置 35dp 的防抖阈值
    val thresholdPx = rememberSaveable(density) { with(density) { 35.dp.toPx() } }
    var isBottomBarShow by rememberSaveable { mutableStateOf(true) }
    var isTopBarShow by rememberSaveable { mutableStateOf(true) }

    // 声明式绑定当前页面系统状态栏与控制栏的沉浸可见性（全局由 ProvideSystemBars 统一仲裁，返回时无缝恢复）
    SystemBarsVisibility(visible = isTopBarShow)

    // 嵌套滚动监听
    val nestedScrollConnection = rememberFileNestedScrollConnection(
        thresholdPx = thresholdPx,
        isPreviewActive = isPreviewActive,
        isBottomBarShow = isBottomBarShow,
        onTopBarShowChange = { isTopBarShow = it },
        onBottomBarShowChange = { isBottomBarShow = it })


    val currentScrollState =
        remember(isPreviewActive, isGridScreen, staggeredGrid, gridState, listState) {
            when {
                isPreviewActive -> staggeredGrid.asScrollState
                isGridScreen -> gridState.asScrollState
                else -> listState.asScrollState
            }
        }

    // 采用标准 Compose snapshotFlow 惯用法监听当前视图滚动触底状态并触发加载更多
    var previousMinimum by rememberSaveable{mutableIntStateOf(contentState.minimumFileMiB)}
    var previousMaximum by rememberSaveable{mutableIntStateOf(contentState.maximumFileMiB)}
    var previousType by rememberSaveable{mutableIntStateOf(contentState.localFilterType)}
    LaunchedEffect(contentState.minimumFileMiB,contentState.maximumFileMiB,contentState.localFilterType){
        if(previousMinimum!=contentState.minimumFileMiB||previousMaximum!=contentState.maximumFileMiB||previousType!=contentState.localFilterType){
            pendingStateScrollToIndex=0
            previousMinimum=contentState.minimumFileMiB
            previousMaximum=contentState.maximumFileMiB
            previousType=contentState.localFilterType
        }
    }
    LaunchedEffect(currentScrollState,fileBeanList.size,contentState.fileFilter,contentState.source.paginationKey) {
        snapshotFlow { currentScrollState.isNearBottom }
            .distinctUntilChanged()
            .collect { isNearBottom ->
                if (isNearBottom && !contentState.isLongClickState && !fileViewModel.contentState.value.filterActive) {
                    fileViewModel.loadMoreFiles(automatic=true)
                }
            }
    }

    // Filtered lists never auto-page from scrolling. At most one extra request if empty.
    // Stop on unchanged data, navigation, account change or any interrupted request.
    LaunchedEffect(settingUiState.uid,contentState.source.paginationKey,contentState.fileFilter){
        val initial=fileViewModel.contentState.value
        if(!initial.filterActive)return@LaunchedEffect
        // The source may change while its first page is still being committed.
        // Wait briefly for that request to finish, without resetting the one-page budget.
        var waits=0
        while(fileViewModel.contentState.value.let{it.isRefreshing||it.isLoadingFolder}&&waits++<40){
            kotlinx.coroutines.delay(250)
            val latest=fileViewModel.contentState.value
            if(latest.source!=initial.source||latest.fileFilter!=initial.fileFilter)return@LaunchedEffect
        }
        // Folder recursion can spend eight directory reads in one batch; require an explicit tap.
        if(initial.source is FileListSource.Filter&&initial.source.recursive&&initial.source.filterType==7)return@LaunchedEffect
        repeat(1){
            kotlinx.coroutines.delay(1500)
            val before=fileViewModel.contentState.value
            if(before.source!=initial.source||before.fileFilter!=initial.fileFilter||
                before.isLongClickState||before.isCutState||before.isRefreshing||before.isLoadingFolder||
                before.totalCount<=before.fileBeanList.size||
                before.bulkSelectableFiles.isNotEmpty()||before.filterPageProgress?.duplicatePage==true)return@LaunchedEffect
            if(fileViewModel.scanPaused.value)return@LaunchedEffect
            fileViewModel.loadMoreFiles(automatic=true).join()
            val after=fileViewModel.contentState.value
            if(after.fileBeanList.size<=before.fileBeanList.size)return@LaunchedEffect
            kotlinx.coroutines.delay(350)
        }
    }

    LaunchedEffect(fileViewModel) {
        fileViewModel.videoResultEvent.collect { index ->
            // 根据当前页面视图模式滚动，使位置接近中央
            val visibleCount = currentScrollState.visibleItemsCount
            val halfCount = if (visibleCount > 0) visibleCount / 2 else 4
            val targetTopIndex = (index - halfCount).coerceAtLeast(0)
            pendingStateScrollToIndex = targetTopIndex
        }
    }

    LaunchedEffect(fileViewModel) {
        fileViewModel.scrollToTopEvent.collect {
            pendingStateScrollToIndex = 0
        }
    }
    // 此时 composition 已 apply、列表已用排序后的数据 measure
    LaunchedEffect(pendingStateScrollToIndex) {
        if (pendingStateScrollToIndex != -1) {
            currentScrollState.requestScrollToItem(pendingStateScrollToIndex, 0)
            pendingStateScrollToIndex = -1
        }
    }

    // 记录上次点击时间，使用 longArrayOf 避免无意义的重组
    val lastClickTime = remember { longArrayOf(0L) }


    val clickHandler = remember(
        fileViewModel,
        fileOpener,
        settingUiState,
        scope,
        isPreviewActive,
        isAutoImagePreview,
        isGridScreen,
        staggeredGrid,
        gridState,
        listState
    ) {
        FileClickHandler(
            fileViewModel = fileViewModel,
            fileOpener = fileOpener,
            settingUiState = settingUiState,
            coroutineScope = scope,
            isPreviewActive = isPreviewActive,
            isAutoImagePreview = isAutoImagePreview,
            isExpandedScreen = isGridScreen,
            staggeredGrid = staggeredGrid,
            gridState = gridState,
            listState = listState,
            onTopBarShowChange = { isTopBarShow = it },
            onBottomBarShowChange = { isBottomBarShow = it },
            lastClickTime = lastClickTime
        )
    }

    showForceOpenDialogBean?.let { bean ->
        if (bean.isFolder) {
            toastProvider.showToast("此功能仅支持文件，不支持文件夹")
            showForceOpenDialogBean = null
        } else {
            ForceOpenDialog(
                bean.name,
                onDismissRequest = { showForceOpenDialogBean = null },
            ) {
                fileViewModel.setRefreshingStatus(true)
                when (it) {
                    ForceOpenType.VIDEO -> clickHandler.handleVideoClick(bean, isForceOpen = true)
                    ForceOpenType.AUDIO -> clickHandler.handleAudioClick(bean)
                    ForceOpenType.IMAGE -> clickHandler.handlePhotoClick(bean, isForceOpen = true)
                    ForceOpenType.TEXT -> clickHandler.handleTextClick(bean, isForceOpen = true)
                    ForceOpenType.WEB -> clickHandler.handleWebClick(bean)
                    ForceOpenType.ARCHIVE -> clickHandler.handleZipClick(bean)
                    ForceOpenType.TORRENT -> clickHandler.handleTorrentClick(bean)
                }
            }
        }
    }

    fun myItemOnClick(fileBean: FileBean) {
        if (fileBean.isFolder) {
            isBottomBarShow = true
            isTopBarShow = true
        }
        clickHandler.myItemOnClick(fileBean)
    }


    var downloadChoice by remember { mutableStateOf<FileBean?>(null) }
    var addChoice by rememberSaveable { mutableStateOf(false) }
    fun onMenuAria2Download(fileBean: FileBean) { downloadChoice=fileBean }
    downloadChoice?.let { fileBean ->
        github.zerorooot.nap511.y115.Y115ChoiceDialog("下载文件",listOf("保存到本机","发送到 Aria2"),
            onDismiss={downloadChoice=null}) { which ->
            if(which==0) context.startActivity(github.zerorooot.nap511.y115.TransferActivity.downloadIntent(context,fileBean))
            else if(settingUiState.aria2Url.ifEmpty{ConfigKeyUtil.ARIA2_URL_DEFAULT_VALUE}==ConfigKeyUtil.ARIA2_URL_DEFAULT_VALUE)
                fileViewModel.openAria2Dialog()
            else fileViewModel.startSendAria2Service(fileBean)
        }
    }
    if(addChoice) github.zerorooot.nap511.y115.Y115ChoiceDialog("添加",listOf("新建文件夹","上传本地文件","磁力工作台","本地传输任务"),
        onDismiss={addChoice=false}) { which ->
        when(which){
            0->fileViewModel.openCreateFolderDialog()
            1->if(!fileViewModel.contentState.value.isQueryState) context.startActivity(github.zerorooot.nap511.y115.TransferActivity.uploadIntent(context,fileViewModel.currentCid))
                else toastProvider.showToast("请先进入目标文件夹")
            2->context.startActivity(github.zerorooot.nap511.y115.MagnetActivity.intent(context,emptyList(),fileViewModel.currentCid,external=true))
            3->context.startActivity(github.zerorooot.nap511.y115.TransferActivity.centerIntent(context))
        }
    }

    // ============================================================
    // Phase 2.3: Extract onBackClick
    // ============================================================
    fun onBack() {
        if (drawerState.invoke()) {
            return
        }
        // 仅当处于普通目录浏览时才保存滚动偏移。若当前为搜索或过滤模式，严禁将搜索结果视口覆盖写入当前父目录的 listLocation！
        if (contentState.currentCid != "0" && !contentState.isLongClickState && !contentState.isQueryState) {
            fileViewModel.setListLocation(contentState.source.paginationKey, currentScrollState)
        }
        if (companionReturn != null && !contentState.isLongClickState && !contentState.isQueryState &&
            !contentState.isCutState && companionReturn.shouldReturn(contentState.currentCid,
                contentState.pathList.map { it.cid }, contentState.isLoadingFolder)) {
            companionReturn.close()
            return
        }
        isBottomBarShow = true
        isTopBarShow = true
        //触发路径和数据源的改变，重组后交由上方滚动
        fileViewModel.back()
    }

    BackHandler(
        companionReturn != null || contentState.currentCid != "0" || contentState.isLongClickState || contentState.isQueryState,
        ::onBack
    )

    fun refresh(forceCache: Boolean = false) {
        // Coil 内存与磁盘清理已全部收拢至 FileViewModel 的 IO 协程中执行，此处纯粹发起刷新
        fileViewModel.refresh(forceCache)
    }

    var categoryFolder by remember(settingUiState.uid) { mutableStateOf<FileBean?>(null) }
    var categoryBusy by remember(settingUiState.uid) { mutableStateOf(false) }
    var categoryMessage by remember(settingUiState.uid) { mutableStateOf("") }
    var batchCategory by remember(settingUiState.uid) { mutableStateOf<github.zerorooot.nap511.y115.BatchCategoryRequest?>(null) }
    fun canClassify(bean:FileBean):Boolean {
        val cfg=fileViewModel.settingUiStateFlow.value
        val state=fileViewModel.contentState.value
        val path=state.pathList
        val layout=cfg.cloudLayout()
        if(!layout.classifyTemp)return false
        val temp=path.firstOrNull{it.name==layout.temp&&path.any{root->root.cid==it.pid&&root.name==layout.root&&root.pid=="0"}}?:return false
        return bean.isFolder&&!state.isQueryState&&bean.name !in layout.categoryDirectories()&&!bean.name.startsWith("Y115-batch-",true)&&
            (state.currentCid==temp.cid||path.any{it.cid==state.currentCid&&it.pid==temp.cid&&it.name in layout.categoryDirectories()})
    }
    fun openCategoryChooser(bean:FileBean){
        if(categoryBusy||batchCategory!=null||!canClassify(bean))return
        categoryMessage=""
        categoryFolder=bean
    }
    fun classifyFolder(bean:FileBean,category:String?=null){
        if(categoryBusy||!canClassify(bean)){
            categoryMessage="当前目录或账号已变化，请返回文件列表重新选择"
            return
        }
        categoryBusy=true
        categoryMessage=""
        val cfg=fileViewModel.settingUiStateFlow.value
        scope.launch{
            try{
                val service=PreviewRepository(fileViewModel.fileRepository,PreviewStore(context)).apply{layout=cfg.cloudLayout()}
                val result=service.classifySelectedFolder(cfg.uid,bean.categoryId,bean.name,category,allowMove={
                    fileViewModel.settingUiStateFlow.value.let{it.uid==cfg.uid&&it.cloudLayout()==cfg.cloudLayout()}&&
                        !TransferGuard.active(context,cfg.uid)&&!DirectoryRequestGuard.blocked()
                })
                toastProvider.showToast(result.message)
                categoryFolder=null
                if(result.moved)refresh(true)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                categoryMessage=e.message?:"分类失败"
                toastProvider.showToast(categoryMessage)
            }finally{categoryBusy=false}
        }
    }
    categoryFolder?.let{bean->
        val current=fileViewModel.contentState.value
        val currentName=current.pathList.lastOrNull{it.cid==current.currentCid}?.name
        AlertDialog(onDismissRequest={if(!categoryBusy)categoryFolder=null},title={Text("重新分类")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(bean.name)
                Text("当前目录："+(currentName?:"待核实"),style=MaterialTheme.typography.bodySmall)
                Text("自动分类只移动有 LTX 证据的文件夹。手动选择会移动整个任务文件夹并保存决定，之后自动分类不会覆盖。")
                listOf("手动纠正为 "+settingUiState.magnetLtxLabel to TempCategoryPolicy.LTX,"手动纠正为其他" to TempCategoryPolicy.OTHER).forEach{(label,category)->
                    OutlinedButton(enabled=!categoryBusy,onClick={classifyFolder(bean,category)},modifier=Modifier.fillMaxWidth()){Text(label)}
                }
                TextButton(enabled=!categoryBusy,onClick={classifyFolder(bean)}){Text("自动分类（仅 "+settingUiState.magnetLtxLabel+"）")}
                if(categoryBusy){LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在核实及移动…")}
                if(categoryMessage.isNotBlank())Text(categoryMessage,color=MaterialTheme.colorScheme.error)
            }},confirmButton={TextButton(enabled=!categoryBusy,onClick={categoryFolder=null}){Text("关闭")}})
    }

    var ed2kInfoFile by remember(settingUiState.uid){mutableStateOf<FileBean?>(null)}
    ed2kInfoFile?.let{bean->
        androidx.compose.runtime.key(settingUiState.uid,bean.uniqueId){
            github.zerorooot.nap511.y115.Ed2kFileInfoDialog(settingUiState.uid,bean,onDismiss={ed2kInfoFile=null})
        }
    }
    var magnetInfoFile by remember(settingUiState.uid){mutableStateOf<FileBean?>(null)}
    var magnetInfoRows by remember(settingUiState.uid){mutableStateOf<List<PreviewStore.ReverseMagnet>>(emptyList())}
    var magnetInfoBusy by remember(settingUiState.uid){mutableStateOf(false)}
    var magnetInfoMessage by remember(settingUiState.uid){mutableStateOf("")}
    fun showMagnetInfo(bean:FileBean,history:Boolean=false){
        if(magnetInfoBusy)return
        val cfg=fileViewModel.settingUiStateFlow.value
        if(cfg.uid.isBlank())return
        magnetInfoFile=bean
        if(!history)magnetInfoRows=emptyList()
        magnetInfoMessage=""
        magnetInfoBusy=true
        scope.launch{
            try{
                val id=if(bean.isFolder)bean.categoryId else bean.fileId
                val rows=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                    val store=PreviewStore(context)
                    if(history)PreviewRepository(fileViewModel.fileRepository,store).findReverseMagnetHistory(
                        cfg.uid,id,bean.isFolder,bean.pickCode,maxPages=3)
                    else store.reverseMagnets(cfg.uid,id,bean.isFolder,bean.pickCode)
                }
                if(fileViewModel.settingUiStateFlow.value.uid==cfg.uid){
                    magnetInfoRows=rows
                    magnetInfoMessage=if(rows.isEmpty())if(history)"最近3页未找到对应磁力" else "本地没有对应磁力记录" else ""
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){magnetInfoMessage=e.message?:"磁力查询失败"}
            finally{magnetInfoBusy=false}
        }
    }
    magnetInfoFile?.let{bean->
        AlertDialog(onDismissRequest={if(!magnetInfoBusy)magnetInfoFile=null},title={Text("磁力信息")},
            text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
                Text(bean.name)
                if(magnetInfoBusy)Text("正在查询…")
                if(magnetInfoMessage.isNotBlank())Text(magnetInfoMessage)
                if(magnetInfoRows.size>1)Text("发现多个关联磁力，请分别核对。")
                for(row in magnetInfoRows){
                    Text(row.name?:"未保存原始名称")
                    Text("Hash: "+row.hash,style=MaterialTheme.typography.bodySmall)
                    Text("分类："+(row.category?:"待确认"),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={row.link.copy(context);toastProvider.showToast("已复制磁力链接")}){
                        Text(if(row.original)"复制原始磁力" else "复制 Hash 磁力")
                    }
                }
                Text("本地历史关联不代表文件仍然可用。",style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=!magnetInfoBusy,onClick={showMagnetInfo(bean,true)}){Text("查询云下载历史（最多3页）")}
                if(canClassify(bean)){
                    OutlinedButton(enabled=!magnetInfoBusy&&!categoryBusy&&magnetInfoRows.size<=1,
                        onClick={magnetInfoFile=null;openCategoryChooser(bean)},modifier=Modifier.fillMaxWidth()){Text("手动纠正 / 重新分类")}
                    if(magnetInfoRows.size>1)Text("多个磁力共用目录，不能整体纠正分类。",style=MaterialTheme.typography.bodySmall)
                }else if(bean.isFolder)Text("仅支持 Y115 临时下载目录下的独立任务文件夹重新分类。",style=MaterialTheme.typography.bodySmall)
            }},confirmButton={TextButton(enabled=!magnetInfoBusy,onClick={magnetInfoFile=null}){Text("关闭")}})
    }

    fun openBatchCategory(){
        if(categoryBusy||batchCategory!=null)return
        val cfg=fileViewModel.settingUiStateFlow.value
        val state=fileViewModel.contentState.value
        val folders=state.fileBeanList.filter{it.uniqueId in state.selectedFileIds&&it.isFolder}
            .distinctBy{it.categoryId}
        val layout=cfg.cloudLayout()
        val path=state.pathList
        val temp=path.firstOrNull{it.name==layout.temp&&path.any{root->root.cid==it.pid&&root.name==layout.root&&root.pid=="0"}}
        if(!layout.classifyTemp||state.isQueryState||state.source !is FileListSource.Folder||temp==null||
            path.none{it.cid==state.currentCid}||path.indexOfFirst{it.cid==state.currentCid}<path.indexOfFirst{it.cid==temp.cid}){
            toastProvider.showToast("请在临时分类目录内执行批量分类")
            return
        }
        batchCategory=github.zerorooot.nap511.y115.BatchCategoryRequest(
            cfg.uid,state.currentCid,cfg.cloudLayout(),folders,state.selectedCount-folders.size,
            state.currentCid!=temp.cid&&path.none{it.cid==state.currentCid&&it.pid==temp.cid&&it.name in layout.categoryDirectories()})
    }
    batchCategory?.let{request->
        github.zerorooot.nap511.y115.BatchCategoryDialog(
            request=request,repository=fileViewModel.fileRepository,
            stillCurrent={
                val cfg=fileViewModel.settingUiStateFlow.value
                val state=fileViewModel.contentState.value
                cfg.uid==request.account&&cfg.cloudLayout()==request.layout&&
                    state.source is FileListSource.Folder&&state.currentCid==request.parentCid
            },
            onDismiss={batchCategory=null},
            onFinished={
                if(fileViewModel.settingUiStateFlow.value.uid==request.account&&
                    fileViewModel.contentState.value.currentCid==request.parentCid){
                    fileViewModel.clearSelection()
                    refresh(true)
                }
            }
        )
    }

    fun myAppBarOnClick(action: AppBarAction) {
        when (action) {
            TopBarAction.BACK -> {
                if (companionReturn == null && contentState.currentCid == "0" && !contentState.isLongClickState && !contentState.isQueryState) {
                    openDrawer()
                    return
                }
                onBack()
            }

            TopBarAction.FILE_FILTER -> fileViewModel.openFileFilterDialog()

            TopBarAction.SEARCH -> {
                if (!contentState.isQueryState) {
                    fileViewModel.setListLocation(
                        contentState.source.paginationKey,
                        currentScrollState
                    )
                }
                fileViewModel.openSearchDialog()
            }

            TopBarAction.TOP -> {
                fileViewModel.topMultiple()
            }

            TopBarAction.STAR -> {
                fileViewModel.starMultiple()
            }

            TopBarAction.STAR_FILE_SCREEN, MenuItemAction.STAR_FILE_SCREEN -> {
                if (!contentState.isQueryState) {
                    fileViewModel.setListLocation(
                        contentState.source.paginationKey,
                        currentScrollState
                    )
                }
                fileViewModel.starFileScreen()
            }

            TopBarAction.SELECT_UP -> fileViewModel.selectToUp()
            TopBarAction.SELECT_DOWN -> fileViewModel.selectToDown()
            TopBarAction.CUT -> fileViewModel.cut()
            TopBarAction.DELETE -> {
                val snapshot=fileViewModel.contentState.value
                val ids=snapshot.selectedFileIds.toSet()
                if(ids.isNotEmpty())cleanupConfirmation.request("删除所选文件？","已选择 ${ids.size} 项，将移入网盘回收站。文件夹内的文件也会一并移入。"){
                    val current=fileViewModel.contentState.value
                    if(current.currentCid==snapshot.currentCid&&current.source==snapshot.source&&current.selectedFileIds==ids)
                        fileViewModel.deleteMultiple()
                    else toastProvider.showToast("选择已变化，请重新确认")
                }
            }
            TopBarAction.SELECT_REVERSE -> fileViewModel.selectReverse()
            TopBarAction.TOGGLE_SELECT_ALL -> fileViewModel.toggleSelectAll()
            TopBarAction.UNZIP_ALL -> {
                fileViewModel.openUnzipAllFileDialog()
            }

            TopBarAction.BATCH_CLASSIFY -> openBatchCategory()

            TopBarAction.BATCH_DOWNLOAD -> {
                val state=fileViewModel.contentState.value
                val chosen=state.fileBeanList.filter { it.uniqueId in state.selectedFileIds && !it.isFolder && it.pickCode.isNotBlank() }
                if(chosen.isEmpty()) toastProvider.showToast("请选择可下载的文件")
                else if(chosen.size>100) toastProvider.showToast("每次最多100个文件，请分批选择")
                else context.startActivity(github.zerorooot.nap511.y115.TransferActivity.batchIntent(context,chosen))
            }
            TopBarAction.BATCH_RENAME -> {
                fileViewModel.onMultiSelectRename()
            }

            MenuItemAction.GALLERY_MODE -> {
                isImagePreviewMode = !isPreviewActive
            }

            MenuItemAction.FILE_SORT -> {
                if (contentState.source is FileListSource.Search) {
                    toastProvider.showToast("搜索模式暂不支持排序")
                } else {
                    fileViewModel.openFileOrderDialog()
                }
            }

            MenuItemAction.RANDOM_PLAY -> {
                // 必须实时取值：本 lambda 被下方 remember(gridState, listState, staggeredGrid,
                // contentState.source.paginationKey, fileOpener, settingUiState) 缓存，捕获组合层的 local val `fileBeanList`
                // 会拿到「新目录骨架屏那一刻」的空列表快照（paginationKey 变化时重建，
                // 之后数据到达只改 fileBeanList、不改 key，lambda 永不重建）。
                val pool = fileViewModel.visibleFileBeanList
                // 加载态按 source 异构：isLoadingFolder 只在 Folder 乐观进场时置位，
                // Search / Filter / Star 走的是 isRefreshing，故必须取或
                val isLoading = contentState.isLoadingFolder || contentState.isRefreshing
                XLog.d("FileScreen RANDOM_PLAY: source=${contentState.source.paginationKey}, poolSize=${pool.size}, isLoading=$isLoading, shuffle=${settingUiState.shuffleRandomQueue}")
                scope.launch {
                    // 不碰 setRefreshingStatus：该字段既驱动下拉转圈，又是 loadMoreFiles 的门禁，
                    // 随机播放没有普通点播那样的成对置位，单方面复位会掐掉用户正在进行的刷新指示器
                    // 开关值显式传参：FileOpener 不再读 settingUiState，避免缓存旧实例导致开关失效
                    fileOpener.openRandomVideo(
                        pool,
                        isLoading = isLoading,
                        shuffle = settingUiState.shuffleRandomQueue
                    )
                }
            }

            MenuItemAction.REFRESH_FILES -> {
                refresh(true)
            }

            else -> {}
        }
    }

    fun itemOnLongClick(fileBean: FileBean) {
        if (!fileViewModel.isLongClickState) {
            fileViewModel.startMultiSelect(fileBean)
            if (!isTopBarShow) {
                isTopBarShow = true
            }
            if (!isBottomBarShow) {
                isBottomBarShow = true
            }
        } else {
            fileViewModel.clearSelection()
        }
    }


    fun fileContentActions(): FileContentActions {
        val bannerActions = FileBannerActions(
            onOpenNotificationSettings = {
                val intent = Intent("android.settings.APP_NOTIFICATION_SETTINGS").apply {
                    putExtra("android.provider.extra.APP_PACKAGE", context.packageName)
                }
                notificationSettingLauncher.launch(intent)
            },
            onDismissNotificationBanner = { isNotificationBannerDismissed = true },
            onOpenBatterySettings = {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = "package:${context.packageName}".toUri()
                }
                batterySettingLauncher.launch(intent)
            },
            onDismissBatteryBanner = {
                fileViewModel.hideBatteryBanner()
            }
        )

        val pathActions = FilePathActions(
            onPathClick = {
                val state = fileViewModel.contentState.value
                val pathString = state.pathList.joinToString("/") { it.name }
                pathString.copy(context)
                toastProvider.showToast("$pathString 已复制到剪切板")
            },
            onPathDoubleClick = {
                scope.launch {
                    currentScrollState.animateScrollToItem(0, 0)
                }
            },
            onPathLongClick = { name, cid ->
                val state = fileViewModel.contentState.value
                val index = state.pathList.indexOfFirst { it.cid == cid }
                val pathString = state.pathList.take(index + 1)
                    .joinToString(separator = "/") { it.name }
                fileViewModel.setDefaultOfflinePath(name, cid, pathString)
            },
            onPathItemClick = { targetCid ->
                val state = fileViewModel.contentState.value
                if (targetCid != state.currentCid) {
                    if (state.currentCid != "0" && !state.isLongClickState && !state.isQueryState) {
                        fileViewModel.setListLocation(
                            state.source.paginationKey,
                            currentScrollState
                        )
                    }
                    val targetName = state.pathList.firstOrNull { it.cid == targetCid }?.name ?: ""
                    fileViewModel.navigateTo(cid = targetCid, targetName = targetName)
                }
            }
        )

        val itemActions = FileItemActions(
            onRefresh = {
                refresh()
            },
            onItemClick = ::myItemOnClick,
            onItemLongClick = ::itemOnLongClick,
            onCut = { fileViewModel.cut(it) },
            onDelete = { target ->
                cleanupConfirmation.request("删除${if(target.isFolder)"文件夹" else "文件"}？",target.name+"\n将移入网盘回收站。"){
                    fileViewModel.delete(target)
                }
            },
            onRename = { fileBean ->
                fileViewModel.openRenameFileDialog(fileBean)
            },
            onFileInfo = { fileBean ->
                fileViewModel.getFileInfo(fileBean)
            },
            onTop = { fileBean ->
                fileViewModel.topFile(fileBean)
            },
            onStar = { fileBean ->
                fileViewModel.starFile(fileBean)
            },
            onUnzip = { fileBean ->
                if (fileBean.isFolder) {
                    toastProvider.showToast("不能解压文件夹！")
                    return@FileItemActions
                }
                if (fileBean.fileIco != R.drawable.zip) {
                    toastProvider.showToast("非压缩文件！")
                    return@FileItemActions
                }
                fileViewModel.unzipFile(fileBean)
            },
            onSetOfflineCid = { fileBean ->
                fileViewModel.setDefaultOfflinePath(fileBean)
            },
            onAria2Download = ::onMenuAria2Download,
            onForceOpen = { showForceOpenDialogBean = it },
            canClassify = ::canClassify,
            onClassify = { openCategoryChooser(it) },
            onMagnetInfo = { showMagnetInfo(it) },
            onEd2kInfo = { ed2kInfoFile=it },
            onLoadImage = { fileBean ->
                fileViewModel.getImage(fileBean)
            })

        return FileContentActions(
            bannerActions = bannerActions, pathActions = pathActions, itemActions = itemActions
        )
    }

    val contentActions = remember(
        isGridScreen,
        isPreviewActive,
        staggeredGrid,
        gridState,
        listState,
        imageLoader,
        clipboardManager,
        scope,
        context,
        settingUiState.uid
    ) {
        fileContentActions()
    }

    val scaffoldState = FileScaffoldState(
        isLongClickState = contentState.isLongClickState,
//        appBarTitle = contentState.appBarTitle,
        appBarTitle = when (val s = contentState.source) {
            is FileListSource.Folder -> contentState.pathList.lastOrNull()?.name ?: s.appName
            else -> s.appName
        },
        isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
        isGridScreen = isGridScreen,
        isBottomBarShow = isBottomBarShow,
        isTopBarShow = isTopBarShow,
        hasCurrentMusic = audioViewModel.uiState.playback.currentMusic != null,
        isCutState = contentState.isCutState,
        fabPosition = fabPosition,
        nestedScrollConnection = nestedScrollConnection,
        currentCid = contentState.currentCid,
        isQueryState = contentState.isQueryState,
        isAllSelected = contentState.isAllSelected,
        selectedCount = contentState.selectedCount,
        canBatchClassify = contentState.fileBeanList.any{it.uniqueId in contentState.selectedFileIds&&canClassify(it)}
    )

    val scaffoldActions = FileScaffoldActions(
        onAppBarClick = { myAppBarOnClick(it) },
        onMusicDetailNav = { onNav(Route.MusicDetail) },
        onCancelCut = { fileViewModel.cancelCut() },
        onCutPaste = { fileViewModel.removeFile() },
        onAddFolder = { addChoice=true })

    val fileItemList = remember(
        fileBeanList,
        contentState.selectedFileIds,
        contentState.highlightedFileId
    ) {
        fileBeanList.map { bean ->
            val isSelected = bean.uniqueId in contentState.selectedFileIds
            FileItemUiModel(
                fileBean = bean,
                isSelected = isSelected,
                isHighlighted = (bean.uniqueId == contentState.highlightedFileId) && !isSelected
            )
        }
    }

    val contentDataState = FileListDataState(
        currentCid = contentState.currentCid,
        pathList = contentState.pathList,
        fileItemList = fileItemList,
        refreshing = refreshing,
        isLoadingFolder = contentState.isLoadingFolder,
        imageCache = fileViewModel.imageBeanCache[contentState.currentCid],
        paginationKey = contentState.source.paginationKey
    )

    val bannerState = FileBannerState(
        isNotificationEnabled = isNotificationEnabled,
        isNotificationBannerDismissed = isNotificationBannerDismissed,
        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
        isBatteryBannerDismissed = isBatteryBannerDismissed
    )

    val displayConfig = FileDisplayConfig(
        isExpandedScreen = isGridScreen,
        isPreviewActive = isPreviewActive,
        isImageHdPreview = settingUiState.imageHdPreview,
        gridCellMinSize = gridCellMinSize
    )

    val listScrollState = FileListScrollState(
        listState = listState, gridState = gridState, staggeredGridState = staggeredGrid
    )


    FileScaffold(
        state = scaffoldState, actions = scaffoldActions, audioViewModel = audioViewModel
    ) { innerPadding ->
        FileScreenContent(
            innerPadding = innerPadding,
            dataState = contentDataState,
            bannerState = bannerState,
            displayConfig = displayConfig,
            scrollState = listScrollState,
            actions = contentActions,
            isTopBarShow = isTopBarShow,
            folderFilter={
                if(countReady&&isTopBarShow&&!contentState.isLongClickState){
                    Text(folderCountLabel,style=MaterialTheme.typography.labelMedium,
                        color=MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=5.dp))
                }
                if(filterQueryActive){
                    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("正在读取子文件夹筛选结果…",modifier=Modifier.weight(1f))
                        TextButton(onClick=fileViewModel::stopFileScan){Text("停止")}
                    }
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                github.zerorooot.nap511.y115.ActiveFileFilterBar(
                    state=contentState.fileFilter,count=contentState.bulkSelectableFiles.size,
                    hasMore=contentState.totalCount>contentState.fileBeanList.size,
                    enabled=!contentState.isLongClickState&&!contentState.isCutState,
                    loading=refreshing,onEdit=fileViewModel::openFileFilterDialog,
                    onChange={github.zerorooot.nap511.y115.FileFilterPreferences(context,settingUiState.uid).saveFilter(it);fileViewModel.setFileFilters(it);pendingStateScrollToIndex=0},
                    onLoadMore={
                        if(!manualFilterPageBusy&&!fileViewModel.contentState.value.isRefreshing){
                            manualFilterPageBusy=true
                            scope.launch{
                                try{
                                    val before=fileViewModel.contentState.value
                                    val account=fileViewModel.settingUiStateFlow.value.uid
                                    val oldIds=before.bulkSelectableFiles.map{it.uniqueId}
                                    val job=fileViewModel.loadMoreFiles()
                                    job.join()
                                    val after=fileViewModel.contentState.value
                                    if(!job.isCancelled&&fileViewModel.settingUiStateFlow.value.uid==account&&
                                        after.source.paginationKey==before.source.paginationKey&&after.fileFilter==before.fileFilter&&
                                        after.currentCid==before.currentCid&&after.filterPageProgress?.duplicatePage!=true){
                                        val index=github.zerorooot.nap511.y115.FilterPagePolicy.firstNewIndex(
                                            after.visibleFileBeanList.map{it.uniqueId},oldIds,after.bulkSelectableFiles.map{it.uniqueId})
                                        if(index>=0){
                                            pendingStateScrollToIndex=index
                                            github.zerorooot.nap511.y115.UnifiedLog.event("file_filter","page_ui_anchor_index",code=index)
                                        }
                                    }
                                }finally{manualFilterPageBusy=false}
                            }
                        }
                    },onStop=fileViewModel::stopFileScan,
                    progress=contentState.filterPageProgress,
                    loadedRows=contentState.fileBeanList.size,
                    onRestart={refresh()},
                    paused=scanPaused,showScope=contentState.source is FileListSource.Search,
                    sizeOrderUnverified=(contentState.source as? FileListSource.Filter)?.let{it.sizeWindow!=null&&!it.sizeOrderVerified}==true
                )
            }
        )
    }
}
