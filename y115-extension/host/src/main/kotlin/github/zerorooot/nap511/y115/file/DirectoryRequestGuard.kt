package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.FilesBean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class DirectoryScanStopped(message:String):IOException(message)
internal class DirectoryBudget(val limit:Int,val parallelReads:Boolean=false):AbstractCoroutineContextElement(Key){
    companion object Key:CoroutineContext.Key<DirectoryBudget>
    private val used=AtomicInteger()
    fun remaining():Int=(limit-used.get()).coerceAtLeast(0)
    fun take(){
        if(used.incrementAndGet()>limit)throw DirectoryScanStopped("本次目录请求预算已用完，可继续核实")
    }
}
internal object DirectoryRequestGuard {
    private val lock=Any()
    private val background=Mutex()
    private val backgroundStart=Mutex()
    private val backgroundSlots=Semaphore(MagnetParallelPolicy.MAX)
    private val inFlight=mutableMapOf<List<Any?>,CompletableDeferred<FilesBean>>()
    private val foreground=AtomicInteger()
    @Volatile private var until=0L
    @Volatile private var prefs:android.content.SharedPreferences?=null
    fun initialize(context:Context){
        MaintenanceReads.initialize(context)
        prefs=context.applicationContext.getSharedPreferences("directory_request_guard",0)
        until=prefs?.getLong("until",0L)?.coerceAtMost(System.currentTimeMillis()+24*60*60*1000L)?:0L
    }
    fun blocked(now:Long=System.currentTimeMillis())=now<until
    fun checkReady(){if(blocked())throw DirectoryScanStopped("115目录接口暂时拒绝请求，请稍后重试")}
    fun cooldownMillis(code:Int,retryAfter:String?=null):Long {
        val minimum=when(code){405->300_000L;429,503->60_000L;else->0L}
        if(minimum==0L)return 0
        val seconds=retryAfter?.toLongOrNull()?.coerceIn(0L,86400L)?.times(1000) ?: 0L
        return maxOf(minimum,seconds)
    }
    fun stop(error:Throwable):Boolean=generateSequence(error){it.cause}.take(8).any{
        it is DirectoryScanStopped || it is HttpException && cooldownMillis(it.code())>0
    }
    fun observe(e:Throwable){
        val http=generateSequence(e){it.cause}.take(8).filterIsInstance<HttpException>().firstOrNull()?:return
        val duration=cooldownMillis(http.code(),http.response()?.headers()?.get("Retry-After"))
        if(duration<=0)return
        synchronized(lock){
            until=maxOf(until,System.currentTimeMillis()+duration)
            prefs?.edit()?.putLong("until",until)?.apply()
        }
        UnifiedLog.event("directory_guard","cooldown",code=http.code(),elapsed=duration)
    }
    /** Count auxiliary archive searches and metadata against the same paced budget. */
    suspend fun <T> auxiliary(load:suspend ()->T):T{
        checkReady()
        val budget=currentCoroutineContext()[DirectoryBudget]
        try{
            if(budget==null)return load()
            return background.withLock{
                backgroundSlots.withPermit{
                    backgroundStart.withLock{
                        while(foreground.get()>0){checkReady();delay(200)}
                        checkReady();budget.take();delay(250);checkReady()
                    }
                    load()
                }
            }
        }catch(e:Throwable){observe(e);throw e}
    }
    suspend fun read(key:List<Any?>,load:suspend ()->FilesBean):FilesBean{
        checkReady()
        val budget=currentCoroutineContext()[DirectoryBudget]
        // Coalesce only identical simultaneous reads in the same account and work scope.
        val scoped=key+listOf(MagnetIndex.epoch(),budget)
        var owner=false
        val deferred=synchronized(lock){inFlight[scoped]?:CompletableDeferred<FilesBean>().also{inFlight[scoped]=it;owner=true}}
        if(!owner)return deferred.await()
        try{
            val result=if(budget==null){
                foreground.incrementAndGet()
                try{checkReady();MaintenanceReads.read(load)}finally{foreground.decrementAndGet()}
            }else{
                suspend fun pacedLoad():FilesBean=backgroundSlots.withPermit{
                    // Pace starts globally, not the entire network round trip.
                    backgroundStart.withLock{
                        while(foreground.get()>0){checkReady();delay(200)}
                        checkReady()
                        budget.take()
                        delay(250)
                        checkReady()
                    }
                    MaintenanceReads.read(load)
                }
                // Only explicitly opted-in magnet parsing can overlap background directory reads.
                if(budget.parallelReads)pacedLoad() else background.withLock{pacedLoad()}
            }
            deferred.complete(result)
            return result
        }catch(e:Throwable){
            observe(e)
            deferred.completeExceptionally(e)
            throw e
        }finally{synchronized(lock){inFlight.remove(scoped)}}
    }
}
