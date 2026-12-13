package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.IOException

internal class ScopedSyncPaused:IOException("手动暂停指定目录同步")

/** Account-scoped, read-only cloud reconciliation. Only configured roots are scanned. */
internal class ScopedMagnetSync(private val context:Context, private val repo:FileRepository,
    private val index:MagnetIndex,private val account:String,private val config:String){
    private val prefs=context.getSharedPreferences("y115_cloud_history_settings",0)
    private fun key(name:String)="scope_"+name+"_"+account
    private val roots=config.split(",").filter{DirectoryScope.validId(it)&&it!="0"}.toSet()
    private val session=SessionGuard.capture(account)
    private val recursive=prefs.getBoolean(key("recursive"),true)
    private val repair=prefs.getBoolean(key("repair"),true)
    private val configuredLimit=prefs.getInt(key("pages"),8).coerceIn(1,24)
    private val limit:Int get()=if(manualRun)configuredLimit else minOf(configuredLimit,8)
    private val interval=prefs.getInt(key("delay"),3).coerceIn(3,60)*1000L
    private val signature=config+"|"+recursive
    private var manualRun=false
    private suspend fun ready(){
        validateScope()
        if(!manualRun&&MagnetParsePriority.active(account))throw MagnetPriorityDeferred()
        if(prefs.getBoolean(key("paused"),false))throw ScopedSyncPaused()
        DirectoryRequestGuard.checkReady()
        if(TransferGuard.active(context,account))throw DirectoryScanStopped("传输任务正在运行")
    }
    private fun validateScope(){
        session.requireValid()
        check(prefs.getString("scope_"+account,"")==config){"同步范围已修改"}
        check(prefs.getBoolean(key("recursive"),true)==recursive){"子目录设置已修改"}
        check(index.enabled()){"索引已关闭"}
    }
    private fun loadObject(name:String):JSONObject=JSONObject(prefs.getString(key(name),"{}")?: "{}")
    private fun inside(id:String,parents:JSONObject):Boolean{
        if(id in roots)return true
        if(!recursive)return false
        var current=id
        val seen=mutableSetOf<String>()
        while(DirectoryScope.validId(current)&&seen.add(current)){
            current=parents.optString(current)
            if(current in roots)return true
        }
        return false
    }
    private fun detach(id:String,parents:JSONObject):Set<String>{
        val removed=mutableSetOf(id)
        var changed=true
        while(changed){
            changed=false
            val keys=parents.keys()
            while(keys.hasNext()){
                val child=keys.next()
                if(parents.optString(child) in removed && removed.add(child))changed=true
            }
        }
        removed.forEach{parents.remove(it)}
        return removed
    }
    suspend fun run(manual:Boolean,publish:suspend(MagnetIndexProgress)->Unit):MagnetIndexProgress{
        if(!lock.tryLock())return MagnetIndexProgress("已有目录同步任务",scoped=true)
        try{manualRun=manual;return reconcile(manual,publish)}finally{lock.unlock()}
    }
    private suspend fun reconcile(manual:Boolean,publish:suspend(MagnetIndexProgress)->Unit):MagnetIndexProgress{
        require(roots.isNotEmpty())
        ready()
        val same=prefs.getString(key("signature"),"")==signature
        val parents=if(same)loadObject("parents") else JSONObject()
        val queue=ArrayDeque<String>()
        val saved=if(same)prefs.getString(key("queue"),"").orEmpty() else ""
        queue.addAll(saved.split(",").filter{it.matches(Regex("[0-9]{1,32}:[0-9]+"))})
        val seen=if(same)prefs.getStringSet(key("seen"),emptySet()).orEmpty().toMutableSet()else mutableSetOf()
        val tracked=listOf("temp","played","saved").flatMap{index.tracked(account,it)}
        val known=index.cloudHistory(account,completedOnly=true).map{it.task}.filter{it.status==2}.groupBy{it.fileId}
        var lastFull=if(same)prefs.getLong(key("full"),0L)else 0L
        fun enqueue(cid:String){
            if(inside(cid,parents)&&queue.none{it.substringBefore(':')==cid}){
                seen.remove(cid);queue.addLast(cid+":0")
            }
        }
        suspend fun checkpoint(){
            validateScope()
            check(prefs.edit().putString(key("signature"),signature).putString(key("parents"),parents.toString())
                .putString(key("queue"),queue.joinToString(",")).putStringSet(key("seen"),seen.toSet())
                .putLong(key("full"),lastFull).commit()){"保存同步断点失败"}
        }
        if(queue.isEmpty()&&(manual||!same||lastFull==0L||System.currentTimeMillis()-lastFull>=86400000L)){
            seen.clear();roots.forEach{enqueue(it)};lastFull=System.currentTimeMillis()
        }
        checkpoint()
        publish(MagnetIndexProgress("准备同步指定目录",pending=queue.size,scoped=true,directories=seen.size))
        var checked=0
        var recovered=0
        var scannedFiles=0
        var currentLabel=""
        fun status(stage:String)=MagnetIndexProgress(stage,done=checked,total=limit,checked=checked,pending=queue.size,
            scoped=true,current=currentLabel,directories=seen.size,files=scannedFiles,recovered=recovered)
        val idsKey=key("page_ids")
        while(queue.isNotEmpty()&&checked<limit){
            ready()
            val item=queue.first()
            val cid=item.substringBefore(':')
            val offset=item.substringAfter(':').toInt()
            if(!inside(cid,parents)){queue.removeFirst();checkpoint();continue}
            currentLabel="CID $cid · 偏移 $offset"
            publish(status("读取目录清单"))
            delay(interval)
            ready()
            val page=kotlinx.coroutines.withContext(DirectoryBudget(1)){repo.getFiles(cid=cid,limit=200,offset=offset,fcMix=1)}
            ready()
            check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"目录响应不一致"}
            if(cid !in roots&&page.path.none{it.cid in roots}){
                val removed=detach(cid,parents)
                index.invalidateIds(account,removed)
                queue.removeAll{it.substringBefore(':') in removed};checkpoint();continue
            }
            currentLabel=page.path.lastOrNull()?.name?.takeIf{it.isNotBlank()}?.let{"$it · CID $cid"}?:currentLabel
            val items=page.fileBeanList
            check(items.isNotEmpty()||offset>=page.count){"目录分页不完整"}
            val observed=if(offset==0)mutableSetOf<String>() else prefs.getStringSet(idsKey,emptySet()).orEmpty().toMutableSet()
            val epoch=MagnetIndex.epoch()
            for(f in items){
                if(f.fileId.isBlank()&&DirectoryScope.childFolder(cid,f.categoryId,f.parentId)){
                    observed.add(f.categoryId)
                    if(recursive){
                        parents.put(f.categoryId,cid)
                        if(f.categoryId !in seen)enqueue(f.categoryId)
                    }
                }else if(f.fileId.isNotBlank()&&DirectoryScope.fileBelongs(cid,f.parentId,f.categoryId)){
                    observed.add(f.fileId)
                    scannedFiles++
                    if(!repair)continue
                    val direct=(known[f.fileId].orEmpty().map{it.infoHash}+index.reverseHashes(account,f.fileId,false,f.pickCode)).map{it.lowercase()}.distinct()
                    // Exact completed-resource CID; reject ambiguous history and shared destinations.
                    var source=cid
                    val lineage=mutableSetOf<String>()
                    var inherited=emptyList<String>()
                    while(inside(source,parents)&&lineage.add(source)){
                        val matches=known[source].orEmpty().filter{it.wpPathId!=source}.map{it.infoHash.lowercase()}.distinct()
                        if(matches.isNotEmpty()){inherited=matches;break}
                        source=parents.optString(source)
                    }
                    val hashes=if(direct.isNotEmpty())direct else inherited.takeIf{it.size==1}.orEmpty()
                    for(hash in hashes.filter{it.matches(Regex("[0-9a-f]{40}"))}){
                        val existing=tracked.firstOrNull{it.hash==hash&&it.fileId==f.fileId&&it.pickCode==f.pickCode}
                        if(existing!=null)index.repairLocatedFile(account,existing,cid,f,epoch)
                        else index.recordScan(account,hash,if(direct.isNotEmpty())cid else source,PreviewScan(listOf(PreviewEntry(f,cid,f.name)),true),epoch)
                        index.rememberReverseTask(account,f.fileId,hash,null)
                        recovered++
                    }
                }else throw IOException("目录条目归属不一致")
            }
            queue.removeFirst()
            if(items.isNotEmpty()&&offset+items.size<page.count){
                queue.addFirst(cid+":"+(offset+items.size))
                check(prefs.edit().putStringSet(idsKey,observed.toSet()).commit())
            }else{
                // Verify absence only after a complete listing. Keep permanent history.
                val missing=tracked.filter{it.folder==cid&&it.fileId !in observed}.map{it.fileId}.toSet()
                val oldChildren=parents.keys().asSequence().filter{parents.optString(it)==cid&&it !in observed}.toList()
                val removed=oldChildren.flatMap{detach(it,parents)}.toSet()
                index.invalidateIds(account,missing+removed)
                queue.removeAll{it.substringBefore(':') in removed&&it.substringBefore(':') !in roots}
                seen.add(cid)
                prefs.edit().remove(idsKey).commit()
            }
            checked++;checkpoint()
            publish(status("指定目录校验"))
        }
        checkpoint()
        return status(if(queue.isEmpty())"指定目录同步完成" else "本轮结束，点击继续同步").copy(current="")
    }
    companion object{
        private val lock=Mutex()
    }
}
