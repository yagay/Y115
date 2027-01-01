package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException

data class OfflineTaskResource(val directory:String,val file:FileBean?=null,val exactBinding:Boolean=true)

/** User-initiated exact identity lookup; historical completion alone does not prove availability. */
suspend fun resolveOfflineTaskResource(context:Context,repo:FileRepository,account:String,row:OfflineUrlItem):OfflineTaskResource?{
    val session=SessionGuard.capture(account)
    val history=if(OfflineLink.parse(row.link)?.protocol==OfflineProtocol.ED2K)
        Ed2kHistory.get(context).bindingsForKey(account,row.key) else emptyList()
    val ids=(listOfNotNull(row.resourceId)+history.map{it.resourceId}).filter{DirectoryScope.validId(it)&&it!="0"&&it!=row.cid&&it!=row.resourceParentId}.distinct()
    val parents=(listOfNotNull(row.resourceParentId,row.moveTarget,row.cid)+history.map{it.parentId}).filter(DirectoryScope::validId).distinct()
    if(ids.isEmpty())return null
    val parsed=OfflineLink.parse(row.link)
    fun fileMatches(file:FileBean)=file.fileId in ids&&file.pickCode.isNotBlank()&&
        (parsed==null||parsed.protocol!=OfflineProtocol.ED2K||parsed.size!=null&&parsed.size==file.size.toLongOrNull())
    suspend fun scoped(cid:String,offset:Int=0,limit:Int=200):github.zerorooot.nap511.data.model.FilesBean?{
        session.requireValid()
        return try{
            repo.getFiles(cid,limit=limit,offset=offset,fcMix=1).also{session.requireValid()}
                .takeIf{it.isSuccess&&DirectoryScope.matches(cid,it.cid,it.path.lastOrNull()?.cid)}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){session.requireValid();UnifiedLog.event("offline","resource_scope_unavailable",error=e);null}
    }
    // Metadata can suggest a new parent after a move, but the listing must confirm the exact ID.
    val hinted=mutableListOf<String>()
    for(id in ids.take(5)){
        try{
            val info=repo.getFileInfo(id)
            session.requireValid()
            hinted.addAll(info.paths.takeLast(2).map{it.fileId}.filter{DirectoryScope.validId(it)&&it!=id})
        }catch(e:CancellationException){throw e}
        catch(e:Exception){session.requireValid();UnifiedLog.event("offline","resource_metadata_unavailable",error=e)}
    }
    for(parent in (hinted+parents).distinct().take(6)){
        var offset=0
        val seen=mutableSetOf<String>()
        for(pageNumber in 1..12){
            val epoch=Ed2kHistory.epoch()
            val page=scoped(parent,offset)?:break
            for(file in page.fileBeanList){
                if(fileMatches(file)&&DirectoryScope.fileBelongs(parent,file.parentId,file.categoryId)){
                    if(parsed?.protocol==OfflineProtocol.ED2K){
                        Ed2kHistory.get(context).remember(account,row.link,file.fileId,parent)
                        Ed2kHistory.observeExisting(context,account,parent,page,epoch)
                    }
                    return OfflineTaskResource(parent,file)
                }
            }
            val batch=page.fileBeanList.map{it.fileId.ifBlank{it.categoryId}}
            if(batch.isEmpty()||!batch.any{seen.add(it)}||offset+batch.size>=page.count)break
            offset+=batch.size
        }
    }
    // A task may identify its own folder instead of a file. Only open that exact verified folder.
    for(id in ids.take(6)){
        val page=scoped(id,limit=2)?:continue
        val exact=page.fileBeanList.firstOrNull{fileMatches(it)&&DirectoryScope.fileBelongs(id,it.parentId,it.categoryId)}
        if(exact!=null)return OfflineTaskResource(id,exact)
        // Expose a matching single file within a verified task folder for user-directed playback.
        // Do not turn name/size evidence alone into permanent file identity.
        val child=page.fileBeanList.singleOrNull()?.takeIf{
            page.count==1&&parsed!=null&&parsed.protocol==OfflineProtocol.ED2K&&parsed.name==it.name&&parsed.size==it.size.toLongOrNull()&&
                it.fileId.isNotBlank()&&it.pickCode.isNotBlank()&&DirectoryScope.fileBelongs(id,it.parentId,it.categoryId)
        }
        return OfflineTaskResource(id,child,exactBinding=false)
    }
    return null
}
