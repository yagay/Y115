package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

private class LtxPreparationDeferred:Exception()
internal data class CategoryEvidenceScan(val queue:List<LtxScanCursor>,val parent:String,val name:String,
    val visited:Set<String> = emptySet(),val seen:Set<String> = emptySet(),val started:Long=System.currentTimeMillis(),val total:Int?=null)
private enum class CategoryEvidence{POSITIVE,NEGATIVE,INCOMPLETE}
data class PreviewEntry(val file: FileBean, val parent: String, val path: String)
data class PreviewScan(val files: List<PreviewEntry>, val truncated: Boolean)
data class PreviewTaskState(val task: OfflineTask, val type: OfflineTaskType, val sourcePage:Int=1)
sealed interface AutoCloudResult {
    data class Managed(val record:PreviewRecord,val newlySubmitted:Boolean):AutoCloudResult
    data class Existing(val tasks:List<PreviewTaskState>):AutoCloudResult
    data class NeedsConfirmation(val reason:String,val category:MagnetActionReason=MagnetActionReason.UNKNOWN):AutoCloudResult
}

class PreviewRepository(private val repo: FileRepository, private val store: PreviewStore,
    private val readBatch:MagnetReadBatch?=null) {
    private val cloud=CloudDirectoryManager(repo,store)
    private val history=OfflineHistoryService(repo,readBatch)
    var layout=CloudDirectoryLayout()
    private val categoryService by lazy {
        PreviewCategoryRepairService(repo,store,submitLock,{layout},{account,folder->existingManagedFolder(account,folder)},::directEntries,::scanDirectory)
    }
    private val cleanupService by lazy {
        PreviewCleanupService(repo,store,submitLock,{layout},::owned,::finished,::confirmedMissing,::scan,::scanDirectory)
    }
    private fun requireAccount(account: String) {
        SessionGuard.capture(account).requireValid()
    }
    suspend fun owned(record: PreviewRecord): Boolean {
        val session=SessionGuard.capture(record.account)
        if(!record.name.startsWith("Y115-preview-"))return false
        val page=repo.getFiles(cid=record.cid,limit=1,fcMix=1)
        session.requireValid()
        val last=page.path.lastOrNull()
        return page.isSuccess&&DirectoryScope.matches(record.cid,page.cid,last?.cid)&&last?.name==record.name&&last?.pid==record.parent
    }
    private suspend fun containsFolder(session:SessionGuard,parent:String,cid:String,name:String):Boolean{
        if(!DirectoryScope.childFolder(parent,cid,parent))return false
        var offset = 0
        val seen = mutableSetOf<List<String>>()
        while (offset < 10000) {
            val page = repo.getFiles(cid = parent, limit = 200, offset = offset, fcMix = 1)
            session.requireValid()
            check(page.isSuccess && DirectoryScope.matches(parent,page.cid,page.path.lastOrNull()?.cid)) { "无法验证临时目录归属：目录响应不一致" }
            if (page.fileBeanList.any { it.fileId.isBlank() && it.categoryId == cid && it.name == name &&
                DirectoryScope.childFolder(parent,it.categoryId,it.parentId) }) return true
            val ids = page.fileBeanList.map { it.fileId.ifBlank { it.categoryId } }
            if (ids.isEmpty() || !seen.add(ids)) return false
            offset += ids.size
            if (page.count > 0 && offset >= page.count) return false
        }
        return false
    }
    suspend fun playedRoot(account:String):PlayedRoot?{
        val session=SessionGuard.capture(account)
        val root=store.playedRoot(account)?:return null
        val parent=root.parent?:"0"
        check((root.parent!=null||root.name.startsWith("Y115-已播放-"))&&containsFolder(session,parent,root.cid,root.name)){"已播放文件夹已移动、重命名或无法确认"}
        return root
    }
    // Opening the folder must not depend on having already moved a file.
    suspend fun openPlayedRoot(account:String):PlayedRoot=submitLock.withLock{
        ensurePlayedRoot(account,SessionGuard.capture(account))
    }
    private suspend fun ensurePlayedRoot(account:String,session:SessionGuard):PlayedRoot{
        val root=cloud.resolve(account,layout,CloudFolder.PLAYED)
        session.requireValid()
        store.putPlayedRoot(account,root)
        return root
    }
    /** Locate existing configured directories without creating them. */
    suspend fun existingManagedFolder(account:String,folder:CloudFolder,allowShared:Boolean=false):String?{
        val session=SessionGuard.capture(account)
        layout.validate()
        suspend fun child(parent:String,name:String):String?{
            val matches=(if(allowShared)readBatch?.folder(parent){directEntries(session,parent)}?:directEntries(session,parent) else directEntries(session,parent)).filter{
                it.fileId.isBlank()&&it.name==name&&DirectoryScope.childFolder(parent,it.categoryId,it.parentId)
            }
            check(matches.size<=1){"网盘存在多个同名目录"}
            return matches.singleOrNull()?.categoryId
        }
        val root=child("0",layout.root)?:return null
        return child(root,layout.name(folder))
    }
    private suspend fun directEntries(session:SessionGuard,cid:String):List<FileBean>{
        val files=mutableListOf<FileBean>()
        var offset=0
        val seen=mutableSetOf<List<String>>()
        while(offset<10000){
            val page=repo.getFiles(cid=cid,limit=200,offset=offset,fcMix=1)
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"无法核实已播放文件夹内容"}
            val items=page.fileBeanList
            if(items.isEmpty()){check(page.count<=offset){"目录分页提前结束"};return files}
            check(seen.add(items.map{it.fileId.ifBlank{it.categoryId}})){"已播放文件夹分页异常"}
            files.addAll(items)
            offset+=items.size
            if(page.count>0&&offset>=page.count)return files
        }
        error("已播放文件夹过大，请在网盘整理后重试")
    }
    /** Move only confirmed played IDs from app-owned, completed temporary tasks, never an entire folder. */
    suspend fun archivePlayed(account:String,allowMove:suspend ()->Boolean={true}):Int=submitLock.withLock{
        val session=SessionGuard.capture(account)
        if(PreviewUse.videoBusy()||!allowMove())return@withLock 0
        var moved=0
        val pending=store.pendingPlayed(account).take(40)
        if(pending.isEmpty()){
            UnifiedLog.event("magnet","played_archive_no_pending")
            return@withLock 0
        }
        for((key,items) in pending.groupBy{it.recordKey}){
            if(PreviewUse.videoBusy()||!allowMove())break
            val record=store.records(account).firstOrNull{it.key==key}
            val batch=if(record==null)store.batchReceipts(account).firstOrNull{it.playbackKey==key&&it.resourceId!=null}else null
            if(record==null&&batch==null){UnifiedLog.event("magnet","played_archive_record_missing");continue}
            val sourceHash=record?.hash?:batch!!.hash
            val sourceCid=record?.cid?:batch!!.resourceId!!
            val scan=if(record!=null){
                if(!owned(record)){UnifiedLog.event("magnet","played_archive_ownership_unconfirmed");continue}
                if(!finished(record)){UnifiedLog.event("magnet","played_archive_task_not_confirmed");continue}
                scan(record)
            }else{
                // For a shared destination, all potentially accepted siblings must be settled,
                // with distinct server resource IDs, before any file can be moved.
                val receipt=batch!!
                val siblings=store.batchReceipts(account).filter{it.root==receipt.root&&it.outcome!=BatchSubmitOutcome.REJECTED}
                val history=batchHistory(account,siblings.map{it.hash}.toSet(),20,includeFailed=true)
                val completed=siblings.mapNotNull{other->
                    history[other.hash].orEmpty().filter{it.task.wpPathId==receipt.root&&
                        MagnetRoutePolicy.readableTask(it.type==OfflineTaskType.CompletedList,it.task.status,it.task.fileId)}.singleOrNull()
                }
                if(completed.size!=siblings.size||completed.any{!MagnetBatchPolicy.distinctResource(receipt.root,it.task.fileId)}||
                    completed.map{it.task.fileId}.distinct().size!=completed.size){
                    UnifiedLog.event("magnet_batch","archive_wait_for_distinct_resources");continue
                }
                val direct=directEntries(session,receipt.root)
                val allScoped=completed.all{match->
                    val sibling=siblings.single{it.hash.equals(match.task.infoHash,true)}
                    val id=match.task.fileId
                    // For a previously archived file, its durable exact binding remains proof.
                    sibling.resourceId==id || (direct.count{entry->
                        if(entry.fileId.isNotBlank())entry.fileId==id&&DirectoryScope.fileBelongs(receipt.root,entry.parentId,entry.categoryId)
                        else entry.categoryId==id&&DirectoryScope.childFolder(receipt.root,entry.categoryId,entry.parentId)
                    }==1&&store.bindBatchResource(account,sibling,id))
                }
                if(!allScoped){UnifiedLog.event("magnet_batch","archive_scope_unconfirmed");continue}
                val task=completed.singleOrNull{it.task.infoHash.equals(receipt.hash,true)&&it.task.fileId==receipt.resourceId}
                if(task==null)continue
                try{scanExisting(account,task)}
                catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                    // A previously moved file can be recovered only by matching its exact ID and pickcode below.
                    UnifiedLog.event("magnet_batch","archive_source_unconfirmed",error=e)
                    PreviewScan(emptyList(),false)
                }
            }
            if(scan.truncated){UnifiedLog.event("magnet","played_archive_scan_incomplete");continue}
            for(item in items){
                if(PreviewUse.videoBusy())break
                session.requireValid()
                val entry=scan.files.firstOrNull{it.file.fileId==item.fileId&&it.file.pickCode==item.pickCode&&MagnetFilter.isVideo(it.file.name,it.file.isVideo==1)}
                if(entry==null){
                    val prior=listOfNotNull(store.playedRoot(account),store.legacyPlayedRoot(account)).distinctBy{it.cid}
                    val found=prior.firstOrNull{root->containsFolder(session,root.parent?:"0",root.cid,root.name)&&directEntries(session,root.cid).any{it.fileId==item.fileId&&it.pickCode==item.pickCode}}
                    if(found!=null){
                        updateIndex{store.index.recordMove(account,sourceHash,sourceCid,found.cid,item.fileId,item.pickCode,"played",true)}
                        store.clearPlayed(account,setOf(item.fileId));moved++
                    }
                    continue
                }
                val root=ensurePlayedRoot(account,session)
                val files=directEntries(session,root.cid)
                if(files.any{it.fileId==item.fileId&&it.pickCode==item.pickCode}){
                    updateIndex{store.index.recordMove(account,sourceHash,sourceCid,root.cid,item.fileId,item.pickCode,"played",true)}
                    store.clearPlayed(account,setOf(item.fileId));moved++;continue
                }
                if(files.any{it.name.equals(entry.file.name,true)}){
                    UnifiedLog.event("magnet","played_name_conflict");continue
                }
                if(PreviewUse.videoBusy()||!allowMove())break
                session.requireValid()
                val result=repo.removeAllFile(root.cid,listOf(entry.file))
                session.requireValid()
                if(!result.state){UnifiedLog.event("magnet","played_move_failed");continue}
                updateIndex{store.index.recordMove(account,sourceHash,sourceCid,root.cid,item.fileId,item.pickCode,"played",false)}
                if(directEntries(session,root.cid).any{it.fileId==item.fileId&&it.pickCode==item.pickCode}){
                    updateIndex{store.index.recordMove(account,sourceHash,sourceCid,root.cid,item.fileId,item.pickCode,"played",true)}
                    store.clearPlayed(account,setOf(item.fileId));moved++
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(entry.parent)
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(root.cid)
                    UnifiedLog.event("magnet","played_archived")
                }else UnifiedLog.event("magnet","played_move_unconfirmed")
            }
        }
        moved
    }
    suspend fun existingTasks(account:String,hash:String,activeFirst:Boolean=false,
        onProgress:(Int,Int)->Unit={_,_->},maxPages:Int=MagnetRoutePolicy.DEFAULT_HISTORY_PAGES,
        requireComplete:Boolean=false,includeFailed:Boolean=false,allowShared:Boolean=true,
        typesOverride:List<OfflineTaskType>?=null):List<PreviewTaskState> =
        history.existingTasks(account,hash,activeFirst,onProgress,maxPages,requireComplete,includeFailed,allowShared,typesOverride)
    /** An explicit missing response is stronger than a failed ownership check. */
    suspend fun confirmedMissing(item:PreviewRecord):Boolean {
        val session=SessionGuard.capture(item.account)
        val page=repo.getFiles(cid=item.cid,limit=1,fcMix=1)
        session.requireValid()
        return MagnetRoutePolicy.confirmedMissing(page.state,page.errNo,page.error)
    }
    /** One fresh traversal per group of hashes, with exact task/page evidence. */
    suspend fun batchHistory(account:String,hashes:Set<String>,maxPages:Int,includeFailed:Boolean=false,allowShared:Boolean=false):Map<String,List<PreviewTaskState>> =
        history.batchHistory(account,hashes,maxPages,includeFailed,allowShared)
    /** Check all existing records and tasks before changing the active pointer. */
    suspend fun prepareAutomatic(account:String,magnet:String,dest:String,
        maxPages:Int=MagnetRoutePolicy.DEFAULT_HISTORY_PAGES,
        onProgress:(Int,Int)->Unit={_,_->},force:Boolean=false,
        resolvedName:String?=null,deleteOld:Boolean=false,
        redownloadChecks:MagnetRoutePolicy.RedownloadChecks=MagnetRoutePolicy.RedownloadChecks(),
        explicitDestination:Boolean=false,classificationRules:List<OfflineClassificationRule> = emptyList(),
        beforeMutation:suspend ()->Unit):AutoCloudResult=submitLock.withLock {
        val session=SessionGuard.capture(account)
        val hash=MagnetIdentity.hash(magnet)
        require(hash.isNotBlank()){"无效磁力"}
        val batch=store.batchReceipt(account,hash)
        if(force)UnifiedLog.event("magnet","redownload_explicit_bypass",code=if(batch!=null)1 else 0)
        if(!force&&batch!=null&&batch.outcome!=BatchSubmitOutcome.REJECTED){
            val tasks=batchHistory(account,setOf(hash),maxOf(1,maxPages),includeFailed=true)[hash].orEmpty()
            if(tasks.any{it.type!=OfflineTaskType.FailedList})return@withLock AutoCloudResult.Existing(tasks.filter{it.type!=OfflineTaskType.FailedList})
            return@withLock AutoCloudResult.NeedsConfirmation("批量提交记录尚未核实，可手动重新下载",MagnetActionReason.BATCH_UNCONFIRMED)
        }
        val previous=store.activeRecords(account).filter{it.hash==hash}
        if(!force&&previous.isEmpty()&&hasLocalCloudHistory(account,hash))
            return@withLock AutoCloudResult.NeedsConfirmation("本地永久历史显示已下载，请核实已有文件或手动重新下载",MagnetActionReason.HISTORY_LOCATION)
        val cleanupKeys=if(force&&deleteOld)(store.records(account).filter{it.hash==hash&&it.submitted}.map{it.key}+
            store.batchReceipts(account).filter{it.hash==hash&&it.outcome!=BatchSubmitOutcome.REJECTED}.map{it.playbackKey}).distinct()else emptyList()
        if(force)UnifiedLog.event("magnet","redownload_cleanup_targets",code=cleanupKeys.size)
        var allMissing=previous.isNotEmpty()
        if(!force)for(item in previous){
            try{
                if(owned(item)){
                    session.requireValid()
                    return@withLock AutoCloudResult.Managed(item.copy(touched=System.currentTimeMillis()).also(store::put),false)
                }
                if(!confirmedMissing(item))allMissing=false
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;allMissing=false;UnifiedLog.event("magnet","history_directory_unconfirmed",error=e)}
        }
        val pending=store.pendingPlayed(account).any{p->previous.any{it.key==p.recordKey}}
        val matches=try{
            val budget=if(force)redownloadChecks.preflightPages else maxPages
            if(force&&budget==0)UnifiedLog.event("magnet","redownload_preflight_disabled")
            existingTasks(account,hash,activeFirst=true,onProgress=onProgress,maxPages=if(!force&&MaintenanceReads.minimal(account))budget.coerceAtMost(1)else budget,requireComplete=previous.isNotEmpty()&&!force,includeFailed=force,allowShared=false)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
            UnifiedLog.event("magnet","history_check_unconfirmed",error=e)
            if(!force)return@withLock AutoCloudResult.NeedsConfirmation("云端任务检查未完成，可手动确认重新下载",MagnetActionReason.HISTORY_QUERY)
            emptyList()
        }
        session.requireValid()
        if(matches.isNotEmpty()&&!force)return@withLock AutoCloudResult.Existing(matches)
        if(previous.isNotEmpty()&&!force&&allMissing){
            try{
                if(scanIndexed(account,hash,strict=true).isNotEmpty())return@withLock AutoCloudResult.NeedsConfirmation("已恢复归档关联，请重新查询已有文件",MagnetActionReason.ARCHIVE_RECOVERY)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;return@withLock AutoCloudResult.NeedsConfirmation("归档目录检查未完成，可手动确认重新下载",MagnetActionReason.HISTORY_QUERY)}
        }
        if(previous.isNotEmpty()&&!MagnetRoutePolicy.mayReplaceHistory(force,allMissing,true,pending))
            return@withLock AutoCloudResult.NeedsConfirmation("旧目录无法确认，可检查网盘或明确重新下载",MagnetActionReason.HISTORY_LOCATION)
        // A previous explicit submission may have succeeded despite a lost response. Recover only its exact new destination.
        if(force){
            val pendingFresh=store.records(account).filter{it.hash==hash&&it.freshDownload&&!it.submitted&&it.superseded}
            for(match in matches.filter{it.type!=OfflineTaskType.FailedList}){
                val candidate=pendingFresh.firstOrNull{it.cid==match.task.wpPathId||it.cid==match.task.fileId}?:continue
                if(owned(candidate)){
                    val recovered=candidate.copy(submitted=true,superseded=false,touched=System.currentTimeMillis(),oldCleanupKeys=cleanupKeys.filterNot{it==candidate.key})
                    store.replaceActive(recovered)
                    store.queueLtxArchive(recovered)
                    UnifiedLog.event("magnet","redownload_pending_recovered")
                    return@withLock AutoCloudResult.Managed(recovered,false)
                }
            }
        }
        if(force&&matches.any{it.type==OfflineTaskType.DownloadingList})
            return@withLock AutoCloudResult.NeedsConfirmation("同一磁力正在云端下载，请等任务结束后再重新下载；不会取消正在下载的任务",MagnetActionReason.ACTIVE_CLOUD)
        UnifiedLog.event("magnet",if(force)"history_manual_replace" else if(previous.isNotEmpty())"history_auto_replace" else "auto_cloud_history_policy_satisfied")
        val knownName=resolvedName?.takeIf{it.isNotBlank()}
            ?: matches.mapNotNull{it.task.name.takeIf{n->n.isNotBlank()}}.distinct().singleOrNull()
            ?: previous.firstNotNullOfOrNull{it.magnetName?.takeIf{n->n.isNotBlank()}}
        if(cleanupKeys.isNotEmpty())for(match in matches.filter{it.type==OfflineTaskType.CompletedList&&it.task.status==2}){
            for(old in store.records(account).filter{it.key in cleanupKeys&&(it.cid==match.task.wpPathId||it.cid==match.task.fileId)}){
                if(owned(old))store.markCompleted(old)
            }
        }
        val record=prepareLocked(account,magnet,dest,beforeMutation,replace=force||previous.isNotEmpty(),resolvedName=knownName,redownload=force,onProgress=onProgress,oldCleanupKeys=cleanupKeys,duplicateCheckPages=redownloadChecks.duplicatePages,explicitDestination=explicitDestination,classificationRules=classificationRules)
        AutoCloudResult.Managed(record,true)
    }
    suspend fun prepare(account:String,magnet:String,dest:String):PreviewRecord=submitLock.withLock{
        prepareLocked(account,magnet,dest)
    }
    /** A duplicate response establishes existence, not terminal status. Check the live active
     * list immediately before deleting a task row; never infer inactivity from cached history. */
    private suspend fun requireInactiveForRedownload(account:String,hash:String,sign:String){
        val session=SessionGuard.capture(account)
        val response=repo.getOfflineTaskList(account,sign,1,OfflineTaskType.DownloadingList)
        session.requireValid()
        check(response.state){"无法核实当前下载任务，未删除旧记录"}
        val active=response.tasks.any{it.infoHash.equals(hash,true)}
        val complete=runCatching{MagnetRoutePolicy.pageFinished(1,response.page,response.pageCount,response.tasks.size)}.getOrDefault(false)
        UnifiedLog.event("magnet","redownload_active_check",code=if(active)2 else if(complete)1 else 0)
        check(!active){"同一磁力正在下载，未取消旧任务"}
        check(complete){"当前下载列表超过一页或分页不完整；请在离线任务中核实，未删除旧记录"}
    }
    /** Only a freshly created, explicitly rejected destination may be recycled. No uncertain
     * network result or existing download directory is eligible. */
    private suspend fun recycleRejectedDestination(record:PreviewRecord,beforeMutation:suspend ()->Unit){
        try{
            val session=SessionGuard.capture(record.account)
            val current=store.latest(record)?:return
            if(current.submitted||!current.freshDownload||!current.superseded||!owned(current))return
            val page=repo.getFiles(cid=current.cid,limit=1,fcMix=1)
            session.requireValid()
            if(!page.isSuccess||!DirectoryScope.matches(current.cid,page.cid,page.path.lastOrNull()?.cid)||
                page.path.lastOrNull()?.name!=current.name||page.path.lastOrNull()?.pid!=current.parent||
                page.count!=0||page.fileBeanList.isNotEmpty())return
            beforeMutation()
            session.requireValid()
            val final=repo.getFiles(cid=current.cid,limit=1,fcMix=1)
            session.requireValid()
            if(!final.isSuccess||!DirectoryScope.matches(current.cid,final.cid,final.path.lastOrNull()?.cid)||
                final.path.lastOrNull()?.name!=current.name||final.path.lastOrNull()?.pid!=current.parent||
                final.count!=0||final.fileBeanList.isNotEmpty())return
            if(repo.delete(current.parent,current.cid).state){
                session.requireValid()
                store.remove(current)
                github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(current.parent)
                UnifiedLog.event("magnet","redownload_rejected_empty_recycled")
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet","redownload_rejected_cleanup_failed",error=e)}
    }
    private suspend fun prepareLocked(account:String,magnet:String,dest:String,beforeMutation:suspend ()->Unit={},replace:Boolean=false,resolvedName:String?=null,redownload:Boolean=false,onProgress:(Int,Int)->Unit={_,_->},oldCleanupKeys:List<String> = emptyList(),duplicateCheckPages:Int=0,explicitDestination:Boolean=false,classificationRules:List<OfflineClassificationRule> = emptyList()):PreviewRecord {
        val session=SessionGuard.capture(account)
        require(DirectoryScope.validId(dest)){"无效目标目录"}
        check(store.playedRoot(account)?.cid!=dest){"请勿把临时下载目标设置为已播放文件夹"}
        val hash=MagnetIdentity.hash(magnet)
        require(hash.isNotBlank()){"暂仅支持含有效 BTIH 的磁力链接"}
        check(redownload||store.batchReceipt(account,hash)?.outcome.let{it==null||it==BatchSubmitOutcome.REJECTED}){"批量任务尚未核实，禁止重复提交"}
        val previous=store.activeRecords(account).filter{it.hash==hash}
        if(previous.isNotEmpty()&&!replace){
            val item=previous.firstOrNull{it.parent==dest}?:previous.first()
            check(owned(item)){"旧目录无法确认，可通过重新下载恢复"}
            return item.copy(touched=System.currentTimeMillis()).also(store::put)
        }
        beforeMutation()
        session.requireValid()
        val magnetName=resolvedName?.takeIf{it.isNotBlank()} ?: MagnetIdentity.displayName(magnet)
        val customRule=if(explicitDestination)null else classificationRules.firstOrNull{it.valid()&&it.routeOnSubmit&&it.matches(magnetName,null)}
        val initialCategory=if(explicitDestination||customRule!=null||!layout.classifyTemp)null else store.manualCategory(account,"",hash)?:if(layout.defaultPreset&&hash in store.index.ltxHashes(account))TempCategoryPolicy.LTX else layout.tempCategory(magnet,magnetName)
        val parent=when{
            explicitDestination&&dest!="0"->verifyOfflineFolder(repo,account,dest).cid
            customRule!=null->verifyOfflineFolder(repo,account,customRule.targetCid).cid
            initialCategory==TempCategoryPolicy.LTX->cloud.tempCategory(account,layout,initialCategory).cid
            dest!="0"->verifyOfflineFolder(repo,account,dest).cid
            initialCategory!=null->cloud.tempCategory(account,layout,initialCategory).cid
            else->cloud.resolve(account,layout,CloudFolder.TEMP).cid
        }
        UnifiedLog.event("magnet",when(initialCategory){
            TempCategoryPolicy.LTX->"temp_category_ltx"
            TempCategoryPolicy.OTHER->"temp_category_other"
            TempCategoryPolicy.UNKNOWN->"temp_category_pending"
            else->"temp_category_disabled"
        })
        val name = "Y115-preview-${UUID.randomUUID().toString().take(12)}"
        val folder = repo.createFolder(parent, name)
        session.requireValid()
        check(folder.state && DirectoryScope.childFolder(parent,folder.cid,parent)) { "无法创建独立临时目录" }
        val time = System.currentTimeMillis()
        val record = PreviewRecord(account, UUID.randomUUID().toString(), hash, folder.cid, parent, name, time, time,magnetName=magnetName,
            superseded=replace,freshDownload=redownload,oldCleanupKeys=oldCleanupKeys,fixedDestination=explicitDestination||customRule!=null)
        // Journal the destination, but keep the previous active record until the new task is accepted.
        store.put(record)
        beforeMutation()
        session.requireValid()
        check(owned(record)){"无法验证新临时目录"}
        var result=repo.addManagedOfflineTask(listOf(magnet),record.cid,name)
        session.requireValid()
        if(redownload&&!result.first&&MagnetRoutePolicy.duplicateTaskError(result.second)){
            UnifiedLog.event("magnet","redownload_duplicate_detected")
            // A known rejection is safe to clean up, but a lost retry response is not.
            var rejected=true
            try{
                beforeMutation()
                val rows=store.index.cloudHistory(account,hash=hash)
                val oldRecords=store.records(account).filter{it.hash==hash&&it.key!=record.key}
                val localCompleted=rows.filter{it.type==OfflineTaskType.CompletedList&&it.task.status==2}
                val hasLocalProof=MagnetRoutePolicy.localTerminalEvidence(
                    localCompleted.isNotEmpty(),oldRecords.any{it.submitted&&it.completedProof})
                val terminal=if(hasLocalProof){
                    UnifiedLog.event("magnet","redownload_local_terminal_evidence",code=localCompleted.size)
                    localCompleted.map{PreviewTaskState(it.task,OfflineTaskType.CompletedList)}
                }else{
                    if(duplicateCheckPages==0){
                        UnifiedLog.event("magnet","redownload_history_fallback_disabled")
                        error("115提示任务已存在，但本地没有已完成凭证。请勾选本次允许历史补查后重试，或在离线任务中手动核实旧任务。")
                    }
                    UnifiedLog.event("magnet","redownload_history_fallback",code=duplicateCheckPages)
                    existingTasks(account,hash,onProgress=onProgress,maxPages=duplicateCheckPages,
                        requireComplete=false,includeFailed=true,allowShared=false,
                        typesOverride=listOf(OfflineTaskType.CompletedList,OfflineTaskType.FailedList))
                }
                session.requireValid()
                check(hasLocalProof||terminal.isNotEmpty()){"未在限定页数内找到旧任务，请提高补查页数或手动核实；未删除旧记录"}
                check(terminal.all{it.type==OfflineTaskType.FailedList||it.type==OfflineTaskType.CompletedList&&it.task.status==2}){"旧任务未确认结束，未删除记录"}
                // Preserve exact old destination evidence before deleting the history row.
                for(match in terminal.filter{it.type==OfflineTaskType.CompletedList}){
                    for(old in oldRecords.filter{it.cid==match.task.wpPathId||it.cid==match.task.fileId}){
                        if(!old.completedProof&&owned(old))store.markCompleted(old)
                    }
                }
                beforeMutation()
                val sign=repo.getOfflineSign().sign
                session.requireValid()
                check(sign.isNotBlank()){"无法获取离线授权"}
                requireInactiveForRedownload(account,hash,sign)
                session.requireValid()
                // Delete only the exact hash's task record, never its source files.
                val removed=repo.deleteOfflineTask(hashMapOf("hash[0]" to hash,"uid" to account,"sign" to sign,
                    "time" to (System.currentTimeMillis()/1000).toString(),"del_source_file" to "0"))
                session.requireValid()
                check(removed.state){"无法清除该磁力的旧离线记录："+removed.errorMsg.ifBlank{removed.error.ifBlank{removed.message}}}
                UnifiedLog.event("magnet","redownload_old_task_record_removed")
                beforeMutation()
                rejected=false
                result=repo.addManagedOfflineTask(listOf(magnet),record.cid,name)
                session.requireValid()
                rejected=!result.first&&MagnetRoutePolicy.duplicateTaskError(result.second)
                if(!result.first)error(result.second.ifBlank{"重新提交失败"})
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                UnifiedLog.event("magnet","redownload_recovery_failed",error=e)
                if(rejected)recycleRejectedDestination(record,beforeMutation)
                throw e
            }
        }
        check(result.first){result.second}
        val accepted=record.copy(submitted=true,superseded=false)
        if(replace)store.replaceActive(accepted)else store.put(accepted)
        store.queueLtxArchive(accepted)
        UnifiedLog.event("magnet",if(redownload)"redownload_submitted" else "managed_download_submitted")
        return accepted
    }
    /** One durable, page-bounded scan of the completed task; never scan the archive root. */
    private suspend fun resumeLtxScan(item:PreviewRecord,initial:FilesBean,allowMove:suspend ()->Boolean):LtxArchiveJournal{
        var state=store.ltxJournal(item)?:LtxArchiveJournal(listOf(LtxScanCursor(item.cid)))
        if(state.scanned)return state
        val session=SessionGuard.capture(item.account)
        repeat(6){
            if(state.queue.isEmpty()||!allowMove())return state
            val cursor=state.queue.first()
            val epoch=MagnetIndex.epoch()
            val page=if(cursor.cid==item.cid&&cursor.offset==0)initial else
                repo.getFiles(cid=cursor.cid,limit=200,offset=cursor.offset,fcMix=1)
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(cursor.cid,page.cid,page.path.lastOrNull()?.cid)&&epoch==MagnetIndex.epoch()){"LTX 目录响应或位置已变化"}
            check(page.path.any{it.cid==item.cid}){"LTX 子目录不属于当前任务"}
            val rows=page.fileBeanList
            val keys=rows.map{it.fileId.ifBlank{it.categoryId}}
            check(keys.all{DirectoryScope.validId(it)&&it!="0"}&&keys.distinct().size==keys.size&&keys.none{it in state.seenIds}){"LTX 分页重复或无效"}
            val children=mutableListOf<LtxScanCursor>()
            val videos=mutableListOf<PreviewEntry>()
            var positive=state.positive&&(layout.defaultPreset||state.files.any{layout.matchesPreset(it.path)})
            for(file in rows){
                val path=if(cursor.prefix.isBlank())file.name else cursor.prefix+"/"+file.name
                if(layout.matchesPreset(path))positive=true
                if(file.fileId.isBlank()){
                    check(DirectoryScope.childFolder(cursor.cid,file.categoryId,file.parentId)&&file.categoryId!=item.cid&&file.categoryId !in state.visited){"LTX 子目录无效"}
                    children.add(LtxScanCursor(file.categoryId,path))
                }else{
                    check(DirectoryScope.fileBelongs(cursor.cid,file.parentId,file.categoryId)){"LTX 文件归属异常"}
                    if(MagnetFilter.isVideo(file.name,file.isVideo==1))videos.add(PreviewEntry(file,cursor.cid,path))
                }
            }
            val nextOffset=cursor.offset+rows.size
            check(page.count>=0&&nextOffset<=page.count&&(rows.isNotEmpty()||nextOffset==page.count)){"LTX 分页不完整"}
            val remaining=state.queue.drop(1)+children
            val queue=if(nextOffset<page.count)listOf(cursor.copy(offset=nextOffset))+remaining else remaining
            val visited=if(nextOffset>=page.count)state.visited+cursor.cid else state.visited
            check(visited.size+queue.size<=200&&state.seenIds.size+keys.size<=5000){"LTX 任务超过安全扫描上限，保留待处理"}
            state=state.copy(queue=queue,visited=visited,seenIds=state.seenIds+keys,files=state.files+videos,
                positive=positive,scanned=queue.isEmpty())
            val archiveVideos=videos.filter{LtxArchivePolicy.accepts(it.file.size,it.file.name,it.file.isVideo==1,layout.ltxMinMb,layout.ltxMaxMb)}
            if(archiveVideos.isNotEmpty())store.index.recordScan(item.account,item.hash,item.cid,PreviewScan(archiveVideos,true),epoch)
            store.saveLtxJournal(item,state)
            if(state.scanned)return state
        }
        return state
    }

    /** Classify first; then archive bounded batches with persistent per-file progress. */
    suspend fun archiveCompletedLtx(item:PreviewRecord,allowMove:suspend ()->Boolean={true},onProgress:(Int,Int)->Unit={_,_->}):Boolean=submitLock.withLock{
        val current=store.latest(item)?:return@withLock false
        if(current.fixedDestination||!store.ltxArchivePending(current))return@withLock true
        if(!layout.classifyTemp||!current.submitted||!current.completedProof||current.superseded||!allowMove()||PreviewUse.busy())return@withLock false
        val manual=store.manualCategory(current.account,current.cid,current.hash)
        val resolved=store.index.resolvedLtx(current.account,current.hash)
        val knownPositive=manual==TempCategoryPolicy.LTX||layout.defaultPreset&&resolved==true||
            HistoryCategoryPolicy.positive(current,null,store.index.hasLtx(current.account,current.hash),layout)
        if(manual==TempCategoryPolicy.OTHER||(layout.defaultPreset&&resolved==false&&!knownPositive)){
            store.finishLtxArchive(current);return@withLock true
        }
        val session=SessionGuard.capture(current.account)
        val prior=store.ltxJournal(current)
        val needFirstPage=prior==null||(!prior.scanned&&prior.queue.firstOrNull()?.let{it.cid==current.cid&&it.offset==0}==true)
        val page=repo.getFiles(cid=current.cid,limit=if(needFirstPage)200 else 1,fcMix=1)
        session.requireValid()
        val last=page.path.lastOrNull()?:return@withLock false
        if(!page.isSuccess||last.cid!=current.cid||last.name!=current.name||
            !DirectoryScope.matches(current.cid,page.cid,last.cid)||current.name.startsWith("Y115-batch-",true))return@withLock false
        val root=page.path.firstOrNull{it.pid=="0"&&it.name==layout.root}?:return@withLock false
        val temp=page.path.firstOrNull{it.pid==root.cid&&it.name==layout.temp}?:return@withLock false
        if(last.pid!=temp.cid&&page.path.none{it.cid==last.pid&&it.pid==temp.cid&&it.name in layout.categoryDirectories()})return@withLock false
        val resumed=prior!=null
        var journal=if(!layout.archiveLtx&&knownPositive)LtxArchiveJournal(emptyList(),positive=true,scanned=true)
            else resumeLtxScan(current,page,allowMove)
        if(!journal.scanned||!allowMove()||PreviewUse.busy())return@withLock false
        val positive=knownPositive||(journal.positive&&(layout.defaultPreset||journal.files.any{layout.matchesPreset(it.path)}))||page.path.any{it.cid==last.pid&&it.pid==temp.cid&&it.name==layout.ltxLabel}
        if(!positive){store.finishLtxArchive(current);return@withLock true}
        if(layout.defaultPreset)store.observeLtx(current)
        val categoryTarget=if(page.path.any{it.cid==last.pid&&it.pid==temp.cid&&it.name==layout.ltxLabel})last.pid
            else cloud.tempCategory(current.account,layout,TempCategoryPolicy.LTX).cid
        session.requireValid()
        if(!allowMove()||PreviewUse.busy())return@withLock false
        if(last.pid!=categoryTarget){
            store.categoryUpdate(current,last.pid,false,current.magnetName,categoryTarget)
            val verified=kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
                session.requireValid()
                val moved=DirectoryRequestGuard.auxiliary{repo.move(mapOf("pid" to categoryTarget,"fid[0]" to current.cid))}
                session.requireValid()
                if(!moved.state)UnifiedLog.event("magnet","ltx_category_move_response_unconfirmed")
                val checkPage=repo.getFiles(cid=current.cid,limit=1,fcMix=1)
                session.requireValid()
                val path=checkPage.path.lastOrNull()
                val ok=checkPage.isSuccess&&path!=null&&path.cid==current.cid&&
                    DirectoryScope.matches(current.cid,checkPage.cid,path.cid)&&path.name==current.name&&path.pid==categoryTarget
                if(ok){
                    store.categoryUpdate(current,categoryTarget,true,current.magnetName,null)
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(last.pid)
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(categoryTarget)
                }
                ok
            }
            if(!verified)return@withLock false
        }else store.categoryUpdate(current,categoryTarget,true,current.magnetName,null)
        if(!layout.archiveLtx){store.finishLtxArchive(current);return@withLock true}
        val eligible=journal.files.filter{LtxArchivePolicy.accepts(it.file.size,it.file.name,it.file.isVideo==1,layout.ltxMinMb,layout.ltxMaxMb)&&
            DirectoryScope.validId(it.file.fileId)&&it.file.fileId!="0"&&it.file.pickCode.isNotBlank()}
        val selected=eligible.filter{it.file.fileId !in journal.done}
        onProgress(eligible.count{it.file.fileId in journal.done},eligible.size)
        if(selected.isEmpty()){store.finishLtxArchive(current,layout);return@withLock true}
        val target=cloud.ltxArchive(current.account,layout).cid
        session.requireValid()
        val original=store.index.tracked(current.account,"temp",current.hash).associateBy{it.fileId}
        val budget=kotlinx.coroutines.currentCoroutineContext()[DirectoryBudget]
        fun remaining()=budget?.remaining()?:Int.MAX_VALUE
        // Keep room for the write and its authoritative FID verification.
        fun prepareBudget(){if(remaining()<=3)throw LtxPreparationDeferred()}
        suspend fun info(id:String):FileInfo{
            prepareBudget()
            val value=DirectoryRequestGuard.auxiliary{repo.getFileInfo(id)}
            session.requireValid()
            return value
        }
        fun parentOf(value:FileInfo,id:String)=value.paths.lastOrNull{it.fileId!=id}?.fileId.orEmpty()
        fun complete(id:String){
            journal=journal.copy(done=journal.done+id,sent=journal.sent-id,conflicts=journal.conflicts.orEmpty()-id)
            store.saveLtxJournal(current,journal)
            onProgress(eligible.count{it.file.fileId in journal.done},eligible.size)
        }
        fun verified(file:FileBean,live:FileInfo){
            try{
                store.index.confirmLtxVideo(current.account,current.hash,current.cid,target,file.copy(name=live.fileName,sha1=live.sha1.ifBlank{file.sha1},size=live.size.takeIf{it.toLongOrNull()?.let{n->n>0}==true}?:file.size),layout.ltxMinMb)
            }catch(e:Exception){
                UnifiedLog.event("magnet","ltx_link_persist_failed",error=e)
                throw e
            }
            LtxDestinationNames.confirm(current.account,target,file.copy(name=live.fileName,parentId=target,categoryId=target))
            complete(file.fileId)
            UnifiedLog.event("magnet","ltx_file_move_verified")
        }
        // Only called after the server explicitly rejects the move due to a name conflict.
        suspend fun named(name:String):List<FileBean>{
            LtxDestinationNames.ensure(repo,current.account,target,allowMove,{prepareBudget()})
            return LtxDestinationNames.matches(current.account,target,name)?:throw LtxPreparationDeferred()
        }
        suspend fun directMove(entry:PreviewEntry,file:FileBean):Boolean{
            prepareBudget()
            if(!allowMove()||PreviewUse.busy())throw DirectoryScanStopped("LTX 移动已暂停")
            session.requireValid()
            journal=journal.copy(sent=journal.sent+file.fileId)
            store.saveLtxJournal(current,journal)
            UnifiedLog.event("magnet","ltx_direct_move_start")
            val moved=kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
                session.requireValid()
                LtxDestinationNames.expectMove(current.account,target,listOf(file.copy(parentId=target,categoryId=target)))
                try{
                    val response=DirectoryRequestGuard.auxiliary{repo.move(mapOf("pid" to target,"fid[0]" to file.fileId))}
                    session.requireValid()
                    if(!response.state&&LtxConflictPolicy.isNameConflict(response.error+" "+response.errorMsg+" "+response.message))
                        LtxDestinationNames.rejectExpectedMove(current.account,target)
                    if(response.state){
                        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(entry.parent)
                        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target)
                        UnifiedLog.event("magnet","ltx_batch_sent",code=1)
                    }
                    response
                }finally{LtxDestinationNames.finishExpectedMove(current.account,target)}
            }
            // A success response (or an ambiguous failure after a completed move)
            // is not proof until the original FID/pickcode is found at the target.
            var live=DirectoryRequestGuard.auxiliary{repo.getFileInfo(file.fileId)}
            session.requireValid()
            // Allow a short, bounded propagation window, never resubmit the move here.
            if(moved.state&&(live.pickCode!=file.pickCode||live.fileName.isBlank()||parentOf(live,file.fileId)!=target)&&remaining()>3&&allowMove()){
                kotlinx.coroutines.delay(1200)
                if(allowMove()&&!PreviewUse.busy())live=info(file.fileId)
            }
            if(live.pickCode!=file.pickCode||live.fileName.isBlank()){
                UnifiedLog.event("magnet","ltx_verify_identity_pending")
                throw DirectoryScanStopped("LTX 移动后文件身份待核实")
            }
            val parent=parentOf(live,file.fileId)
            if(parent==target){
                verified(file,live)
                return true
            }
            if(moved.state){
                LtxDestinationNames.invalidate(current.account,target)
                UnifiedLog.event("magnet","ltx_file_move_unverified")
                throw DirectoryScanStopped("LTX 移动已提交，位置尚未核实")
            }
            val message=moved.error+" "+moved.errorMsg+" "+moved.message
            if(!LtxConflictPolicy.isNameConflict(message)){
                UnifiedLog.event("magnet","ltx_direct_move_rejected")
                throw DirectoryScanStopped("LTX 移动未完成，保留原文件及断点")
            }
            check(parent==entry.parent&&live.paths.any{it.fileId==current.cid}){"LTX 冲突后源文件位置变化"}
            journal=journal.copy(sent=journal.sent-file.fileId,conflicts=journal.conflicts.orEmpty()+file.fileId)
            store.saveLtxJournal(current,journal)
            UnifiedLog.event("magnet","ltx_move_name_conflict")
            return false
        }
        val mode=LtxConflictPolicy.normalize(layout.ltxConflict)
        for(entry in selected.sortedByDescending{it.file.fileId in journal.sent||it.file.fileId in journal.conflicts.orEmpty()}){
            if(remaining()<=4)break
            try{
                if(!allowMove()||PreviewUse.busy())return@withLock false
                session.requireValid()
                var file=entry.file
                // Always verify a resumed mutation before attempting another one.
                if(resumed||file.fileId in journal.sent||file.fileId in journal.conflicts.orEmpty()){
                    val live=info(file.fileId)
                    if(live.pickCode!=file.pickCode||live.fileName.isBlank()){
                        UnifiedLog.event("magnet","ltx_resume_identity_pending")
                        throw DirectoryScanStopped("LTX 源文件身份待核实")
                    }
                    val parent=parentOf(live,file.fileId)
                    if(parent==target){verified(file,live);continue}
                    if(parent!=entry.parent||live.paths.none{it.fileId==current.cid}){
                        UnifiedLog.event("magnet","ltx_resume_location_pending")
                        throw DirectoryScanStopped("LTX 源文件位置变化，保留待处理")
                    }
                    file=file.copy(name=live.fileName,sha1=live.sha1.ifBlank{file.sha1},size=live.size.ifBlank{file.size})
                }
                val known=original[file.fileId]
                if(known==null||known.pickCode!=file.pickCode){
                    store.index.recordScan(current.account,current.hash,current.cid,PreviewScan(listOf(PreviewEntry(file,entry.parent,entry.path)),true),MagnetIndex.epoch())
                }
                if(known?.pickCode!=file.pickCode&&!store.index.hasExactProvenance(current.account,current.hash,file.fileId,file.pickCode)){
                    UnifiedLog.event("magnet","ltx_source_provenance_missing")
                    throw DirectoryScanStopped("LTX 文件关联尚未保存")
                }
                // Ordinary files take the direct move path, without searching/listing the archive.
                if(file.fileId !in journal.conflicts.orEmpty()&&directMove(entry,file))continue
                if(!allowMove()||PreviewUse.busy())return@withLock false
                if(mode==LtxConflictPolicy.SKIP){
                    // Respect the explicit skip policy, without treating it as a verified move.
                    UnifiedLog.event("magnet","ltx_name_conflict_skipped")
                    error("LTX 同名冲突：已按设置保留源文件，待处理")
                }
                if(mode==LtxConflictPolicy.SMART){
                    val matches=named(file.name)
                    val sourceSha=file.sha1.ifBlank{info(file.fileId).sha1}
                    val sameSize=matches.filter{it.fileId.isNotBlank()&&it.pickCode.isNotBlank()&&it.size.toLongOrNull()==file.size.toLongOrNull()}
                    val duplicate=sameSize.firstOrNull{other->
                        LtxConflictPolicy.sameContent(sourceSha,other.sha1.ifBlank{info(other.fileId).sha1},file.size,other.size)
                    }
                    if(duplicate!=null){
                        val live=info(duplicate.fileId)
                        if(live.pickCode==duplicate.pickCode&&parentOf(live,duplicate.fileId)==target&&
                            LtxConflictPolicy.sameContent(sourceSha,live.sha1,file.size,live.size)){
                            store.index.confirmLtxVideo(current.account,current.hash,current.cid,target,duplicate.copy(name=live.fileName,sha1=live.sha1,size=live.size.takeIf{it.toLongOrNull()?.let{n->n>0}==true}?:duplicate.size),layout.ltxMinMb,sourceFile=file)
                            complete(file.fileId)
                            UnifiedLog.event("magnet","ltx_duplicate_linked")
                            continue
                        }
                    }
                }
                // Only an explicit conflict can reach this branch. Candidate names are
                // checked against the exact target index, then the source FID is renamed.
                var resolved=false
                for(attempt in 1..8){
                    if(!allowMove()||PreviewUse.busy())return@withLock false
                    val candidate=LtxConflictPolicy.candidate(entry.file.name,current.hash,mode,attempt)
                    if(named(candidate).isNotEmpty())continue
                    if(file.name!=candidate){
                        prepareBudget()
                        session.requireValid()
                        val renamed=DirectoryRequestGuard.auxiliary{repo.rename(RenameBean(file.fileId,candidate).toRequestBody())}
                        session.requireValid()
                        if(!renamed.state){
                            val message=renamed.error+" "+renamed.errorMsg+" "+renamed.message
                            if(LtxConflictPolicy.isNameConflict(message))continue
                            error("LTX 冲突重命名未完成，保留断点")
                        }
                        file=file.copy(name=candidate)
                        UnifiedLog.event("magnet","ltx_conflict_renamed")
                    }
                    if(directMove(entry,file)){resolved=true;break}
                    // The server reported another conflict; refresh the index for a fresh candidate.
                    LtxDestinationNames.invalidate(current.account,target)
                }
                if(!resolved)error("LTX 同名冲突尚未解决，保留待处理")
            }catch(e:LtxPreparationDeferred){break}
        }
        if(selected.any{it.file.fileId !in journal.done})return@withLock false
        store.finishLtxArchive(current,layout)
        true
    }
    /** Reclassify only completed, app-owned tasks. Move the whole directory to preserve all file IDs. */
    suspend fun reconcileCompletedCategory(item:PreviewRecord,state:PreviewTaskState,scan:PreviewScan?=null,
        allowMove:suspend ()->Boolean={true}):PreviewRecord=submitLock.withLock{
        val current=store.latest(item)?:return@withLock item
        if(current.fixedDestination||!layout.classifyTemp||current.classificationVerified||!allowMove()||PreviewUse.videoBusy())return@withLock current
        // The pending LTX pipeline owns both folder classification and video extraction.
        if(store.ltxArchivePending(current)&&(layout.defaultPreset&&store.index.resolvedLtx(current.account,current.hash)==true||
            HistoryCategoryPolicy.positive(current,state.task,store.index.hasLtx(current.account,current.hash),layout)))return@withLock current
        val task=state.task
        if(state.type!=OfflineTaskType.CompletedList||task.status!=2||!task.infoHash.equals(current.hash,true)||
            (task.wpPathId!=current.cid&&task.fileId!=current.cid)||!current.name.startsWith("Y115-preview-"))return@withLock current
        val session=SessionGuard.capture(current.account)
        // Read one page of the exact completed directory; the breadcrumb proves ancestry.
        val page=repo.getFiles(cid=current.cid,limit=200,fcMix=1)
        session.requireValid()
        val last=page.path.lastOrNull()
        if(last==null||!page.isSuccess||!DirectoryScope.matches(current.cid,page.cid,last.cid)||last.name!=current.name)return@withLock current
        val actual=last.pid
        if(actual!=current.parent&&actual!=current.pendingCategoryParent)return@withLock current
        val temp=page.path.firstOrNull{entry->entry.name==layout.temp&&page.path.any{root->root.cid==entry.pid&&root.name==layout.root&&root.pid=="0"}}?:return@withLock current
        if(actual!=temp.cid&&page.path.none{it.cid==actual&&it.pid==temp.cid&&it.name in layout.categoryDirectories()})return@withLock current
        val names=page.fileBeanList.map{it.name}+scan?.files.orEmpty().map{it.path}
        val positive=HistoryCategoryPolicy.positive(current,task,current.hash in store.index.ltxHashes(current.account),layout)||names.any{layout.matchesPreset(it)}
        if(positive)store.index.recordLtx(current.account,current.hash,listOf(task.name)+names+listOfNotNull(current.magnetName))
        val manual=store.manualCategory(current.account,current.cid,current.hash)
        if(manual!=null||!positive)return@withLock current
        val category=TempCategoryPolicy.LTX
        val target=cloud.tempCategory(current.account,layout,category)
        session.requireValid()
        if(!allowMove()||PreviewUse.videoBusy())return@withLock current
        if(target.cid==actual){
            UnifiedLog.event("magnet","temp_category_verified_"+if(category==TempCategoryPolicy.LTX)"ltx" else "other")
            return@withLock store.categoryUpdate(current,actual,true,task.name,null)
        }
        if(!allowMove()||PreviewUse.videoBusy())return@withLock current
        // Journal target before issuing the move, so an interrupted response can be recovered by CID.
        store.categoryUpdate(current,current.parent,false,task.name,target.cid)
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
            session.requireValid()
            val result=repo.move(mapOf("pid" to target.cid,"fid[0]" to current.cid))
            session.requireValid()
            if(!result.state)UnifiedLog.event("magnet","temp_category_move_response_unconfirmed")
            val verified=repo.getFiles(cid=current.cid,limit=1,fcMix=1)
            session.requireValid()
            val path=verified.path.lastOrNull()
            if(path==null||!verified.isSuccess||!DirectoryScope.matches(current.cid,verified.cid,path.cid)||
                path.name!=current.name||path.pid!=target.cid){
                UnifiedLog.event("magnet","temp_category_move_unconfirmed")
                return@withContext store.latest(current)?:current
            }
            val updated=store.categoryUpdate(current,target.cid,true,task.name,null)
            github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(actual)
            github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target.cid)
            UnifiedLog.event("magnet","temp_category_moved_"+if(category==TempCategoryPolicy.LTX)"ltx" else "other")
            updated
        }
    }
    /** Explicit history fallback: only exact completed resource IDs, never name guesses. */
    suspend fun findReverseMagnetHistory(account:String,id:String,isFolder:Boolean,pickCode:String="",maxPages:Int=3):List<PreviewStore.ReverseMagnet>{
        require(DirectoryScope.validId(id)&&id!="0")
        val session=SessionGuard.capture(account)
        val sign=repo.getOfflineSign().sign
        check(sign.isNotBlank()){"无法读取云下载历史"}
        val receipts=store.batchReceipts(account)
        val seen=mutableSetOf<List<String>>()
        for(page in 1..maxPages.coerceIn(1,20)){
            session.requireValid()
            val response=repo.getOfflineTaskList(account,sign,page,OfflineTaskType.CompletedList)
            session.requireValid()
            check(response.state){"历史查询失败"}
            val done=MagnetRoutePolicy.pageFinished(page,response.page,response.pageCount,response.tasks.size)
            if(response.tasks.isNotEmpty())check(seen.add(response.tasks.map{it.infoHash+":"+it.fileId}.sorted())){"历史分页重复"}
            for(task in response.tasks){
                val hash=task.infoHash.lowercase(java.util.Locale.ROOT)
                if(task.status!=2||task.fileId!=id||receipts.any{it.root==id}||
                    !hash.matches(Regex("[0-9a-f]{40}")))continue
                store.index.rememberReverseTask(account,id,hash,task.name)
                store.index.recordLtx(account,hash,listOf(task.name))
            }
            if(done)break
        }
        return store.reverseMagnets(account,id,isFolder,pickCode)
    }
    /** Explicit single-folder operation. No history lookup or sibling directory traversal. */
    private suspend fun moveCheckedOther(account:String,cid:String,name:String,actual:String,target:String,record:PreviewRecord?,session:SessionGuard,allowMove:suspend ()->Boolean):FolderCategoryResult{
        session.requireValid();check(allowMove()&&!PreviewUse.busy()){"分类已暂停"}
        if(record!=null)store.categoryUpdate(record,actual,false,record.magnetName,target)
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
            session.requireValid();DirectoryRequestGuard.auxiliary{repo.move(mapOf("pid" to target,"fid[0]" to cid))};session.requireValid()
            val after=repo.getFiles(cid=cid,limit=1,fcMix=1);session.requireValid();val last=after.path.lastOrNull()
            check(after.isSuccess&&last!=null&&last.pid==target&&last.name==name&&DirectoryScope.matches(cid,after.cid,last.cid)){"移动到其他未核实"}
            if(record!=null)store.categoryUpdate(record,target,true,record.magnetName,null)
            github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(actual)
            github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target)
        }
        UnifiedLog.event("magnet","category_confirmed_non_ltx")
        return FolderCategoryResult(category=TempCategoryPolicy.OTHER,moved=true)
    }
    /** Only the selected task subtree; save each page and resume under the same bounded request budget. */
    private suspend fun inspectCategoryEvidence(account:String,cid:String,name:String,parent:String,scope:String,expectedHash:String,allowMove:suspend ()->Boolean):CategoryEvidence{
        val session=SessionGuard.capture(account)
        var state=store.categoryEvidence(account,cid,scope)?.takeIf{it.parent==parent&&it.name==name&&System.currentTimeMillis()-it.started<24L*60*60*1000}
            ?:CategoryEvidenceScan(listOf(LtxScanCursor(cid)),parent,name)
        fun incomplete():CategoryEvidence{store.clearCategoryEvidence(account,cid,scope);return CategoryEvidence.INCOMPLETE}
        repeat(6){
            if(state.queue.isEmpty()){store.clearCategoryEvidence(account,cid,scope);return CategoryEvidence.NEGATIVE}
            if(!allowMove()||PreviewUse.busy())throw DirectoryScanStopped("分类内容检查已暂停")
            val cursor=state.queue.first()
            val page=repo.getFiles(cid=cursor.cid,limit=200,offset=cursor.offset,fcMix=1,order="file_name",asc=1)
            session.requireValid()
            val path=page.path
            val root=path.firstOrNull{it.cid==cid}
            if(!page.isSuccess||!DirectoryScope.matches(cursor.cid,page.cid,path.lastOrNull()?.cid)||root?.pid!=parent||root?.name!=name)return incomplete()
            val rows=page.fileBeanList
            val keys=rows.map{if(it.fileId.isNotBlank())"f:"+it.fileId else "d:"+it.categoryId}
            val next=cursor.offset+rows.size
            if(page.count<0||next>page.count||(state.total!=null&&state.total!=page.count)||(rows.isEmpty()&&next<page.count)||keys.distinct().size!=keys.size||keys.any{it in state.seen})return incomplete()
            val children=mutableListOf<LtxScanCursor>()
            var positive=false
            for(row in rows){
                if(row.fileId.isBlank()){
                    if(!DirectoryScope.childFolder(cursor.cid,row.categoryId,row.parentId)||row.categoryId==cid||row.categoryId in state.visited||state.queue.any{it.cid==row.categoryId})return incomplete()
                    children.add(LtxScanCursor(row.categoryId))
                }else if(!DirectoryScope.validId(row.fileId)||row.fileId=="0"||!DirectoryScope.fileBelongs(cursor.cid,row.parentId,row.categoryId))return incomplete()
                if(layout.matchesPreset(row.name))positive=true
                if(row.fileId.isNotBlank()&&row.pickCode.isNotBlank()){
                    val linked=store.index.reverseHashes(account,row.fileId,false,row.pickCode)
                    if(linked.size==1&&(expectedHash.isBlank()||linked.single()==expectedHash)&&store.index.hasLtx(account,linked.single())){
                        positive=true;UnifiedLog.event("magnet","category_exact_file_ltx_evidence")
                    }
                }
            }
            if(positive){store.clearCategoryEvidence(account,cid,scope);UnifiedLog.event("magnet","category_recursive_ltx_found");return CategoryEvidence.POSITIVE}
            val rest=state.queue.drop(1)+children
            val queue=if(next<page.count)listOf(cursor.copy(offset=next))+rest else rest
            val visited=if(next>=page.count)state.visited+cursor.cid else state.visited
            if(visited.size+queue.size>200||state.seen.size+keys.size>5000)return incomplete()
            state=state.copy(queue=queue,visited=visited,seen=state.seen+keys,total=if(next<page.count)page.count else null)
            store.saveCategoryEvidence(account,cid,scope,state)
        }
        if(state.queue.isEmpty()){store.clearCategoryEvidence(account,cid,scope);return CategoryEvidence.NEGATIVE}
        if(scope=="single")return CategoryEvidence.INCOMPLETE
        throw DirectoryScanStopped("分类内容分段检查，继续下一批")
    }
    suspend fun classifySelectedFolder(account:String,cid:String,name:String,category:String?,expectedParent:String?=null,allowMove:suspend ()->Boolean={true},scheduleArchive:Boolean=true,recheckManual:Boolean=false,evidenceScope:String="single"):FolderCategoryResult=submitLock.withLock{
        check(layout.classifyTemp){"分类规则已关闭"}
        require(DirectoryScope.validId(cid)&&cid!="0")
        val session=SessionGuard.capture(account)
        layout.validate()
        check(allowMove()&&!PreviewUse.busy()){"请先结束播放或传输"}
        val page=repo.getFiles(cid=cid,limit=1,fcMix=1)
        session.requireValid()
        val last=page.path.lastOrNull()?:error("无法核实目录")
        check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,last.cid)&&last.name==name){"文件夹已变化"}
        val ancestors=page.path
        val temp=ancestors.firstOrNull{it.name==layout.temp&&ancestors.any{root->root.cid==it.pid&&root.name==layout.root&&root.pid=="0"}}?:error("不在Y115临时目录")
        val actual=last.pid
        check(expectedParent==null||actual==expectedParent){"文件夹已移动，请刷新列表后重选"}
        check(cid!=temp.cid&&ancestors.indexOfFirst{it.cid==cid}>ancestors.indexOfFirst{it.cid==temp.cid}){"仅支持临时目录内部"}
        val direct=actual==temp.cid||ancestors.any{it.cid==actual&&it.pid==temp.cid&&it.name in layout.categoryDirectories()}
        check(!(actual==temp.cid&&name in layout.categoryDirectories())){"分类容器只检查内部任务，不整体移动"}
        val existingRecord=store.activeRecords(account).firstOrNull{it.cid==cid&&it.name==name}
        check(!name.startsWith("Y115-batch-",true)&&store.batchReceipts(account).none{it.root==cid}){"旧共用批次目录不支持整体分类，文件保留原位"}
        val record=if(existingRecord?.completedProof!=true)
            store.recoverLtxRecord(account,cid,name,actual)?:existingRecord else existingRecord
        val reverse=store.reverseMagnets(account,cid,true)
        check(reverse.size<=1){"该文件夹关联多个磁力，不能整体自动分类"}
        val match=reverse.singleOrNull()
        // Nested directories may be shared batch children. Moving them requires exact completed CID evidence.
        val independent=direct||record?.let{it.cid==cid&&it.submitted&&it.completedProof}==true
        val hash=match?.hash?:record?.hash.orEmpty()
        val manual=store.manualCategory(account,cid,hash)
        val alreadyLtx=ancestors.any{it.cid==actual&&it.pid==temp.cid&&it.name==layout.ltxLabel}
        val selected=if(category!=null)category else {
            if(alreadyLtx&&manual!=TempCategoryPolicy.OTHER){
                if(layout.archiveLtx&&layout.classifyTemp){
                    if(record!=null){if(scheduleArchive)store.enqueueExistingLtx(record,layout=layout)}
                    else UnifiedLog.event("magnet","ltx_existing_no_record")
                }
                return@withLock FolderCategoryResult(skipped=CategorySkip.ALREADY_LTX)
            }
            // Every exact magnet title is independent positive evidence. Do not let a preferred
            // display title hide an LTX marker in a different locally confirmed title.
            val exactHistory=store.index.cloudHistory(account,resource=cid,completedOnly=true).map{it.task}
                .filter{it.status==2&&it.fileId==cid&&it.wpPathId!=cid&&(hash.isBlank()||it.infoHash.equals(hash,true))}
            val titleCandidates=buildList<String>{
                match?.name?.let{add(it)}
                record?.magnetName?.let{add(it)}
                if(hash.isNotBlank()){
                    store.categoryCachedTitle(account,hash)?.let{add(it)}
                    store.index.reverseTasks(account,cid).filter{it.hash.equals(hash,true)}.mapNotNullTo(this){it.name}
                    store.index.cloudHistory(account,hash=hash).mapTo(this){it.task.name}
                }
                exactHistory.mapTo(this){it.name}
            }
            val magnetPositive=titleCandidates.any{layout.matchesPreset(it)}
            var positive=magnetPositive||(layout.defaultPreset&&(match?.category==TempCategoryPolicy.LTX||record?.observedLtx==true||store.index.hasLtx(account,hash)))||(!name.startsWith("Y115-preview-",true)&&layout.matchesPreset(name))
            if(magnetPositive)UnifiedLog.event("magnet","category_magnet_title_ltx")
            if(!positive){
                when(inspectCategoryEvidence(account,cid,name,actual,evidenceScope,hash,allowMove)){
                    CategoryEvidence.POSITIVE->positive=true
                    CategoryEvidence.NEGATIVE->{
                        // Full negative content scan plus exact completed magnet identity and a real title.
                        val knownTitle=titleCandidates.any{MagnetTitlePolicy.valid(hash,it)!=null}
                        if(independent&&hash.isNotBlank()&&knownTitle&&(record?.completedProof==true||exactHistory.any{it.infoHash.equals(hash,true)})){
                            if(manual!=null&&!recheckManual)return@withLock FolderCategoryResult(skipped=CategorySkip.MANUAL)
                            val target=cloud.tempCategory(account,layout.copy(classifyTemp=true),TempCategoryPolicy.OTHER)
                            if(actual==target.cid)return@withLock FolderCategoryResult(category=TempCategoryPolicy.OTHER)
                            // Leave automatic demotion of an existing LTX classification disabled.
                            if(!alreadyLtx)return@withLock moveCheckedOther(account,cid,name,actual,target.cid,record,session,allowMove)
                        }
                    }
                    CategoryEvidence.INCOMPLETE->UnifiedLog.event("magnet","category_recursive_incomplete")
                }
            }
            if(!positive)return@withLock FolderCategoryResult(skipped=CategorySkip.NO_LTX_EVIDENCE)
            if(manual!=null&&!recheckManual)return@withLock FolderCategoryResult(skipped=CategorySkip.MANUAL)
            if(!independent)return@withLock FolderCategoryResult(skipped=CategorySkip.NO_LTX_EVIDENCE)
            if(record!=null&&layout.defaultPreset)store.observeLtx(record)
            if(hash.isNotBlank()&&layout.defaultPreset)store.index.recordLtx(account,hash,titleCandidates+listOf("LTX"))
            store.clearCategoryEvidence(account,cid,evidenceScope)
            TempCategoryPolicy.LTX
        }
        require(selected in TempCategoryPolicy.categories)
        check(independent){"子目录缺少独立磁力完成凭证，已检查但保留原位"}
        val target=cloud.tempCategory(account,layout.copy(classifyTemp=true),selected)
        session.requireValid()
        check(allowMove()&&!PreviewUse.busy()){"分类条件已变化"}
        if(actual!=target.cid){
            if(record!=null)store.categoryUpdate(record,actual,false,record.magnetName,target.cid)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
                session.requireValid()
                val result=repo.move(mapOf("pid" to target.cid,"fid[0]" to cid))
                session.requireValid()
                val after=repo.getFiles(cid=cid,limit=1,fcMix=1)
                session.requireValid()
                val path=after.path.lastOrNull()
                check(after.isSuccess&&DirectoryScope.matches(cid,after.cid,path?.cid)&&path?.pid==target.cid&&path?.name==name){"移动未核实，请检查网盘"}
                if(!result.state)UnifiedLog.event("magnet","manual_category_response_unconfirmed")
                if(record!=null)store.categoryUpdate(record,target.cid,true,record.magnetName,null)
                github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(actual)
                github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target.cid)
            }
        }else if(record!=null)store.categoryUpdate(record,actual,true,record.magnetName,null)
        session.requireValid()
        if(category!=null&&category!=TempCategoryPolicy.UNKNOWN){
            store.setManualCategory(account,cid,hash,category)
        }else if(recheckManual&&manual==TempCategoryPolicy.OTHER&&selected==TempCategoryPolicy.LTX){
            // Change only this directory's override, after its new location was verified.
            store.setManualCategory(account,cid,null,TempCategoryPolicy.LTX)
        }
        if(selected==TempCategoryPolicy.LTX&&layout.classifyTemp&&layout.archiveLtx){
            if(record!=null){if(scheduleArchive)store.enqueueExistingLtx(record,layout=layout)}
            else UnifiedLog.event("magnet","ltx_existing_no_record")
        }
        UnifiedLog.event("magnet","manual_category_done")
        FolderCategoryResult(category=selected,moved=actual!=target.cid)
    }
    /** Explicit local-first backfill; only list the configured temporary LTX category, never other roots. */
    suspend fun queueExistingLtx(account:String,allowMove:suspend ()->Boolean={true},onProgress:(String)->Unit={}):String=submitLock.withLock{
        check(layout.classifyTemp&&layout.archiveLtx&&allowMove()){"LTX 归档未启用或当前无法操作"}
        val session=SessionGuard.capture(account)
        val temp=existingManagedFolder(account,CloudFolder.TEMP)?:return@withLock "临时目录不存在或未核实"
        val category=cloud.tempCategory(account,layout,TempCategoryPolicy.LTX).cid
        session.requireValid()
        val records=store.activeRecords(account).associateBy{it.cid}
        var offset=0
        var queued=0
        var skipped=0
        val seen=mutableSetOf<String>()
        repeat(20){
            if(!allowMove())return@withLock "已登记 $queued 个，跳过 $skipped 个；已暂停"
            val page=repo.getFiles(cid=category,limit=200,offset=offset,fcMix=1)
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(category,page.cid,page.path.lastOrNull()?.cid)&&page.path.lastOrNull()?.pid==temp){"LTX 临时目录核实失败"}
            val rows=page.fileBeanList
            for(file in rows){
                if(file.fileId.isNotBlank()) {skipped++;continue}
                check(DirectoryScope.childFolder(category,file.categoryId,file.parentId)&&seen.add(file.categoryId)){"LTX 目录分页重复或归属异常"}
                val record=records[file.categoryId]
                if(record!=null&&record.name==file.name&&!store.ltxArchiveCompleted(record,layout)&&store.enqueueExistingLtx(record,layout=layout))queued++ else skipped++
            }
            offset+=rows.size
            onProgress("已检查 $offset / ${page.count}；已登记 $queued；待核实或跳过 $skipped")
            if(offset>=page.count)return@withLock "已登记 $queued 个归档任务；待核实或跳过 $skipped 个。后台按请求预算继续处理。"
            check(rows.isNotEmpty()){"LTX 目录分页不完整"}
        }
        "已登记 $queued 个，跳过 $skipped 个；达到本轮扫描上限"
    }
    data class CategoryRepair(val cid:String,val name:String,val parent:String,val evidence:String,
        val target:String=TempCategoryPolicy.LTX,val key:String="",val hash:String="")
    /** Local-first repair. Preview never enumerates cloud directories unless explicitly requested. */
    enum class RepairReason(val label:String,val unknown:Boolean=false){
        CANDIDATE("需要修复"), ALREADY("已在正确分类"), MANUAL("手动分类，已保留"),
        NON_LTX("上次完整内容检查未发现 LTX"), MISSING_HISTORY("缺少下载完成凭据",true),
        NO_EVIDENCE("LTX 分类证据不足",true), CONTENT_LIMIT("本轮内容检查额度已用完",true),
        CONTENT_INCOMPLETE("文件夹内容不完整",true), DIRECTORY_FAILED("目录接口请求失败",true),
        DIRECTORY_MISSING("目录已不存在"), DIRECTORY_RESPONSE("目录接口返回异常",true),
        DIRECTORY_PATH("目录路径缺失",true), DIRECTORY_ID("目录 CID 不一致",true), DIRECTORY_NAME("目录名称已变化",true),
        RECORD_CHANGED("本地任务记录已变化",true), OUTSIDE_TEMP("不在临时目录"),
        PARENT_CHANGED("目录位置已变化",true), MOVE_UNCONFIRMED("移动结果待核实",true),
        MOVED("成功移动")
    }
    data class RepairDetail(val cid:String,val name:String,val hash:String,val reason:RepairReason,val explanation:String?=null)
    data class CategoryRepairProgress(
        val stage:String,val total:Int=0,val processed:Int=0,val candidates:Int=0,
        val inspected:Int=0,val moved:Int=0,val already:Int=0,val skipped:Int=0,
        val historyPage:Int=0,val historyPages:Int=0,val current:String="",
        val reasons:Map<RepairReason,Int> = emptyMap()
    ){
        val summary:String get()="已处理 $processed / $total · 候选 $candidates · 内容检查 $inspected"+
            reasons.entries.joinToString(""){" · "+it.key.label+" "+it.value}
    }
    suspend fun previewPreciseCategoryRepair(account:String,useLocal:Boolean=true,historyPages:Int=0,inspectUnknown:Boolean=false,
        allowMove:suspend ()->Boolean={true},onStatus:(CategoryRepairProgress)->Unit={},onProgress:(String)->Unit={},
        onlyCids:Set<String>?=null,onDetail:(RepairDetail)->Unit={}):List<CategoryRepair> =
        categoryService.previewPreciseCategoryRepair(account,useLocal,historyPages,inspectUnknown,allowMove,onStatus,onProgress,onlyCids,onDetail)
    suspend fun applyPreciseCategoryRepair(account:String,plan:List<CategoryRepair>,allowMove:suspend ()->Boolean={true},
        onStatus:(CategoryRepairProgress)->Unit={},onProgress:(String)->Unit={},onDetail:(RepairDetail)->Unit={}):Int =
        categoryService.applyPreciseCategoryRepair(account,plan,allowMove,onStatus,onProgress,onDetail)
    suspend fun previewCategoryRepair(account:String,allowMove:suspend ()->Boolean={true},
        onProgress:(String)->Unit={},knownOnly:Boolean=true,historyPages:Int=3,maxRecords:Int=30,
        includeVerified:Boolean=true,minCreated:Long=0L):List<CategoryRepair> =
        categoryService.previewCategoryRepair(account,allowMove,onProgress,knownOnly,historyPages,maxRecords,includeVerified,minCreated)
    suspend fun applyCategoryRepair(account:String,plan:List<CategoryRepair>,allowMove:suspend ()->Boolean={true}):Int =
        categoryService.applyCategoryRepair(account,plan,allowMove)
    suspend fun reconcileCategories(account:String,maxPages:Int=20,allowMove:suspend ()->Boolean={true},maxRecords:Int=Int.MAX_VALUE):Int =
        categoryService.reconcileCategories(account,maxPages,allowMove,maxRecords)
    suspend fun scan(record: PreviewRecord, stopWhen:((PreviewEntry)->Boolean)?=null): PreviewScan {
        check(DirectoryScope.childFolder(record.parent,record.cid,record.parent)) { "临时目录无效" }
        val epoch=MagnetIndex.epoch()
        val result=scanDirectory(record.account,record.cid,record.parent,stopWhen)
        if(layout.classifyTemp&&layout.defaultPreset&&!record.observedLtx&&result.files.any{layout.matchesPreset(it.path)})store.observeLtx(record)
        if(record.submitted) updateIndex { store.index.recordScan(record.account,record.hash,record.cid,result,epoch) }
        return result
    }
    private suspend fun updateIndex(action:()->Unit){
        try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){ action() } }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet_index","write_failed",error=e)}
    }
    suspend fun recordSaved(item:PreviewRecord,target:String,files:List<FileBean>){
        // The move response alone is not proof. Keep provenance pending until the target is read.
        updateIndex { files.filter{MagnetFilter.isVideo(it.name,it.isVideo==1)}.forEach {
            store.index.recordMove(item.account,item.hash,item.cid,target,it.fileId,it.pickCode,"saved",false)
        } }
        try{
            val session=SessionGuard.capture(item.account)
            val actual=directEntries(session,target).filter{DirectoryScope.fileBelongs(target,it.parentId,it.categoryId)}
            session.requireValid()
            val tracked=store.index.tracked(item.account,"saved").filter{it.folder==target}
            updateIndex{store.index.verifyMoved(item.account,target,"saved",tracked,actual)}
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet_index","saved_verify_pending",error=e)}
    }
    /**
     * Reopen only indexed files whose exact server IDs and pick codes still match.
     * This read-only route does not touch other files in saved/played folders.
     */
    fun hasIndexedEvidence(account:String,hash:String):Boolean = listOf("played","saved","temp").any{store.index.tracked(account,it,hash).isNotEmpty()}
    suspend fun scanIndexed(account:String,hash:String,strict:Boolean=false):List<PreviewEntry>{
        val session=SessionGuard.capture(account)
        val known=store.activeRecords(account).filter{it.hash==hash}.map{it.cid}.toSet()
        val tracked=store.index.tracked(account,"played",hash)+store.index.tracked(account,"saved",hash)+
            store.index.tracked(account,"temp",hash).filter{it.source !in known||it.folder!=it.source}
        val records=store.records(account).filter{it.hash==hash}.associateBy{it.key}
        val pending=store.pendingPlayed(account).mapNotNull{p->
            records[p.recordKey]?.let{MagnetIndex.IndexedFile(hash,it.cid,it.cid,p.fileId,p.pickCode,"played")}
        }
        val entries=mutableListOf<PreviewEntry>()
        for(row in (tracked+pending).distinctBy{it.fileId to it.pickCode}){
            try{
                val epoch=MagnetIndex.epoch()
                val exact=IndexedFileResolver.resolve(repo,session,row.fileId,row.pickCode)?:continue
                val entry=exact.entry
                if(epoch!=MagnetIndex.epoch())continue
                updateIndex{
                    if(row in tracked)store.index.repairLocatedFile(account,row,entry.parent,entry.file,epoch)
                    else store.index.recordMove(account,hash,row.source,entry.parent,row.fileId,row.pickCode,row.location,true)
                }
                entries.add(entry)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){
                if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred||DirectoryRequestGuard.stop(e)||strict)throw e
                UnifiedLog.event("magnet","indexed_identity_unconfirmed",error=e)
            }
        }
        return entries.distinctBy{it.file.fileId}.sortedBy{it.path}
    }

    /** Recover only unambiguous task-to-folder mappings inside the configured temp root. */
    // Directory requests can overlap; each directory still reads its own pages in order.
    // One dispatcher lane serializes progress accounting; suspended network calls overlap.
    private val indexRateLimited=java.util.concurrent.atomic.AtomicBoolean(false)
    private suspend fun <T> parallelIndexPhase(items:List<T>,parallelism:Int,stage:String,progress:MagnetIndexScanProgress,block:suspend (T)->Unit){
        progress.emit(stage,0,items.size)
        var done=0
        while(done<items.size){
            val width=if(indexRateLimited.get())1 else IndexScanPolicy.parallelism(parallelism)
            val batch=items.drop(done).take(width)
            kotlinx.coroutines.coroutineScope{
                val lane=kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
                batch.map{item->async(lane){block(item)}}.forEach{task->
                    task.await()
                    done++
                    progress.emit(stage,done,items.size)
                }
            }
            if(indexRateLimited.get()&&done<items.size)kotlinx.coroutines.delay(1000)
        }
    }
    private suspend fun recoverOrphanSources(account:String,session:SessionGuard,known:Set<String>,progress:MagnetIndexScanProgress,historyBudget:Int,parallelism:Int,completedPages:Map<Int,OfflineInfo>){
        progress.emit("定位临时下载文件夹")
        fun findChild(files:List<FileBean>,parent:String,name:String):String?{
            val matches=files.filter{it.name==name&&it.fileId.isBlank()&&DirectoryScope.childFolder(parent,it.categoryId,it.parentId)}
            return matches.singleOrNull()?.categoryId
        }
        suspend fun findFolder(parent:String,name:String):String?{
            val cached=store.cloudDirectory(account,parent,name)
            if(cached!=null){
                val page=repo.getFiles(cid=cached,limit=1,fcMix=1)
                session.requireValid()
                val last=page.path.lastOrNull()
                if(page.isSuccess&&DirectoryScope.matches(cached,page.cid,last?.cid)&&last?.name==name&&last?.pid==parent)return cached
            }
            return findChild(directEntries(session,parent),parent,name)
        }
        val root=findFolder("0",layout.root)?:return
        val temp=findFolder(root,layout.temp)?:return
        progress.emit("读取临时目录列表")
        // Always discover both category folders, even after classification is disabled.
        // Keep legacy direct children and use each task\u0027s actual parent for verification.
        val parents=listOf(temp)+layout.categoryDirectories().mapNotNull{findFolder(temp,it)}
        val sourceParents=mutableMapOf<String,String>()
        for(parent in parents.distinct()){
            directEntries(session,parent).filter{it.fileId.isBlank()&&it.name.startsWith("Y115-preview-")&&DirectoryScope.childFolder(parent,it.categoryId,it.parentId)}.forEach{entry->
                check(sourceParents.put(entry.categoryId,parent)==null){"临时任务目录归属重复"}
            }
        }
        val children=sourceParents.keys
        val targets=children-known
        val indexed=store.index.tracked(account,"temp").filter{it.source in targets}.groupBy{it.source}
        val removed=store.index.tracked(account,"temp").map{it.source}.distinct().filter{it !in children&&it !in known}
        updateIndex{removed.forEach{store.index.invalidateSource(account,it)}}
        val unresolved=targets.toMutableSet()
        val recovered=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        parallelIndexPhase(indexed.entries.toList(),parallelism,"复核历史临时目录",progress){(source,rows)->
            val hash=rows.map{it.hash}.distinct().singleOrNull()?:return@parallelIndexPhase
            try{
                val epoch=MagnetIndex.epoch()
                val scan=scanDirectory(account,source,sourceParents.getValue(source),null)
                updateIndex{store.index.recordScan(account,hash,source,scan,epoch)}
                if(scan.truncated)progress.error("历史临时目录清单不完整")
                progress.checked()
                recovered.add(source)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                if(DirectoryRequestGuard.stop(e))throw e
                if(MagnetParallelPolicy.rateLimited(e))indexRateLimited.set(true)
                progress.error("历史临时目录读取失败")
                UnifiedLog.event("magnet_index","orphan_verify_failed",error=e)
            }
        }
        unresolved.removeAll(recovered)
        // Routine verification keeps unmatched folders unknown; only explicit rebuild may discover history.
        if(unresolved.isEmpty())return
        if(historyBudget<=0){
            progress.unresolved(unresolved.size)
            progress.note("尚有待匹配目录；本次未查询历史离线任务")
            return
        }
        progress.emit("查询历史离线任务",0,historyBudget,pending=unresolved.size)
        val matches=mutableMapOf<String,MutableSet<String>>()
        var exhausted=false
        val fingerprints=mutableSetOf<List<String>>()
        for(page in 1..historyBudget){
            session.requireValid()
            check(store.index.enabled()){"索引联动已关闭"}
            val result=completedPages[page] ?: break
            session.requireValid()
            check(result.state){"读取历史任务失败"}
            val finished=MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size)
            if(result.tasks.isNotEmpty())check(fingerprints.add(result.tasks.map{it.infoHash+":"+it.wpPathId+":"+it.fileId}.sorted())){"历史任务分页重复"}
            result.tasks.filter{it.status==2&&it.infoHash.matches(Regex("[0-9a-fA-F]{40}"))}.forEach{task->
                val cid=task.wpPathId.takeIf{it in unresolved}?:task.fileId.takeIf{it in unresolved}
                if(cid!=null)matches.getOrPut(cid){mutableSetOf()}.add(task.infoHash.lowercase(java.util.Locale.ROOT))
            }
            progress.emit("查询历史离线任务",page,IndexScanPolicy.progressTotal(result.pageCount,historyBudget),pending=IndexScanPolicy.pendingCount(unresolved,matches))
            if(finished){exhausted=true;break}
            // Stop when every exclusive preview directory has a matching completed task.
            if(matches.keys.containsAll(unresolved)){exhausted=true;break}
        }
        parallelIndexPhase(matches.entries.toList(),parallelism,"恢复历史磁力关联",progress){(source,hashes)->
            val hash=hashes.singleOrNull()?:return@parallelIndexPhase
            try{
                val epoch=MagnetIndex.epoch()
                val scan=scanDirectory(account,source,sourceParents.getValue(source),null)
                updateIndex{store.index.recordScan(account,hash,source,scan,epoch)}
                if(scan.truncated)progress.error("恢复目录清单不完整")
                progress.checked()
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                if(DirectoryRequestGuard.stop(e))throw e
                if(MagnetParallelPolicy.rateLimited(e))indexRateLimited.set(true)
                progress.error("恢复历史目录失败")
                UnifiedLog.event("magnet_index","orphan_recover_failed",error=e)
            }
        }
        // Unknown sources remain unknown: never guess from a filename or SHA1.
        progress.unresolved(IndexScanPolicy.pendingCount(unresolved,matches))
        if(!exhausted)progress.note("已达到本次历史查询页数上限；未匹配目录仍待核实")
    }
    private suspend fun readCompletedHistory(account:String,session:SessionGuard,pages:Int,progress:MagnetIndexScanProgress):Map<Int,OfflineInfo>{
        val budget=MagnetRoutePolicy.historyPageLimit(pages)
        if(budget==0)return emptyMap()
        val result=linkedMapOf<Int,OfflineInfo>()
        try{
            progress.emit("恢复已完成任务记录",0,budget)
            val shared=readBatch
            val sign=if(shared==null)repo.getOfflineSign().sign else ""
            check(shared!=null||sign.isNotBlank()){"无法读取历史离线任务"}
            val seen=mutableSetOf<List<String>>()
            for(page in 1..budget){
                session.requireValid()
                check(store.index.enabled()){"索引联动已关闭"}
                val response=shared?.page(OfflineTaskType.CompletedList,page)?:repo.getOfflineTaskList(account,sign,page,OfflineTaskType.CompletedList)
                session.requireValid()
                check(response.state){"读取历史任务失败"}
                val finished=MagnetRoutePolicy.pageFinished(page,response.page,response.pageCount,response.tasks.size)
                if(response.tasks.isNotEmpty())check(seen.add(response.tasks.map{it.infoHash+":"+it.fileId}.sorted())){"历史任务分页重复"}
                result[page]=response
                progress.emit("恢复已完成任务记录",page,IndexScanPolicy.progressTotal(response.pageCount,budget))
                if(finished)break
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
            if(DirectoryRequestGuard.stop(e))throw e
                if(MagnetParallelPolicy.rateLimited(e))indexRateLimited.set(true)
            progress.error("部分历史完成任务读取失败")
            UnifiedLog.event("magnet_index","completion_history_read_failed",error=e)
        }
        return result
    }
    /** Persistent history is positive evidence only. It never proves current file existence. */
    fun hasLocalCloudHistory(account:String,hash:String):Boolean=
        if(MaintenanceReads.minimal(account))store.index.cloudHistory(account,hash=hash,completedOnly=true).any{it.task.status==2}
        else store.index.hasPreferredCompletedHistory(account,hash)
    /** Full sync is explicitly requested; each successful page is saved before advancing the cursor. */
    suspend fun syncCloudHistory(account:String,full:Boolean,allowSync:suspend ()->Boolean={true},
        onProgress:(String)->Unit={}):Int=CloudHistorySyncService(repo,store).syncCloudHistory(account,full,allowSync,onProgress)
    /** History refresh requires zero directory requests; incremental verification is opt-in. */
    suspend fun syncMagnetHistory(account:String,pages:Int,incremental:Boolean=false,
        onProgress:suspend (MagnetIndexProgress)->Unit={}):MagnetIndexReport=indexRebuildLock.withLock{
        val session=SessionGuard.capture(account)
        val progress=MagnetIndexScanProgress(onProgress)
        readCompletedHistory(account,session,pages,progress)
        if(incremental){
            val pending=store.activeRecords(account).filter{it.submitted&&it.completedProof&&
                store.index.auditAt(account,"temp:"+it.cid)<it.touched}.take(5)
            parallelIndexPhase(pending,1,"增量核实已变化任务",progress){item->
                session.requireValid()
                try{
                    if(scan(item).truncated)progress.error("目录清单不完整")
                    else{store.index.auditDone(account,"temp:"+item.cid);progress.checked()}
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;if(DirectoryRequestGuard.stop(e))throw e;progress.error("增量目录未核实")}
            }
        }
        progress.report()
    }
    suspend fun rebuildMagnetIndex(account:String,historyPages:Int=0,parallelism:Int=IndexScanPolicy.DEFAULT_PARALLELISM,
        completionPages:Int=historyPages,onProgress:suspend (MagnetIndexProgress)->Unit={}):MagnetIndexReport {
        onProgress(MagnetIndexProgress("等待索引扫描锁"))
        return indexRebuildLock.withLock {
            val session=SessionGuard.capture(account)
            val progress=MagnetIndexScanProgress(onProgress)
            val records=store.records(account).filter{it.submitted}
            val started=store.index.auditStart(account)
            indexRateLimited.set(false)
            // Fetch each historical task page only once, even when no orphan folder remains.
            val completedPages=readCompletedHistory(account,session,maxOf(historyPages,completionPages),progress)
            parallelIndexPhase(records.filter{store.index.auditAt(account,"temp:"+it.cid)<started},parallelism,"复核已记录临时目录",progress){item->
                session.requireValid()
                check(store.index.enabled()){"索引联动已关闭"}
                try{
                    val page=repo.getFiles(cid=item.cid,limit=1,fcMix=1)
                    session.requireValid()
                    val last=page.path.lastOrNull()
                    if(!page.isSuccess||!DirectoryScope.matches(item.cid,page.cid,last?.cid)||last?.pid!=item.parent||last?.name!=item.name){
                        if(page.isSuccess)updateIndex{store.index.invalidateSource(account,item.cid)}
                        progress.error("部分临时目录不存在或无法核实归属")
                    }else{
                        if(scan(item).truncated)progress.error("部分临时目录清单不完整")
                        else{store.index.auditDone(account,"temp:"+item.cid);progress.checked()}
                    }
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                    if(DirectoryRequestGuard.stop(e))throw e
                if(MagnetParallelPolicy.rateLimited(e))indexRateLimited.set(true)
                    progress.error("部分临时目录读取失败")
                    UnifiedLog.event("magnet_index","temp_verify_failed",error=e)
                    // A transport failure is not evidence that a file disappeared.
                }
            }
            try{recoverOrphanSources(account,session,records.map{it.cid}.toSet(),progress,MagnetRoutePolicy.historyPageLimit(historyPages),parallelism,completedPages)}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;if(DirectoryRequestGuard.stop(e))throw e;progress.error("历史离线任务或临时目录读取失败");UnifiedLog.event("magnet_index","recover_history_failed",error=e)}
            for(location in listOf("played","saved")){
                val groups=store.index.tracked(account,location).groupBy{it.folder}
                val stage=if(location=="played")"复核已播放目录" else "复核手动保存目录"
                parallelIndexPhase(groups.entries.filter{store.index.auditAt(account,location+":"+it.key)<started},parallelism,stage,progress){(folder,expected)->
                    session.requireValid()
                    check(store.index.enabled()){"索引联动已关闭"}
                    try{
                        val epoch=MagnetIndex.epoch()
                        val files=directEntries(session,folder).filter{DirectoryScope.fileBelongs(folder,it.parentId,it.categoryId)}
                        session.requireValid()
                        updateIndex{store.index.verifyMoved(account,folder,location,expected,files,epoch)}
                        store.index.auditDone(account,location+":"+folder)
                        progress.checked()
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                        if(DirectoryRequestGuard.stop(e))throw e
                if(MagnetParallelPolicy.rateLimited(e))indexRateLimited.set(true)
                        progress.error("部分归档或保存目录读取失败")
                        UnifiedLog.event("magnet_index","moved_verify_failed",error=e)
                        // Keep previous observations on network failure.
                    }
                }
            }
            session.requireValid()
            progress.emit("整理磁力索引")
            progress.report().also{if(it.complete)store.index.auditFinish(account)}
        }
    }
    suspend fun scanExisting(account:String,item:PreviewTaskState,allowShared:Boolean=false):PreviewScan {
        val task=item.task
        val converted=store.batchReceipts(account).firstOrNull{it.hash.equals(task.infoHash,true)&&it.root==task.wpPathId&&it.convertedCid!=null}
        if(converted!=null){
            val record=store.records(account).firstOrNull{it.cid==converted.convertedCid&&it.key==converted.playbackKey}?:error("独立任务记录不存在")
            check(cleanupFolderParent(SessionGuard.capture(account),record)!=null){"独立目录已变化"}
            return scan(record)
        }
        check(MagnetRoutePolicy.readableTask(item.type==OfflineTaskType.CompletedList,task.status,task.fileId)){"尚未确认完成的资源目录"}
        // Revalidate the known task page only, not the entire history again.
        val session=SessionGuard.capture(account)
        val shared=readBatch.takeIf{allowShared}
        val sign=if(shared==null)repo.getOfflineSign().sign else ""
        check(shared!=null||sign.isNotBlank()){"无法获取115签名"}
        session.requireValid()
        val page=shared?.page(OfflineTaskType.CompletedList,item.sourcePage)?:repo.getOfflineTaskList(account,sign,item.sourcePage,OfflineTaskType.CompletedList)
        session.requireValid()
        check(page.state){"读取离线任务失败"}
        MagnetRoutePolicy.pageFinished(item.sourcePage,page.page,page.pageCount,page.tasks.size)
        val current=page.tasks.firstOrNull{it.infoHash.equals(task.infoHash,true)&&it.status==2&&it.fileId==task.fileId}
            ?:error("已有任务位置或目录已变更，请重新查询")
        UnifiedLog.event("magnet","existing_task_revalidated",code=item.sourcePage)
        val receipts=store.batchReceipts(account)
        val receipt=receipts.lastOrNull{it.hash.equals(current.infoHash,true)&&it.root==current.wpPathId}
        check(receipt!=null||receipts.none{it.hash.equals(current.infoHash,true)&&it.outcome!=BatchSubmitOutcome.REJECTED}){"批量任务保存目录与提交凭据不一致"}
        check(receipts.none{it.root==current.fileId}){"服务器返回共用批次目录，无法确认单任务文件归属"}
        val scan=if(receipt!=null){
            check(MagnetBatchPolicy.distinctResource(receipt.root,current.fileId)){"批量资源ID无效"}
            val children=shared?.folder(receipt.root){directEntries(session,receipt.root)}?:directEntries(session,receipt.root)
            val child=children.singleOrNull{entry->
                if(entry.fileId.isNotBlank())entry.fileId==current.fileId&&DirectoryScope.fileBelongs(receipt.root,entry.parentId,entry.categoryId)
                else entry.categoryId==current.fileId&&DirectoryScope.childFolder(receipt.root,entry.categoryId,entry.parentId)
            }?:error("无法核实该批次的独立资源ID")
            check(store.bindBatchResource(account,receipt,current.fileId)){"批量资源与其他任务冲突"}
            if(child.fileId.isNotBlank())PreviewScan(listOf(PreviewEntry(child,receipt.root,child.name)),false)
            else scanDirectory(account,current.fileId,receipt.root,null)
        }else{
            check(receipts.none{it.root==current.wpPathId}){"批次资源没有对应Hash凭据"}
            scanDirectory(account,current.fileId,null,null)
        }
        session.requireValid()
        updateIndex{store.index.recordLtx(account,current.infoHash, listOf(current.name)+scan.files.map{it.file.name})}
        return scan
    }
    private suspend fun scanDirectory(account:String,root:String,excludedParent:String?,stopWhen:((PreviewEntry)->Boolean)?):PreviewScan {
        val session=SessionGuard.capture(account)
        require(DirectoryScope.validId(root)&&root!="0")
        val entries = mutableListOf<PreviewEntry>()
        val queue = ArrayDeque<Pair<String, String>>().apply { add(root to "") }
        val visited = mutableSetOf<String>()
        var truncated = false
        while (queue.isNotEmpty() && visited.size < 200 && entries.size < 5000) {
            session.requireValid()
            val (cid, prefix) = queue.removeFirst()
            if (!visited.add(cid)) continue
            var offset = 0
            val seen = mutableSetOf<List<String>>()
            while (offset < 5000 && entries.size < 5000) {
                val page = repo.getFiles(cid = cid, limit = 200, offset = offset, fcMix = 1)
                session.requireValid()
                check(page.isSuccess && DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)) { "读取云端文件失败：目录响应不一致" }
                val items = page.fileBeanList
                if (items.isEmpty()) { if(page.count>offset)truncated=true; break }
                if (!seen.add(items.map { it.fileId.ifBlank { it.categoryId } })) { truncated = true; break }
                for (f in items) {
                    val path = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
                    if (f.fileId.isBlank() && DirectoryScope.childFolder(cid,f.categoryId,f.parentId) && f.categoryId!=excludedParent && f.categoryId!=root && f.categoryId !in visited)
                        queue.add(f.categoryId to path)
                    else if (f.fileId.isNotBlank() && DirectoryScope.validId(f.fileId) && DirectoryScope.fileBelongs(cid,f.parentId,f.categoryId))
                        entries.add(PreviewEntry(f, cid, path))
                    else truncated=true
                    if (entries.size >= 5000) { truncated = true; break }
                }
                offset += items.size
                // Stop after an entire page, not in the middle of an entry; never claim a partial scan is complete.
                if(stopWhen!=null && entries.any(stopWhen) && (queue.isNotEmpty() || page.count<=0 || offset<page.count))
                    return PreviewScan(entries.distinctBy{it.file.fileId}.sortedBy{it.path},true)
                if (page.count > 0 && offset >= page.count) break
            }
            if (offset >= 5000) truncated = true
        }
        return PreviewScan(entries.distinctBy { it.file.fileId }.sortedBy { it.path }, truncated || queue.isNotEmpty())
    }
    suspend fun taskState(record: PreviewRecord, types: List<OfflineTaskType> = listOf(
        OfflineTaskType.DownloadingList, OfflineTaskType.CompletedList, OfflineTaskType.FailedList
    ), maxPages: Int = 3, allowShared:Boolean=false): PreviewTaskState? {
        val session=SessionGuard.capture(record.account)
        if (record.hash.isBlank()) return null
        if(record.completedProof&&OfflineTaskType.CompletedList in types){
            val converted=store.batchReceipts(record.account).firstOrNull{it.convertedCid==record.cid&&it.playbackKey==record.key}
            if(converted!=null){
                val task=store.index.cloudHistory(record.account,hash=record.hash,completedOnly=true).map{it.task}
                    .firstOrNull{it.status==2&&it.wpPathId==converted.root&&it.fileId==converted.resourceId}
                if(task!=null)return PreviewTaskState(task,OfflineTaskType.CompletedList)
            }
        }
        val shared=if(allowShared)readBatch?:MagnetReadBatch.shared(repo,record.account)else null
        val sign = if(shared==null)repo.getOfflineSign().sign else ""
        if (shared==null&&sign.isBlank()) return null
        for (type in types) {
            for (page in 1..maxPages.coerceIn(1,20)) {
                requireAccount(record.account)
                val result = shared?.page(type,page)?:repo.getOfflineTaskList(record.account, sign, page, type)
                session.requireValid()
                if (!result.state) break
                val matched = result.tasks.firstOrNull { it.infoHash.equals(record.hash,true) &&
                    (it.wpPathId == record.cid || it.fileId == record.cid) }
                if (matched != null){
                    store.rememberTaskName(record,matched.name)
                    if(type==OfflineTaskType.CompletedList&&matched.status==2)store.markCompleted(record)
                    return PreviewTaskState(matched,type,page)
                }
                if (result.tasks.isEmpty() || (result.pageCount > 0 && page >= result.pageCount)) break
            }
        }
        return null
    }
    suspend fun finished(record: PreviewRecord): Boolean {
        val latest=store.latest(record)?:record
        if (!latest.submitted) return false
        if(latest.completedProof)return true
        // Exact durable completion evidence already fetched by normal history browsing.
        val cached=store.index.cloudHistory(latest.account,hash=latest.hash,completedOnly=true).any{
            it.task.status==2&&(it.task.wpPathId==latest.cid||it.task.fileId==latest.cid)
        }
        if(cached){store.markCompleted(latest);return true}
        val maintenance=kotlinx.coroutines.currentCoroutineContext()[MaintenanceBudget]
        // Background maintenance never scans remote history for an individual old task.
        if(maintenance?.automatic==true)return false
        val state = taskState(latest,listOf(OfflineTaskType.CompletedList),if(maintenance!=null)2 else 3,allowShared=true)
        return state?.task?.status == 2
    }
    /** Explicit retry cleanup: only after the new task is complete and has a real readable file list.
     * No archive, manual-save, arbitrary hash match, or currently downloading folder is a target.
     */
    private suspend fun cleanupFolderParent(session:SessionGuard,record:PreviewRecord):String? =
        cleanupService.cleanupFolderParent(session,record)
    suspend fun cleanupReplaced(item:PreviewRecord,allowDelete:suspend ()->Boolean={true}):Int =
        cleanupService.cleanupReplaced(item,allowDelete)
    suspend fun cleanupReplacedForAccount(account:String,allowDelete:suspend ()->Boolean={true}):Int =
        cleanupService.cleanupReplacedForAccount(account,allowDelete)
    suspend fun cleanupEmpty(record:PreviewRecord):Boolean=cleanupService.cleanupEmpty(record)
    suspend fun cleanup(record:PreviewRecord):Boolean = cleanupService.cleanup(record)
    companion object {
        private val submitLock = Mutex();private val indexRebuildLock=Mutex() }
}
