package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineTaskType
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

data class MagnetDownloadLocation(val cid:String,val path:String,val status:String,val files:List<String>,val verified:Boolean=false)
data class MagnetDownloadLocations(val locations:List<MagnetDownloadLocation>,val unverified:Int,
    val limited:Boolean,val historyDisabled:Boolean,val tasks:List<PreviewTaskState> = emptyList(),
    val historyQueryFailed:Boolean=false)

/** Read-only evidence lookup for confirmation. Never submit, move, delete or create cloud files. */
class MagnetDownloadLocationLookup(private val repo:FileRepository,private val store:PreviewStore,
    private val previews:PreviewRepository){
    suspend fun find(account:String,hash:String,historyPages:Int,strictLocation:Boolean=false):MagnetDownloadLocations{
        require(hash.matches(Regex("[a-fA-F0-9]{40}")))
        val session=SessionGuard.capture(account)
        val locations=linkedMapOf<String,MagnetDownloadLocation>()
        val directoryEvidence=linkedMapOf<String,MagnetDirectoryEvidence>()
        var unverified=0
        var limited=false
        val historyDisabled=historyPages==0
        val checked=mutableSetOf<Pair<String,Set<String>>>()
        val matchedIdentity=mutableSetOf<Pair<String,String>>()
        var matchedTasks=emptyList<PreviewTaskState>()
        var historyQueryFailed=false
        suspend fun read(cid:String,record:PreviewRecord?=null,expected:List<MagnetIndex.IndexedFile> = emptyList(),completed:Boolean=false){
            if(!DirectoryScope.validId(cid)||cid=="0"){unverified++;return}
            val checkKey=cid to expected.map{it.fileId}.toSet()
            if(checkKey in checked || (expected.isEmpty()&&cid in locations))return
            if(checked.size>=24){limited=true;return}
            checked.add(checkKey)
            val epoch=MagnetIndex.epoch()
            try{
                val page=repo.getFiles(cid=cid,limit=200,fcMix=1)
                session.requireValid()
                val last=page.path.lastOrNull()
                if(!page.isSuccess||last==null||last.cid!=cid||
                    !DirectoryScope.matches(cid,page.cid,last.cid)||last.name.isBlank()||
                    (record!=null&&last.name!=record.name)){
                    unverified++;return
                }
                val breadcrumb=page.path.filter{it.cid!="0"}.map{it.name}
                if(breadcrumb.isEmpty()||breadcrumb.any{it.isBlank()}){unverified++;return}
                val directoryPath="/"+breadcrumb.joinToString("/")
                val files=mutableListOf<String>()
                val matchedIds=mutableSetOf<String>()
                var current=page
                var offset=0
                var pages=0
                val seen=mutableSetOf<List<String>>()
                val wanted=expected.associateBy{it.fileId}
                do{
                    session.requireValid()
                    val rows=current.fileBeanList
                    if(!seen.add(rows.map{it.fileId.ifBlank{it.categoryId}})){limited=true;break}
                    for(file in rows){
                        if(file.fileId.isBlank()||!DirectoryScope.fileBelongs(cid,file.parentId,file.categoryId))continue
                        val match=wanted[file.fileId]
                        if(expected.isEmpty()||match?.pickCode==file.pickCode){
                            files.add(file.name)
                            if(match!=null&&match.pickCode==file.pickCode){
                                matchedIds.add(file.fileId)
                                matchedIdentity.add(file.fileId to file.pickCode)
                                if(strictLocation||match.folder==cid){
                                    session.requireValid()
                                    val repaired=store.index.repairLocatedFile(account,match,cid,file,epoch)
                                    if(repaired&&match.folder!=cid)UnifiedLog.event("magnet_location","cid_repaired")
                                }
                            }
                        }
                    }
                    pages++
                    offset+=rows.size
                    if(expected.isEmpty()||files.size>=expected.size||rows.isEmpty()||offset>=current.count)break
                    if(pages>=3){limited=true;break}
                    current=repo.getFiles(cid=cid,limit=200,offset=offset,fcMix=1)
                    session.requireValid()
                    if(!current.isSuccess||!DirectoryScope.matches(cid,current.cid,current.path.lastOrNull()?.cid)){
                        limited=true;break
                    }
                }while(true)
                val status=when{
                    expected.isNotEmpty()&&files.isNotEmpty()->"已核实 ${files.size} 个关联文件"
                    expected.isNotEmpty()->"目录存在，原关联文件未核实"
                    completed->"离线任务已完成 · 目录存在"
                    record!=null&&last.pid!=record.parent->"历史目录位置已变化 · 目录存在"
                    else->"历史目录存在 · 下载完成状态未核实"
                }
                if(expected.isNotEmpty()&&files.size<expected.size)limited=true
                if(files.size>5||page.count>page.fileBeanList.size||page.fileBeanList.any{it.fileId.isBlank()})limited=true
                val verified = if(expected.isNotEmpty()) files.isNotEmpty() else (completed || record?.completedProof==true)&&page.fileBeanList.isNotEmpty()
                if((!strictLocation || verified)&&!(locations[cid]?.verified==true&&matchedIds.isEmpty())){
                    locations[cid]=MagnetDownloadLocation(cid,directoryPath,status,files.distinct().take(5),verified)
                    // Only the server's CID breadcrumb and direct entry IDs are evidence.
                    // A partial listing must never be used to hide a parent directory.
                    val directRows=page.fileBeanList
                    val directIds=directRows.filter{it.fileId.isNotBlank()&&DirectoryScope.fileBelongs(cid,it.parentId,it.categoryId)}.map{it.fileId}.toSet()
                    val childIds=directRows.filter{it.fileId.isBlank()&&DirectoryScope.childFolder(cid,it.categoryId,it.parentId)}.map{it.categoryId}.toSet()
                    val allRowsScoped=directRows.all{row->
                        if(row.fileId.isNotBlank())DirectoryScope.validId(row.fileId)&&DirectoryScope.fileBelongs(cid,row.parentId,row.categoryId)
                        else DirectoryScope.childFolder(cid,row.categoryId,row.parentId)
                    }
                    val complete=page.count>=0&&page.count==directRows.size&&allRowsScoped&&directIds.size+childIds.size==directRows.size
                    directoryEvidence[cid]=MagnetDirectoryEvidence(page.path.map{it.cid},directIds+matchedIds,childIds,complete,
                        verified&&((expected.isNotEmpty()&&matchedIds.isNotEmpty())||(expected.isEmpty()&&directIds.isNotEmpty())))
                }else if(!verified)unverified++
            }catch(e:CancellationException){throw e}catch(e:Exception){
                if(DirectoryRequestGuard.stop(e)||AccountLoginGate.isRejection(e))throw e
                unverified++
                UnifiedLog.event("magnet_location","directory_unverified",error=e)
            }
        }
        val finished=withTimeoutOrNull(15000L){
            val tracked=with(kotlinx.coroutines.Dispatchers.IO){
                kotlinx.coroutines.withContext(this){
                    listOf("played","saved","temp").flatMap{store.index.tracked(account,it,hash)}
                }
            }
            if(tracked.isNotEmpty()){
                val exactRows=tracked.distinctBy{it.fileId to it.pickCode}
                if(exactRows.size>24)limited=true
                for(row in exactRows.take(24)){
                    try{
                        val epoch=MagnetIndex.epoch()
                        val exact=IndexedFileResolver.resolve(repo,session,row.fileId,row.pickCode)
                        if(exact==null||epoch!=MagnetIndex.epoch()){unverified++;continue}
                        val entry=exact.entry
                        val cid=entry.parent
                        val names=exact.paths.filter{it.fileId!="0"}.map{it.fileName}
                        if(names.isEmpty()||names.any{it.isBlank()}){unverified++;continue}
                        store.index.repairLocatedFile(account,row,cid,entry.file,epoch)
                        val old=locations[cid]
                        val files=(old?.files.orEmpty()+entry.file.name).distinct()
                        if(files.size>5)limited=true
                        locations[cid]=MagnetDownloadLocation(cid,"/"+names.joinToString("/"),"已核实关联文件",files.take(5),true)
                        val ids=directoryEvidence[cid]?.directFileIds.orEmpty()+row.fileId
                        directoryEvidence[cid]=MagnetDirectoryEvidence(exact.paths.map{it.fileId},ids,emptySet(),false,true)
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){if(DirectoryRequestGuard.stop(e)||AccountLoginGate.isRejection(e))throw e;unverified++}
                }
            }
            if(tracked.isEmpty())for(record in store.records(account).filter{it.hash.equals(hash,true)})read(record.cid,record=record)
            val roots=store.batchReceipts(account).map{it.root}.toSet()
            val cached=if(strictLocation||store.index.preferLocalHistory(account))store.index.cloudHistory(account,hash=hash,completedOnly=true)
                .filter{it.task.status==2} else emptyList()
            // Cached history proves past identity, not current location. Verify only exact resource directories.
            for(row in cached.distinctBy{it.task.fileId}.filter{tracked.isEmpty()}){
                val task=row.task
                if(task.fileId !in roots&&task.wpPathId !in roots&&DirectoryScope.validId(task.fileId)&&task.fileId!="0")
                    read(task.fileId,completed=true)
            }
            // Only fall back to cloud history if the local evidence could not locate a directory.
            if(!historyDisabled&&locations.isEmpty()&&tracked.isEmpty()){
                try{
                    matchedTasks=previews.existingTasks(account,hash,maxPages=historyPages)
                    val roots=store.batchReceipts(account).map{it.root}.toSet()
                    for(task in matchedTasks.filter{it.type==OfflineTaskType.CompletedList&&it.task.status==2}){
                        if(task.task.wpPathId in roots){
                            // Never display a shared root's unrelated files as this magnet's files.
                            try{
                                val scan=previews.scanExisting(account,task)
                                val indexed=scan.files.groupBy{it.parent}
                                for((cid,files) in indexed){
                                    val page=repo.getFiles(cid=cid,limit=1,fcMix=1)
                                    session.requireValid()
                                    if(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){
                                        locations[cid]=MagnetDownloadLocation(cid,"/"+page.path.filter{it.cid!="0"}.joinToString("/"){it.name},
                                            "批量任务 · 已核实 ${files.size} 个文件",files.take(5).map{it.file.name},verified=true)
                                        val ids=files.filter{it.parent==cid&&DirectoryScope.validId(it.file.fileId)}.map{it.file.fileId}.toSet()
                                        // The limit=1 query verifies the path, not the full directory.
                                        directoryEvidence[cid]=MagnetDirectoryEvidence(page.path.map{it.cid},ids,emptySet(),false,ids.isNotEmpty())
                                    }else unverified++
                                }
                            }catch(e:CancellationException){throw e}catch(e:Exception){unverified++}
                        }else if(task.task.fileId !in roots)read(task.task.fileId,completed=true)
                        else unverified++
                    }
                    // History inspection is bounded by the user's existing setting.
                    limited=true
                }catch(e:CancellationException){throw e}catch(e:Exception){
                    limited=true;historyQueryFailed=true
                    UnifiedLog.event("magnet_location","history_unverified",error=e)
                }
            }
            true
        }?:false
        session.requireValid()
        if(!finished)limited=true
        val resolved=MagnetLocationDeduplication.resolve(locations.values.toList(),directoryEvidence)
        UnifiedLog.event("magnet_location","parent_candidates_removed",code=locations.size-resolved.size)
        UnifiedLog.event("magnet_location","verified_locations",code=resolved.size)
        return MagnetDownloadLocations(resolved,unverified,limited,historyDisabled,matchedTasks,historyQueryFailed||!finished&&!historyDisabled)
    }
}
