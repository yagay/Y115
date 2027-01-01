package github.zerorooot.nap511.ui.components.item

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.remember
import github.zerorooot.nap511.y115.CleanupConfirmation
import github.zerorooot.nap511.ui.model.SettingUiState
import github.zerorooot.nap511.ui.screen.setting.SettingActions
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.data.network.client.UserSessionManager

/**
 * 账号与安全 设置项分组
 */
fun LazyListScope.accountSecurityPreferenceItems(
    uiState: SettingUiState,
    onSaveConfig: (String, Any) -> Unit,
    onActionClick: (String) -> Unit
) {
    item { PreferenceCategoryHeader("账号与凭据") }
//    item {
//        EditTextPreferenceItem(
//            title = "用户 ID",
//            summary = uiState.uid,
//            value = uiState.uid,
//            enabled = false,
//            onValueSave = {}
//        )
//    }
    item {
        PreferenceItem(title="115开放平台授权",summary="管理当前账号的开放平台授权",
            onClick={onActionClick("Y115OpenAuthorization")})
    }
    item {
        EditTextPreferenceItem(
            title = "安全操作密钥",
            summary = "清空回收站时输入的数字密码",
            value = uiState.password,
            isNumber = true,
            onValueSave = { onSaveConfig(ConfigKeyUtil.PASSWORD, it) }
        )
    }
    item {
        PreferenceItem(
            title = "应用登录页面",
            summary = "进入应用登录页面，重新登录",
            onClick = { onActionClick("Login") }
        )
    }
    item {
        PreferenceItem(
            title = "网页Web页面",
            summary = "进入网页版115客户端",
            onClick = { onActionClick("Web") }
        )
    }
    item {
        PreferenceItem(
            title = "生成同步口令",
            summary = "生成局域网同步二维码与口令",
            onClick = { onActionClick("GenerateSyncQr") }
        )
    }
    item {
        PreferenceItem(
            title = "扫码同步导入",
            summary = "扫描另一台 nap511 客户端的同步码",
            onClick = { onActionClick("ScanSyncQr") }
        )
    }
}

/**
 * 下载与 Aria2 设置项分组
 */
fun LazyListScope.downloadAria2PreferenceItems(
    uiState: SettingUiState,
    onSaveConfig: (String, Any) -> Unit,
    onActionClick: (String) -> Unit
) {
    item { PreferenceCategoryHeader("Aria2 与离线配置") }
    item {
        EditTextPreferenceItem(
            title = "Aria2 RPC 地址",
            summary = uiState.aria2Url,
            value = uiState.aria2Url,
            onValueSave = { onSaveConfig(ConfigKeyUtil.ARIA2_URL, it) }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "Aria2 授权密钥",
            summary = "若无密码请留空",
            value = uiState.aria2Token,
            onValueSave = { onSaveConfig(ConfigKeyUtil.ARIA2_TOKEN, it) }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "默认离线保存目录",
            summary = if (uiState.defaultOfflinePath.isEmpty()) "长按目录可设置为默认位置" else "默认离线位置为: ${uiState.defaultOfflinePath}",
            value = uiState.defaultOfflineCid,
            label = "文件夹CID",
            onValueSave = { onSaveConfig(ConfigKeyUtil.DEFAULT_OFFLINE_CID, it) }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "离线任务延迟时间",
            summary = "延迟 ${uiState.defaultOfflineTime} 分钟后统一提交离线下载",
            value = uiState.defaultOfflineTime,
            isNumber = true,
            onValueSave = { onSaveConfig(ConfigKeyUtil.DEFAULT_OFFLINE_TIME, it) }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "暂存未下任务链接",
            summary = if (uiState.currentOfflineTask.isEmpty()) {
                "当前无暂存的离线任务"
            } else {
                "共有 ${uiState.currentOfflineTask.split("\n").size} 个任务等待提交"
            },
            value = uiState.currentOfflineTask,
            onValueSave = { onSaveConfig(ConfigKeyUtil.CURRENT_OFFLINE_TASK, it) }
        )
    }
    item {
        PreferenceItem(
            title = "立即处理离线任务",
            summary = "立即提交并下载当前暂存的离线任务",
            onClick = { onActionClick("handleOfflineTask") }
        )
    }
}

/**
 * 播放与媒体 设置项分组
 *
 * @param repeatModeArray 循环模式候选值（R.array.videoRepeatMode），
 *   条目文本与存储值逐字一致，与 themeMode 的双数组写法同构
 */
fun LazyListScope.mediaPlaybackPreferenceItems(
    uiState: SettingUiState,
    onSaveConfig: (String, Any) -> Unit,
    repeatModeArray: Array<String>
) {
    item { PreferenceCategoryHeader("视频与音频") }
    item {
        // 全局控制「播完之后」的自动动作；手动上/下一集按钮不受此设置影响
        ListPreferenceItem(
            title = "视频播放模式",
            value = uiState.videoRepeatMode,
            entries = repeatModeArray,
            entryValues = repeatModeArray,
            onValueSave = { onSaveConfig(ConfigKeyUtil.VIDEO_REPEAT_MODE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "屏幕自动旋转",
            summary = "根据视频画面的宽高比自动切换横竖屏",
            checked = uiState.autoRotateEnabled,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.AUTO_ROTATE, it) }
        )
    }
    item {
        // 只影响「随机播放」菜单；普通点播/强行打开/终端 open 仍按目录序
        SwitchPreferenceItem(
            title = "随机播放顺序",
            summary = "开启后「随机播放」会打乱整个连播队列，选中视频排第一，下一集按随机顺序播放",
            checked = uiState.shuffleRandomQueue,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.SHUFFLE_RANDOM_QUEUE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "优先使用转码视频",
            summary = "默认关闭：优先原文件画质，失败时回退至115转码；开启：直接使用转码流",
            checked = uiState.videoLinkMode,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.VIDEO_LINK_MODE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "隐藏电池提醒",
            summary = "关闭首页弹出的后台电池优化提醒 Banner",
            checked = uiState.hideBatteryBanner,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.HIDE_BATTERY_BANNER, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "字幕自动加载",
            summary = "播放视频或音频时自动加载同目录下的同名字幕（如果字幕存在）",
            checked = uiState.automaticSubtitle,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.AUTOMATIC_SUBTITLE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "播放失败自动重试",
            summary = "重新解析播放地址，每部视频最多重试两次，并尝试恢复进度",
            checked = uiState.autoJumpRetry,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.AUTO_JUMP_RETRY, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "隐藏加载提示",
            summary = "视频缓冲加载时隐藏居中的加载动画",
            checked = uiState.hideLoadingView,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.HIDE_LOADING_VIEW, it) }
        )
    }
}

/**
 * 大屏与扩展 设置项分组
 */
fun LazyListScope.expandedScreenPreferenceItems(
    uiState: SettingUiState,
    onSaveConfig: (String, Any) -> Unit
) {
    item { PreferenceCategoryHeader("自适应与大屏布局") }
    item {
        EditTextPreferenceItem(
            title = "网格最小宽度",
            summary = "自适应网格排布时，单列最小单元目标宽度为 ${uiState.gridCellMinSize} dp",
            value = uiState.gridCellMinSize,
            isNumber = true,
            enabled = uiState.gridScreenEnabled,
            onValueSave = { onSaveConfig(ConfigKeyUtil.GRID_CELL_MIN_SIZE, it) }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "切换瀑布视图",
            summary = "当图片文件数量大于 ${uiState.autoImagePreviewCount} 个时，自动切换到瀑布流视图",
            value = uiState.autoImagePreviewCount,
            isNumber = true,
            onValueSave = { onSaveConfig(ConfigKeyUtil.AUTO_IMAGE_PREVIEW_COUNT, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "高清瀑布视图",
            summary = "开启后，瀑布流视图下将自动请求高清原图",
            checked = uiState.imageHdPreview,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.IMAGE_HD_PREVIEW, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "多列网格模式",
            summary = "开启时由系统根据屏幕宽度原生自适应排布为多列网格；关闭时无论屏幕多宽强制保持经典单列",
            checked = uiState.gridScreenEnabled,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.GRID_SCREEN, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "大屏扩展模式",
            summary = "开启后，根据窗口大小来决定是否将部分页面变为自适应 (Adaptive)页面",
            checked = uiState.expandedScreenEnabled,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.EXPANDED_SCREEN, it) }
        )
    }
}

/**
 * 文件与缓存 设置项分组
 */
fun LazyListScope.fileCachePreferenceItems(
    uiState: SettingUiState,
    onSaveConfig: (String, Any) -> Unit,
    onClearFileCache: () -> Unit = {}
) {
    item { PreferenceCategoryHeader("缓存与检索") }
    item {
        EditTextPreferenceItem(
            title = "单次请求文件数量",
            summary = "每次请求加载 ${uiState.requestLimitCount} 个文件",
            value = uiState.requestLimitCount,
            isNumber = true,
            onValueSave = {
                UserSessionManager.updateRequestLimitCount(it)
                onSaveConfig(ConfigKeyUtil.REQUEST_LIMIT_COUNT, it)
            }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "解压失败转移目录",
            summary = if (uiState.moveFailFile.isEmpty()) {
                "解压失败时不移动压缩包；填写名称后将移至“解压目录\\指定名称”下"
            } else {
                "解压失败的压缩包将移至：解压目录\\${uiState.moveFailFile}"
            },
            value = uiState.moveFailFile,
            onValueSave = { onSaveConfig(ConfigKeyUtil.MOVE_FAIL_FILE, it) }
        )
    }
    item {
        EditTextPreferenceItem(
            title = "文本预览最大限制",
            summary = "支持直接打开并预览 ${uiState.txtSize} KB 以内的文本文件",
            value = uiState.txtSize,
            isNumber = true,
            onValueSave = { onSaveConfig(ConfigKeyUtil.MAX_TXT_SIZE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "下拉刷新缓存清空",
            summary = "下拉刷新时，强制清除当前目录下所有已缓存的文件数据",
            checked = uiState.forceLoadCache,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.FORCE_LOAD_CACHE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "删除跳过置顶星标",
            summary = "多选批量删除时，自动跳过被置顶或星标的文件/文件夹\n注：若所选文件夹内部包含置顶或星标文件，仍会随文件夹一并删除",
            checked = uiState.skipPinnedOrStarredDelete,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.SKIP_PINNED_OR_STARRED_DELETE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "文件夹置顶开关项",
            summary = "开启时文件夹始终显示在文件上方；关闭时文件夹与文件按当前排序规则混合排列\n注：切换后因为有缓存，需要手动刷新文件才生效",
            checked = uiState.keepFoldersOnTop,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.KEEP_FOLDERS_ON_TOP, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "开启请求磁盘缓存",
            summary = "将请求的文件列表缓存至本地存储，提升再次加载速度",
            checked = uiState.saveRequestCache,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.SAVE_REQUEST_CACHE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "前后文件夹预加载",
            summary = "进入子目录时，自动预加载前后相邻文件夹的文件数据",
            checked = uiState.earlyLoading,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.EARLY_LOADING, it) }
        )
    }
    item {
        PreferenceItem(
            title = "立即清空所有缓存",
            summary = "清空内存与磁盘中的全部目录缓存文件",
            onClick = onClearFileCache
        )
    }
}

/**
 * 界面与体验 设置项分组
 */
fun LazyListScope.uiExperiencePreferenceItems(
    uiState: SettingUiState,
    fabArray: Array<String>,
    themeArray: Array<String>,
    onSaveConfig: (String, Any) -> Unit
) {
    item { PreferenceCategoryHeader("主题与手势") }
    item {
        ListPreferenceItem(
            title = "悬浮按钮位置",
            value = uiState.fabPosition,
            entries = fabArray,
            entryValues = fabArray,
            onValueSave = { onSaveConfig(ConfigKeyUtil.FLOATING_ACTION_BUTTON_POSITION, it) }
        )
    }
    item {
        ListPreferenceItem(
            title = "主题颜色模式",
            value = uiState.themeMode,
            entries = themeArray,
            entryValues = themeArray,
            onValueSave = { onSaveConfig(ConfigKeyUtil.THEME_MODE, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "应用动态配色",
            summary = "根据系统壁纸自动衍生应用配色（仅支持 Android 12+）",
            checked = uiState.dynamicColorEnabled,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.DYNAMIC_COLOR, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "改名光标定位",
            summary = "重命名文件时，输入光标自动定位至 '@' 或 '空格' 字符后",
            checked = uiState.positionAfterAt,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.POSITION_AFTER_AT, it) }
        )
    }
    item {
        SwitchPreferenceItem(
            title = "启用调试日志",
            summary = "记录并输出应用核心运行日志，以便排查异常",
            checked = uiState.logEnabled,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.LOG, it) }
        )
    }
}

/**
 * 维护与备份 设置项分组
 */
fun LazyListScope.maintenanceBackupPreferenceItems(
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onActionClick: (String) -> Unit,
    onResetConfig: () -> Unit,
    onRestartApp: () -> Unit
) {
    item { PreferenceCategoryHeader("系统维护与高级诊断") }
    item { PreferenceItem(title="诊断日志中心",summary="查看运行事件、导出日志、搜索及清理",onClick={onActionClick("Y115Diagnostics")}) }
    item {
        PreferenceItem(
            title = "终端命令页面",
            summary = "打开内置 Linux 风格网盘终端工具 (Terminal)",
            onClick = { onActionClick("Terminal") }
        )
    }
    item {
        PreferenceItem(
            title = "导出配置文件",
            summary = "将当前所有应用设置导出为 JSON 配置文件",
            onClick = onExportConfig
        )
    }
    item {
        PreferenceItem(
            title = "导入配置文件",
            summary = "从 JSON 配置文件恢复应用设置并重启应用",
            onClick = onImportConfig
        )
    }
    item {
        PreferenceItem(
            title = "重复文件排查",
            summary = "扫描并清理网盘中的重复文件",
            onClick = { onActionClick("RepeatFile") }
        )
    }
    item {
        PreferenceItem(
            title = "视频播放验证",
            summary = "打开视频播放异常问题诊断页面",
            onClick = { onActionClick("VerifyVideoAccount") }
        )
    }
    item {
        PreferenceItem(
            title = "磁力链接验证",
            summary = "打开磁力添加失败问题诊断页面",
            onClick = { onActionClick("VerifyMagnetLinkAccount") }
        )
    }
    item {
        PreferenceItem(
            title = "恢复默认设置",
            summary = "将所有应用设置恢复为默认状态",
            onClick = onResetConfig
        )
    }
    item {
        PreferenceItem(
            title = "强制重启应用",
            summary = "强制重新启动应用程序",
            onClick = onRestartApp
        )
    }
}

fun LazyListScope.accountSecurityPreferenceItems(
    uiState: SettingUiState,
    actions: SettingActions
) = accountSecurityPreferenceItems(
    uiState = uiState,
    onSaveConfig = actions.onSaveConfig,
    onActionClick = actions.onActionClick
)

fun LazyListScope.downloadAria2PreferenceItems(
    uiState: SettingUiState,
    actions: SettingActions
) = downloadAria2PreferenceItems(
    uiState = uiState,
    onSaveConfig = actions.onSaveConfig,
    onActionClick = actions.onActionClick
)

fun LazyListScope.mediaPlaybackPreferenceItems(
    uiState: SettingUiState,
    actions: SettingActions,
    repeatModeArray: Array<String>
) = mediaPlaybackPreferenceItems(
    uiState = uiState,
    onSaveConfig = actions.onSaveConfig,
    repeatModeArray = repeatModeArray
)

fun LazyListScope.expandedScreenPreferenceItems(
    uiState: SettingUiState,
    actions: SettingActions
) = expandedScreenPreferenceItems(
    uiState = uiState,
    onSaveConfig = actions.onSaveConfig
)

fun LazyListScope.fileCachePreferenceItems(
    uiState: SettingUiState,
    actions: SettingActions
) = fileCachePreferenceItems(
    uiState = uiState,
    onSaveConfig = actions.onSaveConfig,
    onClearFileCache = actions.onClearFileCache
)

fun LazyListScope.uiExperiencePreferenceItems(
    uiState: SettingUiState,
    fabArray: Array<String>,
    themeArray: Array<String>,
    actions: SettingActions
) = uiExperiencePreferenceItems(
    uiState = uiState,
    fabArray = fabArray,
    themeArray = themeArray,
    onSaveConfig = actions.onSaveConfig
)

fun LazyListScope.maintenanceBackupPreferenceItems(
    actions: SettingActions
) = maintenanceBackupPreferenceItems(
    onExportConfig = actions.onExportConfig,
    onImportConfig = actions.onImportConfig,
    onActionClick = actions.onActionClick,
    onResetConfig = actions.onResetConfig,
    onRestartApp = actions.onRestartApp
)


fun LazyListScope.y115PreferenceItems(uiState:SettingUiState,actions:SettingActions){
    val onSaveConfig=actions.onSaveConfig
    val onActionClick=actions.onActionClick
    item { PreferenceCategoryHeader("磁力与传输") }
    item { PreferenceItem(title="磁力过滤与临时目录",summary="管理磁力任务队列、悬浮窗授权、过滤、历史及清理",onClick={onActionClick("Y115Magnets")}) }
    item { SwitchPreferenceItem(title="自动解析磁力",summary="外部磁力默认后台加入任务队列，按设置并行查询；点击悬浮图标查看结果",
        checked=uiState.magnetAutoParse,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_MAGNET_AUTO_PARSE,it)}) }
    item { EditTextPreferenceItem(
        title="同时解析任务数",summary="当前最多 ${uiState.magnetParallel} 个；默认3，云下载提交仍按顺序执行",
        value=uiState.magnetParallel.toString(),label="1–5 个",isNumber=true,
        onValueSave={value->value.toIntOrNull()?.let{
            onSaveConfig(ConfigKeyUtil.Y115_MAGNET_PARALLEL,github.zerorooot.nap511.y115.MagnetParallelPolicy.limit(it))
        }}
    ) }
    item { SwitchPreferenceItem(title="优先云下载后过滤",summary="没有已有资源时优先进入115云下载流程；关闭则优先查找可在提交前过滤的种子",
        checked=uiState.magnetCloudFirst,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_MAGNET_CLOUD_FIRST,it)}) }
    item { SwitchPreferenceItem(title="自动确认云下载",summary="开启后可跳过确认弹窗并消耗离线配额；按下方页数检查，查询异常时停止",
        checked=uiState.magnetAutoConfirm,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_MAGNET_AUTO_CONFIRM,it)}) }
    item { SwitchPreferenceItem(title="自定义分类总开关",summary="关闭后停止分类及 LTX 专属处理，保留所有历史与配置",
        checked=uiState.offlineClassificationEnabled,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_CLASSIFICATION_ENABLED,it)}) }
    if(uiState.offlineClassificationEnabled) {
        item { SwitchPreferenceItem(title="启用 LTX 预设规则",summary="关闭后普通离线下载不受影响",
            checked=uiState.magnetLtxEnabled,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_LTX_ENABLED,it)}) }
        item { github.zerorooot.nap511.y115.OfflineRuleSettings(uiState.offlineRulesJson){onSaveConfig(ConfigKeyUtil.Y115_OFFLINE_RULES,it)} }
    }
    if(uiState.offlineClassificationEnabled&&uiState.magnetLtxEnabled)
    item { SwitchPreferenceItem(title="仅下载 ${uiState.magnetLtxLabel} 磁力",summary="提交前检查已验证的种子名称与文件路径；无缓存时通过 DHT 和链接自带的 Tracker、Peer 查找元数据。确认不含 LTX 才跳过；无法确认则保留待验证任务，不消耗云下载配额。",
        checked=uiState.magnetLtxOnly,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_MAGNET_LTX_ONLY,it)}) }
    item { EditTextPreferenceItem(title="DHT 单次解析超时",summary="当前 ${uiState.magnetDhtTimeout} 秒；开启重试后，到时会继续查询并保留已收到的块",
        value=uiState.magnetDhtTimeout.toString(),label="15–60 秒",isNumber=true,
        onValueSave={value->value.toIntOrNull()?.let{onSaveConfig(ConfigKeyUtil.Y115_DHT_TIMEOUT,github.zerorooot.nap511.y115.DhtMetadataPolicy.timeoutLimit(it))}}) }
    item { EditTextPreferenceItem(title="DHT 自动重试次数",summary="当前 ${uiState.magnetDhtRetries} 次；元数据未收齐时继续找 Peer 补齐，失败仍保留任务",
        value=uiState.magnetDhtRetries.toString(),label="0–2 次",isNumber=true,
        onValueSave={value->value.toIntOrNull()?.let{onSaveConfig(ConfigKeyUtil.Y115_DHT_RETRIES,github.zerorooot.nap511.y115.DhtMetadataPolicy.retryLimit(it))}}) }
    item {
        EditTextPreferenceItem(
            title="历史任务检查页数",
            summary=if(uiState.magnetHistoryPages==0) "已关闭云端历史检查；可能重复下载或消耗配额，仍保留本地记录保护"
                else "正在下载、已完成各最多检查 ${uiState.magnetHistoryPages} 页；更早任务可能未被发现。设为0关闭。",
            value=uiState.magnetHistoryPages.toString(),
            label="0–200（0关闭，每类任务）",
            isNumber=true,
            onValueSave={value -> value.toIntOrNull()?.let{
                onSaveConfig(ConfigKeyUtil.Y115_MAGNET_HISTORY_PAGES,github.zerorooot.nap511.y115.MagnetRoutePolicy.historyPageLimit(it))
            }}
        )
    }
    item { SwitchPreferenceItem(title="重新下载前检测云任务",summary="默认关闭：跳过历史扫描，直接提交新任务",
        checked=uiState.redownloadPreflight,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_REDOWNLOAD_PREFLIGHT,it)}) }
    item { SwitchPreferenceItem(title="重复任务云历史补查",summary="默认关闭：优先使用本地完成凭证；仅在无本地凭证时允许扫描已完成或失败历史",
        checked=uiState.redownloadDuplicateCheck,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_REDOWNLOAD_DUPLICATE_CHECK,it)}) }
    item { EditTextPreferenceItem(title="重新下载最大检测页数",
        summary=if(uiState.redownloadHistoryPages==0)"0页：关闭历史扫描；本地重复任务恢复仍有效" else "各类任务最多 ${uiState.redownloadHistoryPages} 页；仅对已开启的检测生效",
        value=uiState.redownloadHistoryPages.toString(),label="0–200（0关闭，每类任务）",isNumber=true,
        onValueSave={value->value.toIntOrNull()?.let{onSaveConfig(ConfigKeyUtil.Y115_REDOWNLOAD_HISTORY_PAGES,github.zerorooot.nap511.y115.MagnetRoutePolicy.historyPageLimit(it))}}) }
    item { PreferenceItem(title="本地传输任务",summary="上传、下载、断点恢复与任务管理",onClick={onActionClick("Y115Transfers")}) }
    item { PreferenceCategoryHeader("云端目录管理") }
    item { EditTextPreferenceItem(title="Y115专属目录",summary="/${uiState.magnetRootName}",value=uiState.magnetRootName,
        label="文件夹名称（不是路径）",onValueSave={value -> value.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)}?.let{onSaveConfig(ConfigKeyUtil.Y115_DIR_ROOT,it)}}) }
    item { EditTextPreferenceItem(title="临时下载目录",summary="/${uiState.magnetRootName}/${uiState.magnetTempName}",value=uiState.magnetTempName,
        label="文件夹名称（不是路径）",onValueSave={value -> value.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)}?.let{onSaveConfig(ConfigKeyUtil.Y115_DIR_TEMP,it)}}) }
    if(uiState.offlineClassificationEnabled&&uiState.magnetLtxEnabled){
    item { SwitchPreferenceItem(title="同步 LTX 标记到联动应用",summary="关闭不影响普通115已有检测",
        checked=uiState.magnetLtxBadges,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_LTX_BADGES,it)}) }
    item { EditTextPreferenceItem(title="预设分类名称",summary=uiState.magnetLtxLabel,value=uiState.magnetLtxLabel,
        onValueSave={v->v.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)&&it !in listOf("其他","待分类")}?.let{onSaveConfig(ConfigKeyUtil.Y115_LTX_LABEL,it)}}) }
    item { EditTextPreferenceItem(title="预设识别关键词",summary="逗号分隔，满足任意一个即匹配",value=uiState.magnetLtxKeywords,
        onValueSave={v->v.trim().takeIf{it.isNotBlank()}?.let{onSaveConfig(ConfigKeyUtil.Y115_LTX_KEYWORDS,it)}}) }
    item { EditTextPreferenceItem(title="归档视频最大大小",summary="0 为不限",value=uiState.magnetLtxMaxMb.toString(),isNumber=true,
        onValueSave={v->v.toIntOrNull()?.takeIf{it==0||it>=uiState.magnetLtxMinMb}?.let{onSaveConfig(ConfigKeyUtil.Y115_LTX_MAX_MB,it)}}) }
    item { SwitchPreferenceItem(title="临时下载自动分类",summary="下载完成后识别 LTX 并归入临时下载/LTX；非 LTX 保留原分类逻辑",checked=uiState.magnetClassifyTemp,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_CLASSIFY_TEMP,it)}) }
    item { SwitchPreferenceItem(title="自动提取 ${uiState.magnetLtxLabel} 视频",summary="新完成的 LTX 下载中提取符合条件的视频，保留磁力关联",
        checked=uiState.magnetLtxArchive,enabled=uiState.magnetClassifyTemp,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_LTX_ARCHIVE,it)}) }
    item { EditTextPreferenceItem(title="归档视频最小大小",summary="严格大于 ${uiState.magnetLtxMinMb} MB；0 表示所有非空视频",
        value=uiState.magnetLtxMinMb.toString(),label="MB（0–1000000）",isNumber=true,enabled=uiState.magnetClassifyTemp&&uiState.magnetLtxArchive,
        onValueSave={value->value.toIntOrNull()?.takeIf{it in 0..1000000}?.let{onSaveConfig(ConfigKeyUtil.Y115_LTX_MIN_MB,it)}}) }
    item { EditTextPreferenceItem(title="归档目标目录",summary="/${uiState.magnetRootName}/${uiState.magnetLtxDir}",value=uiState.magnetLtxDir,
        label="专属根目录下的文件夹名称",enabled=uiState.magnetClassifyTemp&&uiState.magnetLtxArchive,
        onValueSave={value->value.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)&&listOf(uiState.magnetTempName,uiState.magnetPlayedName,uiState.magnetSavedName,uiState.magnetSeedsName).none{n->n.equals(it,true)}}?.let{onSaveConfig(ConfigKeyUtil.Y115_LTX_DIR,it)}}) }
    item { val modes=github.zerorooot.nap511.y115.LtxConflictPolicy.modes.toTypedArray()
        ListPreferenceItem(title="归档同名文件处理",value=uiState.magnetLtxConflict,entries=modes,entryValues=modes,
            enabled=uiState.magnetClassifyTemp&&uiState.magnetLtxArchive,onValueSave={onSaveConfig(ConfigKeyUtil.Y115_LTX_CONFLICT,it)}) }
    item { github.zerorooot.nap511.y115.TempCategorySettings(uiState) }
    }
    item { EditTextPreferenceItem(title="已播放视频目录",summary="/${uiState.magnetRootName}/${uiState.magnetPlayedName}",value=uiState.magnetPlayedName,
        label="文件夹名称（不是路径）",onValueSave={value -> value.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)}?.let{onSaveConfig(ConfigKeyUtil.Y115_DIR_PLAYED,it)}}) }
    item { EditTextPreferenceItem(title="手动保存目录",summary="/${uiState.magnetRootName}/${uiState.magnetSavedName}",value=uiState.magnetSavedName,
        label="文件夹名称（不是路径）",onValueSave={value -> value.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)}?.let{onSaveConfig(ConfigKeyUtil.Y115_DIR_SAVED,it)}}) }
    item { EditTextPreferenceItem(title="种子文件目录",summary="/${uiState.magnetRootName}/${uiState.magnetSeedsName}",value=uiState.magnetSeedsName,
        label="文件夹名称（不是路径）",onValueSave={value -> value.trim().takeIf{github.zerorooot.nap511.y115.CloudDirectoryPolicy.validName(it)}?.let{onSaveConfig(ConfigKeyUtil.Y115_DIR_SEEDS,it)}}) }
    item { EditTextPreferenceItem(title="手动保存指定目录 ID",summary=uiState.magnetManualSaveCid.ifBlank{"留空使用专属手动保存目录；不允许根目录"},value=uiState.magnetManualSaveCid,isNumber=true,
        onValueSave={value->value.trim().takeIf{it.isEmpty()||(it!="0"&&github.zerorooot.nap511.y115.DirectoryScope.validId(it))}?.let{onSaveConfig(ConfigKeyUtil.Y115_MANUAL_SAVE_CID,it)}}) }
    item { SwitchPreferenceItem(title="自动归档已播放视频",summary="仅移动实际开始播放的视频；不会归档其他勾选文件",checked=uiState.magnetAutoArchivePlayed,onCheckedChange={onSaveConfig(ConfigKeyUtil.Y115_AUTO_ARCHIVE_PLAYED,it)}) }
    item {
        val confirmation=remember(uiState.uid){CleanupConfirmation()}
        confirmation.Dialog()
        SwitchPreferenceItem(title="自动清理空临时目录",summary="仅清理已确认离线完成、归属一致且完全为空的临时目录；开启后自动执行，无需逐次确认",
            checked=uiState.magnetAutoEmptyCleanup,onCheckedChange={enabled->
                if(enabled)confirmation.request("开启自动清理空临时目录？","仅在任务已完成且确认目录完全为空时，自动将独立临时目录移入回收站。不清理非空目录。",confirmLabel="确认开启"){
                    onSaveConfig(ConfigKeyUtil.Y115_AUTO_EMPTY_CLEANUP,true)
                }else onSaveConfig(ConfigKeyUtil.Y115_AUTO_EMPTY_CLEANUP,false)
            })
    }
    item { PreferenceItem(title="根目录保护",summary="磁力及种子自动下载不使用网盘根目录；目录异常时停止，不回退",onClick={onActionClick("Y115Magnets")}) }

    item { PreferenceCategoryHeader("磁力索引与维护") }
    item { github.zerorooot.nap511.y115.MagnetIndexSettings() }
    item { github.zerorooot.nap511.y115.CloudBackupEntry() }
    item { PreferenceCategoryHeader("播放器手势") }
    item {
        SwitchPreferenceItem(
            title = "两侧长按临时2倍速",
            summary = "播放中长按画面左右两侧，松手恢复原倍速",
            checked = uiState.holdSpeedEnabled,
            onCheckedChange = { onSaveConfig(ConfigKeyUtil.Y115_HOLD_SPEED,it) }
        )
    }
    item {
        ListPreferenceItem(
            title = "双击快进快退时间",
            value = uiState.seekSeconds.toString(),
            entries = arrayOf("5秒","10秒","15秒","20秒","30秒","60秒"),
            entryValues = arrayOf("5","10","15","20","30","60"),
            onValueSave = { onSaveConfig(ConfigKeyUtil.Y115_SEEK_SECONDS,it.toIntOrNull() ?: 10) }
        )
    }
    item {
        ListPreferenceItem(
            title = "播放控件自动隐藏时间",
            value = uiState.controlHideSeconds.toString(),
            entries = arrayOf("1秒","2秒","3秒","5秒","8秒","10秒","15秒"),
            entryValues = arrayOf("1","2","3","5","8","10","15"),
            onValueSave = { onSaveConfig(ConfigKeyUtil.Y115_CONTROL_HIDE,it.toIntOrNull() ?: 3) }
        )
    }

}
