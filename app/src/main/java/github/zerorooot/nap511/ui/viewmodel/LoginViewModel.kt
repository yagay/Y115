package github.zerorooot.nap511.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.elvishew.xlog.XLog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import github.zerorooot.nap511.data.repository.AuthRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.screen.auth.LoginCredential
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.platform.ToastProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val authRepository: AuthRepository,
    private val toastProvider: ToastProvider,
) : ViewModel() {

    fun performLogin(credential: LoginCredential, onLoginSuccess: () -> Unit) =
        performLogin(credential, null, onLoginSuccess)

    fun performLogin(credential: LoginCredential, onResult: ((Boolean) -> Unit)?, onLoginSuccess: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            github.zerorooot.nap511.y115.UnifiedLog.event("login","validation_start")
            val success = try { when (credential) {
                is LoginCredential.Cookie -> {
                    val replace = credential.cookieString.replace(" ", "")
                        .replace("[\r\n]".toRegex(), "")
                    authRepository.checkLogin(replace)
                        .onSuccess { toastProvider.showToast("登录成功～") }
                        .onFailure { github.zerorooot.nap511.y115.UnifiedLog.event("login","validation_error",error=it);toastProvider.showToast(if (onResult != null) "网页登录验证失败，请重试" else "验证失败: ${it.localizedMessage}") }
                        .isSuccess
                }

                is LoginCredential.ConfigFile -> {
                    try {
                        val gson = GsonBuilder().setPrettyPrinting().create()
                        val jsonString = credential.rawJson
                        val jsonObject = gson.fromJson(jsonString, JsonObject::class.java)
                        val cookie = jsonObject.get(ConfigKeyUtil.COOKIE).asString
                        authRepository.checkLogin(cookie)
                            .onSuccess {
                                settingsRepository.importConfig(jsonObject)
                                toastProvider.showToast("登录成功～")
                            }
                            .onFailure { github.zerorooot.nap511.y115.UnifiedLog.event("login","validation_error",error=it);toastProvider.showToast("验证失败: ${it.localizedMessage}") }
                            .isSuccess
                    } catch (e: Exception) {
                        toastProvider.showToast("解析配置失败")
                        XLog.e(
                            "LoginScreen: invalid configuration file"
                        )
                        false
                    }
                }
            }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                github.zerorooot.nap511.y115.UnifiedLog.event("login", "validation_exception", error=error)
                toastProvider.showToast("登录验证失败，请重试")
                false
            }
            github.zerorooot.nap511.y115.UnifiedLog.event("login",if(success)"validation_success" else "validation_failed")
            withContext(Dispatchers.Main) {
                onResult?.invoke(success)
                if (success) onLoginSuccess()
            }
        }
    }
}
