package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import java.util.UUID

enum class OfflineUrlState(val label:String){
    QUEUED("等待提交"), VERIFY("待核验"), DOWNLOADING("下载中"), COMPLETED("已完成"), FAILED("失败")
}
data class OfflineUrlItem(
    val link:String,val key:String,val title:String,val cid:String,
    val state:OfflineUrlState=OfflineUrlState.QUEUED,val detail:String="",
    val serverHash:String?=null,val progress:Int?=null,
    val category:String?=null,val dueAt:Long=0,
    val freshAccepted:Boolean=false,val classificationPending:Boolean=false,
    val resourceId:String?=null,val totalBytes:Long?=null,val moveTarget:String?=null,val submittedAt:Long=0,
    val resourceParentId:String?=null,val attemptId:String?=null,val seedSubmission:Boolean=false,val explicitDestination:Boolean=false,
    val requestedCid:String?=null,val createdAt:Long=0,val duplicateReceipt:Boolean=false,val lookupAttempts:Int=0,val nextLookupAt:Long=0,val selectedIndexes:String?=null,val manualDuplicateCheck:Boolean=false
){
    val duplicateNeedsDecision get()=state==OfflineUrlState.VERIFY&&!manualDuplicateCheck&&(duplicateReceipt||detail.contains("10008"))
    val active get()=!duplicateNeedsDecision&&state in setOf(OfflineUrlState.QUEUED,OfflineUrlState.VERIFY,OfflineUrlState.DOWNLOADING)
    val mayRetry get()=!seedSubmission&&(state==OfflineUrlState.COMPLETED||state==OfflineUrlState.FAILED||state==OfflineUrlState.VERIFY&&(lookupAttempts>=5||duplicateNeedsDecision))
    val protocolLabel get()=if(seedSubmission)"BT" else OfflineLink.parse(link)?.protocol?.name?:"URL"
    // Never put original URL/token or filename into the floating service preferences.
    val floatId get()="url:"+MessageDigest.getInstance("SHA-256").digest((key+"|"+attemptId.orEmpty()).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
}

/** Account-local queue; persist VERIFY before the network mutation to prevent
 * unattended re-submission after process death or ambiguous HTTP failure. */
class OfflineUrlQueue(context:Context){
    private val app=context.applicationContext
    private val database=MagnetQueueDatabase.get(app)
    fun items(account:String):List<OfflineUrlItem> = synchronized(lock){
        database.urls(account)
    }
    fun activeItems(account:String):List<OfflineUrlItem> = synchronized(lock){database.urls(account,activeOnly=true).filter{it.active}}
    fun count(account:String):Int=synchronized(lock){database.urlCount(account)}
    private fun save(account:String,rows:List<OfflineUrlItem>){
        database.saveUrls(account,database.urls(account),rows)
        changes.value++
        MagnetFloatService.onAnyQueueChanged(app,account)
    }
    fun enqueue(account:String,links:List<String>,cid:String,delayMinutes:Long=0,explicitDestination:Boolean=false):Int=synchronized(lock){
        require(account.isNotBlank()&&(cid.isEmpty()||DirectoryScope.validId(cid)))
        val old=items(account)
        val known=old.map{it.key}.toMutableSet()
        val magnetHashes=database.hashes(account)
        val added=links.mapNotNull(OfflineLink::parse).filter{
            (it.protocol!=OfflineProtocol.MAGNET||MagnetIdentity.hash(it.original) !in magnetHashes && "bt:"+MagnetIdentity.hash(it.original) !in known)&&known.add(it.key)
        }.map{
            OfflineUrlItem(it.original,it.key,it.name?:it.protocol.name,cid,dueAt=System.currentTimeMillis()+delayMinutes.coerceIn(0,1440)*60_000,attemptId=UUID.randomUUID().toString(),explicitDestination=explicitDestination,requestedCid=cid,createdAt=System.currentTimeMillis())
        }
        if(added.isNotEmpty())save(account,old+added)
        added.size
    }
    /** Observe already submitted links/selected seeds; never send them again automatically.
     * A seed's internal magnet identity is only for cloud association, not a user-provided link. */
    fun trackExternal(account:String,link:String,cid:String,receipt:OfflineSubmissionReceipt,seed:Boolean=false):Boolean=synchronized(lock){
        val parsed=OfflineLink.parse(link)?:return@synchronized false
        if(account.isBlank()||cid.isNotEmpty()&&!DirectoryScope.validId(cid)||receipt.state==OfflineSubmissionState.REJECTED)return@synchronized false
        if(seed&&parsed.protocol!=OfflineProtocol.MAGNET)return@synchronized false
        val key=if(seed)"bt:"+MagnetIdentity.hash(parsed.original) else parsed.key
        val old=items(account)
        val existing=old.firstOrNull{it.key==key}
        if(existing?.active==true)return@synchronized false
        if(existing?.state==OfflineUrlState.COMPLETED)Ed2kHistory.get(app).restoreQueue(account,listOf(existing))
        val row=OfflineUrlItem(parsed.original,key,parsed.name?:if(seed)"BT 种子" else parsed.protocol.name,cid,
            state=OfflineUrlState.VERIFY,detail=when(receipt.state){
                OfflineSubmissionState.ACCEPTED->"服务器已接受，等待核实云端任务"
                OfflineSubmissionState.DUPLICATE->"115 提示任务已存在（10008）"
                else->"提交结果未知，等待核验"
            },serverHash=receipt.serverHash,submittedAt=System.currentTimeMillis(),attemptId=UUID.randomUUID().toString(),seedSubmission=seed,requestedCid=cid,createdAt=System.currentTimeMillis(),duplicateReceipt=receipt.state==OfflineSubmissionState.DUPLICATE)
        // Legacy/direct submissions may target arbitrary user folders. Track only, do not auto-move.
        save(account,old.filterNot{it.key==key}+row)
        true
    }
    /** Write a seed attempt before the RPC, including the exact file selection. */
    fun beginSeed(account:String,hash:String,cid:String,wanted:String):OfflineUrlItem=synchronized(lock){
        require(hash.matches(Regex("[0-9a-fA-F]{40}"))&&wanted.matches(Regex("[0-9]+(,[0-9]+)*")))
        val normalized=hash.lowercase()
        val key="bt:"+normalized
        val old=items(account)
        check(old.none{it.active&&(it.key==key||it.key=="magnet:"+normalized)}){"已有此磁力或种子的离线任务，请先核实"}
        val now=System.currentTimeMillis()
        val row=OfflineUrlItem("magnet:?xt=urn:btih:"+normalized,key,"BT 种子",cid,
            state=OfflineUrlState.VERIFY,detail="正在提交所选种子文件",requestedCid=cid,seedSubmission=true,
            attemptId=UUID.randomUUID().toString(),submittedAt=now,createdAt=now,nextLookupAt=now+120_000,selectedIndexes=wanted)
        save(account,old.filterNot{it.key==key}+row)
        row
    }
    fun finishSeed(account:String,row:OfflineUrlItem,receipt:OfflineSubmissionReceipt)=replace(account,row,row.copy(
        state=if(receipt.state==OfflineSubmissionState.REJECTED)OfflineUrlState.FAILED else OfflineUrlState.VERIFY,
        detail=when(receipt.state){
            OfflineSubmissionState.ACCEPTED->"服务器已接受所选种子文件，等待核验"
            OfflineSubmissionState.DUPLICATE->"115 提示任务已存在（10008）"
            OfflineSubmissionState.REJECTED->"种子提交失败"
            OfflineSubmissionState.UNKNOWN->"种子提交结果未知，等待核验"
        },serverHash=receipt.serverHash,duplicateReceipt=receipt.state==OfflineSubmissionState.DUPLICATE,nextLookupAt=0))
    fun replace(account:String,previous:OfflineUrlItem,next:OfflineUrlItem):Boolean=synchronized(lock){
        val rows=items(account)
        if(previous !in rows)return@synchronized false
        save(account,rows.map{if(it==previous)next else it});true
    }
    fun recheck(account:String,row:OfflineUrlItem):Boolean=if(row.detail=="正在提交所选种子文件"&&row.nextLookupAt>System.currentTimeMillis())false else replace(account,row,row.copy(
        state=OfflineUrlState.VERIFY,detail="等待重新核实云端任务",duplicateReceipt=row.duplicateReceipt||row.detail.contains("10008"),progress=null,lookupAttempts=0,nextLookupAt=0,manualDuplicateCheck=row.duplicateReceipt||row.detail.contains("10008"),freshAccepted=false,classificationPending=false))
    fun changeDestination(account:String,row:OfflineUrlItem,cid:String):Boolean{
        if(row.seedSubmission||row.state !in setOf(OfflineUrlState.QUEUED,OfflineUrlState.FAILED)||!DirectoryScope.validId(cid))return false
        return replace(account,row,row.copy(cid=cid,requestedCid=cid,explicitDestination=true,category=null,
            detail=if(row.state==OfflineUrlState.FAILED)"目标目录已更新，可重新提交" else "目标目录已更新"))
    }
    fun remove(account:String,row:OfflineUrlItem):Boolean=synchronized(lock){
        if(row.state !in listOf(OfflineUrlState.QUEUED,OfflineUrlState.COMPLETED,OfflineUrlState.FAILED))return@synchronized false
        val rows=items(account)
        if(row !in rows)return@synchronized false
        if(row.state==OfflineUrlState.COMPLETED)Ed2kHistory.get(app).restoreQueue(account,listOf(row))
        save(account,rows.filterNot{it==row});true
    }
    fun retry(account:String,row:OfflineUrlItem):Boolean{
        if(!row.mayRetry)return false // selected file indexes cannot be reconstructed from a magnet
        if(row.state==OfflineUrlState.COMPLETED)Ed2kHistory.get(app).restoreQueue(account,listOf(row))
        return replace(account,row,row.copy(
            state=OfflineUrlState.QUEUED,cid=row.requestedCid?:row.cid,duplicateReceipt=false,manualDuplicateCheck=false,lookupAttempts=0,nextLookupAt=0,serverHash=null,progress=null,detail="",dueAt=0,category=null,freshAccepted=false,classificationPending=false,resourceId=null,totalBytes=null,moveTarget=null,submittedAt=0,resourceParentId=null,attemptId=UUID.randomUUID().toString()))
    }
    companion object{
        private val lock=MagnetQueueDatabase.taskLock
        internal val workerMutex=Mutex()
        val changes=MutableStateFlow(0L)
        fun schedule(context:Context,account:String){
            if(account.isBlank())return
            val mgr=WorkManager.getInstance(context)
            val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val data=workDataOf("account" to account)
            mgr.enqueueUniquePeriodicWork("y115-offline-url-periodic",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<OfflineUrlWorker>(15,TimeUnit.MINUTES).setConstraints(constraints).setInputData(data).build())
            mgr.enqueueUniqueWork("y115-offline-url-now-"+account,ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<OfflineUrlWorker>().setConstraints(constraints).setInputData(data).build())
        }
    }
}

@HiltWorker
class OfflineUrlWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result=OfflineUrlQueue.workerMutex.withLock{
        if(!AccountRuntime.awaitReady())return@withLock Result.retry()
        val account=inputData.getString("account").orEmpty()
        if(account.isBlank()||UserSessionManager.uid!=account||UserSessionManager.cookie.isBlank())return@withLock Result.success()
        val queue=OfflineUrlQueue(applicationContext)
        try{
            Ed2kHistory.get(applicationContext).restoreQueue(account,queue.items(account))
            val session=SessionGuard.capture(account)
            settings.settingUiStateFlow.first{it.isLoaded&&it.uid==account}
            // Do not let a newly submitted task erase or move an existing remote download.
            for(row in queue.items(account).filter{it.state==OfflineUrlState.QUEUED&&it.dueAt<=System.currentTimeMillis()}.take(20)){
                session.requireValid()
                val parsed=OfflineLink.parse(row.link)?:continue
                val current=settings.settingUiStateFlow.value
                val rules=if(current.offlineClassificationEnabled&&!row.explicitDestination) offlineRules(current.offlineRulesJson) else emptyList()
                val rule=rules.firstOrNull{it.valid()&&it.routeOnSubmit&&it.matches(parsed.name,parsed.size)}
                var target=row.cid
                if(rule!=null){
                    val dir=repo.getFiles(rule.targetCid,limit=1,fcMix=1)
                    session.requireValid()
                    if(!dir.isSuccess||!DirectoryScope.matches(rule.targetCid,dir.cid,dir.path.lastOrNull()?.cid)){
                        queue.replace(account,row,row.copy(state=OfflineUrlState.FAILED,detail="分类目标无法验证"));continue
                    }
                    if(settings.settingUiStateFlow.value.offlineRulesJson!=current.offlineRulesJson||
                        !settings.settingUiStateFlow.value.offlineClassificationEnabled)continue
                    target=rule.targetCid
                }
                if(!row.explicitDestination&&rule==null&&current.cloudLayout().classifyTemp&&current.cloudLayout().matchesPreset(parsed.name)){
                    val manager=CloudDirectoryManager(repo,PreviewStore(applicationContext))
                    val layout=current.cloudLayout()
                    val archive=layout.archiveLtx&&parsed.size?.let{LtxArchivePolicy.accepts(it.toString(),parsed.name.orEmpty(),false,layout.ltxMinMb,layout.ltxMaxMb)}==true
                    target=if(archive)manager.ltxArchive(account,layout).cid else manager.tempCategory(account,layout,TempCategoryPolicy.LTX).cid
                    if(settings.settingUiStateFlow.value.cloudLayout()!=layout)continue
                }
                if(target.isNotBlank()){
                    try{verifyOfflineFolder(repo,account,target)}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){queue.replace(account,row,row.copy(state=OfflineUrlState.FAILED,detail="目标目录无法核实，请重新选择"));continue}
                }
                val verifying=row.copy(state=OfflineUrlState.VERIFY,detail="正在核验云端提交结果",submittedAt=System.currentTimeMillis(),requestedCid=row.requestedCid?:row.cid,cid=target,category=rule?.name?:current.cloudLayout().ltxLabel.takeIf{target!=row.cid&&current.cloudLayout().classifyTemp&&current.cloudLayout().matchesPreset(parsed.name)})
                if(!queue.replace(account,row,verifying))continue
                val receipt=try{repo.submitTrackedOfflineUrl(row.link,target)}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){UnifiedLog.event("offline","submission_unknown",error=e);continue}
                session.requireValid()
                val next=when(receipt.state){
                    OfflineSubmissionState.ACCEPTED->verifying.copy(detail="服务器已接受，等待云端任务",serverHash=receipt.serverHash,freshAccepted=true)
                    OfflineSubmissionState.DUPLICATE->verifying.copy(duplicateReceipt=true,detail="115 提示任务已存在（10008）",serverHash=receipt.serverHash)
                    OfflineSubmissionState.UNKNOWN->verifying.copy(detail="提交结果未知，等待核验",serverHash=receipt.serverHash)
                    OfflineSubmissionState.REJECTED->verifying.copy(state=OfflineUrlState.FAILED,detail="提交失败"+receipt.code?.let{" ($it)"}.orEmpty()+(if(receipt.message.contains("请验证账号"))" 请验证账号" else ""))
                }
                queue.replace(account,verifying,next)
            }
            val pending=queue.items(account).filter{!it.duplicateNeedsDecision&&(it.state==OfflineUrlState.VERIFY||it.state==OfflineUrlState.DOWNLOADING)&&it.nextLookupAt<=System.currentTimeMillis()}.toMutableList()
            if(pending.isEmpty()){classifyCompleted(account,queue);return@withLock if(queue.items(account).any{it.state==OfflineUrlState.QUEUED&&it.dueAt<=System.currentTimeMillis()})Result.retry() else Result.success()}
            // All three statuses, complete pagination, match original protocol identity or a trusted
            // receipt hash. Never infer identity from a file title, destination or ED2K hash alone.
            val sign=repo.getOfflineSign().sign
            session.requireValid()

            val candidates=mutableMapOf<String,MutableList<Pair<OfflineTask,OfflineTaskType>>>()
            var legacyComplete=0
            var allComplete=false
            fun collect(tasks:List<OfflineTask>,type:OfflineTaskType){
                pending.forEach{row->tasks.filter{matches(row,it)}.forEach{task->
                    val matches=candidates.getOrPut(row.key){mutableListOf()}
                    if(matches.none{(prior,priorType)->prior.infoHash.equals(task.infoHash,true)&&prior.addTime==task.addTime&&prior.fileId==task.fileId&&prior.wpPathId==task.wpPathId&&priorType==type})matches.add(task to type)
                }}
            }
            suspend fun associate(){
                val iterator=pending.iterator()
                while(iterator.hasNext()){
                    val row=iterator.next()
                    val (task,type)=candidates[row.key]?.singleOrNull()?:continue
                    if((row.duplicateReceipt||row.detail.contains("10008"))&&row.serverHash.isNullOrBlank()&&!allComplete&&legacyComplete<3)continue
                    val status=when{
                        type==OfflineTaskType.CompletedList&&task.status==2->OfflineUrlState.COMPLETED
                        type==OfflineTaskType.FailedList->OfflineUrlState.FAILED
                        type==OfflineTaskType.DownloadingList->OfflineUrlState.DOWNLOADING
                        else->OfflineUrlState.VERIFY
                    }
                    val next=row.copy(state=status,manualDuplicateCheck=false,lookupAttempts=0,nextLookupAt=0,title=task.name.ifBlank{row.title},
                        detail=if(row.cid.isNotBlank()&&task.wpPathId.isNotBlank()&&task.wpPathId!=row.cid)"云端实际目录与指定目录不同（保留原目录）" else "已关联云端任务",
                        serverHash=task.infoHash.ifBlank{row.serverHash.orEmpty()},
                        classificationPending=status==OfflineUrlState.COMPLETED&&!row.explicitDestination&&row.freshAccepted&&row.submittedAt>0&&task.addTime>0&&
                            (if(task.addTime<100_000_000_000L)task.addTime*1000 else task.addTime)>=row.submittedAt-120_000&&task.wpPathId==row.cid&&
                            DirectoryScope.validId(task.fileId)&&task.fileId!="0",
                        resourceId=task.fileId.takeIf{it.isNotBlank()},resourceParentId=task.wpPathId.takeIf{DirectoryScope.validId(it)},totalBytes=task.size.takeIf{it>=0},
                        progress=if(status==OfflineUrlState.COMPLETED)100 else task.percentDone.takeIf{it.isFinite()&&it>=0}?.coerceIn(0.0,100.0)?.toInt())
                    if(!queue.replace(account,row,next))continue
                    if(status==OfflineUrlState.COMPLETED)
                        Ed2kHistory.get(applicationContext).remember(account,row.link,task.fileId,task.wpPathId)
                    UnifiedLog.event("offline","linked_"+status.name)
                    iterator.remove()
                    // For newly created single-file ED2K tasks, 115 may return a task
                    // folder as file_id. Verify its exact scope and sole child before
                    // linking the child's stable file ID. Never infer old folder contents.
                    if(status==OfflineUrlState.COMPLETED&&OfflineLink.parse(row.link)?.protocol==OfflineProtocol.ED2K&&task.fileId!=task.wpPathId&&task.fileId!="0"&&DirectoryScope.validId(task.fileId)){
                        try{
                            val evidenceEpoch=Ed2kHistory.epoch()
                            val page=repo.getFiles(task.fileId,limit=2,fcMix=1)
                            session.requireValid()
                            val file=page.fileBeanList.singleOrNull()
                            val parsed=OfflineLink.parse(row.link)
                            if(page.isSuccess&&page.count==1&&DirectoryScope.matches(task.fileId,page.cid,page.path.lastOrNull()?.cid)&&
                                file!=null&&DirectoryScope.validId(file.fileId)&&file.fileId!="0"&&file.fileId!=task.fileId&&
                                DirectoryScope.fileBelongs(task.fileId,file.parentId,file.categoryId)&&
                                parsed!=null&&parsed.name==file.name&&parsed.size==file.size.toLongOrNull()){
                                Ed2kHistory.get(applicationContext).remember(account,row.link,file.fileId,task.fileId)
                                Ed2kHistory.observeExisting(applicationContext,account,task.fileId,page,evidenceEpoch)
                            }
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){UnifiedLog.event("offline","ed2k_child_verify_deferred",error=e)}
                    }
                }
            }
            val pageBudget=if(MaintenanceReads.minimal(account))1 else settings.settingUiStateFlow.value.magnetHistoryPages.coerceIn(1,200)
            for(type in listOf(OfflineTaskType.DownloadingList,OfflineTaskType.CompletedList,OfflineTaskType.FailedList)){
                if(sign.isBlank())break
                var page=1
                val seen=mutableSetOf<List<Pair<String,String>>>()
                while(pending.isNotEmpty()&&page<=pageBudget){
                    session.requireValid()
                    val result=try{repo.getOfflineTaskList(account,sign,page,type)}catch(e:CancellationException){throw e}
                        catch(e:Exception){UnifiedLog.event("offline","legacy_lookup_unavailable",error=e);break}
                    session.requireValid()
                    if(!result.state){break}
                    if(result.tasks.isNotEmpty()&&!seen.add(result.tasks.map{it.infoHash to it.url})){break}
                    UnifiedLog.event("offline","reconcile_"+type.name,code=page)
                    collect(result.tasks,type)
                    if(MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size)){legacyComplete++;break}
                    page++
                }
            }
            val deepLookup=!MaintenanceReads.minimal(account)&&pending.any{(it.duplicateReceipt||it.detail.contains("10008"))&&it.lookupAttempts<20&&it.lookupAttempts%5==0}
            if(deepLookup||pending.any{candidates[it.key].isNullOrEmpty()}){
                val seen=mutableSetOf<List<Pair<String,String>>>()
                for(page in 1..(if(deepLookup)200 else pageBudget)){
                    session.requireValid()
                    val result=repo.getAllOfflineTaskList(account,page)
                    session.requireValid()
                    if(!result.state||result.tasks.isNotEmpty()&&!seen.add(result.tasks.map{it.infoHash to it.url}))break
                    val groups=result.tasks.groupBy{when(it.status){2->OfflineTaskType.CompletedList;3->OfflineTaskType.FailedList;else->OfflineTaskType.DownloadingList}}
                    groups.forEach{(type,tasks)->collect(tasks,type)}
                    UnifiedLog.event("offline","reconcile_all",code=page)
                    if(MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size)){allComplete=true;break}
                }
            }
            associate()
            // Never turn a missing/ambiguous match into a success or submit again.
            // Back off unmatched tasks; the explicit recheck action resets the budget.
            for(row in pending){
                val attempts=(row.lookupAttempts+1).coerceAtMost(20)
                val ambiguous=(candidates[row.key]?.size?:0)>1
                if(row.manualDuplicateCheck){
                    val detail=if(ambiguous)"发现多个匹配任务，请手动确认" else "本轮核实未能关联云端任务"
                    queue.replace(account,row,row.copy(duplicateReceipt=true,manualDuplicateCheck=false,detail=detail))
                    continue
                }
                queue.replace(account,row,row.copy(lookupAttempts=attempts,duplicateReceipt=row.duplicateReceipt||row.detail.contains("10008"),
                    nextLookupAt=System.currentTimeMillis()+minOf(6*60*60_000L,30_000L*(1L shl minOf(attempts,10))),
                    detail=if(ambiguous)"发现多个匹配云端任务，待人工核实" else if(attempts>=5)"多次未找到对应云端任务，待人工核实" else row.detail))
            }
            classifyCompleted(account,queue)
            if(pending.isNotEmpty())UnifiedLog.event("offline","reconcile_unmatched",code=pending.size)
            if(queue.items(account).any{it.state==OfflineUrlState.QUEUED&&it.dueAt<=System.currentTimeMillis()})Result.retry() else Result.success()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){UnifiedLog.event("offline","worker_deferred",error=e);Result.retry()}
    }

    /** Move only a freshly accepted task's exact direct child. No destructive
     * action on duplicate or ambiguous tasks, no replace/rename on conflict. */
    private suspend fun classifyCompleted(account:String,queue:OfflineUrlQueue){
        val session=SessionGuard.capture(account)
        for(row in queue.items(account).filter{it.classificationPending}.take(10)){
            val cfg=settings.settingUiStateFlow.value
            if(!cfg.offlineClassificationEnabled||cfg.uid!=account)return
            val rules=offlineRules(cfg.offlineRulesJson)
            val rule=rules.firstOrNull{it.valid()&&it.moveOnCompletion&&it.matches(row.title,row.totalBytes)}
            if(rule==null){queue.replace(account,row,row.copy(classificationPending=false));continue}
            val target=rule.targetCid
            if(target==row.cid){
                queue.replace(account,row,row.copy(classificationPending=false,category=rule.name))
                continue
            }
            // An interrupted request is verified before another mutation, and a changed
            // rule must not change the target of an already journaled move.
            if(row.moveTarget!=null&&row.moveTarget!=target){
                queue.replace(account,row,row.copy(classificationPending=false,detail="分类规则已变化，保留原文件"));continue
            }
            val id=row.resourceId?:continue
            val src=directEntries(row.cid,session)
            val dst=directEntries(target,session)
            if(src==null||dst==null)continue
            fun idOf(file:FileBean)=file.fileId.ifBlank{file.categoryId}
            val source=src.singleOrNull{idOf(it)==id}
            if(dst.any{idOf(it)==id}&&source==null){
                queue.replace(account,row,row.copy(classificationPending=false,category=rule.name,detail="已验证分类移动",resourceParentId=target))
                continue
            }
            if(source==null||dst.any{it.name.equals(source.name,true)}){
                queue.replace(account,row,row.copy(classificationPending=false,detail="分类未执行：文件位置或同名冲突待核实"));continue
            }
            if(source.isFolder&&source.categoryId==target){
                queue.replace(account,row,row.copy(classificationPending=false,detail="不能移动到自身"));continue
            }
            val targetPage=repo.getFiles(target,limit=1,fcMix=1)
            session.requireValid()
            if(!targetPage.isSuccess||!DirectoryScope.matches(target,targetPage.cid,targetPage.path.lastOrNull()?.cid)||
                targetPage.path.any{it.cid==id})continue
            val latest=settings.settingUiStateFlow.value
            if(latest.uid!=account||!latest.offlineClassificationEnabled||latest.offlineRulesJson!=cfg.offlineRulesJson)return
            if(row.moveTarget!=null){queue.replace(account,row,row.copy(classificationPending=false,detail="分类移动结果未知，保留文件待人工核实"));continue}
            val planned=row.copy(moveTarget=target,detail="正在核实分类移动")
            if(!queue.replace(account,row,planned))continue
            session.requireValid()
            repo.move(mapOf("pid" to target,"fid[0]" to id))
            session.requireValid()
            val verified=directEntries(target,session)
            if(verified?.any{idOf(it)==id}==true)queue.replace(account,planned,planned.copy(classificationPending=false,category=rule.name,detail="已验证分类移动",resourceParentId=target))
            UnifiedLog.event("offline","category_move_checked")
        }
    }
    private suspend fun directEntries(cid:String,session:SessionGuard):List<FileBean>?{
        val all=mutableListOf<FileBean>()
        val ids=mutableSetOf<String>()
        while(all.size<10000){
            val page=repo.getFiles(cid,limit=200,offset=all.size,fcMix=1)
            session.requireValid()
            if(!page.isSuccess||!DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid))return null
            for(file in page.fileBeanList){
                val id=file.fileId.ifBlank{file.categoryId}
                if(!ids.add(id)||!DirectoryScope.validId(id)||id=="0"||
                    !(if(file.fileId.isBlank())DirectoryScope.childFolder(cid,id,file.parentId) else DirectoryScope.fileBelongs(cid,file.parentId,file.categoryId)))return null
                all.add(file)
            }
            if(page.count>=0&&all.size>=page.count)return all
            if(page.fileBeanList.isEmpty())return null
        }
        return null
    }

}

fun offlineRules(json:String):List<OfflineClassificationRule> =
    runCatching{Gson().fromJson<List<OfflineClassificationRule>>(json,object:TypeToken<List<OfflineClassificationRule>>(){}.type).orEmpty()}
        .getOrDefault(emptyList())

internal fun matches(row:OfflineUrlItem,task:OfflineTask):Boolean{
    val remote=OfflineLink.parse(task.url)
    val trusted=row.serverHash?.takeIf{it.isNotBlank()}
    if(trusted!=null&&task.infoHash.isNotBlank()&&!trusted.equals(task.infoHash,true))return false
    val duplicate=row.duplicateReceipt||row.detail.contains("10008")
    val time=if(task.addTime in 1..99_999_999_999L)task.addTime*1000 else task.addTime
    if(!duplicate&&row.submittedAt>0){
        if(time>0&&time<row.submittedAt-5_000)return false
        if(time<=0&&trusted==null)return false
    }
    if(row.seedSubmission){
        if(duplicate&&row.selectedIndexes!=null)return false // remote API does not prove selected file indexes
        val expected=MagnetIdentity.hash(row.link)
        if(expected.isBlank())return false
        return if(remote!=null)remote.protocol==OfflineProtocol.MAGNET&&remote.key=="magnet:"+expected
            else task.url.isBlank()&&expected.equals(task.infoHash,true)
    }
    if(remote!=null)return remote.key==row.key
    return task.url.isBlank()&&(trusted?.equals(task.infoHash,true)==true||
        OfflineLink.parse(row.link)?.protocol==OfflineProtocol.MAGNET&&MagnetIdentity.hash(row.link).equals(task.infoHash,true)&&task.infoHash.isNotBlank())
}
