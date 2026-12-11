package github.zerorooot.nap511.y115
import github.zerorooot.nap511.data.network.client.UserSessionManager
/** Short-lived operation snapshot. Never logged or persisted. */
class SessionGuard private constructor(private val uid:String,private val cookie:String,private val revision:Long) {
    fun valid()=uid.isNotBlank() && cookie.isNotBlank() && UserSessionManager.uid==uid &&
        UserSessionManager.cookie==cookie && UserSessionManager.revision.value==revision && !AccountLoginGate.rejected(uid) && !AccountRuntime.switching.get() && !AccountRuntime.startupError.value
    fun requireValid(){
        if(UserSessionManager.uid==uid&&(UserSessionManager.cookie.isBlank()||AccountLoginGate.rejected(uid)))throw LoginRequiredException()
        check(valid()){"账号或登录凭证已变化，请重新操作"}
    }
    companion object {
        fun capture(account:String=UserSessionManager.uid)=SessionGuard(account,UserSessionManager.cookie,UserSessionManager.revision.value).also{it.requireValid()}
    }
}
