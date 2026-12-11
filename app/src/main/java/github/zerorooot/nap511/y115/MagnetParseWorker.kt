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
        if(cfg.cookie.isBlank()||UserSessionManager.cookie.isBlank()){
            queue.pauseForLogin(account)
            if(!inputData.getBoolean("refresh_only",false)&&cfg.magnetLtxOnly)prefetchWaitingMetadata(account,UserSessionManager.revision.value,DhtMetadataPolicy(cfg.magnetDhtTimeout,cfg.magnetDhtRetries))
            return@withLock Result.success()
        }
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
                    if(!refreshOnly&&settings.settingUiStateFlow.value.magnetLtxOnly)
                        prefetchWaitingMetadata(account,revision,DhtMetadataPolicy(cfg.magnetDhtTimeout,cfg.magnetDhtRetries))
                    Result.success()
                }else Result.retry()
            }else{UnifiedLog.event("magnet_queue","worker_failed",error=e);Result.retry()}
        }finally{if(parsing)MagnetParsePriority.leave(account)}
    }}
    /** Only an explicitly opted-in, already account-bound task may do metadata-only work before login.
     * No cloud calls, credentials, uploads or submissions are performed here. */
    private suspend fun prefetchWaitingMetadata(account:String,revision:Long,policy:DhtMetadataPolicy){
        fun stillBound()=UserSessionManager.uid==account&&UserSessionManager.revision.value==revision&&
            !AccountRuntime.switching.get()&&settings.settingUiStateFlow.value.magnetLtxOnly
        if(!stillBound())return
        val candidates=queue.waitingMetadata(account)
        coroutineScope{
            candidates.map{item->async{
                if(!stillBound())return@async
                try{
                    val verified=store.index.resolvedLtx(account,item.hash)
                    val ltx=verified?:MagnetMetadataService.fetch(applicationContext,item.link,policy).hasLtx
                    if(!stillBound())return@async
                    store.index.recordResolvedMetadata(account,item.hash,ltx)
                    queue.update(account,item.copy(state=if(ltx)MagnetQueueState.WAITING_LOGIN else MagnetQueueState.SKIPPED,
                        detail=if(ltx)"元数据已验证 · 等待登录115" else LtxDecision.NON_LTX.message,
                        metadataAttemptAt=System.currentTimeMillis(),stage=null,nextRetryAt=0,retryReason=null,
                        resumeAfterLogin=ltx&&item.resumeAfterLogin),expected=item)
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(!stillBound())return@async
                    val reason=when((e as? DhtMetadataException)?.reason){
                        DhtFailureReason.NO_NODES->MagnetRetryReason.DHT_NO_NODES
                        DhtFailureReason.TIMEOUT->MagnetRetryReason.DHT_TIMEOUT
                        DhtFailureReason.EARLY_FAILURE->MagnetRetryReason.DHT_NO_METADATA
                        else->null
                    }
                    val now=System.currentTimeMillis()
                    queue.update(account,item.copy(metadataAttemptAt=now,retryReason=reason,
                        nextRetryAt=MagnetTaskPolicy.nextRetryAt(reason,item.retryCount,now),
                        retryCount=item.retryCount+1,detail="等待登录115 · 元数据尚未确认"),expected=item)
                    UnifiedLog.event("magnet_queue","offline_metadata_unverified",error=e)
                }
            }}.awaitAll()
        }
    }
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
