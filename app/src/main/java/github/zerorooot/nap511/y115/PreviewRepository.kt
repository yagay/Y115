package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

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
    suspend fun submitAutomaticBatch(account:String,items:List<MagnetQueueItem>,historyPages:Int,beforeMutation:suspend ()->Unit):Map<String,MagnetQueueItem> = submitLock.withLock{
        val session=SessionGuard.capture(account)
        val result=linkedMapOf<String,MagnetQueueItem>()
        fun blocked(item:MagnetQueueItem,reason:MagnetActionReason,detail:String)=item.copy(state=MagnetQueueState.ACTION,
            detail=detail,localConflict=true,actionReason=reason)
        val historicalHashes=store.records(account).map{it.hash}.toSet()
        val receiptHashes=store.batchReceipts(account).map{it.hash}.toSet()
        val eligible=items.distinctBy{it.hash}.filter{item->
            val safe=item.hash !in historicalHashes&&item.hash !in receiptHashes&& !hasIndexedEvidence(account,item.hash)&&!hasLocalCloudHistory(account,item.hash)
            if(!safe)result[item.id]=if(hasLocalCloudHistory(account,item.hash))
                item.asLocalExisting(store.index.localCompletedName(account,item.hash))
                else blocked(item,MagnetActionReason.HISTORY_LOCATION,"已有历史记录，请核实")
            safe
        }
        if(eligible.isEmpty())return@withLock result
        val historyStart=android.os.SystemClock.elapsedRealtime()
        val matches=try{batchHistory(account,eligible.map{it.hash}.toSet(),historyPages)}
        catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
            UnifiedLog.event("magnet_batch","history_unconfirmed",error=e)
            eligible.forEach{result[it.id]=blocked(it,MagnetActionReason.HISTORY_QUERY,"历史查询未完成")}
            return@withLock result
        }
        UnifiedLog.event("magnet_batch","history_done",code=matches.size,elapsed=android.os.SystemClock.elapsedRealtime()-historyStart)
        val fresh=eligible.filter{item->
            val tasks=matches[item.hash].orEmpty()
            if(tasks.isNotEmpty())result[item.id]=item.copy(state=MagnetQueueState.CLOUD,cloudTasks=tasks,stage=MagnetTaskStage.CLOUD_PENDING,
                detail="已有云任务 · 等待完成",actionReason=null,localConflict=false)
            tasks.isEmpty()
        }
        UnifiedLog.event("magnet_batch","eligible_new",code=fresh.size)
        var rateLimited=false
        val indexedLtx=store.index.ltxHashes(account)
        for((groupCategory,group) in fresh.groupBy{item->if(!layout.classifyTemp)null else store.manualCategory(account,"",item.hash)?:if(item.hash in indexedLtx)TempCategoryPolicy.LTX else layout.tempCategory(item.link,item.title)}){
            if(group.isEmpty())continue
            if(rateLimited){group.forEach{result[it.id]=blocked(it,MagnetActionReason.HISTORY_QUERY,"接口限流，未提交")};continue}
            val groupStart=android.os.SystemClock.elapsedRealtime()
            try{
                beforeMutation()
                session.requireValid()
                val parent=if(groupCategory==null)cloud.resolve(account,layout,CloudFolder.TEMP).cid else cloud.tempCategory(account,layout,groupCategory).cid
                val name="Y115-batch-"+UUID.randomUUID().toString().take(12)
                val folder=repo.createFolder(parent,name)
                session.requireValid()
                check(folder.state&&DirectoryScope.childFolder(parent,folder.cid,parent)){"批次目录创建失败"}
                // Direct breadcrumb verification avoids scanning the growing parent directory.
                val proof=repo.getFiles(cid=folder.cid,limit=1,fcMix=1)
                session.requireValid()
                val last=proof.path.lastOrNull()
                check(proof.isSuccess&&DirectoryScope.matches(folder.cid,proof.cid,last?.cid)&&last?.pid==parent&&last?.name==name){"批次目录验证失败"}
                UnifiedLog.event("magnet_batch","directory_verified",elapsed=android.os.SystemClock.elapsedRealtime()-groupStart)
                val receipts=group.map{BatchDownloadReceipt(it.hash,folder.cid,System.currentTimeMillis())}
                val response=repo.addManagedOfflineBatch(account,group.map{it.link},folder.cid){
                    beforeMutation()
                    session.requireValid()
                    store.putBatchReceipts(account,receipts)
                }
                session.requireValid()
                val outcomes=MagnetBatchPolicy.outcomes(group.map{it.hash}.toSet(),response)
                for(outcome in BatchSubmitOutcome.entries){
                    UnifiedLog.event("magnet_batch","result_"+outcome.name.lowercase(java.util.Locale.ROOT),code=outcomes.values.count{it==outcome})
                }
                UnifiedLog.event("magnet_batch","response_rows",code=response.result?.size?:0)
                store.putBatchReceipts(account,receipts.map{it.copy(outcome=outcomes[it.hash]?:BatchSubmitOutcome.UNKNOWN)})
                for(item in group){
                    val outcome=outcomes[item.hash]
                    result[item.id]=when(outcome){
                        BatchSubmitOutcome.REJECTED->blocked(item,MagnetActionReason.BATCH_REJECTED,"批量提交被拒绝")
                        else->item.copy(state=MagnetQueueState.CLOUD,cloudTasks=emptyList(),stage=MagnetTaskStage.CLOUD_PENDING,detail="批量提交 · 等待云端确认 / 等待完成",
                            localConflict=false,actionReason=null,lastRefresh=0,refreshChecks=0)
                    }
                }
                UnifiedLog.event("magnet_batch","submitted",code=group.size,elapsed=android.os.SystemClock.elapsedRealtime()-groupStart)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                rateLimited=MagnetParallelPolicy.rateLimited(e)
                UnifiedLog.event("magnet_batch","submit_unconfirmed",error=e)
                group.forEach{item->
                    result[item.id]=if(store.batchReceipt(account,item.hash)!=null)
                        item.copy(state=MagnetQueueState.CLOUD,cloudTasks=emptyList(),stage=MagnetTaskStage.CLOUD_PENDING,detail="提交结果未知 · 等待云端确认 / 等待完成",lastRefresh=0,refreshChecks=0)
                    else blocked(item,MagnetActionReason.BATCH_REJECTED,"批量提交未执行")
                }
            }
        }
        result
    }
    /**
     * Convert a completed batch resource to an ordinary independent preview folder.
     * The batch receipt journals the destination before the move; retry reconciles by exact ID.
     * Neither historical task records nor shared batch roots are deleted.
     */
    suspend fun convertBatchResource(account:String,hash:String,root:String,
        allowMove:suspend ()->Boolean={true}):PreviewRecord?=submitLock.withLock{
        val session=SessionGuard.capture(account)
        val receipt=store.batchReceipts(account).singleOrNull{it.hash==hash&&it.root==root}?:return@withLock null
        receipt.convertedCid?.let{cid->return@withLock store.records(account).firstOrNull{it.cid==cid&&it.key==receipt.playbackKey}}
        if(receipt.outcome==BatchSubmitOutcome.REJECTED||!allowMove()||PreviewUse.busy())return@withLock null
        if(store.activeRecords(account).any{it.hash==hash&&it.key!=receipt.playbackKey})return@withLock null
        // Do not relocate a shared resource while a sibling could still be writing into it.
        val siblings=store.batchReceipts(account).filter{it.root==root&&it.outcome!=BatchSubmitOutcome.REJECTED}
        val proofs=siblings.associateWith{member->
            store.index.cloudHistory(account,hash=member.hash,completedOnly=true).map{it.task}
                .filter{it.status==2&&it.wpPathId==root&&MagnetBatchPolicy.distinctResource(root,it.fileId)}
                .distinctBy{it.fileId}.singleOrNull()
        }
        val completedIds=proofs.values.mapNotNull{it?.fileId}
        if(proofs.values.any{it==null}||completedIds.distinct().size!=completedIds.size)return@withLock null
        val task=proofs[receipt]?:return@withLock null
        val id=task.fileId
        if(receipt.resourceId?.let{it!=id}==true||store.batchReceipts(account).any{it.root==id||it.hash!=hash&&it.resourceId==id})return@withLock null
        val source=repo.getFiles(cid=root,limit=200,fcMix=1)
        session.requireValid()
        val last=source.path.lastOrNull()?:return@withLock null
        if(!source.isSuccess||!DirectoryScope.matches(root,source.cid,last.cid)||!last.name.startsWith("Y115-batch-"))return@withLock null
        val temp=source.path.firstOrNull{e->e.name==layout.temp&&source.path.any{p->p.cid==e.pid&&p.name==layout.root&&p.pid=="0"}}?:return@withLock null
        if(last.pid!=temp.cid&&source.path.none{it.cid==last.pid&&it.pid==temp.cid&&it.name in TempCategoryPolicy.categories})return@withLock null
        // Batch size is bounded; read only this exact root, not the entire category.
        val sourceChild=source.fileBeanList.singleOrNull{e->
            if(e.fileId.isNotBlank())e.fileId==id&&DirectoryScope.fileBelongs(root,e.parentId,e.categoryId)
            else e.categoryId==id&&DirectoryScope.childFolder(root,e.categoryId,e.parentId)
        }
        if(sourceChild==null&&receipt.migrationCid==null)return@withLock null
        if(!store.bindBatchResource(account,receipt,id))return@withLock null
        var journal=store.batchReceipts(account).single{it.hash==hash&&it.root==root}
        val title=MagnetTitlePolicy.valid(hash,task.name)
        val manual=store.manualCategory(account,id,hash)
        var category=if(!layout.classifyTemp)null else manual
            ?:if(store.index.hasLtx(account,hash)||title?.contains("LTX",true)==true||sourceChild?.name?.contains("LTX",true)==true)TempCategoryPolicy.LTX
            else if(sourceChild?.fileId?.isNotBlank()==true&&title!=null)TempCategoryPolicy.OTHER else TempCategoryPolicy.UNKNOWN
        if(category==TempCategoryPolicy.UNKNOWN&&journal.migrationCid==null&&sourceChild?.isFolder==true){
            val evidence=scanDirectory(account,id,root,null)
            val paths=evidence.files.map{it.path}
            category=TempCategoryPolicy.completedCategory(title,paths,!evidence.truncated)?:TempCategoryPolicy.UNKNOWN
            if(paths.any{it.contains("LTX",true)})store.index.recordLtx(account,hash,paths)
        }
        if(journal.migrationCid==null){
            if(!allowMove())return@withLock null
            val parent=if(category==null)cloud.resolve(account,layout,CloudFolder.TEMP).cid else cloud.tempCategory(account,layout,category).cid
            val name="Y115-preview-"+UUID.randomUUID().toString().take(12)
            val created=repo.createFolder(parent,name)
            session.requireValid()
            check(created.state&&DirectoryScope.childFolder(parent,created.cid,parent)){"独立目录创建失败"}
            journal=journal.copy(migrationCid=created.cid,migrationParent=parent,migrationName=name)
            store.putBatchReceipts(account,listOf(journal))
        }
        val cid=journal.migrationCid?:return@withLock null
        val parent=journal.migrationParent?:return@withLock null
        val name=journal.migrationName?:return@withLock null
        suspend fun targetPage():FilesBean{
            val page=repo.getFiles(cid=cid,limit=200,fcMix=1)
            session.requireValid()
            val path=page.path.lastOrNull()
            check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,path?.cid)&&path?.name==name&&path?.pid==parent&&page.path.any{it.cid==temp.cid}){"独立目录归属未核实"}
            return page
        }
        fun matchesTarget(page:FilesBean)=page.fileBeanList.any{e->
            if(e.fileId.isNotBlank())e.fileId==id&&DirectoryScope.fileBelongs(cid,e.parentId,e.categoryId)
            else e.categoryId==id&&DirectoryScope.childFolder(cid,e.categoryId,e.parentId)
        }
        var target=targetPage()
        if(!matchesTarget(target)){
            if(sourceChild==null||target.count!=0||target.fileBeanList.isNotEmpty()||!allowMove()||PreviewUse.busy())return@withLock null
            session.requireValid()
            repo.move(mapOf("pid" to cid,"fid[0]" to id))
            session.requireValid()
            target=targetPage()
        }
        check(matchesTarget(target)&&target.count==1&&target.fileBeanList.size==1){"移动未核实，保留转换进度"}
        val now=System.currentTimeMillis()
        val record=PreviewRecord(account,receipt.playbackKey,hash,cid,parent,name,receipt.created,now,
            submitted=true,magnetName=title,completedProof=true,classificationVerified=target.path.none{it.cid==parent&&it.name==TempCategoryPolicy.UNKNOWN},
            observedLtx=store.index.hasLtx(account,hash)||title?.contains("LTX",true)==true)
        store.put(record)
        store.markCompleted(record)
        store.putBatchReceipts(account,listOf(journal.copy(convertedCid=cid)))
        store.index.rememberReverseTask(account,cid,hash,title)
        store.index.rememberReverseTask(account,id,hash,title)
        if(manual!=null)store.setManualCategory(account,cid,hash,manual)
        try{scan(record)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet_batch","converted_index_pending",error=e)}
        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(root)
        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(parent)
        UnifiedLog.event("magnet_batch","converted_independent")
        record
    }
    data class BatchConversionProgress(
        val stage:String,val total:Int=0,val inspected:Int=0,val eligible:Int=0,
        val processed:Int=0,val converted:Int=0,val missingHistory:Int=0,
        val deferred:Int=0,val failed:Int=0,val limit:Int=0,
        val current:String="",val finished:Boolean=false,val paused:Boolean=false
    ){
        val summary:String get()="待转换 $total · 已检查 $inspected · 有完成凭据 $eligible · 已转换 $converted · 缺少历史 $missingHistory · 待核实 $deferred · 异常 $failed"
    }
    suspend fun convertHistoricalBatches(account:String,maxRecords:Int=20,recentOnly:Boolean=false,
        allowMove:suspend ()->Boolean={true},onStatus:(BatchConversionProgress)->Unit={},
        onProgress:(String)->Unit={}):Pair<Int,Int>{
        var progress=BatchConversionProgress("正在读取本地批次记录")
        fun publish(next:BatchConversionProgress){
            progress=next
            onStatus(next)
            onProgress(next.stage+" · "+next.summary)
        }
        publish(progress)
        val session=SessionGuard.capture(account)
        val candidates=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            store.batchReceipts(account).filter{it.convertedCid==null&&it.outcome!=BatchSubmitOutcome.REJECTED&&
                (!recentOnly||it.migrationCid!=null||System.currentTimeMillis()-it.created<24*60*60*1000L)}
                .sortedWith(compareByDescending<BatchDownloadReceipt>{it.migrationCid!=null}.thenBy{store.index.auditAt(account,"batch_convert:"+it.playbackKey)})
        }
        publish(progress.copy(stage="正在检查本地完成凭据",total=candidates.size))
        val ready=mutableListOf<BatchDownloadReceipt>()
        try{
            if(candidates.isEmpty()){
                publish(progress.copy(stage="没有待转换的本地批次记录",finished=true))
                return 0 to 0
            }
            for(receipt in candidates){
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                session.requireValid()
                if(!allowMove()){
                    publish(progress.copy(stage="转换已暂停：账号、播放、传输或目录接口状态不允许操作",paused=true,finished=true))
                    return 0 to 0
                }
                val hasProof=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                    store.index.cloudHistory(account,hash=receipt.hash,completedOnly=true).any{
                        it.task.status==2&&it.task.wpPathId==receipt.root&&MagnetBatchPolicy.distinctResource(receipt.root,it.task.fileId)}
                }
                if(hasProof)ready.add(receipt)
                publish(progress.copy(inspected=progress.inspected+1,eligible=ready.size,
                    missingHistory=progress.missingHistory+if(hasProof)0 else 1))
            }
            val planned=ready.take(maxRecords.coerceAtLeast(0))
            publish(progress.copy(stage="本地检查结束，准备转换",limit=planned.size))
            if(planned.isEmpty()){
                publish(progress.copy(stage="没有具备独立资源完成凭据的任务；请先同步云下载历史",finished=true))
                return 0 to 0
            }
            for(receipt in planned){
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                session.requireValid()
                if(!allowMove()){
                    publish(progress.copy(stage="转换已暂停：账号、播放、传输或目录接口状态不允许操作",paused=true,finished=true))
                    return progress.converted to progress.processed
                }
                val title=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                    store.index.cloudHistory(account,hash=receipt.hash,completedOnly=true).firstOrNull{
                        it.task.status==2&&it.task.wpPathId==receipt.root}?.task?.name
                }
                publish(progress.copy(stage="正在核实、移动并更新索引（${progress.processed+1}/${planned.size}）",
                    current=MagnetTitlePolicy.valid(receipt.hash,title)?:receipt.hash.take(12)))
                var converted=false
                var failed=false
                try{
                    store.index.auditDone(account,"batch_convert:"+receipt.playbackKey)
                    converted=convertBatchResource(account,receipt.hash,receipt.root,allowMove)!=null
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                    if(DirectoryRequestGuard.stop(e))throw e
                    failed=true
                    UnifiedLog.event("magnet_batch","convert_pending",error=e)
                }
                publish(progress.copy(processed=progress.processed+1,converted=progress.converted+if(converted)1 else 0,
                    deferred=progress.deferred+if(!converted&&!failed)1 else 0,
                    failed=progress.failed+if(failed)1 else 0,
                    stage=if(converted)"独立目录已核实" else if(failed)"转换异常，已保留进度" else "资源归属或批次状态待核实"))
            }
            publish(progress.copy(stage=if(ready.size>planned.size)"本轮结束，仍有 ${ready.size-planned.size} 个有凭据的任务可继续"
                else "本轮检查与转换结束",current="",finished=true))
            return progress.converted to progress.processed
        }catch(e:kotlinx.coroutines.CancellationException){
            publish(progress.copy(stage="已停止；已保存的转换进度保留",paused=true,finished=true))
            throw e
        }catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
            publish(progress.copy(stage=if(DirectoryRequestGuard.stop(e))"目录接口限流或请求预算用完；已保存进度"
                else "转换中止：${LogSafety.errorType(e)}",paused=true,finished=true))
            throw e
        }
    }
    /** Check all existing records and tasks before changing the active pointer. */
    suspend fun prepareAutomatic(account:String,magnet:String,dest:String,
        maxPages:Int=MagnetRoutePolicy.DEFAULT_HISTORY_PAGES,
        onProgress:(Int,Int)->Unit={_,_->},force:Boolean=false,
        resolvedName:String?=null,deleteOld:Boolean=false,
        redownloadChecks:MagnetRoutePolicy.RedownloadChecks=MagnetRoutePolicy.RedownloadChecks(),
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
            existingTasks(account,hash,activeFirst=true,onProgress=onProgress,maxPages=budget,requireComplete=previous.isNotEmpty()&&!force,includeFailed=force,allowShared=false)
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
        val record=prepareLocked(account,magnet,dest,beforeMutation,replace=force||previous.isNotEmpty(),resolvedName=knownName,redownload=force,onProgress=onProgress,oldCleanupKeys=cleanupKeys,duplicateCheckPages=redownloadChecks.duplicatePages)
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
    private suspend fun prepareLocked(account:String,magnet:String,dest:String,beforeMutation:suspend ()->Unit={},replace:Boolean=false,resolvedName:String?=null,redownload:Boolean=false,onProgress:(Int,Int)->Unit={_,_->},oldCleanupKeys:List<String> = emptyList(),duplicateCheckPages:Int=0):PreviewRecord {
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
        val initialCategory=if(!layout.classifyTemp)null else store.manualCategory(account,"",hash)?:if(hash in store.index.ltxHashes(account))TempCategoryPolicy.LTX else layout.tempCategory(magnet,magnetName)
        val parent=if(initialCategory==null)cloud.resolve(account,layout,CloudFolder.TEMP).cid else cloud.tempCategory(account,layout,initialCategory).cid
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
            superseded=replace,freshDownload=redownload,oldCleanupKeys=oldCleanupKeys)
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
        UnifiedLog.event("magnet",if(redownload)"redownload_submitted" else "managed_download_submitted")
        return accepted
    }
    /** Reclassify only completed, app-owned tasks. Move the whole directory to preserve all file IDs. */
    suspend fun reconcileCompletedCategory(item:PreviewRecord,state:PreviewTaskState,scan:PreviewScan?=null,
        allowMove:suspend ()->Boolean={true}):PreviewRecord=submitLock.withLock{
        val current=store.latest(item)?:return@withLock item
        if(!layout.classifyTemp||current.classificationVerified||!allowMove()||PreviewUse.videoBusy())return@withLock current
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
        if(actual!=temp.cid&&page.path.none{it.cid==actual&&it.pid==temp.cid&&it.name in TempCategoryPolicy.categories})return@withLock current
        val names=page.fileBeanList.map{it.name}+scan?.files.orEmpty().map{it.path}
        val complete=scan?.truncated==false||(page.count>0&&page.count<=page.fileBeanList.size&&page.fileBeanList.none{it.fileId.isBlank()})
        val positive=HistoryCategoryPolicy.positive(current,task,current.hash in store.index.ltxHashes(current.account))||names.any{it.contains("LTX",true)}
        if(positive)store.index.recordLtx(current.account,current.hash,listOf(task.name)+names+listOfNotNull(current.magnetName))
        val category=store.manualCategory(current.account,current.cid,current.hash)?:if(positive)TempCategoryPolicy.LTX else TempCategoryPolicy.completedCategory(task.name,names,complete)
            ?:return@withLock current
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
    /** The folder menu handles batches as individual resources, never as one category. */
    suspend fun classifyOrConvertSelectedFolder(account:String,cid:String,name:String,category:String?=null,
        allowMove:suspend ()->Boolean={true},onProgress:(String)->Unit={}):String{
        val isBatch=name.startsWith("Y115-batch-",true)||store.batchReceipts(account).any{it.root==cid}
        if(!isBatch)return "已分类到 "+classifySelectedFolder(account,cid,name,category,allowMove)
        require(category==null){"批次必须逐个自动分类"}
        return convertSelectedBatchFolder(account,cid,name,allowMove,onProgress)
    }
    suspend fun convertSelectedBatchFolder(account:String,cid:String,name:String,
        allowMove:suspend ()->Boolean={true},onProgress:(String)->Unit={}):String =
        kotlinx.coroutines.withContext(DirectoryBudget(100)){
            val session=SessionGuard.capture(account)
            require(DirectoryScope.validId(cid)&&cid!="0")
            suspend fun verifyRoot():FilesBean{
                session.requireValid()
                val page=repo.getFiles(cid=cid,limit=200,fcMix=1)
                session.requireValid()
                val last=page.path.lastOrNull()?:error("无法核实批次目录")
                check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,last.cid)&&last.name==name&&
                    last.name.startsWith("Y115-batch-",true)){"批次目录已变化"}
                val temp=page.path.firstOrNull{e->e.name==layout.temp&&page.path.any{root->root.cid==e.pid&&root.name==layout.root&&root.pid=="0"}}?:error("不在Y115临时目录")
                check(last.pid==temp.cid||page.path.any{it.cid==last.pid&&it.pid==temp.cid&&it.name in TempCategoryPolicy.categories}){"不在临时下载分类目录"}
                return page
            }
            check(allowMove()&&!PreviewUse.busy()){"请先结束播放或传输"}
            verifyRoot()
            val members=store.batchReceipts(account).filter{it.root==cid&&it.outcome!=BatchSubmitOutcome.REJECTED}
            if(members.isEmpty())return@withContext "未找到可靠批次凭据，文件保留原位"
            val pending=members.filter{it.convertedCid==null}
            var moved=0
            var checked=0
            for(member in pending){
                if(!allowMove()||PreviewUse.busy())break
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                checked++
                try{
                    if(convertBatchResource(account,member.hash,cid,allowMove)!=null)moved++
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                    if(DirectoryRequestGuard.stop(e))throw e
                    UnifiedLog.event("magnet_batch","selected_convert_pending",error=e)
                }
                onProgress("已转换 $moved / ${pending.size} 个磁力")
            }
            val remaining=store.batchReceipts(account).filter{it.root==cid&&it.outcome!=BatchSubmitOutcome.REJECTED&&it.convertedCid==null}
            var recycled=false
            if(remaining.isEmpty()&&allowMove()&&!PreviewUse.busy()){
                // Recheck under the same mutation lock. Never recycle a nonempty shared root,
                // an unconfirmed listing, or a directory with pending playback/archive work.
                recycled=submitLock.withLock{
                    val all=store.batchReceipts(account).filter{it.root==cid}
                    if(all.isEmpty()||all.any{it.outcome!=BatchSubmitOutcome.REJECTED&&it.convertedCid==null}||
                        store.pendingPlayed(account).any{p->all.any{it.playbackKey==p.recordKey}}||
                        !allowMove()||PreviewUse.busy())return@withLock false
                    val after=verifyRoot()
                    if(after.count!=0||after.fileBeanList.isNotEmpty())return@withLock false
                    val final=verifyRoot()
                    if(final.count!=0||final.fileBeanList.isNotEmpty()||!allowMove()||PreviewUse.busy())return@withLock false
                    val parent=final.path.last().pid
                    session.requireValid()
                    val result=repo.delete(parent,cid)
                    session.requireValid()
                    if(result.state){
                        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(parent)
                        UnifiedLog.event("magnet_batch","selected_empty_root_recycled")
                    }
                    result.state
                }
            }
            UnifiedLog.event("magnet_batch","selected_convert_done",code=moved)
            "已转换 $moved 个磁力"+(if(remaining.isNotEmpty())"；${remaining.size} 个待核实，保留原位" else "")+
                (if(recycled)"；空批次已移入回收站" else "；未删除批次目录")
        }

    /** Explicit single-folder operation. No history lookup or sibling directory traversal. */
    suspend fun classifySelectedFolder(account:String,cid:String,name:String,category:String?,allowMove:suspend ()->Boolean={true}):String=submitLock.withLock{
        require(DirectoryScope.validId(cid)&&cid!="0"&&name !in TempCategoryPolicy.categories)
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
        check(actual==temp.cid||ancestors.any{it.cid==actual&&it.pid==temp.cid&&it.name in TempCategoryPolicy.categories}){"仅支持临时目录下的任务文件夹"}
        val record=store.activeRecords(account).firstOrNull{it.cid==cid&&it.name==name}
        val batchMembers=store.batchReceipts(account).filter{it.root==cid&&it.outcome!=BatchSubmitOutcome.REJECTED}
        check(batchMembers.size<=1){"共用批次目录包含多个磁力，请勿整体分类"}
        val reverse=store.reverseMagnets(account,cid,true)
        check(reverse.size<=1){"该文件夹关联多个磁力，不能整体自动分类"}
        val match=reverse.singleOrNull()
        val selected=category?:store.manualCategory(account,cid,match?.hash?:record?.hash)?:run{
            val hash=match?.hash?:record?.hash.orEmpty()
            val title=match?.name?:record?.magnetName?.let{MagnetTitlePolicy.valid(hash,it)}
            val localPositive=match?.category==TempCategoryPolicy.LTX||record?.observedLtx==true||store.index.hasLtx(account,hash)
            if(localPositive||title?.contains("LTX",true)==true)return@run TempCategoryPolicy.LTX
            // Read only the selected folder, at most one additional page. A filename is
            // positive evidence only; a partial listing cannot prove absence of LTX.
            val listing=repo.getFiles(cid=cid,limit=200,offset=0,fcMix=1)
            session.requireValid()
            check(listing.isSuccess&&DirectoryScope.matches(cid,listing.cid,listing.path.lastOrNull()?.cid)){"无法读取当前文件夹，请手动选择分类"}
            val names=listing.fileBeanList.map{it.name}
            if(names.any{it.contains("LTX",true)}){
                if(record!=null)store.observeLtx(record)
                if(hash.isNotBlank())store.index.recordLtx(account,hash,names)
                TempCategoryPolicy.LTX
            }else if(title!=null&&listing.count>0&&listing.count<=names.size&&listing.fileBeanList.none{it.fileId.isBlank()})TempCategoryPolicy.OTHER
            else if(!name.startsWith("Y115-preview-",true)&&name.contains("LTX",true))TempCategoryPolicy.LTX
            else if(names.isNotEmpty()&&listing.count>0&&listing.count<=names.size&&listing.fileBeanList.none{it.fileId.isBlank()})TempCategoryPolicy.OTHER
            else error("当前文件夹未取得完整分类证据，请手动选择 LTX 或其他")
        }
        require(selected in TempCategoryPolicy.categories)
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
        if(category!=null&&category!=TempCategoryPolicy.UNKNOWN){
            store.setManualCategory(account,cid,match?.hash?:record?.hash,category)
        }
        UnifiedLog.event("magnet","manual_category_done")
        selected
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
        if(layout.classifyTemp&&!record.observedLtx&&result.files.any{it.path.contains("LTX",ignoreCase=true)})store.observeLtx(record)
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
            store.index.tracked(account,"temp",hash).filter{it.source !in known}
        val entries=mutableListOf<PreviewEntry>()
        for((folder,expected) in tracked.groupBy{it.folder}){
            val epoch=MagnetIndex.epoch()
            val actual=try{(if(strict)directEntries(session,folder) else readBatch?.folder(folder){directEntries(session,folder)}?:directEntries(session,folder)).filter{DirectoryScope.fileBelongs(folder,it.parentId,it.categoryId)}}
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                    UnifiedLog.event("magnet","indexed_folder_unconfirmed",error=e)
                    if(strict){
                        val checkPage=repo.getFiles(cid=folder,limit=1,fcMix=1)
                        session.requireValid()
                        if(!MagnetRoutePolicy.confirmedMissing(checkPage.state,checkPage.errNo,checkPage.error))throw e
                    }
                    continue
                }
            session.requireValid()
            for((location,rows) in expected.groupBy{it.location}){
                updateIndex{store.index.verifyMoved(account,folder,location,rows,actual,epoch)}
            }
            val byId=actual.associateBy{it.fileId}
            expected.forEach{row->
                val file=byId[row.fileId]
                if(file!=null&&file.pickCode==row.pickCode&&MagnetFilter.isVideo(file.name,file.isVideo==1))
                    entries.add(PreviewEntry(file,folder,file.name))
            }
        }
        // Only search recovery roots for identities not already verified in their tracked folders.
        val missing=tracked.any{row->entries.none{it.file.fileId==row.fileId&&it.file.pickCode==row.pickCode}}
        val recordKeys=store.records(account).filter{it.hash==hash}.map{it.key}.toSet()
        val pendingMissing=recordKeys.isNotEmpty()&&store.pendingPlayed(account).any{row->
            row.recordKey in recordKeys&&entries.none{it.file.fileId==row.fileId&&it.file.pickCode==row.pickCode}
        }
        if(missing||pendingMissing)entries.addAll(recoverMovedFiles(account,hash,strict))
        session.requireValid()
        return entries.distinctBy{it.file.fileId}.sortedBy{it.path}
    }

    /** Recover previously observed file identities after moves, including legacy archive folders.
     * A name or file SHA1 is never treated as a torrent hash.
     */
    private suspend fun recoverMovedFiles(account:String,hash:String,strict:Boolean):List<PreviewEntry>{
        val session=SessionGuard.capture(account)
        val records=store.records(account).filter{it.hash==hash}.associateBy{it.key}
        val evidence=mutableMapOf<Pair<String,String>,String>()
        for(location in listOf("temp","played","saved")){
            store.index.tracked(account,location,hash).forEach{row->evidence[row.fileId to row.pickCode]=row.source}
        }
        store.pendingPlayed(account).forEach{pending->
            records[pending.recordKey]?.let{record->evidence[pending.fileId to pending.pickCode]=record.cid}
        }
        if(evidence.isEmpty())return emptyList()
        val found=mutableListOf<PreviewEntry>()
        val folders=linkedMapOf<String,String>()
        suspend fun resolve(location:String,action:suspend ()->String?){
            try{action()?.let{if(it!="0"&&DirectoryScope.validId(it))folders[it]=location}}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet","archive_discovery_unconfirmed",error=e);if(strict)throw e}
        }
        resolve("played"){existingManagedFolder(account,CloudFolder.PLAYED,allowShared=!strict)}
        resolve("saved"){existingManagedFolder(account,CloudFolder.SAVED,allowShared=!strict)}
        listOfNotNull(store.playedRoot(account),store.legacyPlayedRoot(account)).distinctBy{it.cid}.forEach{root->
            resolve("played"){
                val parent=root.parent?:"0"
                val rows=if(!strict)readBatch?.folder(parent){directEntries(session,parent)}else null
                val valid=if(rows==null)containsFolder(session,parent,root.cid,root.name)else rows.any{
                    it.fileId.isBlank()&&it.categoryId==root.cid&&it.name==root.name&&DirectoryScope.childFolder(parent,it.categoryId,it.parentId)
                }
                root.cid.takeIf{valid}
            }
        }
        resolve("saved"){layout.manualCid.ifBlank{null}}
        for((folder,location) in folders){
            try{
                val files=if(strict)directEntries(session,folder) else readBatch?.folder(folder){directEntries(session,folder)}?:directEntries(session,folder)
                session.requireValid()
                files.filter{DirectoryScope.fileBelongs(folder,it.parentId,it.categoryId)&&MagnetFilter.isVideo(it.name,it.isVideo==1)}.forEach{file->
                    val source=evidence[file.fileId to file.pickCode]?:return@forEach
                    updateIndex{store.index.recordMove(account,hash,source,folder,file.fileId,file.pickCode,location,true)}
                    found.add(PreviewEntry(file,folder,file.name))
                }
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet","archive_recovery_unconfirmed",error=e);if(strict)throw e}
        }
        if(found.isNotEmpty())UnifiedLog.event("magnet","archive_identity_recovered",code=found.size)
        return found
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
        val parents=listOf(temp)+TempCategoryPolicy.categories.mapNotNull{findFolder(temp,it)}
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
    fun hasLocalCloudHistory(account:String,hash:String):Boolean=store.index.hasPreferredCompletedHistory(account,hash)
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
        val shared=readBatch.takeIf{allowShared}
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
        val state = taskState(latest,listOf(OfflineTaskType.CompletedList),20)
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
    suspend fun cleanup(record:PreviewRecord,automatic:Boolean=false,retentionDays:Int?=null):Boolean =
        cleanupService.cleanup(record,automatic,retentionDays)
    companion object {
        private val submitLock = Mutex();private val indexRebuildLock=Mutex() }
}
