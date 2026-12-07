package github.zerorooot.nap511.y115

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.concurrent.atomic.AtomicInteger

data class PreviewRecord(val account: String, val key: String, val hash: String, val cid: String,
    val parent: String, val name: String, val created: Long, val touched: Long, val submitted: Boolean = false,val superseded:Boolean=false,val magnetName:String?=null,val classificationVerified:Boolean=false,val pendingCategoryParent:String?=null,val observedLtx:Boolean=false,val freshDownload:Boolean=false,val completedProof:Boolean=false,val oldCleanupKeys:List<String>?=null)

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
    private fun read(): List<PreviewRecord> = try {
        gson.fromJson<List<PreviewRecord>>(prefs.getString("records", "[]"),
            object : TypeToken<List<PreviewRecord>>() {}.type) ?: emptyList()
    } catch (_: Exception) { emptyList() }
    fun records(account: String) = synchronized(lock) { read().filter { it.account == account }.sortedByDescending { it.touched } }
    fun activeRecords(account:String)=records(account).filterNot{it.superseded}
    /** Keep former records for archive provenance; only replace the active download pointer. */
    fun replaceActive(item:PreviewRecord)=synchronized(lock){
        val list=read().filterNot{it.account==item.account&&it.cid==item.cid}.map{
            if(it.account==item.account&&it.hash==item.hash)it.copy(superseded=true)else it
        }+item.copy(superseded=false)
        check(prefs.edit().putString("records",gson.toJson(list)).commit()){"历史记录替换失败"}
    }
    fun put(item: PreviewRecord) = synchronized(lock) {
        val old=read()
        val current=old.firstOrNull{it.account==item.account&&it.key==item.key&&it.cid==item.cid}
        // A playback/refresh touch must never overwrite a verified cloud folder relocation.
        val merged=current?.let{item.copy(parent=it.parent,magnetName=it.magnetName?:item.magnetName,
            classificationVerified=it.classificationVerified&&(!item.observedLtx||it.observedLtx),pendingCategoryParent=it.pendingCategoryParent,observedLtx=it.observedLtx||item.observedLtx,
            submitted=it.submitted||item.submitted,superseded=it.superseded,freshDownload=it.freshDownload||item.freshDownload,completedProof=it.completedProof||item.completedProof,oldCleanupKeys=it.oldCleanupKeys)}?:item
        val list = old.filterNot { it.account == item.account && it.cid == item.cid } + merged
        check(prefs.edit().putString("records", gson.toJson(list)).commit()) { "临时目录记录保存失败" }
    }
    fun rememberTaskName(item:PreviewRecord,name:String?):PreviewRecord=synchronized(lock){
        val all=read()
        val current=all.firstOrNull{it.account==item.account&&it.key==item.key&&it.cid==item.cid}?:return@synchronized item
        val valid=MagnetTitlePolicy.valid(item.hash,name)?:return@synchronized current
        if(current.magnetName==valid)return@synchronized current
        val updated=current.copy(magnetName=valid)
        check(prefs.edit().putString("records",gson.toJson(all.map{if(it==current)updated else it})).commit()){"任务名称保存失败"}
        updated
    }
    fun markCompleted(item:PreviewRecord)=synchronized(lock){
        val all=read()
        val current=all.firstOrNull{it.account==item.account&&it.key==item.key&&it.cid==item.cid}?:return@synchronized
        if(!current.completedProof)check(prefs.edit().putString("records",gson.toJson(all.map{if(it==current)it.copy(completedProof=true,submitted=true)else it})).commit()){"完成凭据保存失败"}
        runCatching{index.recordCompleted(current.account,listOf(current.hash))}.onFailure{UnifiedLog.event("magnet_index","completion_history_failed",error=it)}
    }
    /** Only remove consent targets from the persisted plan; stale UI touches cannot restore them. */
    fun finishOldCleanup(item:PreviewRecord,key:String)=synchronized(lock){
        val all=read()
        val current=all.firstOrNull{it.account==item.account&&it.key==item.key&&it.cid==item.cid}?:return@synchronized
        val remaining=current.oldCleanupKeys.orEmpty().filterNot{it==key}
        check(prefs.edit().putString("records",gson.toJson(all.map{if(it==current)it.copy(oldCleanupKeys=remaining)else it})).commit()){"旧文件清理记录保存失败"}
    }
    fun latest(item:PreviewRecord):PreviewRecord?=records(item.account).firstOrNull{it.key==item.key&&it.cid==item.cid}
    fun observeLtx(item:PreviewRecord)=synchronized(lock){
        val all=read()
        val current=all.firstOrNull{it.account==item.account&&it.key==item.key&&it.cid==item.cid}?:return@synchronized
        if(!current.observedLtx)check(prefs.edit().putString("records",gson.toJson(all.map{if(it==current)it.copy(observedLtx=true,classificationVerified=false)else it})).commit()){"分类证据保存失败"}
    }
    fun categoryUpdate(item:PreviewRecord,parent:String,verified:Boolean,taskName:String?,pending:String?):PreviewRecord=synchronized(lock){
        val all=read()
        val current=all.firstOrNull{it.account==item.account&&it.key==item.key&&it.cid==item.cid}?:error("临时任务记录已不存在")
        val updated=current.copy(parent=parent,classificationVerified=verified,pendingCategoryParent=pending,
            magnetName=MagnetTitlePolicy.valid(current.hash,taskName)?:current.magnetName,submitted=true)
        check(prefs.edit().putString("records",gson.toJson(all.filterNot{it.account==item.account&&it.cid==item.cid}+updated)).commit()){"分类记录保存失败"}
        updated
    }
    fun remove(item: PreviewRecord) = synchronized(lock) {
        prefs.edit().putString("records", gson.toJson(read().filterNot { it.account == item.account && it.cid == item.cid })).commit()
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
    fun pendingPlayed(account:String):List<PlayedPending> = synchronized(lock){
        gson.fromJson<List<PlayedPending>>(prefs.getString("played_pending_$account","[]"),
            object:TypeToken<List<PlayedPending>>(){}.type)?:emptyList()
    }
    fun markPlayed(account:String,recordKey:String,fileId:String,pickCode:String)=synchronized(lock){
        SessionGuard.capture(account)
        if(!DirectoryScope.validId(fileId)||fileId=="0"||pickCode.isBlank()||
            (records(account).none{it.key==recordKey}&&batchReceipts(account).none{it.playbackKey==recordKey&&it.resourceId!=null&&it.outcome==BatchSubmitOutcome.ACCEPTED}))return@synchronized false
        val pending=pendingPlayed(account)
        if(pending.any{it.fileId==fileId})return@synchronized true
        check(pending.size<5000){"已播放待归档记录已满"}
        check(prefs.edit().putString("played_pending_$account",gson.toJson(pending+PlayedPending(recordKey,fileId,pickCode))).commit()){"无法保存已播放记录"}
        true
    }
    fun clearPlayed(account:String,ids:Set<String>)=synchronized(lock){
        check(prefs.edit().putString("played_pending_$account",gson.toJson(pendingPlayed(account).filterNot{it.fileId in ids})).commit()){"无法更新归档记录"}
    }
    // Separate from PreviewRecord: a batch root must never enter whole-folder archive or cleanup.
    fun batchReceipts(account:String):List<BatchDownloadReceipt> = synchronized(lock){
        gson.fromJson<List<BatchDownloadReceipt>>(prefs.getString("batch_receipts_"+account,"[]"),
            object:TypeToken<List<BatchDownloadReceipt>>(){}.type)?:emptyList()
    }
    /** A confirmed independent redownload supersedes routing, not historical batch provenance. */
    fun batchReceipt(account:String,hash:String):BatchDownloadReceipt?=synchronized(lock){
        val receipt=batchReceipts(account).lastOrNull{it.hash.equals(hash,true)}?:return@synchronized null
        if(receipt.convertedCid!=null)return@synchronized null
        val newer=activeRecords(account).any{it.hash.equals(hash,true)&&it.freshDownload&&it.submitted&&it.created>=receipt.created}
        receipt.takeUnless{newer}
    }
    fun putBatchReceipts(account:String,receipts:List<BatchDownloadReceipt>)=synchronized(lock){
        val old=batchReceipts(account)
        val keys=receipts.map{it.hash to it.root}.toSet()
        check(prefs.edit().putString("batch_receipts_"+account,gson.toJson(old.filterNot{(it.hash to it.root) in keys}+receipts)).commit()){"批量提交凭据保存失败"}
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
    fun categoryScanStamp(item:PreviewRecord):String?=prefs.getString("category_scan_"+item.account+"_"+item.key,null)
    fun rememberCategoryScan(item:PreviewRecord,stamp:String){prefs.edit().putString("category_scan_"+item.account+"_"+item.key,stamp).apply()}
    fun autoCategoryRepair(account:String)=prefs.getBoolean("category_repair_auto_$account",false)
    fun setAutoCategoryRepair(account:String,enabled:Boolean){
        check(prefs.edit().putBoolean("category_repair_auto_$account",enabled).commit()){"自动分类修复设置保存失败"}
    }
    fun retention(account: String) = prefs.getInt("retention_$account", 0).coerceIn(0, 30)
    fun setRetention(account: String, days: Int) { prefs.edit().putInt("retention_$account", days.coerceIn(0, 30)).apply() }
    companion object { private val lock = Any() }
}
