package github.zerorooot.nap511.y115

import android.os.SystemClock
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.OfflineInfo
import github.zerorooot.nap511.data.model.OfflineTaskType
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared account/session-scoped discovery cache. A separate instance is used for fresh post-submit reads. */
class MagnetReadBatch(private val repo:FileRepository,private val account:String){
    private val session=SessionGuard.capture(account)
    private val signLock=Mutex()
    private val historyLocks=Array(16){Mutex()}
    private val folderLocks=Array(16){Mutex()}
    private val folderCache=android.util.LruCache<String,Timed<List<FileBean>>>(32)
    private val historyCache=android.util.LruCache<String,Timed<OfflineInfo>>(100)
    private data class Timed<T>(val value:T,val at:Long)
    private var sign:Timed<String>?=null
    @Volatile private var retryAt=0L
    @Volatile private var reducedUntil=0L
    val throttled get()=reducedUntil>now()
    private fun now()=SystemClock.elapsedRealtime()
    fun observe(error:Throwable){
        if(MagnetParallelPolicy.rateLimited(error)){
            synchronized(this){retryAt=maxOf(retryAt,now()+15000);reducedUntil=maxOf(reducedUntil,now()+60000)}
            UnifiedLog.event("magnet_parallel","rate_limit_reduce_to_one",error=error)
        }
    }
    suspend fun awaitReady(){
        while(retryAt>now())delay((retryAt-now()).coerceAtLeast(1))
        session.requireValid()
    }
    private suspend fun <T> read(call:suspend ()->T):T{
        awaitReady()
        return try{call().also{session.requireValid()}}catch(e:CancellationException){throw e}
        catch(e:Exception){observe(e);throw e}
    }
    private suspend fun historySign():String=signLock.withLock{
        sign?.takeIf{now()-it.at<30000L}?.value?:read{repo.getOfflineSign().sign}.also{
            check(it.isNotBlank()){"无法获取115签名"}
            sign=Timed(it,now())
        }
    }
    suspend fun page(type:OfflineTaskType,page:Int):OfflineInfo{
        val key=type.name+":"+page
        val lock=historyLocks[(key.hashCode() and Int.MAX_VALUE)%historyLocks.size]
        return lock.withLock{
        session.requireValid()
        val ttl=if(type==OfflineTaskType.DownloadingList)10000L else 30000L
        historyCache.get(key)?.takeIf{now()-it.at<ttl}?.let{
            UnifiedLog.event("magnet_parallel","history_page_hit")
            return@withLock it.value
        }
        val token=historySign()
        val response=read{repo.getOfflineTaskList(account,token,page,type)}
        if(response.state){
            historyCache.put(key,Timed(response,now()))
        }else signLock.withLock{if(sign?.value==token)sign=null}
        UnifiedLog.event("magnet_parallel","history_page_fetch",code=page)
        response
        }
    }
    suspend fun folder(cid:String,load:suspend ()->List<FileBean>):List<FileBean>{
        val lock=folderLocks[(cid.hashCode() and Int.MAX_VALUE)%folderLocks.size]
        return lock.withLock{
            session.requireValid()
            folderCache.get(cid)?.takeIf{now()-it.at<20000L}?.let{
                UnifiedLog.event("magnet_parallel","folder_hit")
                return@withLock it.value
            }
            val start=now()
            read(load).also{folderCache.put(cid,Timed(it,now()));UnifiedLog.event("magnet_parallel","folder_fetch",code=it.size,elapsed=now()-start)}
        }
    }
    companion object{
        private val lock=Any()
        private var active:Triple<String,Long,MagnetReadBatch>?=null
        fun shared(repo:FileRepository,account:String):MagnetReadBatch=synchronized(lock){
            val revision=github.zerorooot.nap511.data.network.client.UserSessionManager.revision.value
            active?.takeIf{it.first==account&&it.second==revision&&it.third.repo===repo&&it.third.session.valid()}?.third
                ?:MagnetReadBatch(repo,account).also{active=Triple(account,revision,it)}
        }
        fun invalidate(account:String){synchronized(lock){if(active?.first==account)active=null}}
    }
}
