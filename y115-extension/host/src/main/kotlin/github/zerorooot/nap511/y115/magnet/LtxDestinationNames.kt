package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import android.os.SystemClock
import java.util.Locale

/**
 * Shared, direct-child name index of the archive destination only. The archive mutex
 * serializes callers; local mutation notifications can also arrive from the file browser.
 * Pages survive per-folder request budgets. Never conclude absence from a partial listing.
 */
internal object LtxDestinationNames {
    private class Snapshot(val account:String,val target:String,val revision:Long){
        val rows=linkedMapOf<String,FileBean>()
        val names=mutableMapOf<String,MutableSet<String>>()
        var count=-1
        var offset=0
        var complete=false
        var checked=0L
        var completedAt=0L
        fun add(file:FileBean){
            val id=file.fileId.ifBlank{file.categoryId}
            rows.put(id,file)?.let{old->
                names[key(old.name)]?.let{set->set.remove(id);if(set.isEmpty())names.remove(key(old.name))}
            }
            names.getOrPut(key(file.name)){linkedSetOf()}.add(id)
        }
    }
    private data class Expected(val account:String,val target:String,val rows:List<FileBean>)
    private val lock=Any()
    private var snapshot:Snapshot?=null
    private var expected:Expected?=null
    private var sequence=0L
    private fun key(name:String)=name.lowercase(Locale.ROOT)
    fun progress():Long=synchronized(lock){sequence}
    private fun current(account:String,target:String):Snapshot?=snapshot?.takeIf{
        it.account==account&&it.target==target&&it.revision==UserSessionManager.revision.value
    }
    fun invalidate(account:String,folder:String?=null):Unit=synchronized(lock){
        if(snapshot?.let{it.account==account&&(folder==null||it.target==folder)}==true)snapshot=null
    }
    fun expectMove(account:String,target:String,rows:List<FileBean>):Unit=synchronized(lock){
        expected=Expected(account,target,rows)
    }
    fun rejectExpectedMove(account:String,target:String):Unit=synchronized(lock){
        if(expected?.let{it.account==account&&it.target==target}==true)expected=null
    }
    fun finishExpectedMove(account:String,target:String):Unit=synchronized(lock){
        if(expected?.let{it.account==account&&it.target==target}==true){
            // No successful mutation callback: a remote move may still have taken place.
            expected=null
            invalidate(account,target)
        }
    }
    fun onMove(account:String,ids:Collection<String>,destination:String):Unit=synchronized(lock){
        val plan=expected?.takeIf{it.account==account&&it.target==destination&&it.rows.map{row->row.fileId}.toSet()==ids.toSet()}
        if(plan!=null)expected=null
        val s=snapshot?.takeIf{it.account==account}?:return@synchronized
        if(destination==s.target){
            if(plan==null||!s.complete){snapshot=null;return@synchronized}
            plan.rows.forEach{s.add(it)}
            s.count=s.rows.size
            s.offset=s.count
        }else if(ids.any{it==s.target||it in s.rows}){
            snapshot=null
        }
        // If a direct child not yet seen during a scan was moved, next-page count
        // mismatch forces a safe restart instead of treating a partial index as complete.
    }
    fun confirm(account:String,target:String,file:FileBean):Unit=synchronized(lock){
        val s=current(account,target)?:return@synchronized
        if(!s.complete)return@synchronized
        if(file.fileId !in s.rows){snapshot=null;return@synchronized}
        s.add(file)
    }
    fun matches(account:String,target:String,name:String):List<FileBean>?=synchronized(lock){
        val s=current(account,target)?.takeIf{it.complete}?:return@synchronized null
        s.names[key(name)].orEmpty().mapNotNull{s.rows[it]}
    }
    suspend fun ensure(repo:FileRepository,account:String,target:String,allowMove:suspend ()->Boolean,beforeRead:()->Unit){
        val session=SessionGuard.capture(account)
        val s=synchronized(lock){
            val now=SystemClock.elapsedRealtime()
            val existing=current(account,target)
            if(existing==null||(existing.complete&&now-existing.completedAt>15*60_000L)){
                Snapshot(account,target,UserSessionManager.revision.value).also{snapshot=it}
            }else existing
        }
        // An occasional one-row probe detects external additions/deletions without
        // fetching thousands of names repeatedly. Local mutations invalidate or update the index.
        if(s.complete&&SystemClock.elapsedRealtime()-s.checked>=30_000L){
            check(allowMove()){"LTX 目标目录核实暂停"}
            beforeRead()
            val probe=repo.getFiles(cid=target,limit=1,offset=0,fcMix=1)
            session.requireValid()
            check(probe.isSuccess&&DirectoryScope.matches(target,probe.cid,probe.path.lastOrNull()?.cid)){"LTX 目标目录核实失败"}
            synchronized(lock){
                if(snapshot!==s)throw DirectoryScanStopped("LTX 目标目录已变化")
                if(probe.count!=s.count){snapshot=null;throw DirectoryScanStopped("LTX 目标目录数量已变化，重新索引")}
                s.checked=SystemClock.elapsedRealtime()
            }
        }
        while(!s.complete){
            check(allowMove()){"LTX 目标目录核实暂停"}
            beforeRead()
            val offset=s.offset
            val page=repo.getFiles(cid=target,limit=200,offset=offset,fcMix=1)
            session.requireValid()
            synchronized(lock){
                if(snapshot!==s)throw DirectoryScanStopped("LTX 目标目录已变化")
                if(!page.isSuccess||!DirectoryScope.matches(target,page.cid,page.path.lastOrNull()?.cid)){
                    snapshot=null;error("LTX 目标目录响应无效")
                }
                val rows=page.fileBeanList
                val next=offset+rows.size
                if(page.count<0||(s.count>=0&&page.count!=s.count)||next>page.count||(rows.isEmpty()&&next<page.count)){
                    snapshot=null;throw DirectoryScanStopped("LTX 目标目录分页变化，重新索引")
                }
                val ids=rows.map{it.fileId.ifBlank{it.categoryId}}
                val valid=ids.all{DirectoryScope.validId(it)&&it!="0"}&&ids.distinct().size==ids.size&&ids.none{it in s.rows}&&
                    rows.all{file->if(file.fileId.isNotBlank())DirectoryScope.fileBelongs(target,file.parentId,file.categoryId)
                        else DirectoryScope.childFolder(target,file.categoryId,file.parentId)}
                if(!valid){snapshot=null;error("LTX 目标目录分页重复或文件归属异常")}
                s.count=page.count
                rows.forEach{s.add(it)}
                s.offset=next
                s.complete=next==s.count
                s.checked=SystemClock.elapsedRealtime()
                sequence++
                if(s.complete){
                    s.completedAt=s.checked
                    UnifiedLog.event("magnet","ltx_destination_index_ready",code=s.count)
                }else UnifiedLog.event("magnet","ltx_destination_index_page",code=s.offset)
            }
        }
    }
}
