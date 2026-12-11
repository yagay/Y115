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

enum class MagnetQueueState { MANUAL, QUEUED, RUNNING, MANAGED, INDEXED, CLOUD, SEED, LOCAL, ACTION, FAILED, SKIPPED, LOCAL_EXISTING, WAITING_LOGIN, LTX_UNVERIFIED }
data class MagnetQueueItem(
    val id:String,val link:String,val hash:String,val title:String,
    val dest:String,val state:MagnetQueueState,val detail:String="",
    val recordCid:String?=null,val cloudTasks:List<PreviewTaskState>?=null,
    val seed:TorrentFileBean?=null,val cloudChecked:Boolean=false,val localConflict:Boolean=false,
    val titleRank:Int=0,val lastRefresh:Long=0,val refreshChecks:Int=0,val progressPercent:Int?=null,
    val actionReason:MagnetActionReason?=null,val completionKnown:Boolean=false,
    val resumeAfterLogin:Boolean=false,val stage:MagnetTaskStage?=null,
    val retryReason:MagnetRetryReason?=null,val retryCount:Int=0,val nextRetryAt:Long=0,val lastAttemptAt:Long=0
){
    val pending get()=state==MagnetQueueState.QUEUED||state==MagnetQueueState.RUNNING
    val waitingCloud get()=!completionKnown&&(state==MagnetQueueState.MANAGED||state==MagnetQueueState.CLOUD)&&
        (stage==MagnetTaskStage.CLOUD_PENDING||stage==null&&legacyCloudPending())
    // Legacy JSON compatibility only. New transitions store a typed stage.
    private fun legacyCloudPending()=detail=="等待云端文件"||detail.contains("尚无可读取文件")||detail.contains("等待完成")||
            detail.contains("等待文件同步")||detail.contains("下载中")||state==MagnetQueueState.CLOUD&&cloudTasks.orEmpty().any{it.type==OfflineTaskType.DownloadingList}
    val active get()=pending||waitingCloud
    val downloadPercent:Int? get()=if(waitingCloud)progressPercent?.coerceIn(0,100)?:cloudTasks.orEmpty().firstOrNull{it.type==OfflineTaskType.DownloadingList}?.task?.percentDone?.takeIf{it.isFinite()&&it>=0}?.coerceIn(0.0,100.0)?.toInt() else null
    val titleEvidence get()=MagnetTitle(title,if(titleRank>0)titleRank else if(MagnetTitlePolicy.valid(hash,title)!=null)MagnetTitlePolicy.LINK else 0)
    val needsRefresh get()=!completionKnown&&(waitingCloud||state in listOf(MagnetQueueState.MANAGED,MagnetQueueState.INDEXED,MagnetQueueState.CLOUD)&&
        titleEvidence.rank<MagnetTitlePolicy.CLOUD&&refreshChecks<4)
    fun named(cloud:String?=null,seedName:String?=null,storedName:String?=null,files:List<PreviewEntry> = emptyList()):MagnetQueueItem{
        val candidate=MagnetTitlePolicy.choose(hash,titleEvidence,cloud,seedName,
            MagnetIdentity.displayName(link)?:storedName,files.map{MagnetTitleFile(it.file.name,it.file.size.toLongOrNull()?:0L,MagnetFilter.isVideo(it.file.name,it.file.isVideo==1))})
        return copy(title=candidate.name,titleRank=candidate.rank)
    }
    fun asLocalExisting(cloudName:String?=null)=copy(state=MagnetQueueState.LOCAL_EXISTING,
        detail="本地已有 · 已下载历史",recordCid=null,cloudTasks=null,seed=null,cloudChecked=false,
        localConflict=false,actionReason=null,completionKnown=true,progressPercent=null).named(cloud=cloudName)
    fun checked()=copy(lastRefresh=System.currentTimeMillis(),refreshChecks=(refreshChecks+1).coerceAtMost(1000))
}

/** Private durable queue. A task is keyed by account + normalized info hash, not by Activity. */
class MagnetParseQueue(context:Context){
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("y115_magnet_parse_queue",Context.MODE_PRIVATE)
    private val gson=Gson()
    private val database=MagnetQueueDatabase.get(app)
    private fun read(account:String)=database.read(account)
    private fun publish(account:String){
        changes.value=changes.value+1
        if(UserSessionManager.uid==account)runCatching{MagnetFloatService.onQueueChanged(app,account,database.read(account,"active=1"))}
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
                resumeAfterLogin=false)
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
    fun page(account:String,filter:MagnetQueueFilter,limit:Int,offset:Int=0):List<MagnetQueueItem> = synchronized(lock){
        if(filter==MagnetQueueFilter.ALL)database.read(account,limit=limit,offset=offset,newest=true)
        else database.read(account,"category=?",listOf(filter.name),limit,offset,true)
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
    fun enqueue(account:String,links:List<String>,dest:String,auto:Boolean):Int=synchronized(lock){
        require(account.isNotBlank())
        val items=mutableListOf<MagnetQueueItem>()
        val known=database.hashes(account).toMutableSet()
        val titles=nameCache(account)
        val index=MagnetIndex.get(app)
        val freshHashes=PreviewStore(app).activeRecords(account).filter{it.freshDownload&&it.submitted&&!it.completedProof}.map{it.hash}.toSet()
        var count=0
        for(link in links){
            val hash=MagnetIdentity.hash(link)
            if(hash.isBlank()||hash in known)continue
            known.add(hash)
            val title=MagnetTitlePolicy.choose(hash,titles[hash],link=MagnetIdentity.displayName(link))
            val item=MagnetQueueItem(UUID.randomUUID().toString(),link,hash,title.name,dest,
                if(auto)MagnetQueueState.QUEUED else MagnetQueueState.MANUAL,titleRank=title.rank)
            val resolved=if(hash !in freshHashes&&index.hasPreferredCompletedHistory(account,hash))
                item.asLocalExisting(index.localCompletedName(account,hash))
                else if(auto&&(UserSessionManager.cookie.isBlank()||AccountLoginGate.rejected(account)))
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
                index.hasPreferredCompletedHistory(account,item.hash)){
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
        if(item!=null&&!item.pending)updateRows(account,listOf(item.copy(state=MagnetQueueState.QUEUED,detail="",recordCid=null,cloudTasks=null,seed=null,cloudChecked=false,localConflict=false,lastRefresh=0,refreshChecks=0,progressPercent=null,actionReason=null,completionKnown=false,stage=null,retryReason=null,retryCount=0,nextRetryAt=0,lastAttemptAt=0)))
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
    fun clearResolved(account:String)=synchronized(lock){
        if(database.delete(account,"active=0 AND state NOT IN ('MANUAL','ACTION','FAILED','WAITING_LOGIN','LTX_UNVERIFIED')")>0)publish(account)
    }
    fun recoverInterrupted(account:String)=synchronized(lock){
        updateRows(account,database.read(account,"state='RUNNING'").map{it.copy(state=MagnetQueueState.QUEUED,stage=null,detail="等待恢复查询")})
    }
    fun claimBatch(account:String,count:Int):List<MagnetQueueItem> =synchronized(lock){
        val active=database.read(account,"state='QUEUED'",limit=MagnetBatchPolicy.limit(count))
            .map{it.copy(state=MagnetQueueState.RUNNING,stage=MagnetTaskStage.DISCOVERY,detail="查询已有资源",lastAttemptAt=System.currentTimeMillis(),nextRetryAt=0)}
        updateRows(account,active)
        active
    }
    companion object{
        private val lock=Any()
        val changes=MutableStateFlow(0L)
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        /** Fast bounded follow-up; the periodic worker handles longer cloud synchronization delays. */
        suspend fun refreshSoon(context:Context,account:String){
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
            manager.enqueueUniquePeriodicWork("y115-magnet-parse-refresh-"+account,ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<MagnetParseWorker>(15,TimeUnit.MINUTES)
                    .setInputData(workDataOf("account" to account,"periodic_sweep" to true)).setConstraints(constraints()).build()).result.await()
        }
    }
}

/** The worker does not require any Activity to be resumed. Explicit user settings still gate cloud submissions. */
@HiltWorker
class MagnetParseWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository,private val auth:AuthRepository
):CoroutineWorker(context,params){
    private val queue=MagnetParseQueue(applicationContext)
    private val store=PreviewStore(applicationContext)
    override suspend fun doWork():Result=withContext(DirectoryBudget(48,parallelReads=true)){mutex.withLock{
        val account=inputData.getString("account").orEmpty()
        if(account.isBlank())return@withLock Result.success()
        if(!AccountRuntime.awaitReady())return@withLock Result.retry()
        if(UserSessionManager.uid!=account)return@withLock Result.success()
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        if(cfg.uid!=account)return@withLock Result.success()
        queue.recoverLegacyUnverified(account)
        if(cfg.cookie.isBlank()||UserSessionManager.cookie.isBlank()){queue.pauseForLogin(account);return@withLock Result.success()}
        val refreshOnly=inputData.getBoolean("refresh_only",false)
        if(!refreshOnly)queue.promoteDueRetries(account)
        if(refreshOnly&&!queue.hasRefresh(account))return@withLock Result.success()
        if(!refreshOnly&&!queue.hasPending(account)&&!queue.hasWaitingLogin(account)&&!queue.hasRefresh(account))return@withLock Result.success()
        val revision=UserSessionManager.revision.value
        val start=android.os.SystemClock.elapsedRealtime()
        val parsing=!inputData.getBoolean("refresh_only",false)&&(queue.hasPending(account)||queue.hasWaitingLogin(account))
        if(parsing)MagnetParsePriority.enter(account)
        try{
            AccountLoginGate.verify(auth,account)
            val readBatch=MagnetReadBatch.shared(repo,account)
            if(!inputData.getBoolean("refresh_only",false)){
                queue.resumeLogin(account)
                queue.reconcileLocalHistory(account)
                queue.recoverInterrupted(account)
                while(android.os.SystemClock.elapsedRealtime()-start<6*60*1000L){
                    AccountLoginGate.verify(auth,account)
                    DirectoryRequestGuard.checkReady()
                    readBatch.awaitReady()
                    val latest=settings.settingUiStateFlow.first{it.isLoaded}
                    check(latest.uid==account){"账号已切换"}
                    val count=MagnetParallelPolicy.effective(latest.magnetParallel,readBatch.throttled)
                    val bulk=latest.magnetBatch&&MagnetRoutePolicy.directCloud(latest.magnetCloudFirst,latest.magnetAutoConfirm)&&!readBatch.throttled
                    val target=if(bulk)MagnetBatchPolicy.limit(latest.magnetBatchSize) else count
                    if(bulk&&MagnetBatchPolicy.collectNeeded(queue.queuedCount(account),target)){
                        val collectStart=android.os.SystemClock.elapsedRealtime()
                        // A fixed upper bound, not a sliding debounce: a steady stream cannot starve older tasks.
                        withTimeoutOrNull(MagnetBatchPolicy.COLLECT_MS){
                            MagnetParseQueue.changes.first{
                                queue.queuedCount(account)>=target
                            }
                        }
                        UnifiedLog.event("magnet_batch","collect_wait",elapsed=android.os.SystemClock.elapsedRealtime()-collectStart)
                        readBatch.awaitReady()
                    }
                    val batch=queue.claimBatch(account,target)
                    if(batch.isEmpty())break
                    UnifiedLog.event("magnet_parallel","parse_batch",code=batch.size)
                    val parseStart=android.os.SystemClock.elapsedRealtime()
                    suspend fun parseOne(item:MagnetQueueItem):MagnetQueueItem?{
                            val service=PreviewRepository(repo,store,readBatch).apply{layout=latest.cloudLayout()}
                            val itemStart=android.os.SystemClock.elapsedRealtime()
                            UnifiedLog.event("magnet_parallel","parse_item_start")
                            return try{
                                AccountLoginGate.verify(auth,account)
                                readBatch.awaitReady()
                                val result=resolve(account,item,service,deferBatch=bulk)
                                SessionGuard.capture(account).requireValid()
                                queue.update(account,result)
                                result.takeIf{it.state==MagnetQueueState.RUNNING&&it.stage==MagnetTaskStage.READY_TO_SUBMIT}
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){
                                if(AccountLoginGate.isRejection(e)||AccountLoginGate.rejected(account)){
                                     AccountLoginGate.noteRejected(account,revision);throw LoginRequiredException()
                                 }
                                 if(DirectoryRequestGuard.stop(e))throw e
                                readBatch.observe(e)
                                UnifiedLog.event("magnet_queue","parse_failed",error=e)
                                if(MagnetParallelPolicy.rateLimited(e))
                                    queue.update(account,item.copy(state=MagnetQueueState.ACTION,detail="接口限流，请稍后检查",actionReason=MagnetActionReason.HISTORY_QUERY,localConflict=true))
                                else queue.update(account,item.copy(state=MagnetQueueState.FAILED,detail="解析失败，请重试"))
                                null
                            }finally{
                                UnifiedLog.event("magnet_parallel","parse_item_end",elapsed=android.os.SystemClock.elapsedRealtime()-itemStart)
                            }
                    }
                    suspend fun submitReady(readyItems:List<MagnetQueueItem>){
                        if(readyItems.isEmpty())return
                        UnifiedLog.event("magnet_batch","preflight_done",code=readyItems.size,elapsed=android.os.SystemClock.elapsedRealtime()-parseStart)
                        val service=PreviewRepository(repo,store).apply{layout=latest.cloudLayout()}
                        val results=service.submitAutomaticBatch(account,readyItems,latest.magnetHistoryPages){
                            val now=settings.settingUiStateFlow.first{it.isLoaded}
                            check(now.uid==account&&now.magnetBatch&&now.magnetAutoConfirm&&now.magnetCloudFirst&&
                                now.magnetHistoryPages==latest.magnetHistoryPages&&now.cloudLayout()==latest.cloudLayout()&&now.magnetLtxOnly==latest.magnetLtxOnly){"批量下载设置已改变"}
                            check(!now.magnetLtxOnly||readyItems.all{store.index.hasVerifiedLtx(account,it.hash)}){"批量中存在未确认 LTX 的任务，未提交"}
                            AccountLoginGate.verify(auth,account)
                            SessionGuard.capture(account).requireValid()
                        }
                        MagnetReadBatch.invalidate(account)
                        for(item in readyItems){
                            val next=results[item.id]?:item.copy(state=MagnetQueueState.ACTION,detail="批量提交结果待核实",localConflict=true,actionReason=MagnetActionReason.BATCH_UNCONFIRMED)
                            // Submission path never waits for completed-resource directory scans.
                            // Persist the evidence; refresh stage (or explicit open) verifies actual files.
                            queue.update(account,next)
                        }
                    }
                    if(bulk){
                        coroutineScope{
                            val ready=Channel<MagnetQueueItem>(target)
                            val cursor=java.util.concurrent.atomic.AtomicInteger()
                            val producers=launch{
                                try{
                                    coroutineScope{
                                        List(minOf(count,batch.size)){slot->async{
                                            while(android.os.SystemClock.elapsedRealtime()-start<6*60*1000L){
                                                if(readBatch.throttled&&slot!=0)break
                                                val item=batch.getOrNull(cursor.getAndIncrement())?:break
                                                parseOne(item)?.let{ready.send(it)}
                                            }
                                        }}.awaitAll()
                                    }
                                }finally{ready.close()}
                            }
                            for(first in ready){
                                val group=mutableListOf(first)
                                val until=android.os.SystemClock.elapsedRealtime()+MagnetBatchPolicy.COLLECT_MS
                                while(group.size<target){
                                    val remaining=until-android.os.SystemClock.elapsedRealtime()
                                    if(remaining<=0)break
                                    val next=withTimeoutOrNull(remaining){ready.receiveCatching().getOrNull()}?:break
                                    group.add(next)
                                }
                                submitReady(group)
                            }
                            producers.join()
                        }
                        queue.recoverInterrupted(account)
                    }else{
                        // Each slot takes the next queued item immediately; a slow item cannot stall the other slots.
                        coroutineScope{
                            batch.mapIndexed{slot,initial->async{
                                var item:MagnetQueueItem?=initial
                                while(item!=null){
                                    parseOne(item)
                                    item=if(android.os.SystemClock.elapsedRealtime()-start<6*60*1000L&&
                                        (!readBatch.throttled||slot==0)){
                                        readBatch.awaitReady()
                                        val live=settings.settingUiStateFlow.first{it.isLoaded}
                                        if(live.uid==account&&live.magnetParallel==latest.magnetParallel&&
                                            live.magnetHistoryPages==latest.magnetHistoryPages&&live.cloudLayout()==latest.cloudLayout()&&
                                            live.magnetCloudFirst==latest.magnetCloudFirst&&live.magnetAutoConfirm==latest.magnetAutoConfirm&&
                                            live.magnetBatch==latest.magnetBatch&&live.magnetLtxOnly==latest.magnetLtxOnly)
                                            queue.claimBatch(account,1).firstOrNull() else null
                                    }else null
                                }
                            }}.awaitAll()
                        }
                    }
                    UnifiedLog.event("magnet_batch","parse_round_finished",elapsed=android.os.SystemClock.elapsedRealtime()-parseStart)
                }
                if(queue.hasPending(account))return@withLock Result.retry()
            }
            // Fresh shared snapshot for progress refresh; no stale pre-submission pages.
            val refreshBatch=MagnetReadBatch(repo,account)
            val service=PreviewRepository(repo,store,refreshBatch).apply{layout=cfg.cloudLayout()}
            val now=System.currentTimeMillis()
            val visibleRefresh=inputData.getBoolean("visible_refresh",false)
            val refreshItems=queue.refreshItems(account).filter{(MagnetTitlePolicy.refreshDue(it.waitingCloud,it.titleEvidence.rank,it.refreshChecks,it.lastRefresh,now)||
                visibleRefresh&&it.waitingCloud&&(it.lastRefresh<=0L||now<it.lastRefresh||now-it.lastRefresh>=30000L))}
                .sortedBy{it.lastRefresh}.take(20)
            val batchHashes=refreshItems.filter{it.state==MagnetQueueState.CLOUD}.map{it.hash}.toSet()
            val refreshStart=android.os.SystemClock.elapsedRealtime()
            val batchTasks=if(batchHashes.isEmpty())emptyMap() else try{service.batchHistory(account,batchHashes,1,includeFailed=true,allowShared=true)}catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("magnet_batch","refresh_unconfirmed",error=e);null}
            for(item in refreshItems){
                if(android.os.SystemClock.elapsedRealtime()-start>7*60*1000L)break
                try{
                    val record=store.activeRecords(account).firstOrNull{it.hash==item.hash&&it.cid==item.recordCid}
                    val receipt=store.batchReceipt(account,item.hash)
                    val refreshed=if(record!=null)managed(item,record,service)
                    else if(receipt!=null&&receipt.outcome!=BatchSubmitOutcome.REJECTED&&item.state==MagnetQueueState.CLOUD){
                        // A failed snapshot is not a missing task and must not advance missing-evidence counters.
                        if(batchTasks==null)continue
                        val matches=batchTasks[item.hash].orEmpty().filter{it.task.wpPathId==receipt.root}
                        if(matches.any{it.type!=OfflineTaskType.FailedList}){
                            val next=cloud(item,matches.filter{it.type!=OfflineTaskType.FailedList},service)
                            if(next.waitingCloud&&item.refreshChecks>=4&&matches.none{it.type==OfflineTaskType.DownloadingList}&&
                                matches.any{it.type==OfflineTaskType.CompletedList})
                                next.copy(state=MagnetQueueState.ACTION,detail="批量任务完成，资源归属未核实",localConflict=true,actionReason=MagnetActionReason.BATCH_UNCONFIRMED)
                            else next
                        }
                        else if(matches.any{it.type==OfflineTaskType.FailedList})item.copy(state=MagnetQueueState.ACTION,detail="云下载失败",actionReason=MagnetActionReason.BATCH_REJECTED,localConflict=true)
                        else if(item.refreshChecks>=4)item.copy(state=MagnetQueueState.ACTION,detail="批量提交待核实",actionReason=MagnetActionReason.BATCH_UNCONFIRMED,localConflict=true)
                        else item
                    }
                    else if(item.state==MagnetQueueState.CLOUD){
                        if(batchTasks==null)continue
                        val allMatches=batchTasks[item.hash].orEmpty()
                        val matches=allMatches.filter{it.type!=OfflineTaskType.FailedList}
                        if(matches.isEmpty()&&allMatches.any{it.type==OfflineTaskType.FailedList}){
                            queue.update(account,item.copy(state=MagnetQueueState.ACTION,detail="云下载失败",localConflict=true,actionReason=MagnetActionReason.HISTORY_LOCATION,cloudTasks=null,progressPercent=null).checked(),expected=item)
                            continue
                        }
                        if(matches.isNotEmpty())cloud(item,matches,service)
                        else if(item.refreshChecks>=4)item.copy(state=MagnetQueueState.ACTION,detail="首页未找到云端任务，请手动核实",localConflict=true,actionReason=MagnetActionReason.HISTORY_LOCATION,cloudTasks=null,progressPercent=null)
                        else item
                    }else if(item.state==MagnetQueueState.INDEXED){
                        // Verified index is enough for the label; files are read on open.
                        item.copy(completionKnown=true)
                    }else if(item.state==MagnetQueueState.MANAGED&&item.refreshChecks>=4){
                        item.copy(state=MagnetQueueState.ACTION,detail="原任务记录未找到，请核实",localConflict=true,actionReason=MagnetActionReason.HISTORY_LOCATION,progressPercent=null)
                    }else item
                    queue.update(account,refreshed.checked(),expected=item)
                }catch(e:CancellationException){throw e}catch(e:Exception){
                    if(AccountLoginGate.isRejection(e)||AccountLoginGate.rejected(account))throw LoginRequiredException()
                    if(DirectoryRequestGuard.stop(e))throw e
                    UnifiedLog.event("magnet_queue","refresh_failed",error=e)
                    // A failed read is not new evidence; retain the prior task state.
                }
            }
            UnifiedLog.event("magnet_batch","refresh_done",code=refreshItems.size,elapsed=android.os.SystemClock.elapsedRealtime()-refreshStart)
            val remains=queue.hasRefresh(account)
            if(remains&&inputData.getBoolean("quick_refresh",false)&&runAttemptCount<4)return@withLock Result.retry()
            if(remains&&!inputData.getBoolean("refresh_only",false)){
                try{MagnetParseQueue.refreshSoon(applicationContext,account)}catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("magnet_queue","quick_refresh_schedule_failed",error=e)}
            }
            Result.success()
        }catch(e:CancellationException){throw e}catch(e:Exception){
            if(AccountLoginGate.isRejection(e)||AccountLoginGate.rejected(account)){
                if(UserSessionManager.uid==account&&UserSessionManager.revision.value==revision){
                    AccountLoginGate.noteRejected(account,revision)
                    queue.pauseForLogin(account)
                    UnifiedLog.event("magnet_queue","waiting_login")
                    Result.success()
                }else Result.retry()
            }else{UnifiedLog.event("magnet_queue","worker_failed",error=e);Result.retry()}
        }finally{if(parsing)MagnetParsePriority.leave(account)}
    }}
    private suspend fun managed(item:MagnetQueueItem,record:PreviewRecord,service:PreviewRepository):MagnetQueueItem{
        // Completion is historical proof, not proof that files still exist.
        val current=store.latest(record)?:record
        if(current.completedProof){
            if(current.oldCleanupKeys.orEmpty().isNotEmpty())TempCategoryWorker.schedule(applicationContext,immediate=true)
            return item.copy(state=MagnetQueueState.MANAGED,recordCid=current.cid,
            cloudTasks=null,stage=MagnetTaskStage.CLOUD_READY,detail="云下载已完成 · 点击查看文件",completionKnown=true,progressPercent=null)
            .named(storedName=current.magnetName)
        }
        val state=try{service.taskState(current,maxPages=1,allowShared=true)}catch(e:CancellationException){throw e}
            catch(e:Exception){throw e}
        if(state?.type==OfflineTaskType.CompletedList&&state.task.status==2){
            store.index.recordLtx(current.account,current.hash,listOf(state.task.name))
            try{service.reconcileCompletedCategory(current,state,allowMove={
                settings.settingUiStateFlow.value.let{it.uid==current.account&&it.cloudLayout()==service.layout}&&
                    !TransferGuard.active(applicationContext,current.account)&&!DirectoryRequestGuard.blocked()&&!PreviewUse.busy()
            })}catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("magnet","targeted_category_failed",error=e)}
            if(current.oldCleanupKeys.orEmpty().isNotEmpty())TempCategoryWorker.schedule(applicationContext,immediate=true)
            if(state.task.fileId!=current.cid&&MagnetRoutePolicy.readableTask(true,state.task.status,state.task.fileId))
                return cloud(item,listOf(state),service)
            return item.copy(state=MagnetQueueState.MANAGED,recordCid=current.cid,cloudTasks=null,
                stage=MagnetTaskStage.CLOUD_READY,detail="云下载已完成 · 点击查看文件",completionKnown=true,progressPercent=null)
                .named(cloud=state.task.name,storedName=current.magnetName)
        }
        if(state==null&&item.refreshChecks>=4)return item.copy(state=MagnetQueueState.ACTION,detail="首页未找到云端任务，请手动核实",localConflict=true,actionReason=MagnetActionReason.HISTORY_LOCATION,progressPercent=null)
        val detail=when(state?.type){
            OfflineTaskType.DownloadingList->"云下载中"
            OfflineTaskType.FailedList->"云下载失败 · 点击查看"
            else->if(item.stage==MagnetTaskStage.CLOUD_READY)item.detail else "等待云端文件"
        }
        return item.copy(state=MagnetQueueState.MANAGED,recordCid=current.cid,cloudTasks=null,detail=detail,
            stage=when(state?.type){OfflineTaskType.FailedList->MagnetTaskStage.CLOUD_FAILED;else->if(state==null&&item.stage==MagnetTaskStage.CLOUD_READY)MagnetTaskStage.CLOUD_READY else MagnetTaskStage.CLOUD_PENDING},
            completionKnown=false,progressPercent=state?.takeIf{it.type==OfflineTaskType.DownloadingList}?.task?.percentDone?.takeIf{it.isFinite()&&it>=0}?.coerceIn(0.0,100.0)?.toInt())
            .named(cloud=state?.task?.name,storedName=current.magnetName)
    }
    private suspend fun cloud(item:MagnetQueueItem,tasks:List<PreviewTaskState>,service:PreviewRepository):MagnetQueueItem{
        val account=itemAccount()
        val completed=tasks.firstOrNull{it.type==OfflineTaskType.CompletedList&&it.task.status==2}
        val receipt=store.batchReceipt(account,item.hash)
        if(completed!=null&&receipt!=null&&completed.task.wpPathId==receipt.root){
            try{
                store.index.saveCloudHistory(account,OfflineTaskType.CompletedList,listOf(completed.task))
                val converted=service.convertBatchResource(account,item.hash,receipt.root){
                    settings.settingUiStateFlow.value.let{it.uid==account&&it.cloudLayout()==service.layout}&&
                        !TransferGuard.active(applicationContext,account)&&!DirectoryRequestGuard.blocked()&&!PreviewUse.busy()
                }
                if(converted!=null)return item.copy(state=MagnetQueueState.MANAGED,recordCid=converted.cid,cloudTasks=null,
                    stage=MagnetTaskStage.CLOUD_READY,detail="已转换独立任务 · 点击查看文件",completionKnown=true,progressPercent=null,actionReason=null,localConflict=false).named(storedName=converted.magnetName)
                TempCategoryWorker.schedule(applicationContext,immediate=true)
            }catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("magnet_batch","convert_pending",error=e)}
        }
        val active=tasks.firstOrNull{it.type==OfflineTaskType.DownloadingList}
        if(completed!=null)store.index.recordLtx(itemAccount(),item.hash,listOf(completed.task.name))
        return item.copy(state=MagnetQueueState.CLOUD,recordCid=null,cloudTasks=tasks.take(10),
            completionKnown=completed!=null,progressPercent=null,stage=if(completed!=null)MagnetTaskStage.CLOUD_READY else MagnetTaskStage.CLOUD_PENDING,
            detail=if(completed!=null)"云下载已完成 · 点击查看文件" else "已有云任务 · 等待完成")
            .named(cloud=(completed?:active?:tasks.firstOrNull())?.task?.name)
    }
    private fun itemAccount()=inputData.getString("account").orEmpty()
    private suspend fun resolve(account:String,item:MagnetQueueItem,service:PreviewRepository,deferBatch:Boolean=false):MagnetQueueItem{
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        check(cfg.uid==account){"账号已切换"}
        service.layout=cfg.cloudLayout()
        val activeFresh=store.activeRecords(account).any{it.hash==item.hash&&it.freshDownload&&it.submitted&&!it.completedProof}
        if(!activeFresh&&service.hasLocalCloudHistory(account,item.hash)){
            UnifiedLog.event("magnet_queue","local_history_hit_before_metadata")
            return item.asLocalExisting(store.index.localCompletedName(account,item.hash))
        }
        val receipt=store.batchReceipt(account,item.hash)
        if(receipt!=null&&receipt.outcome!=BatchSubmitOutcome.REJECTED){
            val matches=service.batchHistory(account,setOf(item.hash),1,includeFailed=true)[item.hash].orEmpty().filter{it.task.wpPathId==receipt.root}
            if(matches.any{it.type!=OfflineTaskType.FailedList})return cloud(item,matches.filter{it.type!=OfflineTaskType.FailedList},service)
            return item.copy(state=MagnetQueueState.ACTION,detail="批量提交待核实",actionReason=MagnetActionReason.BATCH_UNCONFIRMED,localConflict=true)
        }
        val fresh=store.activeRecords(account).firstOrNull{it.hash==item.hash&&it.freshDownload&&it.submitted}
        if(fresh!=null&&service.owned(fresh))return managed(item,fresh,service)
        val indexed=service.scanIndexed(account,item.hash)
        if(indexed.isNotEmpty())return item.copy(state=MagnetQueueState.INDEXED,detail="已有文件 · 点击查看").named(files=indexed)
        // Local historical hits are resolved before any seed or DHT metadata request.
        if(store.activeRecords(account).none{it.hash==item.hash}&&
            (service.hasLocalCloudHistory(account,item.hash)||service.hasIndexedEvidence(account,item.hash))){
            UnifiedLog.event("magnet_queue","local_history_hit_before_metadata")
            return item.copy(state=MagnetQueueState.ACTION,detail="本地已有磁力记录 · 无需重复解析",localConflict=true,actionReason=MagnetActionReason.HISTORY_LOCATION)
        }
        if(cfg.magnetLtxOnly){
            queue.update(account,item.copy(state=MagnetQueueState.RUNNING,stage=MagnetTaskStage.METADATA,detail="对比本地磁力记录 / 验证 LTX"))
            var failure:String?=null
            var retry:MagnetRetryReason?=null
            val decision=MagnetLtxGate.evaluate(applicationContext,repo,account,item.link,
                policy=DhtMetadataPolicy(cfg.magnetDhtTimeout,cfg.magnetDhtRetries),onUnavailable={failure=it},
                onDhtFailure={reason->retry=when(reason){
                    DhtFailureReason.TIMEOUT->MagnetRetryReason.DHT_TIMEOUT
                    DhtFailureReason.NO_NODES->MagnetRetryReason.DHT_NO_NODES
                    DhtFailureReason.EARLY_FAILURE->MagnetRetryReason.DHT_NO_METADATA
                    else->null
                }})
            if(decision==LtxDecision.UNKNOWN){
                try{AccountLoginGate.verify(auth,account,maxAgeMillis=15_000L)}
                catch(e:CancellationException){throw e}catch(e:LoginRequiredException){throw e}
                catch(e:Exception){UnifiedLog.event("magnet_ltx","login_check_unavailable",error=e)}
            }
            if(decision!=LtxDecision.ALLOW){
                val next=if(decision==LtxDecision.UNKNOWN)MagnetTaskPolicy.nextRetryAt(retry,item.retryCount,System.currentTimeMillis()) else 0L
                return item.copy(state=decision.blockedState(),stage=null,retryReason=retry,nextRetryAt=next,
                    detail=if(decision==LtxDecision.UNKNOWN&&failure!=null)"待验证 LTX · "+failure+(if(next>0)" · 已安排自动重试" else " · 点击重试") else decision.message,actionReason=null)
            }
        }
        suspend fun submit():MagnetQueueItem{
            queue.update(account,item.copy(state=MagnetQueueState.RUNNING,stage=MagnetTaskStage.SUBMITTING,detail="提交云下载"))
            return when(val result=service.prepareAutomatic(account,item.link,item.dest,maxPages=cfg.magnetHistoryPages,
                onProgress={page,total->queue.update(account,item.copy(state=MagnetQueueState.RUNNING,stage=MagnetTaskStage.HISTORY,detail="检查历史任务 "+page+"/"+total.coerceAtLeast(page)))},
                beforeMutation={
                    val now=settings.settingUiStateFlow.first{it.isLoaded}
                    check(now.uid==account&&now.magnetAutoConfirm&&now.magnetCloudFirst&&now.cloudLayout()==cfg.cloudLayout()&&now.magnetHistoryPages==cfg.magnetHistoryPages&&now.magnetLtxOnly==cfg.magnetLtxOnly){"自动下载设置已改变"}
                    AccountLoginGate.verify(auth,account)
                    SessionGuard.capture(account).requireValid()
                })){
                is AutoCloudResult.Managed->if(result.newlySubmitted)
                    item.copy(state=MagnetQueueState.MANAGED,recordCid=result.record.cid,cloudTasks=null,
                        stage=MagnetTaskStage.CLOUD_PENDING,detail="等待云端文件",completionKnown=false,progressPercent=null).named(storedName=result.record.magnetName)
                    else managed(item,result.record,service)
                is AutoCloudResult.Existing->cloud(item,result.tasks,service)
                is AutoCloudResult.NeedsConfirmation->item.copy(state=MagnetQueueState.ACTION,detail=result.reason,localConflict=true,actionReason=result.category)
            }
        }
        if(MagnetRoutePolicy.directCloud(cfg.magnetCloudFirst,cfg.magnetAutoConfirm)){
            if(deferBatch&&receipt==null&&store.records(account).none{it.hash==item.hash}&&
                (!cfg.magnetClassifyTemp||store.manualCategory(account,"",item.hash)!=null||store.index.hasLtx(account,item.hash)||TempCategoryPolicy.category(item.link,item.title)==TempCategoryPolicy.LTX)){
                if(service.hasIndexedEvidence(account,item.hash)||service.hasLocalCloudHistory(account,item.hash)){
                    // A read failure or moved file must not be interpreted as permission to redownload.
                    return item.copy(state=MagnetQueueState.ACTION,detail="已有索引未核实",actionReason=MagnetActionReason.HISTORY_LOCATION,localConflict=true)
                }
                return item.copy(state=MagnetQueueState.RUNNING,stage=MagnetTaskStage.READY_TO_SUBMIT,detail="等待批量提交")
            }
            // Share positive discovery across hashes, but never authorize a write using a cached absence.
            if(service.hasLocalCloudHistory(account,item.hash)&&store.activeRecords(account).none{it.hash==item.hash})
                return item.asLocalExisting(store.index.localCompletedName(account,item.hash))
            if(store.activeRecords(account).none{it.hash==item.hash}&&cfg.magnetHistoryPages>0){
                val matches=try{service.existingTasks(account,item.hash,activeFirst=true,maxPages=cfg.magnetHistoryPages)}
                catch(e:CancellationException){throw e}catch(e:Exception){
                    if(AccountLoginGate.isRejection(e))throw e
                    UnifiedLog.event("magnet_parallel","preflight_unconfirmed",error=e)
                    return item.copy(state=MagnetQueueState.ACTION,detail="历史查询未完成",localConflict=true,actionReason=MagnetActionReason.HISTORY_QUERY)
                }
                if(matches.isNotEmpty())return cloud(item,matches,service)
            }
            return submit()
        }
        return when(val result=MagnetLookup(applicationContext,repo,store,service).find(account,item.link,item.dest,cfg.magnetCloudFirst,cfg.magnetHistoryPages)){
            is MagnetLookupResult.Managed->managed(item,result.record,service)
            is MagnetLookupResult.Cloud->cloud(item,result.tasks,service)
            is MagnetLookupResult.Seed->item.copy(state=MagnetQueueState.SEED,seed=result.bean,detail="种子清单已解析 · 点击查看").named(seedName=result.bean.torrentName)
            is MagnetLookupResult.Local->item.copy(state=MagnetQueueState.LOCAL,detail="已取得种子元数据 · 点击查看").named(seedName=result.metadata.name)
            is MagnetLookupResult.Unresolved->item.copy(state=MagnetQueueState.ACTION,
                detail=MagnetQueuePresentation.actionLabel(MagnetQueuePresentation.unresolvedReason(result.cloudChecked,result.localConflict,cfg.magnetHistoryPages)),
                cloudChecked=result.cloudChecked,localConflict=result.localConflict,
                actionReason=MagnetQueuePresentation.unresolvedReason(result.cloudChecked,result.localConflict,cfg.magnetHistoryPages))
        }
    }
    companion object{private val mutex=Mutex()}
}
