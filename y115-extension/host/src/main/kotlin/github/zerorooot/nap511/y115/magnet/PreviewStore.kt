package github.zerorooot.nap511.y115

import android.content.Context
import com.google.gson.Gson
import java.util.concurrent.atomic.AtomicInteger

data class PreviewRecord(val account: String, val key: String, val hash: String, val cid: String,
    val parent: String, val name: String, val created: Long, val touched: Long, val submitted: Boolean = false,val superseded:Boolean=false,val magnetName:String?=null,val classificationVerified:Boolean=false,val pendingCategoryParent:String?=null,val observedLtx:Boolean=false,val freshDownload:Boolean=false,val completedProof:Boolean=false,val oldCleanupKeys:List<String>?=null,val fixedDestination:Boolean=false)

data class PlayedPending(val recordKey:String,val fileId:String,val pickCode:String)
data class PlayedRoot(val cid:String,val name:String,val parent:String?=null)

object PreviewUse {
    private val videos = AtomicInteger()
    private val screens = AtomicInteger()
    private val audio = AtomicInteger()
    fun audioOpened() { audio.incrementAndGet() }
    fun audioClosed() { audio.updateAndGet{(it-1).coerceAtLeast(0)} }
    fun videoOpened() { videos.incrementAndGet() }
    fun videoClosed() { videos.updateAndGet { (it - 1).coerceAtLeast(0) } }
    fun screenOpened() { screens.incrementAndGet() }
    fun screenClosed() { screens.updateAndGet { (it - 1).coerceAtLeast(0) } }
    fun videoBusy() = videos.get() > 0
    fun busy() = videoBusy() || screens.get() > 0 || audio.get() > 0
}


class PreviewStore(context: Context) {
    private val app=context.applicationContext
    internal val index by lazy { MagnetIndex.get(app) }
    private val prefs = context.applicationContext.getSharedPreferences("y115_previews", 0)
    private val gson = Gson()
    private val database=PreviewStateDatabase.get(app)
    fun records(account:String)=synchronized(lock){database.records(account)}
    fun activeRecords(account:String)=records(account).filterNot{it.superseded}
    /** Keep former records for archive provenance; only replace the active download pointer. */
    fun replaceActive(item:PreviewRecord)=synchronized(lock){database.replaceActive(item)}
    fun put(item: PreviewRecord) = synchronized(lock) {
        val current=database.record(item.account,item.cid)?.takeIf{it.key==item.key}
        // A playback/refresh touch must never overwrite a verified cloud folder relocation.
        val merged=current?.let{item.copy(parent=it.parent,magnetName=it.magnetName?:item.magnetName,
            classificationVerified=it.classificationVerified&&(!item.observedLtx||it.observedLtx),pendingCategoryParent=it.pendingCategoryParent,observedLtx=it.observedLtx||item.observedLtx,
            submitted=it.submitted||item.submitted,superseded=it.superseded,freshDownload=it.freshDownload||item.freshDownload,completedProof=it.completedProof||item.completedProof,oldCleanupKeys=it.oldCleanupKeys,fixedDestination=it.fixedDestination)}?:item
        database.putRecord(merged)
    }
    fun rememberTaskName(item:PreviewRecord,name:String?):PreviewRecord=synchronized(lock){
        val current=database.record(item.account,item.cid)?.takeIf{it.key==item.key}?:return@synchronized item
        val valid=MagnetTitlePolicy.valid(item.hash,name)?:return@synchronized current
        if(current.magnetName==valid)return@synchronized current
        val updated=current.copy(magnetName=valid)
        database.putRecord(updated)
        updated
    }
    fun markCompleted(item:PreviewRecord)=synchronized(lock){
        val current=database.record(item.account,item.cid)?.takeIf{it.key==item.key}?:return@synchronized
        if(!current.completedProof)database.putRecord(current.copy(completedProof=true,submitted=true))
        runCatching{index.recordCompleted(current.account,listOf(current.hash))}.onFailure{UnifiedLog.event("magnet_index","completion_history_failed",error=it)}
    }
    /** Only remove consent targets from the persisted plan; stale UI touches cannot restore them. */
    fun finishOldCleanup(item:PreviewRecord,key:String)=synchronized(lock){
        val current=database.record(item.account,item.cid)?.takeIf{it.key==item.key}?:return@synchronized
        val remaining=current.oldCleanupKeys.orEmpty().filterNot{it==key}
        database.putRecord(current.copy(oldCleanupKeys=remaining))
    }
    fun latest(item:PreviewRecord):PreviewRecord?=synchronized(lock){database.record(item.account,item.cid)?.takeIf{it.key==item.key}}
    fun observeLtx(item:PreviewRecord)=synchronized(lock){
        val current=database.record(item.account,item.cid)?.takeIf{it.key==item.key}?:return@synchronized
        if(!current.observedLtx)database.putRecord(current.copy(observedLtx=true,classificationVerified=current.fixedDestination))
    }
    fun categoryUpdate(item:PreviewRecord,parent:String,verified:Boolean,taskName:String?,pending:String?):PreviewRecord=synchronized(lock){
        val current=database.record(item.account,item.cid)?.takeIf{it.key==item.key}?:error("临时任务记录已不存在")
        val updated=current.copy(parent=parent,classificationVerified=verified,pendingCategoryParent=pending,
            magnetName=MagnetTitlePolicy.valid(current.hash,taskName)?:current.magnetName,submitted=true)
        database.putRecord(updated)
        updated
    }
    fun remove(item: PreviewRecord) = synchronized(lock) {
        database.removeRecord(item.account,item.cid)
        prefs.edit().remove(ltxCompletedKey(item)).apply()
        runCatching { index.invalidateSource(item.account,item.cid) }.onFailure { UnifiedLog.event("magnet_index","invalidate_failed",error=it) }
    }
    fun playedRoot(account:String):PlayedRoot?=synchronized(lock){
        prefs.getString("played_root_$account",null)?.let{gson.fromJson(it,PlayedRoot::class.java)}
    }
    fun legacyPlayedRoot(account:String):PlayedRoot?=synchronized(lock){
        prefs.getString("legacy_played_root_$account",null)?.let{gson.fromJson(it,PlayedRoot::class.java)}
    }
    fun putPlayedRoot(account:String,root:PlayedRoot)=synchronized(lock){
        val previous=playedRoot(account)
        val editor=prefs.edit()
        if(previous!=null&&previous.cid!=root.cid&&previous.parent==null)editor.putString("legacy_played_root_$account",gson.toJson(previous))
        check(editor.putString("played_root_$account",gson.toJson(root)).commit()){"已播放文件夹记录保存失败"}
    }
    fun cloudDirectory(account:String,parent:String,name:String):String?=synchronized(lock){
        prefs.getString("cloud_dir_${account}_${parent}_$name",null)
    }
    fun putCloudDirectory(account:String,parent:String,name:String,cid:String)=synchronized(lock){
        check(prefs.edit().putString("cloud_dir_${account}_${parent}_$name",cid).commit()){"云端目录记录保存失败"}
    }
    fun pendingPlayed(account:String):List<PlayedPending> = synchronized(lock){database.pendingPlayed(account)}
    fun markPlayed(account:String,recordKey:String,fileId:String,pickCode:String)=synchronized(lock){
        SessionGuard.capture(account)
        if(!DirectoryScope.validId(fileId)||fileId=="0"||pickCode.isBlank()||
            (records(account).none{it.key==recordKey}&&batchReceipts(account).none{it.playbackKey==recordKey&&it.resourceId!=null&&it.outcome==BatchSubmitOutcome.ACCEPTED}))return@synchronized false
        val pending=pendingPlayed(account)
        if(pending.any{it.fileId==fileId})return@synchronized true
        check(pending.size<5000){"已播放待归档记录已满"}
        database.addPlayed(account,PlayedPending(recordKey,fileId,pickCode))
        true
    }
    fun clearPlayed(account:String,ids:Set<String>)=synchronized(lock){
        database.clearPlayed(account,ids)
    }
    // Separate from PreviewRecord: a batch root must never enter whole-folder archive or cleanup.
    fun batchReceipts(account:String):List<BatchDownloadReceipt> = synchronized(lock){database.receipts(account)}
    /** A confirmed independent redownload supersedes routing, not historical batch provenance. */
    fun batchReceipt(account:String,hash:String):BatchDownloadReceipt?=synchronized(lock){
        val receipt=batchReceipts(account).lastOrNull{it.hash.equals(hash,true)}?:return@synchronized null
        if(receipt.convertedCid!=null)return@synchronized null
        val newer=activeRecords(account).any{it.hash.equals(hash,true)&&it.freshDownload&&it.submitted&&it.created>=receipt.created}
        receipt.takeUnless{newer}
    }
    fun putBatchReceipts(account:String,receipts:List<BatchDownloadReceipt>)=synchronized(lock){
        database.putReceipts(account,receipts)
    }
    fun bindBatchResource(account:String,receipt:BatchDownloadReceipt,id:String)=synchronized(lock){
        val all=batchReceipts(account)
        val current=all.lastOrNull{it.hash==receipt.hash&&it.root==receipt.root}?:return@synchronized false
        if(!MagnetBatchPolicy.distinctResource(current.root,id)||
            current.resourceId?.let{it!=id}==true||
            all.any{it.hash!=current.hash&&it.resourceId==id}||all.any{it.root==id})return@synchronized false
        putBatchReceipts(account,listOf(current.copy(resourceId=id,outcome=BatchSubmitOutcome.ACCEPTED)))
        true
    }
    data class ReverseMagnet(val hash:String,val name:String?,val link:String,val original:Boolean,
        val category:String?)
    fun reverseMagnets(account:String,id:String,isFolder:Boolean,pickCode:String=""):List<ReverseMagnet>{
        if(account.isBlank()||id=="0"||!DirectoryScope.validId(id))return emptyList()
        val records=records(account)
        val receipts=batchReceipts(account).filter{it.outcome!=BatchSubmitOutcome.REJECTED}
        val historical=index.reverseTasks(account,id)
        val cached=index.cloudHistory(account,resource=id,completedOnly=true).filter{it.task.status==2&&receipts.none{r->r.root==id}}
        val queue=MagnetParseQueue(app)
        val items=queue.items(account)
        val hashes=buildSet<String>{
            addAll(index.reverseHashes(account,id,isFolder,pickCode))
            historical.forEach{add(it.hash)}
            cached.forEach{add(it.task.infoHash.lowercase(java.util.Locale.ROOT))}
            if(isFolder)records.filter{it.cid==id&&it.submitted}.forEach{add(it.hash)}
            receipts.filter{it.resourceId==id||isFolder&&it.root==id}.forEach{add(it.hash)}
        }.filter{it.matches(Regex("[0-9a-f]{40}"))}.sorted()
        return hashes.map{hash->
            val record=records.firstOrNull{it.hash==hash&&it.magnetName!=null}
            val item=items.firstOrNull{it.hash==hash&&MagnetIdentity.hash(it.link)==hash}
            val cachedTask=cached.firstOrNull{it.task.infoHash.equals(hash,true)}?.task?:index.cloudHistory(account,hash=hash).firstOrNull()?.task
            val title=MagnetTitlePolicy.choose(hash,queue.cachedTitle(account,hash),
                cloud=cachedTask?.name?:historical.firstOrNull{it.hash==hash}?.name,
                link=record?.magnetName?:item?.let{MagnetIdentity.displayName(it.link)})
            val name=title.name.takeIf{title.rank>MagnetTitlePolicy.FALLBACK}
            val category=manualCategory(account,id,hash)?:if(index.hasLtx(account,hash)||
                records.any{it.hash==hash&&it.observedLtx}||name?.contains("LTX",true)==true)TempCategoryPolicy.LTX else null
            val original=item?.link?:cachedTask?.url?.takeIf{MagnetIdentity.hash(it)==hash}
            ReverseMagnet(hash,name,original?:"magnet:?xt=urn:btih:$hash",original!=null,category)
        }
    }
    // User overrides are distinct from positive filename evidence and survive moves.
    fun manualCategory(account:String,cid:String,hash:String?=null):String?=synchronized(lock){
        val byFolder=prefs.getString("manual_category_cid_${account}_$cid",null)
        byFolder?:hash?.takeIf{it.matches(Regex("[0-9a-fA-F]{40}"))}?.let{
            prefs.getString("manual_category_hash_${account}_${it.lowercase(java.util.Locale.ROOT)}",null)
        }
    }
    fun setManualCategory(account:String,cid:String,hash:String?,category:String)=synchronized(lock){
        require(category==TempCategoryPolicy.LTX||category==TempCategoryPolicy.OTHER)
        val editor=prefs.edit().putString("manual_category_cid_${account}_$cid",category)
        hash?.takeIf{it.matches(Regex("[0-9a-fA-F]{40}"))}?.let{
            editor.putString("manual_category_hash_${account}_${it.lowercase(java.util.Locale.ROOT)}",category)
        }
        check(editor.commit()){"手动分类保存失败"}
    }
    internal fun categoryCachedTitle(account:String,hash:String):String?=MagnetParseQueue(app).cachedTitle(account,hash)?.name
    internal fun categoryEvidence(account:String,cid:String,scope:String):CategoryEvidenceScan?=
        prefs.getString("category_evidence_v1_${account}_${cid}_$scope",null)?.let{raw->runCatching{gson.fromJson(raw,CategoryEvidenceScan::class.java)}.getOrNull()}
    internal fun saveCategoryEvidence(account:String,cid:String,scope:String,scan:CategoryEvidenceScan){
        check(prefs.edit().putString("category_evidence_v1_${account}_${cid}_$scope",gson.toJson(scan)).commit()){"分类内容检查断点保存失败"}
    }
    internal fun clearCategoryEvidence(account:String,cid:String,scope:String){prefs.edit().remove("category_evidence_v1_${account}_${cid}_$scope").apply()}
    fun ltxArchiveAttempt(item:PreviewRecord)=prefs.getLong("ltx_attempt_"+item.account+"_"+item.key,0L)
    fun markLtxArchiveAttempt(item:PreviewRecord){prefs.edit().putLong("ltx_attempt_"+item.account+"_"+item.key,System.currentTimeMillis()).apply()}
    private fun ltxRetryKey(item:PreviewRecord)="ltx_retry_"+item.account+"_"+item.key
    private fun ltxFailureKey(item:PreviewRecord)="ltx_failures_"+item.account+"_"+item.key
    fun ltxArchiveDue(item:PreviewRecord,now:Long=System.currentTimeMillis())=now>=prefs.getLong(ltxRetryKey(item),0L)
    fun ltxArchiveProgress(item:PreviewRecord,progress:Boolean){
        val failures=if(progress)0 else (prefs.getInt(ltxFailureKey(item),0)+1).coerceAtMost(6)
        val delay=if(progress)0L else (15L*60*1000*(1L shl (failures-1))).coerceAtMost(6L*60*60*1000)
        prefs.edit().putInt(ltxFailureKey(item),failures).putLong(ltxRetryKey(item),System.currentTimeMillis()+delay).apply()
    }
    /** Recover an independent completed resource by exact CID, never by name or a shared download destination. */
    internal fun recoverLtxRecord(account:String,cid:String,name:String,parent:String):PreviewRecord?=synchronized(lock){
        if(account.isBlank()||!DirectoryScope.validId(cid)||cid=="0"||!DirectoryScope.validId(parent)||parent=="0"||name.startsWith("Y115-batch-",true)||batchReceipts(account).any{it.root==cid})return@synchronized null
        val existing=database.record(account,cid)
        if(existing?.superseded==true)return@synchronized null
        val completed=index.cloudHistory(account,resource=cid,completedOnly=true).map{it.task}.filter{it.status==2&&it.fileId==cid&&it.wpPathId!=cid&&it.infoHash.lowercase(java.util.Locale.ROOT).matches(Regex("[0-9a-f]{40}"))}
        val historyHashes=completed.map{it.infoHash.lowercase(java.util.Locale.ROOT)}.toSet()
        val archivedHashes=index.archivedSourceHashes(account,cid)
        val hashes=historyHashes+archivedHashes
        if(hashes.size!=1){
            if(hashes.isEmpty()&&existing!=null&&existing.submitted&&existing.completedProof&&existing.name==name)return@synchronized existing
            UnifiedLog.event("magnet",if(hashes.isEmpty())"ltx_cid_repair_no_exact_history" else "ltx_cid_repair_ambiguous")
            return@synchronized null
        }
        val hash=hashes.single()
        if(existing!=null&&existing.hash!=hash)return@synchronized null
        val title=completed.firstOrNull()?.name?:index.reverseTasks(account,cid).firstOrNull{it.hash==hash}?.name
        val now=System.currentTimeMillis()
        val repaired=existing?.copy(name=name,parent=parent,touched=now,submitted=true,completedProof=true,magnetName=MagnetTitlePolicy.valid(hash,title)?:existing.magnetName)
            ?:PreviewRecord(account,java.util.UUID.randomUUID().toString(),hash,cid,parent,name,now,now,submitted=true,completedProof=true,magnetName=MagnetTitlePolicy.valid(hash,title))
        database.putRecord(repaired)
        index.rememberReverseTask(account,cid,hash,repaired.magnetName)
        index.recordCompleted(account,listOf(hash))
        UnifiedLog.event("magnet",if(historyHashes.isEmpty())"ltx_cid_repair_archived_identity" else "ltx_cid_repair_exact_history")
        repaired
    }
    fun ltxArchivePending(item:PreviewRecord)=!item.fixedDestination&&prefs.getBoolean("ltx_archive_pending_"+item.account+"_"+item.key,false)
    private fun ltxCompletedKey(item:PreviewRecord)="ltx_archive_completed_v1_"+item.account+"_"+item.key
    private fun ltxLayoutStamp(layout:CloudDirectoryLayout)=gson.toJson(layout)
    fun ltxArchiveCompleted(item:PreviewRecord,layout:CloudDirectoryLayout):Boolean=
        !ltxArchivePending(item)&&prefs.getString(ltxCompletedKey(item),null)==ltxLayoutStamp(layout)
    fun enqueueExistingLtx(item:PreviewRecord,schedule:Boolean=true,layout:CloudDirectoryLayout?=null,recheck:Boolean=false):Boolean=synchronized(lock){
        val current=latest(item)?:return@synchronized false
        if(current.fixedDestination||current.superseded||!current.submitted)return@synchronized false
        val proof=current.completedProof||index.cloudHistory(current.account,hash=current.hash,completedOnly=true).any{it.task.status==2&&it.task.fileId==current.cid&&it.task.wpPathId!=current.cid}||index.archivedSourceHashes(current.account,current.cid)==setOf(current.hash)
        if(!proof||manualCategory(current.account,current.cid,current.hash)==TempCategoryPolicy.OTHER){
            UnifiedLog.event("magnet","ltx_existing_proof_missing")
            return@synchronized false
        }
        if(!current.completedProof)markCompleted(current)
        if(!current.observedLtx)observeLtx(current)
        if(!recheck&&layout!=null&&ltxArchiveCompleted(current,layout)){
            UnifiedLog.event("magnet","ltx_existing_already_archived")
            return@synchronized true
        }
        if(ltxArchivePending(current)){
            // Do not reset retry/backoff or the journal when another caller sees the same task.
            if(schedule)LtxArchiveWorker.schedule(app,current.account,true)
            return@synchronized true
        }
        queueLtxArchive(current)
        if(schedule)LtxArchiveWorker.schedule(app,current.account,true)
        UnifiedLog.event("magnet","ltx_existing_queued")
        true
    }
    fun queueLtxArchive(item:PreviewRecord){
        check(prefs.edit().remove(ltxCompletedKey(item)).putBoolean("ltx_archive_pending_"+item.account+"_"+item.key,true).commit())
    }
    private fun ltxJournalKey(item:PreviewRecord)="ltx_journal_"+item.account+"_"+item.key
    internal fun ltxJournal(item:PreviewRecord):LtxArchiveJournal?=
        prefs.getString(ltxJournalKey(item),null)?.let{raw->
            runCatching{gson.fromJson(raw,LtxArchiveJournal::class.java)}.getOrNull()
        }
    internal fun saveLtxJournal(item:PreviewRecord,journal:LtxArchiveJournal){
        check(prefs.edit().putString(ltxJournalKey(item),gson.toJson(journal)).commit()){"LTX 断点保存失败"}
    }
    fun finishLtxArchive(item:PreviewRecord,completedLayout:CloudDirectoryLayout?=null)=synchronized(lock){
        val editor=prefs.edit().remove("ltx_archive_pending_"+item.account+"_"+item.key).remove(ltxJournalKey(item)).remove(ltxRetryKey(item)).remove(ltxFailureKey(item)).remove("ltx_attempt_"+item.account+"_"+item.key)
        if(completedLayout!=null)editor.putString(ltxCompletedKey(item),ltxLayoutStamp(completedLayout))
        else editor.remove(ltxCompletedKey(item))
        check(editor.commit()){"LTX 归档完成状态保存失败"}
    }
    fun categoryScanStamp(item:PreviewRecord):String?=prefs.getString("category_scan_"+item.account+"_"+item.key,null)
    fun rememberCategoryScan(item:PreviewRecord,stamp:String){prefs.edit().putString("category_scan_"+item.account+"_"+item.key,stamp).apply()}
    fun autoCategoryRepair(account:String)=prefs.getBoolean("category_repair_auto_$account",false)
    fun setAutoCategoryRepair(account:String,enabled:Boolean){
        check(prefs.edit().putBoolean("category_repair_auto_$account",enabled).commit()){"自动分类修复设置保存失败"}
    }
    companion object { private val lock = Any() }
}
