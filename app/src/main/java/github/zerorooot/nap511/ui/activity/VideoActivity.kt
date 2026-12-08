package github.zerorooot.nap511.ui.activity

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.elvishew.xlog.XLog
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import com.shuyu.gsyvideoplayer.GSYVideoManager
import com.shuyu.gsyvideoplayer.listener.GSYSampleCallBack
import com.shuyu.gsyvideoplayer.player.PlayerFactory
import github.zerorooot.nap511.R
import github.zerorooot.nap511.ui.activity.helper.ExoPlayerInitializer
import github.zerorooot.nap511.ui.activity.helper.PlayerEngineBridge
import github.zerorooot.nap511.ui.activity.helper.VideoRenderRecovery
import github.zerorooot.nap511.y115.PlaybackArchivePolicy
import github.zerorooot.nap511.y115.PlaybackArchiveDecision
import github.zerorooot.nap511.y115.PlaybackStallMonitor
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import android.os.SystemClock
import github.zerorooot.nap511.y115.UnifiedLog
import github.zerorooot.nap511.ui.activity.helper.SubtitlePanelController
import github.zerorooot.nap511.ui.activity.helper.VideoDrawerController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import github.zerorooot.nap511.data.model.LaunchVideoParams
import github.zerorooot.nap511.ui.model.VideoUiState
import github.zerorooot.nap511.ui.dialog.CaptchaVideoContent
import github.zerorooot.nap511.ui.player.MyGSYVideoPlayer
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.ui.navigation.findMatchingSubtitle
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.network.client.VideoErrorMapper
import github.zerorooot.nap511.data.network.client.isHandledException
import github.zerorooot.nap511.ui.viewmodel.VideoUiEvent
import github.zerorooot.nap511.ui.viewmodel.VideoViewModel
import github.zerorooot.nap511.platform.ToastProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import tv.danmaku.ijk.media.exo2.Exo2PlayerManager
import androidx.core.view.isVisible

/**
 * 视频播放界面 Activity
 * 
 * 核心功能包括：
 * 1. 沉浸式全屏视频播放与系统状态栏/刘海屏适配；
 * 2. 结合 GSYVideoPlayer 与 ExoPlayer 进行网络/本地视频播放控制；
 * 3. 关联 VideoViewModel 进行状态监听（集数切换、返回保存历史记录、UI 事件提示等）；
 * 4. 结合 SubtitlePanelController 与 VideoDrawerController 实现字幕设置与侧边抽屉菜单；
 * 5. 处理横竖屏旋转与返回按键逻辑。
 */
@AndroidEntryPoint
class VideoActivity : AppCompatActivity() {

    @Inject
    lateinit var toastProvider: ToastProvider

    /** 视频播放业务逻辑与状态管理 ViewModel */
    private val viewModel: VideoViewModel by viewModels()

    /** 自定义 GSY 视频播放器控件 */
    private lateinit var videoPlayer: MyGSYVideoPlayer

    /** 字幕面板控制器（负责字幕下载、选择与样式绑定） */
    private lateinit var subtitlePanelController: SubtitlePanelController

    /** 侧边抽屉面板控制器（负责选集列表、画面设置、字幕面板等抽屉交互） */
    private lateinit var videoDrawerController: VideoDrawerController

    /** 115 账号安全验证码 WebView 弹窗实例 */
    private var captchaDialog: Dialog? = null

    private lateinit var launchVideoParams: LaunchVideoParams
    private val recordedPlayed=mutableSetOf<String>()
    private var lastArchiveReason=""
    private fun archiveReason(reason:String){
        if(lastArchiveReason==reason)return
        lastArchiveReason=reason
        UnifiedLog.event("magnet","played_check_"+reason)
    }

    @OptIn(UnstableApi::class)
    private fun recordActualPlayback(snapshot:PlayerEngineBridge.Snapshot?){
        if(!::launchVideoParams.isInitialized)return
        val key=launchVideoParams.previewRecordKey?:return
        val account=launchVideoParams.previewAccount?:return
        val state=viewModel.uiState.value
        val info=state.videoInfo
        val entry=viewModel.videoList.getOrNull(state.fileBeanIndex)
        if(entry!=null&&entry.fileId in recordedPlayed)return
        if(snapshot==null){archiveReason("engine_unavailable");return}
        val player=snapshot.player
        val expected=info?.videoUrl?.ifBlank{info.downloadUrl}.orEmpty()
        val decision=PlaybackArchivePolicy.evaluate(
            player.isPlaying,player.currentPosition,player.videoFormat!=null,state.isLoadingEpisode,
            entry!=null&&info!=null&&entry.fileId.isNotBlank()&&entry.pickCode.isNotBlank()&&
                entry.fileId==info.fileId&&entry.pickCode==info.pickCode,
            expected.isNotBlank()&&snapshot.source==expected)
        if(decision!=PlaybackArchiveDecision.CONFIRMED){
            archiveReason(decision.name.lowercase(java.util.Locale.ROOT));return
        }
        if(entry==null)return
        try{
            if(github.zerorooot.nap511.y115.PreviewStore(this).markPlayed(account,key,entry.fileId,entry.pickCode)){
                recordedPlayed.add(entry.fileId)
                lastArchiveReason=""
                UnifiedLog.event("magnet","played_confirmed")
            }else archiveReason("record_rejected")
        }catch(e:Exception){
            if(lastArchiveReason!="record_failed"){
                lastArchiveReason="record_failed"
                UnifiedLog.event("magnet","played_record_failed",error=e)
            }
        }
    }

    /** 移除 Snackbar 引用（用于复用原生生命周期与及时清理） */
    private var activeSnackbar: Snackbar? = null
    private var recoverySnackbar:Snackbar?=null
    private val stallMonitor=PlaybackStallMonitor()
    private val renderRecovery=VideoRenderRecovery()
    private var monitoredEngine:ExoPlayer?=null
    private var monitoredSource:String?=null
    private var monitoredMode=PlaybackStallMonitor.Mode.IDLE
    private var lastHealthLog=0L
    private fun resetPlaybackMonitor(){
        stallMonitor.reset();renderRecovery.reset();monitoredEngine=null;monitoredSource=null
        monitoredMode=PlaybackStallMonitor.Mode.IDLE;lastHealthLog=0L
    }
    @OptIn(UnstableApi::class)
    private fun checkPlaybackHealth(snapshot:PlayerEngineBridge.Snapshot?){
        val state=viewModel.uiState.value
        val info=state.videoInfo
        val expected=info?.videoUrl?.ifBlank{info.downloadUrl}.orEmpty()
        if(snapshot==null||snapshot.source!=expected||expected.isBlank()||state.isLoadingEpisode||
            captchaDialog?.isShowing==true||!hasWindowFocus()||isFinishing){
            resetPlaybackMonitor();return
        }
        val player=snapshot.player
        if(monitoredEngine!==player||monitoredSource!=snapshot.source){
            resetPlaybackMonitor();monitoredEngine=player;monitoredSource=snapshot.source
        }
        val mode=when{
            !player.playWhenReady||player.playbackSuppressionReason!=Player.PLAYBACK_SUPPRESSION_REASON_NONE->PlaybackStallMonitor.Mode.IDLE
            player.playbackState==Player.STATE_BUFFERING->PlaybackStallMonitor.Mode.BUFFERING
            player.playbackState==Player.STATE_READY&&player.isPlaying->PlaybackStallMonitor.Mode.PLAYING
            else->PlaybackStallMonitor.Mode.IDLE
        }
        val now=SystemClock.elapsedRealtime()
        val position=player.currentPosition.coerceAtLeast(0L)
        val counters=player.videoDecoderCounters
        counters?.ensureUpdated()
        val frames=counters?.renderedOutputBufferCount
        if(mode!=monitoredMode||now-lastHealthLog>=15000){
            monitoredMode=mode;lastHealthLog=now
            UnifiedLog.event("player","health_"+mode.name.lowercase(java.util.Locale.ROOT),code=player.playbackState)
            UnifiedLog.event("player","health_position_seconds",code=(position/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            UnifiedLog.event("player","health_buffer_seconds",code=(player.totalBufferedDuration/1000).coerceIn(0,Int.MAX_VALUE.toLong()).toInt())
            frames?.let{UnifiedLog.event("player","health_rendered_frames",code=it)}
        }
        // Surface and first-frame health are independent of decoder counters and audio position.
        if(renderRecovery.sample(videoPlayer,player,mode==PlaybackStallMonitor.Mode.PLAYING,now,frames)){
            stallMonitor.reset()
            return
        }
        val fault=stallMonitor.sample(now,mode,position,frames)?:return
        UnifiedLog.event("player","watchdog_"+fault.name.lowercase(java.util.Locale.ROOT))
        if(viewModel.rePlayNewVideo(position)){
            UnifiedLog.event("player","watchdog_recover")
        }else showPlaybackRecovery(position)
    }
    private fun showPlaybackRecovery(position:Long){
        recoverySnackbar?.dismiss()
        recoverySnackbar=Snackbar.make(videoPlayer,"播放停滞",Snackbar.LENGTH_INDEFINITE)
            .setAction("重试"){
                resetPlaybackMonitor()
                viewModel.rePlayNewVideo(position,manualRetry=true)
            }.also{applyCapsuleStyle(it);it.show()}
    }

    private enum class OrientationState {
        PENDING,        // 等待自适应决策（首播或切集初始态）
        AUTO_APPLIED,   // 系统自适应已成功执行
        USER_LOCKED     // 用户已手动介入（永久锁定当前集，杜绝异步回调覆写）
    }

    private var currentOrientationState = OrientationState.PENDING

    /**
     * 规范屏幕方向策略：
     * - 横屏：SENSOR_LANDSCAPE (双向重力感应横屏)
     * - 竖屏：PORTRAIT (严格正向竖屏，绝不颠倒)
     */
    private fun applyOrientation(targetIsLandscape: Boolean) {
        XLog.d("VideoActivity applyOrientation: targetIsLandscape=$targetIsLandscape")
        requestedOrientation = if (targetIsLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    /**
     * 统一更新控制栏按钮（上一集、下一集、移除按钮）的启用状态与视觉透明度
     * 完全依赖响应式 state.isLoadingEpisode 与列表边界，彻底消除分散变量带来的竞态
     */
    private fun updateControlButtonsState(state: VideoUiState = viewModel.uiState.value) {
        val prevEnabled = state.hasPrev && !state.isLoadingEpisode
        videoPlayer.findViewById<View>(R.id.prev_episode)?.apply {
            isEnabled = prevEnabled
            alpha = if (prevEnabled) 1.0f else 0.3f
        }

        val nextEnabled = state.hasNext && !state.isLoadingEpisode
        videoPlayer.findViewById<View>(R.id.next_episode)?.apply {
            isEnabled = nextEnabled
            alpha = if (nextEnabled) 1.0f else 0.3f
        }

        val discardEnabled =
            !state.isLoadingEpisode && state.fileBeanIndex in viewModel.videoList.indices
        videoPlayer.findViewById<View>(R.id.btn_discard)?.apply {
            isEnabled = discardEnabled
            alpha = if (discardEnabled) 1.0f else 0.4f
        }

        val starEnabled =
            !state.isLoadingEpisode && state.fileBeanIndex in viewModel.videoList.indices
        videoPlayer.findViewById<TextView>(R.id.btn_star)?.apply {
            isEnabled = starEnabled
            alpha = if (starEnabled) 1.0f else 0.4f
            if (state.isCurrentVideoStar) {
                text = "⭐"
                setTextColor(0xFFFFD700.toInt())
                setBackgroundResource(R.drawable.bg_star_inner_capsule_active)
            } else {
                text = "☆"
                setTextColor(0xFFE0E0E0.toInt())
                setBackgroundResource(R.drawable.bg_star_inner_capsule)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        github.zerorooot.nap511.y115.PreviewUse.videoOpened()
        applyImmersivePlayback()
        setContentView(R.layout.activity_video)
        installPlayerSafeArea()

        // ----------------------------------------------------
        // 2. 解析启动参数并初始化 ViewModel
        // ----------------------------------------------------
        val paramsJson = intent.getStringExtra("bean")
        launchVideoParams = Gson().fromJson(paramsJson, LaunchVideoParams::class.java)

        // 初始化状态机为 PENDING
        currentOrientationState = OrientationState.PENDING
        viewModel.initParams(launchVideoParams)

        val videoInfo = launchVideoParams.videoInfo
        // 构建视频请求的网络 Http Header（携带 Cookie 和 User-Agent）
        val headerMap = hashMapOf(
            "cookie" to UserSessionManager.cookie,
            "User-Agent" to ConfigKeyUtil.USER_AGENT
        )
        // 播放地址优先选择在线播放链接，若为空则退而使用下载链接
        val address = videoInfo.videoUrl.ifEmpty { videoInfo.downloadUrl }
        val title = videoInfo.fileName

        // ----------------------------------------------------
        // 3. 播放器控件绑定与底层内核 (ExoPlayer) 初始化
        // ----------------------------------------------------
        videoPlayer = findViewById(R.id.pre_video_player)
        videoPlayer.setOnRepairVideo {
            if (renderRecovery.manualRepair(videoPlayer)) {
                stallMonitor.reset()
                toastProvider.showToast("正在恢复视频画面")
            } else toastProvider.showToast("视频尚未准备完成")
        }
        // 根据 ViewModel 配置设置是否隐藏加载中的等待视图
        videoPlayer.setHideLoadingView(viewModel.hideLoading)

        // 绑定播放器真实尺寸监听 (包含 onVideoSizeChanged 与 onInfo 旋转角更新)
        videoPlayer.setOnVideoDimensionResolvedListener { width, height, rotation ->
            viewModel.onRealVideoDimensionsLoaded(width, height, rotation)
        }

        // 初始化 ExoPlayer 内核的 OkHttp 拦截器错误回调
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var ticks=0
                while(true) {
                    delay(500)
                    if(::videoPlayer.isInitialized) {
                        val snapshot=PlayerEngineBridge.current(videoPlayer)
                        checkPlaybackHealth(snapshot)
                        recordActualPlayback(snapshot)
                        if(++ticks>=4){
                            ticks=0
                            val player=snapshot?.player
                            if(player?.isPlaying==true)viewModel.observePlayback(player.currentPosition,player.duration)
                            if(::videoDrawerController.isInitialized){
                                videoDrawerController.qualityController.refresh()
                                videoDrawerController.mediaInfoController.refresh()
                                videoDrawerController.refreshVisibleEpisodeProgress()
                            }
                        }
                    }
                }
            }
        }
        ExoPlayerInitializer.initGSYExoPlayerWithOkHttp(launchVideoParams.videoAttribute.mediaPrefixEnabled,
            onPrefixUsed={github.zerorooot.nap511.y115.DiagnosticReport.event(applicationContext,"player","prefix_hit")},
            onHlsUsed={github.zerorooot.nap511.y115.DiagnosticReport.event(applicationContext,"player","hls_hit")}) { url, contentType, errorBody ->
            viewModel.handleInterceptorError(
                currentPositionMs = videoPlayer.currentPositionWhenPlaying,
                url = url,
                contentType = contentType,
                errorBody = errorBody
            )
        }
        // 设置 GSYVideoPlayer 使用 Exo2PlayerManager 作为播放引擎内核
        PlayerFactory.setPlayManager(Exo2PlayerManager::class.java)

        // ----------------------------------------------------
        // 5. 播放器属性设置与按钮点击监听绑定
        // ----------------------------------------------------
        videoPlayer.apply {
            setUp(address, false, null, headerMap, title)
            titleTextView.visibility = View.VISIBLE
            titleTextView.isSelected = true // 开启文本跑马灯滚动效果
            seekRatio = 10f // 设置滑动手势快进/快退的灵敏比例
            configureY115Gestures(launchVideoParams.videoAttribute.holdSpeedEnabled, launchVideoParams.videoAttribute.seekSeconds, launchVideoParams.videoAttribute.controlHideSeconds)
            backButton.visibility = View.VISIBLE
            isShowFullAnimation = false // 关闭全屏切换默认动画

            // 全屏/旋转屏幕按钮
            fullscreenButton.setOnClickListener {
                rotateScreen()
            }
            // 顶部返回按钮
            backButton.setOnClickListener {
                performBack()
            }
            // 加星按钮 (微胶囊按钮)
            findViewById<View>(R.id.btn_star)?.setOnClickListener {
                viewModel.toggleCurrentVideoStar()
            }
            // 移除按钮 (胶囊按钮)
            findViewById<View>(R.id.btn_discard)?.setOnClickListener {
                videoPlayer.hideAllDrawers()
                videoPlayer.setSubtitleEnabled(false)
                viewModel.discardCurrentVideo(videoPlayer.currentPositionWhenPlaying)
            }
            // 上一集按钮
            findViewById<View>(R.id.prev_episode)?.setOnClickListener {
                playNextVideo(false)
            }
            // 下一集按钮
            findViewById<View>(R.id.next_episode)?.setOnClickListener {
                playNextVideo(true)
            }
        }

        // 绑定 GSY 播放回调并开始播放
        videoPlayer.setVideoAllCallBack(gSYErrorCallBack)
        // ----------------------------------------------------
        // 6. 控制器初始化（字幕与侧边抽屉）
        // ----------------------------------------------------
        subtitlePanelController = SubtitlePanelController(this, videoPlayer, viewModel, toastProvider)
        videoDrawerController =
            VideoDrawerController(this, videoPlayer, viewModel, subtitlePanelController)
        videoPlayer.startPlayLogic()

        // 若传入了本地字幕列表，默认加载并应用首条本地字幕
        if (launchVideoParams.localSubtitleItem.isNotEmpty()) {
            // 为初次播放的视频匹配字幕（不显示 Toast）
            loadMatchingSubtitleForVideo(title)
        }

        // ----------------------------------------------------
        // 7. 系统返回键按压处理
        // ----------------------------------------------------
        onBackPressedDispatcher.addCallback(this) {
            // 如果侧边抽屉面板正处于显示状态，优先关闭抽屉；否则执行标准返回操作
            if (videoPlayer.isAnyDrawerShowing) {
                videoPlayer.hideAllDrawers()
            } else {
                performBack()
            }
        }

        // ----------------------------------------------------
        // 8. 观察 ViewModel 状态与 UI 事件
        // ----------------------------------------------------
        observeViewModel()
    }

    /**
     * 订阅并监听 [VideoViewModel] 的状态 ([VideoViewModel.uiState]) 与单次 UI 事件 ([VideoViewModel.uiEvent])
     */
    private fun observeViewModel() {
        lifecycleScope.launch {
            // 在生命周期处于 STARTED 状态时收集数据，处于 STOPPED 时自动暂停
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 1. 监听 UI 状态变化
                launch {
                    viewModel.uiState.collect { state ->
                        // 更新抽屉菜单中选中的剧集索引
                        videoDrawerController.updateEpisodeSelectedIndex(state.fileBeanIndex)

                        // 统一更新控制栏按钮（上一集、下一集、移除按钮）的启用状态与透明度
                        updateControlButtonsState(state)

                        // 将最新的状态同步更新给字幕面板控制器
                        subtitlePanelController.bindState(state)
                    }
                }
                // 2. 监听单次 UI 事件
                launch {
                    viewModel.uiEvent.collect { event ->
                        when (event) {
                            // 屏幕自适应旋转请求
                            is VideoUiEvent.RequestOrientation -> {
                                XLog.d("VideoActivity receive RequestOrientation: targetIsLandscape=${event.targetIsLandscape}, currentState=$currentOrientationState")
                                // 核心门禁：只要用户未手动介入锁定，允许自适应执行与毫秒级纠偏
                                if (currentOrientationState != OrientationState.USER_LOCKED) {
                                    applyOrientation(event.targetIsLandscape)
                                    currentOrientationState = OrientationState.AUTO_APPLIED
                                }
                            }

                            // 切换播放下一集/上一集视频
                            is VideoUiEvent.PlayNext -> {
                                resetPlaybackMonitor()
                                recoverySnackbar?.dismiss();recoverySnackbar=null
                                if (event.isEpisodeSwitch) {
                                    // 核心切集收拢点：新剧集统一复位为 PENDING，覆盖所有切集途径
                                    currentOrientationState = OrientationState.PENDING
                                    videoPlayer.hideAllDrawers()
                                }
                                videoDrawerController.qualityController.beforeSourceChange(event.isEpisodeSwitch)
                                videoDrawerController.mediaInfoController.beforeSourceChange()
                                pendingResumeMs = event.resumePositionMs
                                videoPlayer.playNext(event.videoUrl, event.title)
                                if (event.videoUrl.isEmpty()) {
                                    toastProvider.showToast("获取视频链接失败，视频可能被删除，请刷新重试！")
                                    viewModel.onEpisodeLoadError()
                                } else if (event.isEpisodeSwitch) {
                                    // 切换集数时的字幕联动：为新集数匹配并自动加载对应字幕
                                    loadMatchingSubtitleForVideo(event.title)
                                }
                            }

                            // 弹出 Toast 消息
                            is VideoUiEvent.Toast -> {
                                toastProvider.showToast(event.message)
                            }

                            // 旋转屏幕
                            is VideoUiEvent.RotateScreen -> {
                                rotateScreen()
                            }

                            // 弹出 115 账号安全验证码弹窗
                            is VideoUiEvent.ShowCaptchaDialog -> {
                                XLog.i("Video Activity ShowCaptchaDialog")
                                showCaptchaDialog()
                            }

                            // 选集列表变动，刷新选集抽屉
                            is VideoUiEvent.EpisodeListUpdated -> {
                                videoDrawerController.refreshEpisodeDrawer()
                            }

                            // 单个视频被移出列表，弹出撤回提示 Snackbar
                            is VideoUiEvent.SingleVideoDiscarded -> {
                                showDiscardSnackbar()
                            }

                            // 列表全部移除，暂停并进入延时自退流程
                            is VideoUiEvent.AllVideosDiscarded -> {
                                videoPlayer.onVideoPause()
                                showAllDiscardedSnackbar(event.autoExitDelayMs)
                            }

                            // 携带播放历史及结果返回上个界面
                            is VideoUiEvent.FinishWithResult -> {
                                activeSnackbar?.dismiss()
                                activeSnackbar = null
                                val returnIntent = Intent().apply {
                                    putExtra("videoHistory", event.videoHistoryJson)
                                    putExtra("toast", event.toast)
                                    putExtra("pickCode", event.pickCode)
                                    putExtra("cid", event.cid)
                                    putExtra("discard", event.discardJson)
                                    putExtra("star", event.starJson)
                                }
                                setResult(event.resultCode, returnIntent)
                                videoPlayer.setVideoAllCallBack(null)
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 根据视频文件名自动寻找并联动本地对应的字幕文件
     *
     * @param videoFileName 当前/新集数的视频文件名（含后缀，如 "b.mp4"）
     */
    private fun loadMatchingSubtitleForVideo(
        videoFileName: String
    ) {
        // 先无条件关停播放器字幕，避免残留上一集字幕
        videoPlayer.setSubtitleEnabled(false)

        if (launchVideoParams.localSubtitleItem.isEmpty() || !launchVideoParams.videoAttribute.automaticSubtitle) return

        // 统一复用公共匹配算法（支持同名及语言扩展后缀）
        val matchedSubtitle = findMatchingSubtitle(videoFileName, launchVideoParams.localSubtitleItem)
        if (matchedSubtitle != null) {
            // 匹配到新集数对应的本地字幕：自动挂载应用
            subtitlePanelController.applySubtitle(matchedSubtitle, showToast = false)
        }
    }

    /**
     * 弹出 115 视频验证码 WebView 弹窗
     *
     * 1. 切换至主线程，暂停视频播放；
     * 2. 构建包含 [CaptchaVideoContent] 的 Compose 原生 Dialog 弹窗；
     * 3. 验证成功：关闭弹窗，获取当前视频播放地址与标题，调用 [videoPlayer.playNext] 重新播放；
     * 4. 验证取消/失败：关闭弹窗，调用 [performBack] 退出 Activity。
     *
     */
    private fun showCaptchaDialog() {
        lifecycleScope.launch(Dispatchers.Main) {
            if (captchaDialog?.isShowing == true) return@launch

            // 释放视频播放器，停止 ExoPlayer 在后台重复重试请求
            GSYVideoManager.releaseAllVideos()

            val dialog = Dialog(this@VideoActivity, android.R.style.Theme_Translucent_NoTitleBar)
            captchaDialog = dialog

            val composeView = ComposeView(this@VideoActivity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                // 显式为 ComposeView 绑定 ViewTreeOwner，规避 Dialog 独立 Window 查找 ViewTree 失败导致的 IllegalStateException
                setViewTreeLifecycleOwner(this@VideoActivity)
                setViewTreeViewModelStoreOwner(this@VideoActivity)
                setViewTreeSavedStateRegistryOwner(this@VideoActivity)

                setContent {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.5f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CaptchaVideoContent(
                            onDismiss = {
                                lifecycleScope.launch(Dispatchers.Main) {
                                    captchaDialog?.dismiss()
                                    captchaDialog = null
                                    performBack(toast = "验证取消", resultCode = RESULT_CANCELED)
                                }
                            },
                            onSuccess = {
                                lifecycleScope.launch(Dispatchers.Main) {
                                    captchaDialog?.dismiss()
                                    captchaDialog = null
                                    val currentInfo = viewModel.uiState.value.videoInfo
                                    val address =
                                        currentInfo?.videoUrl?.ifEmpty { currentInfo.downloadUrl }
                                            ?: ""
                                    val title = currentInfo?.fileName ?: ""
                                    if (address.isNotEmpty()) {
                                        videoPlayer.playNext(address, title)
                                    } else {
                                        viewModel.rePlayNewVideo()
                                    }
                                }
                            }
                        )
                    }
                }
            }
            dialog.setContentView(composeView)
            dialog.window?.apply {
                setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                decorView.setViewTreeLifecycleOwner(this@VideoActivity)
                decorView.setViewTreeViewModelStoreOwner(this@VideoActivity)
                decorView.setViewTreeSavedStateRegistryOwner(this@VideoActivity)
            }
            dialog.setOnCancelListener {
                performBack(toast = "验证取消", resultCode = RESULT_CANCELED)
            }
            dialog.show()
        }
    }

    /**
     * 旋转切换屏幕方向：
     * 用户点击全屏/旋转按钮，立即进入 USER_LOCKED 锁定态，并取反当前朝向
     */
    @SuppressLint("SourceLockedOrientationActivity")
    fun rotateScreen() {
        currentOrientationState = OrientationState.USER_LOCKED
        val isCurrentlyLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        XLog.d("VideoActivity rotateScreen: user manual rotate, isCurrentlyLandscape=$isCurrentlyLandscape -> target=${!isCurrentlyLandscape}")
        applyOrientation(targetIsLandscape = !isCurrentlyLandscape)
    }

    /**
     * 播放上一集或下一集
     *
     * @param isNext true 表示下一集，false 表示上一集
     */
    private fun playNextVideo(isNext: Boolean) {
        videoPlayer.hideAllDrawers()
        videoPlayer.setSubtitleEnabled(false)
        viewModel.playNextVideo(isNext, videoPlayer.currentPositionWhenPlaying)
    }

    /**
     * 执行退出/返回操作，将当前播放进度保存至历史记录，并关闭当前 Activity
     */
    private fun performBack(toast: String = "", resultCode: Int = RESULT_OK) {
        viewModel.back(videoPlayer.currentPositionWhenPlaying, toast, resultCode)
    }

    /**
     * GSYVideoPlayer 播放器全局异常错误监听回调
     */
    private var pendingResumeMs = 0L

    private val gSYErrorCallBack = object : GSYSampleCallBack() {
        /**
         * 播放完成回调（GSY 在 AUTO_COMPLETE 态回调，仅当前 media listener 会收到）
         *
         * 注意：完成态 currentPositionWhenPlaying 恒为 0，不能用于历史上报；
         * 此时 manager 尚未 release，getDuration() 仍返回真实时长，故取 videoPlayer.duration。
         */
        override fun onAutoComplete(url: String?, vararg objects: Any?) {
            super.onAutoComplete(url, *objects)
            // 验证码弹窗期间播完不触发循环动作，避免与验证流程互相干扰
            if (captchaDialog?.isShowing == true) {
                XLog.i("VideoActivity onAutoComplete: 验证码弹窗显示中，忽略循环动作")
                return
            }
            XLog.i(
                "VideoActivity onAutoComplete: duration=${videoPlayer.duration}, " +
                        "currentPosition=${videoPlayer.currentPositionWhenPlaying}"
            )
            viewModel.onPlaybackCompleted(videoPlayer.duration)
        }

        override fun onPrepared(url: String?, vararg objects: Any?) {
            super.onPrepared(url, *objects)
            github.zerorooot.nap511.y115.DiagnosticReport.event(this@VideoActivity,"player","prepared")
            resetPlaybackMonitor()
            recoverySnackbar?.dismiss();recoverySnackbar=null
            viewModel.onEpisodeLoaded()
            if(::videoDrawerController.isInitialized){
                videoDrawerController.qualityController.prepared()
                videoDrawerController.mediaInfoController.prepared()
            }
            if (pendingResumeMs > 0) {
                if(PlayerEngineBridge.seek(videoPlayer,pendingResumeMs))pendingResumeMs=0L
            }
            val rawW = videoPlayer.currentVideoWidth
            val rawH = videoPlayer.currentVideoHeight
            if (rawW > 0 && rawH > 0) {
                viewModel.onRealVideoDimensionsLoaded(rawW, rawH, videoPlayer.effectiveRotation)
            }
        }

        override fun onPlayError(url: String?, vararg objects: Any?) {
            github.zerorooot.nap511.y115.DiagnosticReport.event(this@VideoActivity,"player","play_error")
            if(::videoDrawerController.isInitialized)videoDrawerController.mediaInfoController.failed()
            viewModel.onEpisodeLoadError()
            // 如果验证码弹窗正在显示，忽略播放错误回调，避免在验证码处理过程中退出 Activity
            if (captchaDialog?.isShowing == true) {
                return
            }

            // 尝试获取底层 ExoPlayer 实例及其错误对象
            val exoError = PlayerEngineBridge.player(videoPlayer)?.playerError
            // 如果该异常已被 OkHttp 拦截器或其他逻辑处理，则无需重复提示处理
            if (isHandledException(exoError)) {
                return
            }

            super.onPlayError(url, *objects)
            // 解析错误码获取对应中文或可读性强的错误描述
            val errorStatus =
                if (objects.getOrNull(2) is Int && videoPlayer.gsyVideoManager.player is Exo2PlayerManager) {
                    val code = (objects[2] as Int)
                    VideoErrorMapper.getErrorMessage(code)
                } else {
                    "UNKNOWN_ERROR"
                }
            XLog.e("播放失败 $errorStatus")
            if (!viewModel.rePlayNewVideo(videoPlayer.currentPositionWhenPlaying)) {
                if(viewModel.manualPlaybackSource!=null)toastProvider.showToast("当前所选画质播放失败，可手动切换其他画质")
                else viewModel.back(videoPlayer.currentPositionWhenPlaying, errorStatus)
            }
        }
    }

    /** Video surface fills the actual window; only interactive controls avoid the cutout/bars. */
    private fun applyImmersivePlayback() {
        WindowCompat.setDecorFitsSystemWindows(window,false)
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.P){
            val attrs=window.attributes
            attrs.layoutInDisplayCutoutMode=if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.R)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes=attrs
        }
        WindowCompat.getInsetsController(window,window.decorView).apply{
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun installPlayerSafeArea() {
        val root=findViewById<View>(R.id.video_safe_root)
        // Cache XML margins once, rather than accumulating insets on every dispatch/rotation.
        val ids=listOf(R.id.layout_top,R.id.layout_bottom,R.id.layout_drawer,R.id.lock_screen,
            R.id.small_close,R.id.back_tiny)
        val controls=ids.mapNotNull{id->
            val child=root.findViewById<View>(id)?:return@mapNotNull null
            val lp=child.layoutParams as? ViewGroup.MarginLayoutParams?:return@mapNotNull null
            Triple(id,child,intArrayOf(lp.leftMargin,lp.topMargin,lp.rightMargin,lp.bottomMargin,lp.marginStart,lp.marginEnd))
        }
        root.setPadding(0,0,0,0)
        var previousSafe:androidx.core.graphics.Insets?=null
        ViewCompat.setOnApplyWindowInsetsListener(root){_,insets->
            val bars=insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
            val cutout=insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout())
            val safe=androidx.core.graphics.Insets.max(bars,cutout)
            if(previousSafe!=safe){
                previousSafe=safe
                root.findViewById<MyGSYVideoPlayer>(R.id.pre_video_player)?.setFeedbackSafeInsets(safe.left,safe.top,safe.right,safe.bottom)
                for((id,child,base) in controls){
                    val lp=child.layoutParams as? ViewGroup.MarginLayoutParams?:continue
                    val top=when(id){R.id.layout_top,R.id.layout_drawer,R.id.small_close,R.id.back_tiny->safe.top;else->0}
                    val bottom=when(id){R.id.layout_bottom,R.id.layout_drawer,R.id.bottom_progressbar->safe.bottom;else->0}
                    val rtl=child.layoutDirection==View.LAYOUT_DIRECTION_RTL
                    lp.setMargins(base[0]+safe.left,base[1]+top,base[2]+safe.right,base[3]+bottom)
                    lp.marginStart=base[4]+if(rtl)safe.right else safe.left
                    lp.marginEnd=base[5]+if(rtl)safe.left else safe.right
                    child.layoutParams=lp
                }
                UnifiedLog.event("player","edge_to_edge_controls_safe")
                XLog.d("VideoActivity fullscreen controls insets: "+safe+"; surface root padding=0")
            }
            // Do not let child layouts reapply the system-bar padding to the video surface.
            WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),androidx.core.graphics.Insets.NONE)
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),androidx.core.graphics.Insets.NONE)
                .build()
        }
        ViewCompat.requestApplyInsets(root)
        root.post { ViewCompat.requestApplyInsets(root) }
    }

    override fun onConfigurationChanged(newConfig:Configuration){
        super.onConfigurationChanged(newConfig)
        applyImmersivePlayback()
        val root=findViewById<View>(R.id.video_safe_root)
        root?.post{ViewCompat.requestApplyInsets(root)}
        if (::videoPlayer.isInitialized) renderRecovery.geometryChanged()
    }

    override fun onPause() {
        resetPlaybackMonitor()
        UnifiedLog.event("player","activity_pause")
        viewModel.stopMediaPrefetch()
        if (::videoPlayer.isInitialized) {
            if(::launchVideoParams.isInitialized)recordActualPlayback(PlayerEngineBridge.current(videoPlayer))
            videoPlayer.endTemporarySpeed()
            videoPlayer.onVideoPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        applyImmersivePlayback()
        resetPlaybackMonitor()
        UnifiedLog.event("player","activity_resume")
        if (::videoPlayer.isInitialized) videoPlayer.onVideoResume()
        findViewById<View>(R.id.video_safe_root)?.let{ViewCompat.requestApplyInsets(it)}
    }

    /**
     * 将 Snackbar 样式美化为右下角轻量半透明微胶囊，避免遮挡主要画面与台词字幕
     */
    private fun applyCapsuleStyle(snackbar: Snackbar) {
        val snackbarView = snackbar.view
        snackbarView.setBackgroundResource(R.drawable.bg_discard_capsule)
        snackbarView.elevation = 0f
        val params = snackbarView.layoutParams as? ViewGroup.MarginLayoutParams
        if (params != null) {
            params.width = ViewGroup.LayoutParams.WRAP_CONTENT
            if (params is android.widget.FrameLayout.LayoutParams) {
                params.gravity = Gravity.BOTTOM or Gravity.END
            }
            params.rightMargin = (24 * resources.displayMetrics.density).toInt()
            params.bottomMargin = (16 * resources.displayMetrics.density).toInt()
            snackbarView.layoutParams = params
        }
    }

    /**
     * 显示已移出列表提示 Snackbar（支持点击撤回），锚定在底部控制栏上方，避免遮挡上一集/下一集与进度条
     */
    private fun showDiscardSnackbar() {
        activeSnackbar?.dismiss()
        val snackbar = Snackbar.make(videoPlayer, "已移出列表", Snackbar.LENGTH_LONG)
            .setAction("撤回") {
                viewModel.undoDiscard()
            }
        // 锚定在底部控制栏 layout_bottom 之上（仅在可见时），避免遮挡播放按钮与进度条
        videoPlayer.findViewById<View>(R.id.layout_bottom)?.let { bottomView ->
            if (bottomView.isVisible) {
                snackbar.anchorView = bottomView
            }
        }
        applyCapsuleStyle(snackbar)
        activeSnackbar = snackbar
        snackbar.show()
    }

    /**
     * 弹出全部已移出列表提示 Snackbar，通过原生 onDismissed 回调在超时或滑动消除时自动退出 Activity；
     * 若用户点击"撤回"则忽略退出
     *
     * @param delayMs 延时退出时间（毫秒）
     */
    private fun showAllDiscardedSnackbar(delayMs: Long) {
        activeSnackbar?.dismiss()
        val snackbar = Snackbar.make(
            videoPlayer,
            "已全部移出列表，${delayMs / 1000}秒后自动退出",
            delayMs.toInt()
        ).setAction("撤回") {
            viewModel.undoDiscard()
        }
        // 锚定在底部控制栏 layout_bottom 之上，避免遮挡播放按钮与进度条
        videoPlayer.findViewById<View>(R.id.layout_bottom)?.let { bottomView ->
            snackbar.anchorView = bottomView
        }
        applyCapsuleStyle(snackbar)
        snackbar.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                if (event == DISMISS_EVENT_TIMEOUT || event == DISMISS_EVENT_SWIPE) {
                    performBack()
                }
            }
        })
        activeSnackbar = snackbar
        snackbar.show()
    }

    override fun onDestroy() {
        recoverySnackbar?.dismiss();recoverySnackbar=null
        resetPlaybackMonitor()
        activeSnackbar?.dismiss()
        activeSnackbar = null
        captchaDialog?.dismiss()
        captchaDialog = null
        if (::videoPlayer.isInitialized) {
            videoPlayer.setOnRepairVideo(null)
            videoPlayer.endTemporarySpeed()
        }
        viewModel.stopMediaPrefetch()
        GSYVideoManager.releaseAllVideos()
        github.zerorooot.nap511.y115.PreviewUse.videoClosed()
        if(::launchVideoParams.isInitialized){
            launchVideoParams.previewAccount?.let{
                github.zerorooot.nap511.y115.PlayedArchiveWorker.schedule(applicationContext,it)
            }
        }
        github.zerorooot.nap511.y115.PlaybackPrefix.clear()
        github.zerorooot.nap511.y115.HlsWarmup.clear()
        super.onDestroy()
    }
}

