package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Destructive operations remain behind the same shared mutation lock and verified ownership. */
internal class PreviewCleanupService(
    private val repo:FileRepository,
    private val store:PreviewStore,
    private val submitLock:Mutex,
    private val layoutProvider:()->CloudDirectoryLayout,
    private val owned:suspend (PreviewRecord)->Boolean,
    private val finished:suspend (PreviewRecord)->Boolean,
    private val confirmedMissing:suspend (PreviewRecord)->Boolean,
    private val scan:suspend (PreviewRecord,((PreviewEntry)->Boolean)?)->PreviewScan,
    private val scanDirectory:suspend (String,String,String?,((PreviewEntry)->Boolean)?)->PreviewScan
){
    private val layout get()=layoutProvider()
    internal suspend fun cleanupFolderParent(session:SessionGuard,record:PreviewRecord):String?{
        val page=repo.getFiles(cid=record.cid,limit=1,fcMix=1)
        session.requireValid()
        val last=page.path.lastOrNull()?:return null
        if(!page.isSuccess||!DirectoryScope.matches(record.cid,page.cid,last.cid)||last.name!=record.name)return null
        val temp=page.path.firstOrNull{e->e.name==layout.temp&&page.path.any{root->root.cid==e.pid&&root.name==layout.root&&root.pid=="0"}}?:return null
        if(last.pid!=temp.cid&&page.path.none{it.cid==last.pid&&it.pid==temp.cid&&it.name in TempCategoryPolicy.categories})return null
        return last.pid
    }
    private fun duplicateCopies(old:PreviewScan,new:PreviewScan):Boolean{
        if(old.truncated||new.truncated||new.files.isEmpty())return false
        val newIds=new.files.map{it.file.fileId}.toSet()
        val available=new.files.toMutableList()
        for(entry in old.files){
            if(entry.file.fileId in newIds)return false
            val index=available.indexOfFirst{copy->
                val sameSize=copy.file.size==entry.file.size
                val bothSha=entry.file.sha1.isNotBlank()&&copy.file.sha1.isNotBlank()
                sameSize&&if(bothSha)entry.file.sha1.equals(copy.file.sha1,true)
                else copy.path==entry.path&&copy.file.name==entry.file.name
            }
            if(index<0)return false
            available.removeAt(index)
        }
        return true
    }
    /** Only the exact independently identified child of an old batch may be recycled. */
    private suspend fun cleanupBatchResource(current:PreviewRecord,key:String,newScan:PreviewScan,
        session:SessionGuard,allowDelete:suspend ()->Boolean):Boolean{
        val receipts=store.batchReceipts(current.account)
        val receipt=receipts.singleOrNull{it.playbackKey==key&&it.hash==current.hash}?:return false
        val cached=store.index.cloudHistory(current.account,hash=current.hash,completedOnly=true)
            .map{it.task}.filter{it.status==2&&it.wpPathId==receipt.root&&MagnetBatchPolicy.distinctResource(receipt.root,it.fileId)}
        val ids=(cached.map{it.fileId}+listOfNotNull(receipt.resourceId)).distinct()
        val resource=ids.singleOrNull()?:return false
        if(resource==current.cid||receipts.any{it.root==resource||it.hash!=current.hash&&it.resourceId==resource})return false
        val rootPage=repo.getFiles(cid=receipt.root,limit=200,fcMix=1)
        session.requireValid()
        val last=rootPage.path.lastOrNull()?:return false
        if(!rootPage.isSuccess||!DirectoryScope.matches(receipt.root,rootPage.cid,last.cid)||!last.name.startsWith("Y115-batch-"))return false
        val temp=rootPage.path.firstOrNull{e->e.name==layout.temp&&rootPage.path.any{root->root.cid==e.pid&&root.name==layout.root&&root.pid=="0"}}?:return false
        if(last.pid!=temp.cid&&rootPage.path.none{it.cid==last.pid&&it.pid==temp.cid&&it.name in TempCategoryPolicy.categories})return false
        val child=rootPage.fileBeanList.singleOrNull{e->
            if(e.fileId.isNotBlank())e.fileId==resource&&DirectoryScope.fileBelongs(receipt.root,e.parentId,e.categoryId)
            else e.categoryId==resource&&DirectoryScope.childFolder(receipt.root,e.categoryId,e.parentId)
        }?:return false
        if(store.pendingPlayed(current.account).any{it.recordKey==key})return false
        val oldScan=if(child.fileId.isNotBlank())PreviewScan(listOf(PreviewEntry(child,receipt.root,child.name)),false)
            else scanDirectory(current.account,resource,receipt.root,null)
        if(!duplicateCopies(oldScan,newScan)){UnifiedLog.event("magnet","redownload_batch_files_unmatched");return false}
        if(!allowDelete()||PreviewUse.videoBusy()||cleanupFolderParent(session,current)==null)return false
        session.requireValid()
        val result=repo.delete(receipt.root,resource)
        session.requireValid()
        if(!result.state)return false
        store.finishOldCleanup(current,key)
        store.index.invalidateIds(current.account,listOf(resource)+oldScan.files.map{it.file.fileId})
        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(receipt.root)
        UnifiedLog.event("magnet","redownload_old_batch_resource_recycled")
        return true
    }
    suspend fun cleanupReplaced(item:PreviewRecord,allowDelete:suspend ()->Boolean={true}):Int=submitLock.withLock{
        val current=store.latest(item)?:return@withLock 0
        val keys=current.oldCleanupKeys.orEmpty()
        if(keys.isEmpty()||current.superseded||!current.freshDownload||!current.submitted||
            !allowDelete()||PreviewUse.videoBusy())return@withLock 0
        val session=SessionGuard.capture(current.account)
        if(cleanupFolderParent(session,current)==null){UnifiedLog.event("magnet","redownload_cleanup_new_location_unconfirmed");return@withLock 0}
        if(!finished(current)){UnifiedLog.event("magnet","redownload_cleanup_new_incomplete");return@withLock 0}
        val newScan=scan(current,null)
        if(newScan.truncated||newScan.files.none{it.file.fileId.isNotBlank()&&it.file.pickCode.isNotBlank()}){
            UnifiedLog.event("magnet","redownload_cleanup_new_files_unconfirmed");return@withLock 0
        }
        var deleted=0
        for(key in keys.take(10)){
            if(!allowDelete()||PreviewUse.videoBusy())break
            try{
                if(key.startsWith("batch:")&&store.records(current.account).none{it.key==key}){
                    if(cleanupBatchResource(current,key,newScan,session,allowDelete))deleted++
                    else UnifiedLog.event("magnet","redownload_batch_cleanup_pending")
                    continue
                }
                val old=store.records(current.account).firstOrNull{it.key==key}
                if(old==null){store.finishOldCleanup(current,key);continue}
                if(!MagnetRoutePolicy.mayDeleteReplaced(current.hash,current.cid,old.hash,old.cid,old.superseded,old.submitted,true))continue
                if(store.pendingPlayed(current.account).any{it.recordKey==old.key})continue
                val parent=cleanupFolderParent(session,old)
                if(parent==null){
                    if(confirmedMissing(old)){store.remove(old);store.finishOldCleanup(current,key)}
                    else UnifiedLog.event("magnet","redownload_cleanup_old_location_unconfirmed")
                    continue
                }
                // The old exact directory may outlive its cloud task row. Cached completion
                // evidence can restore the proof, but never substitutes for comparing files.
                if(!old.completedProof){
                    val cached=store.index.cloudHistory(current.account,hash=old.hash,completedOnly=true).any{
                        it.task.status==2&&(it.task.wpPathId==old.cid||it.task.fileId==old.cid)}
                    if(cached)store.markCompleted(old)
                    else if(!finished(old)){UnifiedLog.event("magnet","redownload_cleanup_old_incomplete");continue}
                }
                val oldScan=scan(old,null)
                if(!duplicateCopies(oldScan,newScan)){UnifiedLog.event("magnet","redownload_old_files_unmatched");continue}
                if(!allowDelete()||PreviewUse.videoBusy()||cleanupFolderParent(session,old)!=parent||cleanupFolderParent(session,current)==null||
                    store.pendingPlayed(current.account).any{it.recordKey==old.key})continue
                session.requireValid()
                val result=repo.delete(parent,old.cid)
                session.requireValid()
                if(result.state){
                    store.remove(old);store.finishOldCleanup(current,key);deleted++
                    store.index.invalidateIds(current.account,oldScan.files.map{it.file.fileId})
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(parent)
                    UnifiedLog.event("magnet","redownload_old_folder_recycled")
                }else UnifiedLog.event("magnet","redownload_old_folder_delete_failed")
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;if(DirectoryRequestGuard.stop(e))throw e;UnifiedLog.event("magnet","redownload_old_cleanup_failed",error=e)}
        }
        deleted
    }
    suspend fun cleanupReplacedForAccount(account:String,allowDelete:suspend ()->Boolean={true}):Int{
        var count=0
        for(item in store.activeRecords(account).filter{it.oldCleanupKeys.orEmpty().isNotEmpty()}){
            if(!allowDelete())break
            count+=cleanupReplaced(item,allowDelete)
        }
        return count
    }
    suspend fun cleanupEmpty(record:PreviewRecord):Boolean=submitLock.withLock{
        if(PreviewUse.busy()||store.pendingPlayed(record.account).any{it.recordKey==record.key})return@withLock false
        val session=SessionGuard.capture(record.account)
        if(!record.submitted||!owned(record))return@withLock false
        val page=repo.getFiles(cid=record.cid,limit=1,fcMix=1)
        session.requireValid()
        if(!page.isSuccess||!DirectoryScope.matches(record.cid,page.cid,page.path.lastOrNull()?.cid)||page.count!=0||page.fileBeanList.isNotEmpty())return@withLock false
        if(!finished(record)||PreviewUse.busy()||!owned(record)||store.pendingPlayed(record.account).any{it.recordKey==record.key})return@withLock false
        val finalPage=repo.getFiles(cid=record.cid,limit=1,fcMix=1)
        session.requireValid()
        if(!finalPage.isSuccess||!DirectoryScope.matches(record.cid,finalPage.cid,finalPage.path.lastOrNull()?.cid)||finalPage.count!=0||finalPage.fileBeanList.isNotEmpty()||PreviewUse.busy())return@withLock false
        val result=repo.delete(record.parent,record.cid)
        session.requireValid()
        if(result.state){store.remove(record);UnifiedLog.event("magnet","empty_preview_cleaned")}
        result.state
    }
    suspend fun cleanup(record: PreviewRecord): Boolean = submitLock.withLock {
        val session=SessionGuard.capture(record.account)
        if (PreviewUse.videoBusy()) return@withLock false
        if(store.pendingPlayed(record.account).any{it.recordKey==record.key})return@withLock false
        if (!finished(record) || !owned(record)) return@withLock false
        session.requireValid()
        val latest = store.records(record.account).firstOrNull { it.cid == record.cid && it.key == record.key } ?: return@withLock false
        if (PreviewUse.videoBusy()) return@withLock false
        session.requireValid()
        if(latest.hash!=record.hash||latest.parent!=record.parent||latest.name!=record.name)return@withLock false
        if(!owned(latest)||store.pendingPlayed(latest.account).any{it.recordKey==latest.key})return@withLock false
        val parent=cleanupFolderParent(session,latest)?:return@withLock false
        if(parent!=record.parent||PreviewUse.videoBusy()||store.pendingPlayed(latest.account).any{it.recordKey==latest.key})return@withLock false
        session.requireValid()
        val result = repo.delete(parent, latest.cid)
        session.requireValid()
        if (result.state) store.remove(latest)
        result.state
    }

}
