package github.zerorooot.nap511.y115

import android.content.Context
import androidx.work.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.model.OfflineTaskType
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.AuthRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import androidx.hilt.work.HiltWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.concurrent.futures.await
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Private durable queue. A task is keyed by account + normalized info hash, not by Activity. */
class MagnetParseQueue(context:Context){
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("y115_magnet_parse_queue",Context.MODE_PRIVATE)
    private val gson=Gson()
    private val database=MagnetQueueDatabase.get(app)
    private fun read(account:String)=database.read(account)
    private fun publish(account:String){
        changes.value=changes.value+1
        if(UserSessionManager.uid==account)runCatching{MagnetFloatService.onAnyQueueChanged(app,account)}
    }
    private fun updateRows(account:String,items:List<MagnetQueueItem>){
        if(items.isEmpty())return
        database.update(account,items);publish(account)
    }
    fun find(account:String,id:String?):MagnetQueueItem?=synchronized(lock){
        if(id==null)null else database.read(account,"id=?",listOf(id),1).firstOrNull()
    }
    fun findHash(account:String,hash:String):MagnetQueueItem?=synchronized(lock){database.read(account,"hash=?",listOf(hash),1).firstOrNull()}
    fun count(account:String):Int=synchronized(lock){database.count(account)}
    fun queuedCount(account:String):Int=synchronized(lock){database.count(account,"state='QUEUED'")}
    fun activeCount(account:String):Int=synchronized(lock){database.count(account,"active=1")}
    fun hasPending(account:String):Boolean=synchronized(lock){database.count(account,"state IN ('QUEUED','RUNNING')")>0}
    fun hasScheduledRetry(account:String):Boolean=synchronized(lock){database.count(account,"state='LTX_UNVERIFIED' AND retry_at>0")>0}
    fun waitingMetadata(account:String,now:Long=System.currentTimeMillis()):List<MagnetQueueItem> = synchronized(lock){
        database.read(account,"state='WAITING_LOGIN' AND (metadata_attempt_at=0 OR (retry_at>0 AND retry_at<=?))",listOf(now.toString()),limit=3)
    }
    fun hasDueRetry(account:String,now:Long=System.currentTimeMillis()):Boolean=synchronized(lock){database.count(account,"state='LTX_UNVERIFIED' AND retry_at>0 AND retry_at<=?",listOf(now.toString()))>0}
    fun promoteDueRetries(account:String,now:Long=System.currentTimeMillis())=synchronized(lock){
        updateRows(account,database.read(account,"state='LTX_UNVERIFIED' AND retry_at>0 AND retry_at<=?",listOf(now.toString())).map{
            it.copy(state=MagnetQueueState.QUEUED,stage=null,detail="等待自动重新验证",nextRetryAt=0,retryCount=it.retryCount+1)
        })
    }
    fun hasWaitingLogin(account:String):Boolean=synchronized(lock){database.count(account,"state='WAITING_LOGIN'")>0}
    fun pauseForLogin(account:String)=synchronized(lock){
        updateRows(account,database.read(account,"state IN ('QUEUED','RUNNING')").map{
            it.copy(state=MagnetQueueState.WAITING_LOGIN,detail="等待登录115 · 登录后自动继续",resumeAfterLogin=true)
        })
    }
    fun resumeLogin(account:String)=synchronized(lock){
        updateRows(account,database.read(account,"state='WAITING_LOGIN'").map{
            it.copy(state=if(it.resumeAfterLogin)MagnetQueueState.QUEUED else MagnetQueueState.LTX_UNVERIFIED,
                detail=if(it.resumeAfterLogin)"登录已恢复 · 等待解析" else "登录已恢复 · 点击重新验证 LTX",
                resumeAfterLogin=false,stage=null,nextRetryAt=0)
        })
    }
    fun recoverLegacyUnverified(account:String)=synchronized(lock){
        updateRows(account,database.read(account,"state='SKIPPED'").filter{
            it.detail.contains("无法确认 LTX 元数据")
        }.map{it.copy(state=MagnetQueueState.LTX_UNVERIFIED,detail=LtxDecision.UNKNOWN.message)})
    }
    fun hasRefresh(account:String):Boolean=synchronized(lock){database.count(account,"refresh=1")>0}
    fun activeItems(account:String):List<MagnetQueueItem> = synchronized(lock){database.read(account,"active=1")}
    fun refreshItems(account:String):List<MagnetQueueItem> = synchronized(lock){database.read(account,"refresh=1")}
    fun counts(account:String):Map<MagnetQueueFilter,Int> = synchronized(lock){database.counts(account)}
    fun page(account:String,filter:MagnetQueueFilter,limit:Int,offset:Int=0,newest:Boolean=false):List<MagnetQueueItem> = synchronized(lock){
        if(filter==MagnetQueueFilter.ALL)database.read(account,limit=limit,offset=offset,newest=newest)
        else database.read(account,"category=?",listOf(filter.name),limit,offset,newest)
    }
    private fun nameCache(account:String):LinkedHashMap<String,MagnetTitle> = try{
        gson.fromJson<LinkedHashMap<String,MagnetTitle>>(prefs.getString("names_"+account,"{}"),object:TypeToken<LinkedHashMap<String,MagnetTitle>>(){}.type)?:linkedMapOf()
    }catch(_:Exception){linkedMapOf()}
    private fun cacheName(account:String,item:MagnetQueueItem){
        val evidence=item.titleEvidence
        if(evidence.rank<=0)return
        val cache=nameCache(account)
        val old=cache[item.hash]
        if(old!=null&&old.rank>evidence.rank)return
        if(old==evidence)return
        cache.remove(item.hash);cache[item.hash]=evidence
        while(cache.size>500)cache.remove(cache.keys.first())
        prefs.edit().putString("names_"+account,gson.toJson(cache)).apply()
    }
    fun items(account:String):List<MagnetQueueItem> = synchronized(lock){read(account)}
    fun cachedTitle(account:String,hash:String):MagnetTitle?=synchronized(lock){nameCache(account)[hash]}
    fun enqueue(account:String,links:List<String>,dest:String,auto:Boolean,explicitDestination:Boolean=false,selectionOnly:Boolean=false):Int=synchronized(lock){
        require(account.isNotBlank())
        val items=mutableListOf<MagnetQueueItem>()
        val known=database.hashes(account).toMutableSet()
        val urlKeys=database.urls(account).map{it.key}.toSet()
        val titles=nameCache(account)
        val index=MagnetIndex.get(app)
        val freshHashes=PreviewStore(app).activeRecords(account).filter{it.freshDownload&&it.submitted&&!it.completedProof}.map{it.hash}.toSet()
        var count=0
        for(link in links){
            val hash=MagnetIdentity.hash(link)
            if(hash.isBlank()||hash in known||"magnet:"+hash in urlKeys||"bt:"+hash in urlKeys)continue
            known.add(hash)
            val title=MagnetTitlePolicy.choose(hash,titles[hash],link=MagnetIdentity.displayName(link))
            val item=MagnetQueueItem(UUID.randomUUID().toString(),link,hash,title.name,dest,
                if(auto)MagnetQueueState.QUEUED else MagnetQueueState.MANUAL,titleRank=title.rank,explicitDestination=explicitDestination,selectionOnly=selectionOnly,createdAt=System.currentTimeMillis())
            val resolved=if(hash !in freshHashes&&index.hasPreferredCompletedHistory(account,hash))
                item.asLocalExisting(index.localCompletedName(account,hash))
                else if(auto&&UserSessionManager.cookie.isBlank())
                    item.copy(state=MagnetQueueState.WAITING_LOGIN,detail="等待登录115 · 登录后自动继续",resumeAfterLogin=true)
                else item
            items.add(resolved)
            val evidence=resolved.titleEvidence
            if(evidence.rank>0&&(titles[hash]?.rank?:0)<=evidence.rank){titles.remove(hash);titles[hash]=evidence}
            count++
        }
        if(count>0){
            database.insert(account,items)
            while(titles.size>500)titles.remove(titles.keys.first())
            prefs.edit().putString("names_"+account,gson.toJson(titles)).apply()
            publish(account)
        }
        count
    }
    /** Reclassify previously blocked historical hits without touching active downloads or failures. */
    fun reconcileLocalHistory(account:String)=synchronized(lock){
        if(account.isBlank()||UserSessionManager.uid!=account)return@synchronized
        val index=MagnetIndex.get(app)
        if(!index.preferLocalHistory(account))return@synchronized
        val items=database.read(account,"state='ACTION'")
        val freshHashes=PreviewStore(app).activeRecords(account).filter{it.freshDownload&&it.submitted&&!it.completedProof}.map{it.hash}.toSet()
        val updated=items.map{item->
            if(item.hash !in freshHashes&&item.state==MagnetQueueState.ACTION&&
                MagnetQueuePresentation.reason(item)==MagnetActionReason.HISTORY_LOCATION&&
                runCatching{index.hasPreferredCompletedHistory(account,item.hash)}.getOrElse{error->
                    UnifiedLog.event("magnet_queue","history_lookup_failed",error=error)
                    false
                }){
                item.asLocalExisting(index.localCompletedName(account,item.hash)).also{cacheName(account,it)}
            }else item
        }
        updateRows(account,updated.zip(items).filter{it.first!=it.second}.map{it.first})
    }
    fun update(account:String,item:MagnetQueueItem,expected:MagnetQueueItem?=null)=synchronized(lock){
        val current=find(account,item.id)
        if(current!=null&&(expected==null||expected==current)){
            val best=MagnetTitlePolicy.choose(item.hash,current.titleEvidence,cloud=item.title.takeIf{item.titleEvidence.rank==MagnetTitlePolicy.CLOUD},
                seed=item.title.takeIf{item.titleEvidence.rank==MagnetTitlePolicy.SEED},link=item.title.takeIf{item.titleEvidence.rank==MagnetTitlePolicy.LINK},
                files=if(item.titleEvidence.rank==MagnetTitlePolicy.FILE)listOf(MagnetTitleFile(item.title,0,true))else emptyList())
            val stage=when(item.state){
                MagnetQueueState.RUNNING->item.stage?.takeIf{it in setOf(MagnetTaskStage.DISCOVERY,MagnetTaskStage.METADATA,MagnetTaskStage.HISTORY,MagnetTaskStage.READY_TO_SUBMIT,MagnetTaskStage.SUBMITTING)}
                MagnetQueueState.CLOUD,MagnetQueueState.MANAGED->item.stage?.takeIf{it in setOf(MagnetTaskStage.CLOUD_PENDING,MagnetTaskStage.CLOUD_READY,MagnetTaskStage.CLOUD_FAILED)}
                else->null
            }
            val merged=item.copy(title=best.name,titleRank=best.rank,stage=stage)
            if(current!=merged){cacheName(account,merged);updateRows(account,listOf(merged))}
        }
    }
    fun start(account:String,id:String)=synchronized(lock){
        val item=find(account,id)
        if(item!=null&&!item.pending)updateRows(account,listOf(item.copy(state=MagnetQueueState.QUEUED,detail="",recordCid=null,cloudTasks=null,seed=null,cloudChecked=false,localConflict=false,lastRefresh=0,refreshChecks=0,progressPercent=null,actionReason=null,completionKnown=false,stage=null,retryReason=null,retryCount=0,nextRetryAt=0,lastAttemptAt=0,metadataAttemptAt=0)))
    }
    fun remove(account:String,id:String)=synchronized(lock){
        if(database.delete(account,"id=? AND state!='RUNNING'",listOf(id))>0)publish(account)
    }
    fun dismissViewed(account:String,id:String,hash:String):Boolean=synchronized(lock){
        if(account.isBlank()||UserSessionManager.uid!=account)return@synchronized false
        val current=find(account,id)?:return@synchronized true
        if(current.hash!=hash||current.pending)return@synchronized false
        if(database.delete(account,"id=? AND hash=?",listOf(id,hash))>0)publish(account)
        true
    }
    fun resetRefresh(account:String)=synchronized(lock){
        val candidates=database.read(account,"state IN ('MANAGED','INDEXED','CLOUD')")
        updateRows(account,candidates.filter{it.waitingCloud||it.titleEvidence.rank<MagnetTitlePolicy.CLOUD}
            .filter{it.lastRefresh!=0L||it.refreshChecks!=0}.map{it.copy(lastRefresh=0,refreshChecks=0)})
    }
    internal suspend fun cleanupSnapshot(account:String,filter:MagnetQueueFilter)=withContext(kotlinx.coroutines.Dispatchers.IO){
        synchronized(lock){database.cleanupSnapshot(account,filter)}
    }
    internal suspend fun clearSnapshot(plan:QueueCleanup)=withContext(kotlinx.coroutines.Dispatchers.IO){
        synchronized(lock){
            if(plan.account.isBlank()||UserSessionManager.uid!=plan.account)return@synchronized 0
            val removed=database.clearSnapshot(plan)
            if(removed>0)publish(plan.account)
            removed
        }
    }
    fun recoverInterrupted(account:String)=synchronized(lock){
        updateRows(account,database.read(account,"state='RUNNING'").map{it.copy(state=MagnetQueueState.QUEUED,stage=null,detail="等待恢复查询")})
    }
    fun claimBatch(account:String,count:Int):List<MagnetQueueItem> =synchronized(lock){
        val active=database.read(account,"state='QUEUED'",limit=MagnetParallelPolicy.limit(count))
            .map{it.copy(state=MagnetQueueState.RUNNING,stage=MagnetTaskStage.DISCOVERY,detail="查询已有资源",lastAttemptAt=System.currentTimeMillis(),nextRetryAt=0)}
        updateRows(account,active)
        active
    }
    companion object{
        private val lock=MagnetQueueDatabase.taskLock
        val changes=MutableStateFlow(0L)
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        /** Fast bounded follow-up; the periodic worker handles longer cloud synchronization delays. */
        suspend fun refreshSoon(context:Context,account:String){
            if(MaintenanceReads.minimal(account))return
            val request=OneTimeWorkRequestBuilder<MagnetParseWorker>()
                .setInputData(workDataOf("account" to account,"refresh_only" to true,"quick_refresh" to true))
                .setInitialDelay(15,TimeUnit.SECONDS).setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork("y115-magnet-quick-"+account,ExistingWorkPolicy.KEEP,request).result.await()
        }
        /** A foreground overlay can request a bounded read-only progress refresh, never a new download. */
        suspend fun refreshVisible(context:Context,account:String){
            val request=OneTimeWorkRequestBuilder<MagnetParseWorker>()
                .setInputData(workDataOf("account" to account,"refresh_only" to true,"visible_refresh" to true))
                .setConstraints(constraints()).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork("y115-magnet-visible-"+account,ExistingWorkPolicy.KEEP,request).result.await()
        }
        suspend fun schedule(context:Context,account:String){
            if(account.isBlank())return
            val manager=WorkManager.getInstance(context.applicationContext)
            val request=OneTimeWorkRequestBuilder<MagnetParseWorker>().setInputData(workDataOf("account" to account))
                .setConstraints(constraints()).setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS).build()
            manager.enqueueUniqueWork("y115-magnet-parse-"+account,ExistingWorkPolicy.KEEP,request).result.await()
            // Adding magnets should leave the existing periodic job scheduled.
            manager.enqueueUniquePeriodicWork("y115-magnet-parse-refresh-"+account,ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<MagnetParseWorker>(15,TimeUnit.MINUTES)
                    .setInputData(workDataOf("account" to account,"periodic_sweep" to true)).setConstraints(constraints()).build()).result.await()
        }
    }
}

