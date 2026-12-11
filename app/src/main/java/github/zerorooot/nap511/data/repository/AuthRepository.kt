package github.zerorooot.nap511.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import com.elvishew.xlog.XLog
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import github.zerorooot.nap511.data.model.AvatarBean
import github.zerorooot.nap511.data.model.Base115Response
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.y115.LoginRequiredException
import github.zerorooot.nap511.y115.AccountLoginGate
import github.zerorooot.nap511.data.network.client.NetworkClient
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 账号鉴权与远程 RPC 服务仓储契约
 */
interface AuthRepository {
    /**
     * 校验 115 登录凭证（Cookie）并同步 UserSession 与 Avatar 信息
     */
    suspend fun checkLogin(cookie: String): Result<AvatarBean>
    suspend fun validateCookie(cookie:String):Result<AvatarBean> = Result.failure(UnsupportedOperationException("不支持独立验证"))

    /**
     * 校验 Aria2 连通性并保存配置
     */
    suspend fun checkAndSaveAria2(
        aria2Url: String,
        aria2Token: String
    ): Result<String>
}

/**
 * 默认生产环境鉴权与 RPC 服务仓储实现
 */
@Singleton
class DefaultAuthRepository(
    private val settingsRepository: SettingsRepository,
    private val okHttpClient: OkHttpClient = NetworkClient.sharedOkHttpClient
) : AuthRepository {

    @Inject
    constructor(settingsRepository: SettingsRepository) : this(
        settingsRepository = settingsRepository,
        okHttpClient = NetworkClient.sharedOkHttpClient
    )
    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * 校验 115 登录凭证（Cookie）并同步 UserSession 与 Avatar 信息
     */
    override suspend fun validateCookie(cookie: String): Result<AvatarBean> = withContext(Dispatchers.IO) {
        val timestamp = System.currentTimeMillis() / 1000
        val avatarUrl = "https://my.115.com/?ct=ajax&ac=nav&_$timestamp"
        val ua = ConfigKeyUtil.USER_AGENT

        val request = Request.Builder()
            .url(avatarUrl)
            .addHeader("Cookie", cookie)
            .addHeader("User-Agent", ua)
            .get()
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (response.code == 401) throw LoginRequiredException()
                if (!response.isSuccessful) {
                    error("网络请求失败: HTTP ${response.code}")
                }

                val bodyStr = response.body.string()
                // Do not log raw login responses or account identifiers.

                val type = object : TypeToken<Base115Response<AvatarBean>>() {}.type
                val result = gson.fromJson<Base115Response<AvatarBean>>(bodyStr, type)

                val rawAvatarBean = result?.takeIf{it.state}?.data ?: run {
                    val json = JsonParser.parseString(bodyStr).takeIf { it.isJsonObject }?.asJsonObject
                    val detail = listOf("message", "msg", "error", "error_msg").mapNotNull { key ->
                        json?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
                    }.joinToString(" ")
                    if (AccountLoginGate.explicitLoginRejection(detail)) throw LoginRequiredException()
                    error("无法确认115登录状态，请重试")
                }

                val expireString = Instant.ofEpochSecond(rawAvatarBean.expire)
                    .atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                val avatarBean = rawAvatarBean.copy(expireString = expireString)

                check(avatarBean.userId.isNotBlank()) { "账号验证失败" }
                avatarBean
            }
        }
    }

    override suspend fun checkLogin(cookie:String):Result<AvatarBean> = withContext(Dispatchers.IO) {
        validateCookie(cookie).mapCatching { avatar ->
            val current=settingsRepository.getDataSuspend(ConfigKeyUtil.UID,"")
            check(current.isBlank() || current==avatar.userId) { "请使用设置中的多账号管理切换账号" }
            check(!github.zerorooot.nap511.y115.AccountRuntime.switching.get()){"账号切换中"}
            settingsRepository.activateAccount(avatar.userId,cookie,gson.toJson(avatar),
                settingsRepository.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_CID,""),
                settingsRepository.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_PATH,""),
                settingsRepository.getDataSuspend(ConfigKeyUtil.PASSWORD,""),
                settingsRepository.getDataSuspend(ConfigKeyUtil.CURRENT_OFFLINE_TASK,""))
            UserSessionManager.updateSession(cookie,avatar.userId)
            avatar
        }
    }

    /**
     * 校验 Aria2 连通性并保存配置
     */
    override suspend fun checkAndSaveAria2(
        aria2Url: String,
        aria2Token: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val requestJson = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", "nap511")
            addProperty("method", "aria2.getVersion")
            add("params", JsonArray().apply {
                if (aria2Token.isNotEmpty()) add("token:$aria2Token")
            })
        }

        val request = Request.Builder()
            .url(aria2Url)
            .post(requestJson.toString().toRequestBody(jsonMediaType))
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("aria2配置失败, HTTP ${response.code}")
                }

                val bodyStr = response.body.string()
                val bodyJson = JsonParser.parseString(bodyStr).asJsonObject

                if (bodyJson.has("error")) {
                    val errorMsg = bodyJson.getAsJsonObject("error")?.get("message")?.asString
                    error("aria2配置失败, ${errorMsg ?: "未知错误"}")
                } else {
                    settingsRepository.saveData(ConfigKeyUtil.ARIA2_URL, aria2Url)
                    settingsRepository.saveData(ConfigKeyUtil.ARIA2_TOKEN, aria2Token)
                    XLog.d("DefaultAuthRepository: aria2 configured successfully for $aria2Url")
                    "aria2配置成功，请重新下载文件"
                }
            }
        }
    }
}
