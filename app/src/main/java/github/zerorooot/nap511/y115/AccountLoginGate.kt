package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.AuthRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException

class LoginRequiredException : IOException("115账号未登录或登录已失效，请重新登录")

/** Shared, read-only login check. Never store credentials or mistake network errors for logout. */
object AccountLoginGate {
    private data class Evidence(val account:String,val revision:Long,val checkedAt:Long,val rejected:Boolean)
    private val mutex=Mutex()
    @Volatile private var evidence:Evidence?=null

    fun explicitLoginRejection(message:String):Boolean {
        val text=message.trim().lowercase()
        return listOf("请先登录","请登录","重新登录","未登录","没有登录","登录失效","登录已失效",
            "登录过期","登录已过期","登录超时","cookie expired","not logged in","login required",
            "please log in","please login","session expired").any{text.contains(it)}
    }

    fun isRejection(error:Throwable):Boolean = generateSequence(error){it.cause}.take(8).any{
        it is LoginRequiredException || it is HttpException && it.code()==401
    }

    fun rejected(account:String):Boolean = evidence?.let{
        it.account==account&&it.revision==UserSessionManager.revision.value&&it.rejected
    }==true

    fun noteRejected(account:String,revision:Long){
        if(UserSessionManager.uid==account&&UserSessionManager.revision.value==revision){
            evidence=Evidence(account,revision,android.os.SystemClock.elapsedRealtime(),true)
            UnifiedLog.event("account","login_required")
        }
    }

    suspend fun verify(auth:AuthRepository,account:String,maxAgeMillis:Long=120_000L)=mutex.withLock{
        val revision=UserSessionManager.revision.value
        val cookie=UserSessionManager.cookie
        check(account.isNotBlank()&&UserSessionManager.uid==account&&!AccountRuntime.switching.get()){"账号已切换"}
        if(cookie.isBlank())throw LoginRequiredException()
        val now=android.os.SystemClock.elapsedRealtime()
        val before=evidence
        if(rejected(account)&&before!=null&&now-before.checkedAt in 0L..120_000L)throw LoginRequiredException()
        if(evidence?.let{it.account==account&&it.revision==revision&&!it.rejected&&now-it.checkedAt in 0L..maxAgeMillis}==true)return@withLock
        val avatar=try{auth.validateCookie(cookie).getOrThrow()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(isRejection(e)){noteRejected(account,revision);throw LoginRequiredException()}
                throw e
            }
        check(UserSessionManager.uid==account&&UserSessionManager.revision.value==revision&&!AccountRuntime.switching.get()){"账号或登录凭证已变化"}
        if(avatar.userId!=account){noteRejected(account,revision);throw LoginRequiredException()}
        if(evidence!==before&&rejected(account))throw LoginRequiredException()
        evidence=Evidence(account,revision,android.os.SystemClock.elapsedRealtime(),false)
    }
}
