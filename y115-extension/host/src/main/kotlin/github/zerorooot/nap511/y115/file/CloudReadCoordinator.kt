package github.zerorooot.nap511.y115

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import retrofit2.HttpException

/** Read-only offline API concurrency and server cooldown, shared by UI, history and queue.
 * No response caching here: even a fresh pre-submit check goes to the server. */
internal class CloudReadDeferred:java.io.IOException("115离线查询暂时限流，稍后恢复")
internal object CloudReadCoordinator {
    private val slots=Semaphore(1)
    private val starts=Mutex()
    private val lock=Any()
    private var lastStart=0L
    private var blockedUntil=0L
    private fun now()=SystemClock.elapsedRealtime()
    private fun checkReady(){
        DirectoryRequestGuard.checkReady()
        if(synchronized(lock){blockedUntil>now()})throw CloudReadDeferred()
    }
    private fun observe(error:Throwable){
        val http=generateSequence(error){it.cause}.take(8).filterIsInstance<HttpException>().firstOrNull()?:return
        DirectoryRequestGuard.observe(error)
        val duration=DirectoryRequestGuard.cooldownMillis(http.code(),http.response()?.headers()?.get("Retry-After"))
        if(duration<=0)return
        synchronized(lock){blockedUntil=maxOf(blockedUntil,now()+duration)}
        UnifiedLog.event("offline_api","cooldown",code=http.code(),elapsed=duration)
    }
    suspend fun <T> read(account:String,call:suspend ()->T):T {
        val session=SessionGuard.capture(account)
        checkReady()
        return slots.withPermit{
            starts.withLock{
                checkReady()
                session.requireValid()
                val remaining=200L-(now()-lastStart)
                if(remaining>0)delay(remaining)
                checkReady()
                session.requireValid()
                lastStart=now()
            }
            try{MaintenanceReads.read{call().also{session.requireValid()}}}
            catch(e:CancellationException){throw e}
            catch(e:Exception){observe(e);throw e}
        }
    }
}
