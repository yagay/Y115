package github.zerorooot.nap511.ui.model

import com.google.gson.annotations.SerializedName
import github.zerorooot.nap511.util.ConfigKeyUtil

/**
 * 设置界面的 UI 状态数据类
 */
data class SettingUiState(
    /** 是否已完成从 DataStore 磁盘的首次读取 */
    val isLoaded: Boolean = false,
    /** 用户 ID */
    @SerializedName(ConfigKeyUtil.UID) val uid: String = "",

    /** 账号 Cookie（登录凭证） */
    @SerializedName(ConfigKeyUtil.COOKIE) val cookie: String = "",

    /** 安全操作密钥（清空回收站时输入的数字密码） */
    @SerializedName(ConfigKeyUtil.PASSWORD) val password: String = "",

    /** Aria2 RPC 地址 */
    @SerializedName(ConfigKeyUtil.ARIA2_URL) val aria2Url: String = "",

    /** Aria2 授权密钥 */
    @SerializedName(ConfigKeyUtil.ARIA2_TOKEN) val aria2Token: String = "",

    /** 是否开启屏幕自动旋转（根据视频画面的宽高比自动切换横竖屏） */
    @SerializedName(ConfigKeyUtil.AUTO_ROTATE) val autoRotateEnabled: Boolean = false,

    /** 是否隐藏加载提示（视频缓冲加载时隐藏居中的加载动画） */
    @SerializedName(ConfigKeyUtil.HIDE_LOADING_VIEW) val hideLoadingView: Boolean = false,

    /** 是否开启前后文件夹预加载（进入子目录时，自动预加载前后相邻文件夹的文件数据） */
    @SerializedName(ConfigKeyUtil.EARLY_LOADING) val earlyLoading: Boolean = false,

    /** 是否开启请求磁盘缓存（将请求的文件列表缓存至本地存储，提升再次加载速度） */
    @SerializedName(ConfigKeyUtil.SAVE_REQUEST_CACHE) val saveRequestCache: Boolean = true,

    /** 是否开启高清瀑布视图（开启后，瀑布流视图下将自动请求高清原图） */
    @SerializedName(ConfigKeyUtil.IMAGE_HD_PREVIEW) val imageHdPreview: Boolean = false,

    /** 是否开启改名光标定位（重命名文件时，输入光标自动定位至 '@' 或 '空格' 字符后） */
    @SerializedName(ConfigKeyUtil.POSITION_AFTER_AT) val positionAfterAt: Boolean = false,

    /** 是否开启下拉刷新缓存清空（下拉刷新时，强制清除当前目录下所有已缓存的文件数据） */
    @SerializedName(ConfigKeyUtil.FORCE_LOAD_CACHE) val forceLoadCache: Boolean = false,

    /** 视频解析模式（开启：优先转码；关闭：原文件优先并允许转码回退） */
    @SerializedName(ConfigKeyUtil.VIDEO_LINK_MODE) val videoLinkMode: Boolean = false,

    /** 是否开启有限次数播放重试（原文件或转码播放异常时重新解析） */
    @SerializedName(ConfigKeyUtil.AUTO_JUMP_RETRY) val autoJumpRetry: Boolean = true,
    @SerializedName(ConfigKeyUtil.Y115_HOLD_SPEED) val holdSpeedEnabled: Boolean = true,
    @SerializedName(ConfigKeyUtil.Y115_SEEK_SECONDS) val seekSeconds: Int = 10,
    @SerializedName(ConfigKeyUtil.Y115_CONTROL_HIDE) val controlHideSeconds: Int = 3,
    @SerializedName(ConfigKeyUtil.Y115_MAGNET_AUTO_PARSE) val magnetAutoParse:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_MAGNET_CLOUD_FIRST) val magnetCloudFirst:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_MAGNET_AUTO_CONFIRM) val magnetAutoConfirm:Boolean=false,
    @SerializedName(ConfigKeyUtil.Y115_CLASSIFICATION_ENABLED) val offlineClassificationEnabled:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_LTX_BADGES) val magnetLtxBadges:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_LTX_LABEL) val magnetLtxLabel:String="LTX",
    @SerializedName(ConfigKeyUtil.Y115_LTX_KEYWORDS) val magnetLtxKeywords:String="LTX",
    @SerializedName(ConfigKeyUtil.Y115_LTX_MAX_MB) val magnetLtxMaxMb:Int=0,
    @SerializedName(ConfigKeyUtil.Y115_LTX_ENABLED) val magnetLtxEnabled:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_OFFLINE_RULES) val offlineRulesJson:String="[]",
    @SerializedName(ConfigKeyUtil.Y115_MAGNET_LTX_ONLY) val magnetLtxOnly:Boolean=false,
    @SerializedName(ConfigKeyUtil.Y115_MAGNET_HISTORY_PAGES) val magnetHistoryPages:Int=3,
    @SerializedName(ConfigKeyUtil.Y115_REDOWNLOAD_PREFLIGHT) val redownloadPreflight:Boolean=false,
    @SerializedName(ConfigKeyUtil.Y115_REDOWNLOAD_DUPLICATE_CHECK) val redownloadDuplicateCheck:Boolean=false,
    @SerializedName(ConfigKeyUtil.Y115_REDOWNLOAD_HISTORY_PAGES) val redownloadHistoryPages:Int=0,
    @SerializedName(ConfigKeyUtil.Y115_MAGNET_PARALLEL) val magnetParallel:Int=3,
    @SerializedName(ConfigKeyUtil.Y115_DHT_TIMEOUT) val magnetDhtTimeout:Int=60,
    @SerializedName(ConfigKeyUtil.Y115_DHT_RETRIES) val magnetDhtRetries:Int=1,
    @SerializedName(ConfigKeyUtil.Y115_DIR_ROOT) val magnetRootName:String="Y115",
    @SerializedName(ConfigKeyUtil.Y115_DIR_TEMP) val magnetTempName:String="临时下载",
    @SerializedName(ConfigKeyUtil.Y115_CLASSIFY_TEMP) val magnetClassifyTemp:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_LTX_ARCHIVE) val magnetLtxArchive:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_LTX_MIN_MB) val magnetLtxMinMb:Int=300,
    @SerializedName(ConfigKeyUtil.Y115_LTX_DIR) val magnetLtxDir:String="LTX",
    @SerializedName(ConfigKeyUtil.Y115_LTX_CONFLICT) val magnetLtxConflict:String="智能去重并重命名",
    @SerializedName(ConfigKeyUtil.Y115_DIR_PLAYED) val magnetPlayedName:String="已播放",
    @SerializedName(ConfigKeyUtil.Y115_DIR_SAVED) val magnetSavedName:String="手动保存",
    @SerializedName(ConfigKeyUtil.Y115_DIR_SEEDS) val magnetSeedsName:String="种子文件",
    @SerializedName(ConfigKeyUtil.Y115_MANUAL_SAVE_CID) val magnetManualSaveCid:String="",
    @SerializedName(ConfigKeyUtil.Y115_AUTO_EMPTY_CLEANUP) val magnetAutoEmptyCleanup:Boolean=true,
    @SerializedName(ConfigKeyUtil.Y115_AUTO_ARCHIVE_PLAYED) val magnetAutoArchivePlayed:Boolean=true,

    /** 是否启用应用动态配色（根据系统壁纸自动衍生应用配色，仅支持 Android 12+） */
    @SerializedName(ConfigKeyUtil.DYNAMIC_COLOR) val dynamicColorEnabled: Boolean = true,

    /** 主题颜色模式（如跟随系统、浅色模式、深色模式） */
    @SerializedName(ConfigKeyUtil.THEME_MODE) val themeMode: String = "跟随系统",


    /** 是否启用调试日志（记录并输出应用核心运行日志，以便排查异常） */
    @SerializedName(ConfigKeyUtil.LOG) val logEnabled: Boolean = false,

    /** 暂存未下的离线任务链接 */
    @SerializedName(ConfigKeyUtil.CURRENT_OFFLINE_TASK) val currentOfflineTask: String = "",

    /** 单次请求加载的文件数量 */
    @SerializedName(ConfigKeyUtil.REQUEST_LIMIT_COUNT) val requestLimitCount: String = "200",

    val offlineDirectoryJson:String="",
    val aria2DownloadDir:String="",

    /** 默认离线保存目录的文件夹 CID */
    @SerializedName(ConfigKeyUtil.DEFAULT_OFFLINE_CID) val defaultOfflineCid: String = "",

    /** 默认离线保存目录路径 */
    @SerializedName(ConfigKeyUtil.DEFAULT_OFFLINE_PATH) val defaultOfflinePath: String = "",

    /** 悬浮按钮位置 */
    @SerializedName(ConfigKeyUtil.FLOATING_ACTION_BUTTON_POSITION) val fabPosition: String = "End",

    /** 解压失败转移目录名称（解压失败的压缩包将移至：解压目录\指定名称） */
    @SerializedName(ConfigKeyUtil.MOVE_FAIL_FILE) val moveFailFile: String = "",

    /** 离线任务延迟时间（单位：分钟） */
    @SerializedName(ConfigKeyUtil.DEFAULT_OFFLINE_TIME) val defaultOfflineTime: String = "5",

    /** 文本预览最大限制（单位：KB） */
    @SerializedName(ConfigKeyUtil.MAX_TXT_SIZE) val txtSize: String = "200",

    /** 是否启用大屏扩展模式（在平板或大屏设备上启用大屏展开布局） */
    @SerializedName(ConfigKeyUtil.EXPANDED_SCREEN) val expandedScreenEnabled: Boolean = true,

    /** 是否启用多列网格模式（在平板或大屏设备上列表多行排列） */
    @SerializedName(ConfigKeyUtil.GRID_SCREEN) val gridScreenEnabled: Boolean = true,

    /** 文件夹优先置顶（开启时文件夹始终显示在文件最上方） */
    @SerializedName(ConfigKeyUtil.KEEP_FOLDERS_ON_TOP) val keepFoldersOnTop: Boolean = true,


    /** 网格布局单列最小宽度（单位：dp） */
    @SerializedName(ConfigKeyUtil.GRID_CELL_MIN_SIZE) val gridCellMinSize: String = "340",

    /** 自动切换到瀑布流视图的图片数量阈值 */
    @SerializedName(ConfigKeyUtil.AUTO_IMAGE_PREVIEW_COUNT) val autoImagePreviewCount: String = "1150",

    /** 是否隐藏电池提醒（关闭首页弹出的后台电池优化提醒 Banner） */
    @SerializedName(ConfigKeyUtil.HIDE_BATTERY_BANNER) val hideBatteryBanner: Boolean = false,

    /** 自动加载字幕 Automatic subtitle */
    @SerializedName(ConfigKeyUtil.AUTOMATIC_SUBTITLE) val automaticSubtitle: Boolean = false,
    /**
     * 视频循环模式：播完暂停 / 自动连播 / 列表循环 / 单集循环
     * 随 LaunchVideoParams 快照下发给播放器，下次打开播放器生效；旧配置缺 key 时回落「播完暂停」
     */
    @SerializedName(ConfigKeyUtil.VIDEO_REPEAT_MODE) val videoRepeatMode: String = ConfigKeyUtil.REPEAT_MODE_NONE,
    /** 随机播放时是否打乱整个连播队列（默认关闭，关闭时行为与旧版一致） */
    @SerializedName(ConfigKeyUtil.SHUFFLE_RANDOM_QUEUE) val shuffleRandomQueue: Boolean = false,
    /** 是否在多选删除时跳过置顶或星标文件/文件夹 */
    @SerializedName(ConfigKeyUtil.SKIP_PINNED_OR_STARRED_DELETE) val skipPinnedOrStarredDelete: Boolean = false,
)
