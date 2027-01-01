package github.zerorooot.nap511.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.JsonObject
import github.zerorooot.nap511.ui.model.SettingUiState
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

// 数据源扩展声明：定义在文件顶层，专供 AppContainer 或 getInstance 生产构建使用
val Context.settingDataStore: DataStore<Preferences> by preferencesDataStore(name = "Setting")

/**
 * 设置仓储契约接口
 */
interface SettingsRepository {

    /**
     * 获取指定 Key 的 Flow 数据流（轻量读取单个 Key）
     */
    fun <T : Any> getDataFlow(key: String, defaultValue: T): Flow<T>

    /**
     * 挂起函数获取指定 Key 的当前值（轻量读取单个 Key）
     */
    suspend fun <T : Any> getDataSuspend(key: String, defaultValue: T): T

    /**
     * 统一暴露设置状态的 StateFlow (支持预热与状态复用)
     * 【冷启动性能优化】：对 DataStore 磁盘流进行单次映射，
     * 避免了原先 31 个独立 Flow 及多层 combine 产生的协同与微任务调度开销，显著加速冷启动首帧就绪速度。
     */
    val settingUiStateFlow: StateFlow<SettingUiState>

    /**
     * 保存单个配置项
     */
    suspend fun <T : Any> saveData(key: String, newValue: T)

    /**
     * 导入并解析 JsonObject 配置信息，存储至 DataStore
     */
    suspend fun importConfig(jsonObject: JsonObject)

    /**
     * 重置除登录凭证外的所有配置
     */
    suspend fun removeSubmittedOfflineLinks(account:String,links:List<String>) {}
    suspend fun resetConfig()
    suspend fun activateAccount(uid:String,cookie:String,avatar:String,cid:String,path:String,password:String,pending:String) {
        error("此设置仓储不支持原子账号切换")
    }
}

/**
 * 基于 Jetpack DataStore 的设置仓储默认生产实现
 */
@Singleton
class DataStoreSettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences> // 核心：构造注入 DataStore 实例
) : SettingsRepository {

    // 独立的作用域，用于后台预热 DataStore
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 获取指定 Key 的 Flow 数据流（轻量读取单个 Key）
     */
    override fun <T : Any> getDataFlow(key: String, defaultValue: T): Flow<T> {
        val prefKey = getValueKey(key, defaultValue)
        return dataStore.data.map { preferences ->
            preferences[prefKey] ?: defaultValue
        }
    }

    /**
     * 挂起函数获取指定 Key 的当前值（轻量读取单个 Key）
     */
    override suspend fun <T : Any> getDataSuspend(key: String, defaultValue: T): T {
        return getDataFlow(key, defaultValue).first()
    }

    private val defaultSettingUiState = SettingUiState()

    /**
     * 统一暴露设置状态的 StateFlow (支持预热与状态复用)
     * 【冷启动性能优化】：对 DataStore 磁盘流进行单次映射，
     * 避免了原先 31 个独立 Flow 及多层 combine 产生的协同与微任务调度开销，显著加速冷启动首帧就绪速度。
     */
    override val settingUiStateFlow: StateFlow<SettingUiState> = dataStore.data
        .map { pref ->
            val default = defaultSettingUiState
            SettingUiState(
                isLoaded = true, // 核心：磁盘 DataStore 产生第一组真实数据后标记为就绪
                uid = pref[stringPreferencesKey(ConfigKeyUtil.UID)] ?: default.uid,
                cookie = pref[stringPreferencesKey(ConfigKeyUtil.COOKIE)] ?: default.cookie,
                password = pref[stringPreferencesKey(ConfigKeyUtil.PASSWORD)] ?: default.password,
                aria2Url = pref[stringPreferencesKey(ConfigKeyUtil.ARIA2_URL)]
                    ?: ConfigKeyUtil.ARIA2_URL_DEFAULT_VALUE,
                aria2Token = pref[stringPreferencesKey(ConfigKeyUtil.ARIA2_TOKEN)]
                    ?: default.aria2Token,
                autoRotateEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.AUTO_ROTATE)]
                    ?: default.autoRotateEnabled,
                hideLoadingView = pref[booleanPreferencesKey(ConfigKeyUtil.HIDE_LOADING_VIEW)]
                    ?: default.hideLoadingView,
                earlyLoading = pref[booleanPreferencesKey(ConfigKeyUtil.EARLY_LOADING)]
                    ?: default.earlyLoading,
                saveRequestCache = pref[booleanPreferencesKey(ConfigKeyUtil.SAVE_REQUEST_CACHE)]
                    ?: default.saveRequestCache,
                imageHdPreview = pref[booleanPreferencesKey(ConfigKeyUtil.IMAGE_HD_PREVIEW)]
                    ?: default.imageHdPreview,
                positionAfterAt = pref[booleanPreferencesKey(ConfigKeyUtil.POSITION_AFTER_AT)]
                    ?: default.positionAfterAt,
                forceLoadCache = pref[booleanPreferencesKey(ConfigKeyUtil.FORCE_LOAD_CACHE)]
                    ?: default.forceLoadCache,
                videoLinkMode = pref[booleanPreferencesKey(ConfigKeyUtil.VIDEO_LINK_MODE)]
                    ?: default.videoLinkMode,
                autoJumpRetry = pref[booleanPreferencesKey(ConfigKeyUtil.AUTO_JUMP_RETRY)]
                    ?: default.autoJumpRetry,
                holdSpeedEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_HOLD_SPEED)] ?: true,
                seekSeconds = (pref[intPreferencesKey(ConfigKeyUtil.Y115_SEEK_SECONDS)] ?: 10).coerceIn(5,60),
                controlHideSeconds = (pref[intPreferencesKey(ConfigKeyUtil.Y115_CONTROL_HIDE)] ?: 3).coerceIn(1,15),
                magnetAutoParse = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_MAGNET_AUTO_PARSE)] ?: default.magnetAutoParse,
                magnetCloudFirst = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_MAGNET_CLOUD_FIRST)] ?: default.magnetCloudFirst,
                magnetAutoConfirm = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_MAGNET_AUTO_CONFIRM)] ?: default.magnetAutoConfirm,
                offlineClassificationEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_CLASSIFICATION_ENABLED)] ?: default.offlineClassificationEnabled,
                magnetLtxBadges = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_LTX_BADGES)] ?: default.magnetLtxBadges,
                magnetLtxLabel = pref[stringPreferencesKey(ConfigKeyUtil.Y115_LTX_LABEL)] ?: default.magnetLtxLabel,
                magnetLtxKeywords = pref[stringPreferencesKey(ConfigKeyUtil.Y115_LTX_KEYWORDS)] ?: default.magnetLtxKeywords,
                magnetLtxMaxMb = (pref[intPreferencesKey(ConfigKeyUtil.Y115_LTX_MAX_MB)] ?: default.magnetLtxMaxMb).coerceAtLeast(0),
                magnetLtxEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_LTX_ENABLED)] ?: default.magnetLtxEnabled,
                offlineRulesJson = pref[stringPreferencesKey(ConfigKeyUtil.Y115_OFFLINE_RULES)] ?: default.offlineRulesJson,
                magnetLtxOnly = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_MAGNET_LTX_ONLY)] ?: default.magnetLtxOnly,
                magnetHistoryPages = github.zerorooot.nap511.y115.MagnetRoutePolicy.historyPageLimit(pref[intPreferencesKey(ConfigKeyUtil.Y115_MAGNET_HISTORY_PAGES)] ?: default.magnetHistoryPages),
                redownloadPreflight = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_REDOWNLOAD_PREFLIGHT)] ?: default.redownloadPreflight,
                redownloadDuplicateCheck = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_REDOWNLOAD_DUPLICATE_CHECK)] ?: default.redownloadDuplicateCheck,
                redownloadHistoryPages = github.zerorooot.nap511.y115.MagnetRoutePolicy.historyPageLimit(pref[intPreferencesKey(ConfigKeyUtil.Y115_REDOWNLOAD_HISTORY_PAGES)] ?: default.redownloadHistoryPages),
                magnetParallel = github.zerorooot.nap511.y115.MagnetParallelPolicy.limit(pref[intPreferencesKey(ConfigKeyUtil.Y115_MAGNET_PARALLEL)] ?: default.magnetParallel),
                 magnetDhtTimeout = github.zerorooot.nap511.y115.DhtMetadataPolicy.timeoutLimit(pref[intPreferencesKey(ConfigKeyUtil.Y115_DHT_TIMEOUT)] ?: default.magnetDhtTimeout),
                 magnetDhtRetries = github.zerorooot.nap511.y115.DhtMetadataPolicy.retryLimit(pref[intPreferencesKey(ConfigKeyUtil.Y115_DHT_RETRIES)] ?: default.magnetDhtRetries),
                magnetRootName = pref[stringPreferencesKey(ConfigKeyUtil.Y115_DIR_ROOT)] ?: default.magnetRootName,
                magnetTempName = pref[stringPreferencesKey(ConfigKeyUtil.Y115_DIR_TEMP)] ?: default.magnetTempName,
                magnetClassifyTemp = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_CLASSIFY_TEMP)] ?: default.magnetClassifyTemp,
                magnetLtxArchive = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_LTX_ARCHIVE)] ?: default.magnetLtxArchive,
                magnetLtxMinMb = (pref[intPreferencesKey(ConfigKeyUtil.Y115_LTX_MIN_MB)] ?: default.magnetLtxMinMb).coerceIn(0,1000000),
                magnetLtxDir = pref[stringPreferencesKey(ConfigKeyUtil.Y115_LTX_DIR)] ?: default.magnetLtxDir,
                magnetLtxConflict = github.zerorooot.nap511.y115.LtxConflictPolicy.normalize(pref[stringPreferencesKey(ConfigKeyUtil.Y115_LTX_CONFLICT)] ?: default.magnetLtxConflict),
                magnetPlayedName = pref[stringPreferencesKey(ConfigKeyUtil.Y115_DIR_PLAYED)] ?: default.magnetPlayedName,
                magnetSavedName = pref[stringPreferencesKey(ConfigKeyUtil.Y115_DIR_SAVED)] ?: default.magnetSavedName,
                magnetSeedsName = pref[stringPreferencesKey(ConfigKeyUtil.Y115_DIR_SEEDS)] ?: default.magnetSeedsName,
                magnetManualSaveCid = pref[stringPreferencesKey(ConfigKeyUtil.Y115_MANUAL_SAVE_CID)] ?: "",
                magnetAutoEmptyCleanup = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_AUTO_EMPTY_CLEANUP)] ?: default.magnetAutoEmptyCleanup,
                magnetAutoArchivePlayed = pref[booleanPreferencesKey(ConfigKeyUtil.Y115_AUTO_ARCHIVE_PLAYED)] ?: default.magnetAutoArchivePlayed,
                dynamicColorEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.DYNAMIC_COLOR)]
                    ?: default.dynamicColorEnabled,
                themeMode = pref[stringPreferencesKey(ConfigKeyUtil.THEME_MODE)]
                    ?: default.themeMode,
                logEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.LOG)] ?: default.logEnabled,
                currentOfflineTask = pref[stringPreferencesKey(ConfigKeyUtil.CURRENT_OFFLINE_TASK)]
                    ?: default.currentOfflineTask,
                requestLimitCount = pref[stringPreferencesKey(ConfigKeyUtil.REQUEST_LIMIT_COUNT)]
                    ?: default.requestLimitCount,
                offlineDirectoryJson = pref[stringPreferencesKey(github.zerorooot.nap511.y115.offlineDirectoryKey(pref[stringPreferencesKey(ConfigKeyUtil.UID)].orEmpty()))].orEmpty(),
                aria2DownloadDir = pref[stringPreferencesKey(ConfigKeyUtil.ARIA2_DOWNLOAD_DIR)].orEmpty(),
                defaultOfflineCid = pref[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_CID)]
                    ?: default.defaultOfflineCid,
                defaultOfflinePath = pref[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_PATH)]
                    ?: default.defaultOfflinePath,
                fabPosition = pref[stringPreferencesKey(ConfigKeyUtil.FLOATING_ACTION_BUTTON_POSITION)]
                    ?: default.fabPosition,
                moveFailFile = pref[stringPreferencesKey(ConfigKeyUtil.MOVE_FAIL_FILE)]
                    ?: default.moveFailFile,
                defaultOfflineTime = pref[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_TIME)]
                    ?: default.defaultOfflineTime,
                txtSize = pref[stringPreferencesKey(ConfigKeyUtil.MAX_TXT_SIZE)] ?: default.txtSize,
                expandedScreenEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.EXPANDED_SCREEN)]
                    ?: default.expandedScreenEnabled,
                gridScreenEnabled = pref[booleanPreferencesKey(ConfigKeyUtil.GRID_SCREEN)]
                    ?: default.gridScreenEnabled,
                gridCellMinSize = pref[stringPreferencesKey(ConfigKeyUtil.GRID_CELL_MIN_SIZE)]
                    ?: default.gridCellMinSize,
                autoImagePreviewCount = pref[stringPreferencesKey(ConfigKeyUtil.AUTO_IMAGE_PREVIEW_COUNT)]
                    ?: default.autoImagePreviewCount,
                hideBatteryBanner = pref[booleanPreferencesKey(ConfigKeyUtil.HIDE_BATTERY_BANNER)]
                    ?: default.hideBatteryBanner,
                automaticSubtitle = pref[booleanPreferencesKey(ConfigKeyUtil.AUTOMATIC_SUBTITLE)]
                    ?: default.automaticSubtitle,
                // 循环模式同为 String 存储，沿用 themeMode 的映射写法；缺 key 时回落「不循环」
                videoRepeatMode = pref[stringPreferencesKey(ConfigKeyUtil.VIDEO_REPEAT_MODE)]
                    ?: default.videoRepeatMode,
                // 新开关随 DataStore 磁盘流映射，导入/局域网同步/重置均复用既有链路
                shuffleRandomQueue = pref[booleanPreferencesKey(ConfigKeyUtil.SHUFFLE_RANDOM_QUEUE)]
                    ?: default.shuffleRandomQueue,
                keepFoldersOnTop = pref[booleanPreferencesKey(ConfigKeyUtil.KEEP_FOLDERS_ON_TOP)]
                    ?: default.keepFoldersOnTop,
                skipPinnedOrStarredDelete = pref[booleanPreferencesKey(ConfigKeyUtil.SKIP_PINNED_OR_STARRED_DELETE)]
                    ?: default.skipPinnedOrStarredDelete
            )
        }.stateIn(
            scope = repositoryScope,
            started = SharingStarted.Eagerly,
            initialValue = SettingUiState(isLoaded = false)
        )

    /**
     * 保存单个配置项
     */
    override suspend fun <T : Any> saveData(key: String, newValue: T) {
        val prefKey = getValueKey(key, newValue)
        dataStore.edit { preferences ->
            preferences[prefKey] = newValue
        }
    }

    /**
     * 导入并解析 JsonObject 配置信息，存储至 DataStore
     */
    override suspend fun activateAccount(uid:String,cookie:String,avatar:String,cid:String,path:String,password:String,pending:String) {
        require(uid.isNotBlank() && cookie.isNotBlank())
        dataStore.edit { p ->
            p[stringPreferencesKey(ConfigKeyUtil.UID)]=uid
            p[stringPreferencesKey(ConfigKeyUtil.COOKIE)]=cookie
            p[stringPreferencesKey(ConfigKeyUtil.AVATAR_BEAN)]=avatar
            p[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_CID)]=cid
            p[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_PATH)]=path
            p[stringPreferencesKey(ConfigKeyUtil.PASSWORD)]=password
            p[stringPreferencesKey(ConfigKeyUtil.CURRENT_OFFLINE_TASK)]=pending
        }
    }

    override suspend fun importConfig(jsonObject: JsonObject) {
        val protectedKeys=setOf(ConfigKeyUtil.COOKIE,ConfigKeyUtil.UID,ConfigKeyUtil.AVATAR_BEAN,
            ConfigKeyUtil.DEFAULT_OFFLINE_CID,ConfigKeyUtil.DEFAULT_OFFLINE_PATH,ConfigKeyUtil.PASSWORD,ConfigKeyUtil.CURRENT_OFFLINE_TASK)
        jsonObject.entrySet().forEach { (key, element) ->
            if (key !in protectedKeys && element.isJsonPrimitive) {
                val primitive = element.asJsonPrimitive
                when {
                    primitive.isBoolean -> saveData(key, primitive.asBoolean)
                    primitive.isString -> saveData(key, primitive.asString)
                    primitive.isNumber -> {
                        val num = primitive.asNumber
                        try {
                            if (num.toDouble() == num.toLong().toDouble()) {
                                if (num.toLong() in Int.MIN_VALUE..Int.MAX_VALUE) {
                                    saveData(key, primitive.asInt)
                                } else {
                                    saveData(key, primitive.asLong)
                                }
                            } else {
                                saveData(key, primitive.asDouble)
                            }
                        } catch (_: Throwable) {
                            saveData(key, primitive.asString)
                        }
                    }
                }
            }
        }


    }

    /**
     * 重置除登录凭证外的所有配置
     */
    override suspend fun removeSubmittedOfflineLinks(account:String,links:List<String>) {
        dataStore.edit { p ->
            if(p[stringPreferencesKey(ConfigKeyUtil.UID)]==account) {
                val key=stringPreferencesKey(ConfigKeyUtil.CURRENT_OFFLINE_TASK)
                p[key]=github.zerorooot.nap511.y115.OfflineQueuePolicy.remaining(p[key].orEmpty().lines(),links).joinToString("\n")
            }
        }
    }
    override suspend fun resetConfig() {
        val currentUid = getDataSuspend(ConfigKeyUtil.UID, "")
        val currentCookie = getDataSuspend(ConfigKeyUtil.COOKIE, "")
        val currentAvatar = getDataSuspend(ConfigKeyUtil.AVATAR_BEAN, "")
        val password = getDataSuspend(ConfigKeyUtil.PASSWORD, "")

        dataStore.edit { it.clear() }

        if (currentUid.isNotEmpty()) {
            saveData(ConfigKeyUtil.UID, currentUid)
        }
        if (currentCookie.isNotEmpty()) {
            saveData(ConfigKeyUtil.COOKIE, currentCookie)
        }
        if (currentAvatar.isNotEmpty()) {
            saveData(ConfigKeyUtil.AVATAR_BEAN, currentAvatar)
        }
        if (password.isNotEmpty()) {
            saveData(ConfigKeyUtil.PASSWORD, password)
        }
    }

    // =========================================================================
    //  原本 DataStoreUtil 的私有转译辅助方法，现收归为 Class 的私有方法
    // =========================================================================
    @Suppress("UNCHECKED_CAST")
    private fun <T> getValueKey(key: String, defaultValue: T): Preferences.Key<T> {
        return when (defaultValue) {
            is Int -> intPreferencesKey(key)
            is Long -> longPreferencesKey(key)
            is String -> stringPreferencesKey(key)
            is Boolean -> booleanPreferencesKey(key)
            is Float -> floatPreferencesKey(key)
            is Double -> doublePreferencesKey(key)
            is Set<*> -> stringSetPreferencesKey(key)
            else -> throw IllegalArgumentException("Unsupported DataStore type for key: $key")
        } as Preferences.Key<T>
    }
}
