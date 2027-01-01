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
    val resourceParentId:String?=null,val attemptId:String?=null,val seedSubmission:Boolean=false,val explicitDestination:Boolean=false
){
    val active get()=state in setOf(OfflineUrlState.QUEUED,OfflineUrlState.VERIFY,OfflineUrlState.DOWNLOADING)
    val protocolLabel get()=if(seedSubmission)"BT" else OfflineLink.parse(link)?.protocol?.name?:"URL"
    // Never put original URL/token or filename into the floating service preferences.
    val floatId get()="url:"+MessageDigest.getInstance("SHA-256").digest((key+"|"+attemptId.orEmpty()).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
}

/** Account-local queue; persist VERIFY before the network mutation to prevent
 * unattended re-submission after process death or ambiguous HTTP failure. */
class OfflineUrlQueue(context:Context){
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("y115_offline_url_queue",0)
    private val gson=Gson()
    fun items(account:String):List<OfflineUrlItem> = synchronized(lock){
        if(account.isBlank())emptyList() else gson.fromJson<List<OfflineUrlItem>>(prefs.getString(account,"[]"),
            object:TypeToken<List<OfflineUrlItem>>(){}.type).orEmpty()
    }
    private fun save(account:String,rows:List<OfflineUrlItem>){
        check(prefs.edit().putString(account,gson.toJson(rows)).commit()){"无法保存离线任务"}
        changes.value++
        MagnetFloatService.onAnyQueueChanged(app,account)
    }
    fun enqueue(account:String,links:List<String>,cid:String,delayMinutes:Long=0,explicitDestination:Boolean=false):Int=synchronized(lock){
        require(account.isNotBlank()&&(cid.isEmpty()||DirectoryScope.validId(cid)))
        val old=items(account)
        val known=old.map{it.key}.toMutableSet()
        val added=links.mapNotNull(OfflineLink::parse).filter{known.add(it.key)}.map{
            OfflineUrlItem(it.original,it.key,it.name?:it.protocol.name,cid,dueAt=System.currentTimeMillis()+delayMinutes.coerceIn(0,1440)*60_000,attemptId=UUID.randomUUID().toString(),explicitDestination=explicitDestination)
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
                OfflineSubmissionState.DUPLICATE->"10008 任务已存在，等待关联"
                else->"提交结果未知，等待核验"
            },serverHash=receipt.serverHash,submittedAt=System.currentTimeMillis(),attemptId=UUID.randomUUID().toString(),seedSubmission=seed)
        // Legacy/direct submissions may target arbitrary user folders. Track only, do not auto-move.
        save(account,old.filterNot{it.key==key}+row)
        true
    }
    fun replace(account:String,previous:OfflineUrlItem,next:OfflineUrlItem):Boolean=synchronized(lock){
        val rows=items(account)
        if(previous !in rows)return@synchronized false
        save(account,rows.map{if(it==previous)next else it});true
    }
    fun recheck(account:String,row:OfflineUrlItem):Boolean=replace(account,row,row.copy(
        state=OfflineUrlState.VERIFY,detail="等待重新核实云端任务",progress=null,freshAccepted=false,classificationPending=false))
    fun remove(account:String,row:OfflineUrlItem):Boolean=synchronized(lock){
        if(row.state !in listOf(OfflineUrlState.COMPLETED,OfflineUrlState.FAILED))return@synchronized false
        val rows=items(account)
        if(row !in rows)return@synchronized false
        if(row.state==OfflineUrlState.COMPLETED)Ed2kHistory.get(app).restoreQueue(account,listOf(row))
        save(account,rows.filterNot{it==row});true
    }
    fun retry(account:String,row:OfflineUrlItem):Boolean{
        if(row.seedSubmission)return false // selected file indexes cannot be reconstructed from a magnet
        if(row.state==OfflineUrlState.COMPLETED)Ed2kHistory.get(app).restoreQueue(account,listOf(row))
        return replace(account,row,row.copy(
            state=OfflineUrlState.QUEUED,serverHash=null,progress=null,detail="",dueAt=0,category=null,freshAccepted=false,classificationPending=false,resourceId=null,totalBytes=null,moveTarget=null,submittedAt=0,resourceParentId=null,attemptId=UUID.randomUUID().toString()))
    }
    companion object{
        private val lock=Any()
        internal val workerMutex=Mutex()
        val changes=MutableStateFlow(0L)
        fun schedule(context:Context,account:String){
            if(account.isBlank())return
            val mgr=WorkManager.getInstance(context)
            val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val data=workDataOf("account" to account)
            mgr.enqueueUniquePeriodicWork("y115-offline-url-periodic",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<OfflineUrlWorker>(15,TimeUnit.MINUTES).setConstraints(constraints).setInputData(data).build())
            mgr.enqueueUniqueWork("y115-offline-url-now",ExistingWorkPolicy.KEEP,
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
                val verifying=row.copy(state=OfflineUrlState.VERIFY,detail="正在核验云端提交结果",submittedAt=System.currentTimeMillis(),cid=target,category=rule?.name?:current.cloudLayout().ltxLabel.takeIf{target!=row.cid&&current.cloudLayout().classifyTemp&&current.cloudLayout().matchesPreset(parsed.name)})
                if(!queue.replace(account,row,verifying))continue
                val receipt=try{repo.submitTrackedOfflineUrl(row.link,target)}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){UnifiedLog.event("offline","submission_unknown",error=e);continue}
                session.requireValid()
                val next=when(receipt.state){
                    OfflineSubmissionState.ACCEPTED->verifying.copy(detail="服务器已接受，等待云端任务",serverHash=receipt.serverHash,freshAccepted=true)
                    OfflineSubmissionState.DUPLICATE->verifying.copy(detail="10008 任务已存在，等待关联",serverHash=receipt.serverHash)
                    OfflineSubmissionState.UNKNOWN->verifying.copy(detail="提交结果未知，等待核验",serverHash=receipt.serverHash)
                    OfflineSubmissionState.REJECTED->verifying.copy(state=OfflineUrlState.FAILED,detail="提交失败"+receipt.code?.let{" ($it)"}.orEmpty()+(if(receipt.message.contains("请验证账号"))" 请验证账号" else ""))
                }
                queue.replace(account,verifying,next)
            }
            val pending=queue.items(account).filter{it.state==OfflineUrlState.VERIFY||it.state==OfflineUrlState.DOWNLOADING}.toMutableList()
            if(pending.isEmpty()){classifyCompleted(account,queue);return@withLock if(queue.items(account).any{it.state==OfflineUrlState.QUEUED&&it.dueAt<=System.currentTimeMillis()})Result.retry() else Result.success()}
            // All three statuses, complete pagination, match original protocol identity or a trusted
            // receipt hash. Never infer identity from a file title, destination or ED2K hash alone.
            val sign=repo.getOfflineSign().sign
            session.requireValid()

            suspend fun associate(tasks:List<OfflineTask>,type:OfflineTaskType){
                val iterator=pending.iterator()
                while(iterator.hasNext()){
                    val row=iterator.next()
                    val task=tasks.filter{matches(row,it)}.singleOrNull()?:continue
                    val status=when{
                        type==OfflineTaskType.CompletedList&&task.status==2->OfflineUrlState.COMPLETED
                        type==OfflineTaskType.FailedList->OfflineUrlState.FAILED
                        type==OfflineTaskType.DownloadingList->OfflineUrlState.DOWNLOADING
                        else->OfflineUrlState.VERIFY
                    }
                    val next=row.copy(state=status,title=task.name.ifBlank{row.title},
                        detail=if(row.cid.isNotBlank()&&task.wpPathId.isNotBlank()&&task.wpPathId!=row.cid)"云端实际目录与指定目录不同（保留原目录）" else "已关联云端任务",
                        serverHash=task.infoHash.ifBlank{row.serverHash.orEmpty()},
                        classificationPending=status==OfflineUrlState.COMPLETED&&!row.explicitDestination&&row.freshAccepted&&row.submittedAt>0&&task.addTime>0&&
                            (if(task.addTime<100_000_000_000L)task.addTime*1000 else task.addTime)>=row.submittedAt-120_000&&task.wpPathId==row.cid&&
                            DirectoryScope.validId(task.fileId)&&task.fileId!="0",
                        resourceId=task.fileId.takeIf{it.isNotBlank()},resourceParentId=task.wpPathId.takeIf{DirectoryScope.validId(it)},totalBytes=task.size.takeIf{it>=0},
                        progress=if(status==OfflineUrlState.COMPLETED)100 else task.percentDone.takeIf{it.isFinite()&&it>=0}?.coerceIn(0.0,100.0)?.toInt())
                    if(status==OfflineUrlState.COMPLETED)
                        Ed2kHistory.get(applicationContext).remember(account,row.link,task.fileId,task.wpPathId)
                    queue.replace(account,row,next)
                    UnifiedLog.event("offline","linked_"+status.name)
                    iterator.remove()
                    // For newly created single-file ED2K tasks, 115 may return a task
                    // folder as file_id. Verify its exact scope and sole child before
                    // linking the child's stable file ID. Never infer old folder contents.
                    if(next.classificationPending&&OfflineLink.parse(row.link)?.protocol==OfflineProtocol.ED2K&&task.fileId!=task.wpPathId){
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
            for(type in listOf(OfflineTaskType.DownloadingList,OfflineTaskType.CompletedList,OfflineTaskType.FailedList)){
                if(sign.isBlank())break
                var page=1
                val seen=mutableSetOf<List<Pair<String,String>>>()
                while(pending.isNotEmpty()&&page<=200){
                    session.requireValid()
                    val result=try{repo.getOfflineTaskList(account,sign,page,type)}catch(e:CancellationException){throw e}
                        catch(e:Exception){UnifiedLog.event("offline","legacy_lookup_unavailable",error=e);break}
                    session.requireValid()
                    if(!result.state){break}
                    if(result.tasks.isNotEmpty()&&!seen.add(result.tasks.map{it.infoHash to it.url})){break}
                    UnifiedLog.event("offline","reconcile_"+type.name,code=page)
                    associate(result.tasks,type)
                    if(MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size))break
                    page++
                }
            }
            if(pending.isNotEmpty()){
                val seen=mutableSetOf<List<Pair<String,String>>>()
                for(page in 1..200){
                    session.requireValid()
                    val result=repo.getAllOfflineTaskList(account,page)
                    session.requireValid()
                    if(!result.state||result.tasks.isNotEmpty()&&!seen.add(result.tasks.map{it.infoHash to it.url}))break
                    val groups=result.tasks.groupBy{when(it.status){2->OfflineTaskType.CompletedList;3->OfflineTaskType.FailedList;else->OfflineTaskType.DownloadingList}}
                    groups.forEach{(type,tasks)->associate(tasks,type)}
                    UnifiedLog.event("offline","reconcile_all",code=page)
                    if(pending.isEmpty()||MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size))break
                }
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
    if(row.seedSubmission){
        val expected=MagnetIdentity.hash(row.link)
        if(expected.isBlank())return false
        return if(remote!=null)remote.protocol==OfflineProtocol.MAGNET&&remote.key=="magnet:"+expected
            else task.url.isBlank()&&expected.equals(task.infoHash,true)
    }
    if(remote!=null)return remote.key==row.key
    return task.url.isBlank()&&!row.serverHash.isNullOrBlank()&&row.serverHash.equals(task.infoHash,true)
}
