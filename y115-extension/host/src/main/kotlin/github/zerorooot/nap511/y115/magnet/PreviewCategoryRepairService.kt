package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.y115.PreviewRepository.CategoryRepair
import github.zerorooot.nap511.y115.PreviewRepository.RepairReason
import github.zerorooot.nap511.y115.PreviewRepository.RepairDetail
import github.zerorooot.nap511.y115.PreviewRepository.CategoryRepairProgress
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Category repair plans and verified moves; never submits offline downloads. */
internal class PreviewCategoryRepairService(
    private val repo:FileRepository,
    private val store:PreviewStore,
    private val submitLock:Mutex,
    private val layoutProvider:()->CloudDirectoryLayout,
    private val existingManagedFolder:suspend (String,CloudFolder)->String?,
    private val directEntries:suspend (SessionGuard,String)->List<FileBean>,
    private val scanDirectory:suspend (String,String,String?,((PreviewEntry)->Boolean)?)->PreviewScan
){
    private val layout get()=layoutProvider()
    private val cloud=CloudDirectoryManager(repo,store)
    suspend fun previewPreciseCategoryRepair(account:String,useLocal:Boolean=true,historyPages:Int=0,inspectUnknown:Boolean=false,
        allowMove:suspend ()->Boolean={true},onStatus:(CategoryRepairProgress)->Unit={},onProgress:(String)->Unit={},
        onlyCids:Set<String>?=null,onDetail:(RepairDetail)->Unit={}):List<CategoryRepair> =
        kotlinx.coroutines.withContext(DirectoryBudget(100)){
            var progress=CategoryRepairProgress("等待分类操作锁")
            fun publish(next:CategoryRepairProgress){progress=next;onStatus(next);onProgress(next.stage+" · "+next.summary)}
            publish(progress)
            submitLock.withLock{
                check(layout.classifyTemp&&allowMove()){"分类已暂停：账号、播放、传输或目录接口状态不允许操作"}
                val session=SessionGuard.capture(account)
                publish(progress.copy(stage="读取本地索引和任务记录"))
                val records=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                    store.activeRecords(account).filter{!it.fixedDestination&&it.submitted&&it.name.startsWith("Y115-preview-")&&(onlyCids==null||it.cid in onlyCids)}
                }
                val indexed=if(useLocal)kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){store.index.ltxHashes(account)}else emptySet()
                publish(progress.copy(stage="准备检查",total=records.size))
                val tasks=mutableMapOf<String,OfflineTask>()
                val budget=MagnetRoutePolicy.historyPageLimit(historyPages)
                if(budget>0){
                    publish(progress.copy(stage="获取云历史授权",historyPages=budget))
                    val sign=repo.getOfflineSign().sign
                    check(sign.isNotBlank()){"无法读取历史任务"}
                    val byCid=records.associateBy{it.cid}
                    for(page in 1..budget){
                        check(allowMove()){"历史查询暂停"}
                        publish(progress.copy(stage="查询云历史第 $page 页",historyPage=page-1))
                        val response=repo.getOfflineTaskList(account,sign,page,OfflineTaskType.CompletedList)
                        session.requireValid()
                        check(response.state){"读取历史任务失败"}
                        val done=MagnetRoutePolicy.pageFinished(page,response.page,response.pageCount,response.tasks.size)
                        for(task in response.tasks){
                            val record=listOf(task.fileId,task.wpPathId).distinct().mapNotNull{byCid[it]}
                                .filter{HistoryCategoryPolicy.matches(it,task)}.singleOrNull()?:continue
                            tasks[record.cid]=task
                        }
                        publish(progress.copy(stage="云历史第 $page 页已读取",historyPage=page,historyPages=if(done)page else budget))
                        if(done)break
                    }
                }
                val root=store.cloudDirectory(account,"0",layout.root)
                val temp=root?.let{store.cloudDirectory(account,it,layout.temp)}
                val ltx=temp?.let{store.cloudDirectory(account,it,layout.ltxLabel)}
                val result=mutableListOf<CategoryRepair>()
                fun finish(record:PreviewRecord,reason:RepairReason){
                    onDetail(RepairDetail(record.cid,record.magnetName?:record.name,record.hash,reason))
                    publish(progress.copy(processed=progress.processed+1,candidates=result.size,
                        already=progress.already+if(reason==RepairReason.ALREADY)1 else 0,
                        skipped=progress.skipped+if(reason.unknown)1 else 0,
                        reasons=progress.reasons+(reason to ((progress.reasons[reason]?:0)+1))))
                }
                publish(progress.copy(stage="逐个检查本地任务",historyPages=0,historyPage=0))
                for(record in records){
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(allowMove()){"本地检查暂停"}
                    session.requireValid()
                    publish(progress.copy(stage="检查任务分类证据",current=record.magnetName?:record.name))
                    if(store.manualCategory(account,record.cid,record.hash)!=null){finish(record,RepairReason.MANUAL);continue}
                    val task=tasks[record.cid]?:if(useLocal)kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                        store.index.cloudHistory(account,hash=record.hash,completedOnly=true).map{it.task}.firstOrNull{HistoryCategoryPolicy.matches(record,it)}
                    }else null
                    if(!record.completedProof&&task==null){
                        finish(record,RepairReason.MISSING_HISTORY);continue
                    }
                    if(record.parent==ltx&&record.classificationVerified&&record.pendingCategoryParent==null){
                        finish(record,RepairReason.ALREADY);continue
                    }
                    var positive=(useLocal&&HistoryCategoryPolicy.positive(record,null,record.hash in indexed,layout))||layout.matchesPreset(task?.name)
                    val stamp=HistoryCategoryPolicy.stamp(record,task)
                    val knownNonLtx=store.categoryScanStamp(record)==stamp
                    var reason=if(knownNonLtx)RepairReason.NON_LTX else RepairReason.NO_EVIDENCE
                    // Negative classification is only durable for a matching completed content check.
                    // A name without LTX is not sufficient to prove it is non-LTX.
                    if(!positive&&inspectUnknown&&!knownNonLtx&&progress.inspected>=30)reason=RepairReason.CONTENT_LIMIT
                    if(!positive&&inspectUnknown&&progress.inspected<30&&!knownNonLtx){
                        publish(progress.copy(stage="检查指定文件夹内容",inspected=progress.inspected+1))
                        val page=try{repo.getFiles(cid=record.cid,limit=200,fcMix=1)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;if(DirectoryRequestGuard.stop(e))throw e;UnifiedLog.event("magnet","category_content_check_failed",error=e);null}
                        session.requireValid()
                        if(page!=null&&page.isSuccess&&DirectoryScope.matches(record.cid,page.cid,page.path.lastOrNull()?.cid)&&page.path.lastOrNull()?.name==record.name){
                            positive=page.fileBeanList.any{layout.matchesPreset(it.name)}
                            if(positive){store.observeLtx(record);store.index.recordLtx(account,record.hash,page.fileBeanList.map{it.name})}
                            else if(page.count>0&&page.count<=page.fileBeanList.size&&page.fileBeanList.none{it.fileId.isBlank()}){
                                store.rememberCategoryScan(record,stamp);reason=RepairReason.NON_LTX
                            }else reason=RepairReason.CONTENT_INCOMPLETE
                        }else reason=RepairReason.DIRECTORY_FAILED
                    }
                    if(positive){
                        if(task!=null){store.rememberTaskName(record,task.name);store.markCompleted(record)}
                        result.add(CategoryRepair(record.cid,record.name,record.parent,task?.name?:record.magnetName?:record.name,
                            TempCategoryPolicy.LTX,record.key,record.hash))
                    }
                    finish(record,if(positive)RepairReason.CANDIDATE else reason)
                }
                publish(progress.copy(stage=if(result.isEmpty())"检查完成，没有需要修复的任务" else "修复名单已生成",current=""))
                result
            }
        }

    /** Verify exact CID breadcrumbs before and after each batch; no parent listing or recursive scan. */
    suspend fun applyPreciseCategoryRepair(account:String,plan:List<CategoryRepair>,allowMove:suspend ()->Boolean={true},
        onStatus:(CategoryRepairProgress)->Unit={},onProgress:(String)->Unit={},onDetail:(RepairDetail)->Unit={}):Int=kotlinx.coroutines.withContext(DirectoryBudget(100)){
        val selected=plan.distinctBy{it.cid}.take(30)
        var progress=CategoryRepairProgress("等待分类操作锁",total=selected.size,candidates=selected.size)
        fun publish(next:CategoryRepairProgress){progress=next;onStatus(next);onProgress(next.stage+" · "+next.summary)}
        fun finish(entry:CategoryRepair,reason:RepairReason,explanation:String?=null){
            onDetail(RepairDetail(entry.cid,entry.evidence,entry.hash,reason,explanation))
            if(reason.unknown||reason==RepairReason.DIRECTORY_MISSING)UnifiedLog.event("magnet","category_repair_"+reason.name.lowercase(java.util.Locale.ROOT))
            publish(progress.copy(processed=progress.processed+1,moved=progress.moved+if(reason==RepairReason.MOVED)1 else 0,
                already=progress.already+if(reason==RepairReason.ALREADY)1 else 0,skipped=progress.skipped+if(reason.unknown)1 else 0,
                reasons=progress.reasons+(reason to ((progress.reasons[reason]?:0)+1))))
        }
        publish(progress)
        submitLock.withLock{
            if(selected.isEmpty()){publish(progress.copy(stage="没有待移动任务"));return@withLock 0}
            check(layout.classifyTemp&&allowMove()&&!PreviewUse.busy()){"移动已暂停：请检查账号、播放、传输及目录接口"}
            val session=SessionGuard.capture(account)
            publish(progress.copy(stage="核实 LTX 目标目录"))
            val target=cloud.tempCategory(account,layout,TempCategoryPolicy.LTX).cid
            val records=store.activeRecords(account).associateBy{it.cid}
            for(group in selected.chunked(10)){
                check(allowMove()&&!PreviewUse.busy()){"移动已暂停"}
                val ready=mutableListOf<Pair<PreviewRecord,String>>()
                for(entry in group){
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(allowMove()){"核实已暂停"}
                    publish(progress.copy(stage="核实待移动目录",current=entry.evidence))
                    val record=records[entry.cid]
                    if(record==null||record.key!=entry.key||record.hash!=entry.hash||record.name!=entry.name){finish(entry,RepairReason.RECORD_CHANGED);continue}
                    if(store.manualCategory(account,record.cid,record.hash)!=null){finish(entry,RepairReason.MANUAL);continue}
                    if(!record.completedProof){finish(entry,RepairReason.MISSING_HISTORY);continue}
                    var page:FilesBean?=null
                    var requestError:String?=null
                    for(limit in listOf(1,20)){
                        check(allowMove()){"核实已暂停"}
                        try{
                            page=repo.getFiles(cid=record.cid,limit=limit,fcMix=1)
                            session.requireValid()
                            val result=page
                            if(result!=null&&result.isSuccess&&DirectoryScope.matches(record.cid,result.cid,result.path.lastOrNull()?.cid)&&result.path.lastOrNull()!=null)break
                            if(result!=null&&MagnetRoutePolicy.confirmedMissing(result.state,result.errNo,result.error))break
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                            if(DirectoryRequestGuard.stop(e))throw e
                            requestError=LogSafety.errorType(e)
                            UnifiedLog.event("magnet","category_directory_check_failed",error=e)
                        }
                        publish(progress.copy(stage="正在重试核实指定目录"))
                    }
                    val verifiedPage=page
                    if(verifiedPage==null){finish(entry,RepairReason.DIRECTORY_FAILED,requestError);continue}
                    if(MagnetRoutePolicy.confirmedMissing(verifiedPage.state,verifiedPage.errNo,verifiedPage.error)){
                        finish(entry,RepairReason.DIRECTORY_MISSING,"115确认目录不存在；保留永久磁力历史，不执行移动");continue
                    }
                    if(!verifiedPage.isSuccess){finish(entry,RepairReason.DIRECTORY_RESPONSE,"115错误码："+verifiedPage.errNo);continue}
                    val last=verifiedPage.path.lastOrNull()
                    if(last==null){finish(entry,RepairReason.DIRECTORY_PATH,"接口未返回目录路径");continue}
                    if(!DirectoryScope.matches(record.cid,verifiedPage.cid,last.cid)){
                        finish(entry,RepairReason.DIRECTORY_ID,"请求CID："+record.cid+"；响应CID："+verifiedPage.cid+"；路径CID："+last.cid);continue
                    }
                    if(last.name!=record.name){
                        finish(entry,RepairReason.DIRECTORY_NAME,"记录名称："+record.name+"；实际名称："+last.name);continue
                    }
                    val temp=verifiedPage.path.firstOrNull{e->e.name==layout.temp&&verifiedPage.path.any{root->root.cid==e.pid&&root.name==layout.root&&root.pid=="0"}}
                    if(temp==null){finish(entry,RepairReason.OUTSIDE_TEMP);continue}
                    val actual=last.pid
                    if(actual!=temp.cid&&verifiedPage.path.none{it.cid==actual&&it.pid==temp.cid&&it.name in layout.categoryDirectories()}){
                        finish(entry,RepairReason.OUTSIDE_TEMP);continue
                    }
                    if(actual==target){
                        store.categoryUpdate(record,target,true,record.magnetName,null).also{if(layout.archiveLtx&&layout.classifyTemp)store.enqueueExistingLtx(it)}
                        finish(entry,RepairReason.ALREADY);continue
                    }
                    if(actual!=record.parent&&actual!=record.pendingCategoryParent){
                        finish(entry,RepairReason.PARENT_CHANGED);continue
                    }
                    ready.add(record to actual)
                    publish(progress.copy(stage="已核实本批 ${ready.size} 个目录"))
                }
                if(ready.isEmpty())continue
                check(allowMove()&&!PreviewUse.busy()){"移动已暂停"}
                publish(progress.copy(stage="正在移动本批 ${ready.size} 个目录",current=""))
                for((record,parent) in ready)store.categoryUpdate(record,parent,false,record.magnetName,target)
                val body=mutableMapOf("pid" to target)
                ready.forEachIndexed{idx,pair->body["fid[$idx]"]=pair.first.cid}
                session.requireValid()
                try{repo.move(body)}catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;if(DirectoryRequestGuard.stop(e))throw e;UnifiedLog.event("magnet","precise_category_move_unconfirmed",error=e)}
                session.requireValid()
                for((record,parent) in ready){
                    check(allowMove()){"移动后核实暂停，已保留待核实目标"}
                    publish(progress.copy(stage="核实移动结果",current=record.magnetName?:record.name))
                    val after=repo.getFiles(cid=record.cid,limit=1,fcMix=1)
                    session.requireValid()
                    val last=after.path.lastOrNull()
                    val ok=after.isSuccess&&DirectoryScope.matches(record.cid,after.cid,last?.cid)&&last?.pid==target&&last?.name==record.name
                    if(ok)store.categoryUpdate(record,target,true,record.magnetName,null).also{if(layout.archiveLtx&&layout.classifyTemp)store.enqueueExistingLtx(it)}
                    finish(group.first{it.cid==record.cid},if(ok)RepairReason.MOVED else RepairReason.MOVE_UNCONFIRMED)
                    github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(parent)
                }
                github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target)
            }
            publish(progress.copy(stage="本轮移动完成",current=""))
            progress.moved
        }
    }
    /** History first. Read each parent once, never infer ownership from a filename. */
    suspend fun previewCategoryRepair(account:String,allowMove:suspend ()->Boolean={true},
        onProgress:(String)->Unit={},knownOnly:Boolean=true,historyPages:Int=3,maxRecords:Int=30,
        includeVerified:Boolean=true,minCreated:Long=0L):List<CategoryRepair> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.currentCoroutineContext()[DirectoryBudget]?:DirectoryBudget(100)){
            submitLock.withLock{
                if(!layout.classifyTemp||!allowMove())return@withLock emptyList()
                val session=SessionGuard.capture(account)
                val local=store.activeRecords(account).filter{!it.fixedDestination&&it.submitted&&it.created>=minCreated&&it.name.startsWith("Y115-preview-")&&
                    (includeVerified||!it.classificationVerified||it.pendingCategoryParent!=null)}
                if(local.isEmpty())return@withLock emptyList()
                val byCid=local.associateBy{it.cid}
                val tasks=linkedMapOf<String,OfflineTask>()
                val ambiguous=mutableSetOf<String>()
                val budget=MagnetRoutePolicy.historyPageLimit(historyPages)
                if(budget>0){
                    val sign=repo.getOfflineSign().sign
                    check(sign.isNotBlank()){"无法读取已完成任务"}
                    val fingerprints=mutableSetOf<List<String>>()
                    for(page in 1..budget){
                        if(!allowMove())return@withLock emptyList()
                        session.requireValid()
                        val response=repo.getOfflineTaskList(account,sign,page,OfflineTaskType.CompletedList)
                        session.requireValid()
                        check(response.state){"读取已完成任务失败"}
                        val finished=MagnetRoutePolicy.pageFinished(page,response.page,response.pageCount,response.tasks.size)
                        if(response.tasks.isNotEmpty())check(fingerprints.add(response.tasks.map{it.infoHash+":"+it.fileId+":"+it.wpPathId}.sorted())){"历史任务分页重复"}
                        for(task in response.tasks){
                            val matched=listOf(task.fileId,task.wpPathId).distinct().mapNotNull{byCid[it]}
                                .filter{HistoryCategoryPolicy.matches(it,task)}.singleOrNull()?:continue
                            val old=tasks[matched.cid]
                            if(old!=null&&(old.fileId!=task.fileId||old.wpPathId!=task.wpPathId))ambiguous.add(matched.cid)
                            else tasks[matched.cid]=task
                        }
                        onProgress("读取已完成任务：$page / ${IndexScanPolicy.progressTotal(response.pageCount,budget)} 页")
                        if(finished)break
                    }
                }
                val indexedLtx=store.index.ltxHashes(account)
                val candidates=local.filter{it.cid !in ambiguous&&(it.completedProof||tasks.containsKey(it.cid))&&
                    (!knownOnly||!it.classificationVerified||it.pendingCategoryParent!=null||HistoryCategoryPolicy.positive(it,tasks[it.cid],it.hash in indexedLtx,layout))}
                if(candidates.isEmpty())return@withLock emptyList()
                val temp=existingManagedFolder(account,CloudFolder.TEMP)?:return@withLock emptyList()
                val roots=directEntries(session,temp)
                fun categoryId(name:String):String?=roots.filter{it.fileId.isBlank()&&it.name==name&&DirectoryScope.childFolder(temp,it.categoryId,it.parentId)}.singleOrNull()?.categoryId
                val other=categoryId(TempCategoryPolicy.OTHER)
                val ltx=categoryId(layout.ltxLabel)
                val allowed=setOfNotNull(temp,other,ltx)
                val parentLists=mutableMapOf(temp to roots)
                suspend fun children(parent:String):List<FileBean>{
                    return parentLists[parent]?:directEntries(session,parent).also{parentLists[parent]=it}
                }
                val result=mutableListOf<CategoryRepair>()
                var examined=0
                var unknown=0
                // Positive history evidence first; previously inspected negatives are skipped.
                for(original in candidates.sortedByDescending{HistoryCategoryPolicy.positive(it,tasks[it.cid],it.hash in indexedLtx,layout)}){
                    if(!allowMove()||examined>=maxRecords)break
                    if(store.manualCategory(account,original.cid,original.hash)!=null)continue
                    val task=tasks[original.cid]
                    val stamp=HistoryCategoryPolicy.stamp(original,task)
                    val positive=HistoryCategoryPolicy.positive(original,task,original.hash in indexedLtx,layout)
                    if(original.parent==ltx&&original.classificationVerified&&original.pendingCategoryParent==null)continue
                    if(original.parent==other&&original.classificationVerified&&original.pendingCategoryParent==null&&!positive&&
                        (knownOnly||store.categoryScanStamp(original)==stamp))continue
                    val parents=listOfNotNull(original.pendingCategoryParent,original.parent).distinct().filter{it in allowed}
                    val matches=parents.flatMap{parent->children(parent).filter{it.fileId.isBlank()&&it.categoryId==original.cid&&
                        it.name==original.name&&DirectoryScope.childFolder(parent,it.categoryId,it.parentId)}.map{parent to it}}
                    val actual=matches.singleOrNull()?.first?:continue
                    examined++
                    if(task!=null){store.rememberTaskName(original,task.name);store.markCompleted(original)}
                    var found=positive
                    var deepComplete=false
                    if(!knownOnly&&!found&&actual!=ltx&&store.categoryScanStamp(original)!=stamp){
                        val scan=scanDirectory(account,original.cid,actual){layout.matchesPreset(it.path)}
                        found=scan.files.any{layout.matchesPreset(it.path)}
                        deepComplete=!scan.truncated
                        if(found)store.observeLtx(original)
                        else if(deepComplete)store.rememberCategoryScan(original,HistoryCategoryPolicy.stamp(store.latest(original)?:original,task))
                        else unknown++
                    }
                    val target=HistoryCategoryPolicy.target(found,actual==ltx)
                    if(target==null){
                        onProgress("已核实 $examined 个任务 · 待移动 ${result.size} · 未发现 LTX，保留原位")
                        continue
                    }
                    val targetId=ltx
                    if(found)store.observeLtx(original)
                    val current=store.latest(original)?:continue
                    if(targetId==actual){
                        if(!current.classificationVerified||current.pendingCategoryParent!=null||current.parent!=actual)
                            store.categoryUpdate(current,actual,true,task?.name,null)
                    }else{
                        result.add(CategoryRepair(current.cid,current.name,actual,
                            (task?.name?:current.magnetName?:current.name),target,current.key,current.hash))
                    }
                    onProgress("已核实 $examined 个任务 · 待移动 ${result.size} · 未确认 $unknown")
                }
                UnifiedLog.event("magnet","history_category_preview",code=result.size)
                onProgress("历史分类预览：待移动 ${result.size} 个 · 本次核实 $examined 个 · 未确认 $unknown 个")
                result
            }
        }
    /** Fresh parent snapshots authorize each batch. Verify actual post-move parent contents. */
    suspend fun applyCategoryRepair(account:String,plan:List<CategoryRepair>,allowMove:suspend ()->Boolean={true}):Int =
        kotlinx.coroutines.withContext(kotlinx.coroutines.currentCoroutineContext()[DirectoryBudget]?:DirectoryBudget(100)){
            submitLock.withLock{
                if(plan.isEmpty()||!layout.classifyTemp||!allowMove()||PreviewUse.videoBusy())return@withLock 0
                val session=SessionGuard.capture(account)
                val temp=existingManagedFolder(account,CloudFolder.TEMP)?:return@withLock 0
                val roots=directEntries(session,temp)
                val categories=roots.filter{it.fileId.isBlank()&&it.name in layout.categoryDirectories()&&
                    DirectoryScope.childFolder(temp,it.categoryId,it.parentId)}.groupBy{it.name}
                check(categories.values.all{it.size==1}){"分类目录名称重复"}
                val allowed=setOf(temp)+categories.values.flatten().map{it.categoryId}
                val parents=mutableMapOf(temp to roots)
                suspend fun list(parent:String):List<FileBean> = parents[parent]?:directEntries(session,parent).also{parents[parent]=it}
                var moved=0
                for((category,entries) in plan.distinctBy{it.cid}.filter{it.target==TempCategoryPolicy.LTX}.groupBy{it.target}){
                    if(!allowMove()||PreviewUse.videoBusy())break
                    val target=categories[layout.categoryName(category)]?.singleOrNull()?.categoryId?:cloud.tempCategory(account,layout,category).cid
                    val occupied=list(target).map{it.name.lowercase(java.util.Locale.ROOT)}.toMutableSet()
                    for(group in entries.chunked(20)){
                        if(!allowMove()||PreviewUse.videoBusy())break
                        val records=store.activeRecords(account).associateBy{it.cid}
                        val ready=mutableListOf<Pair<PreviewRecord,CategoryRepair>>()
                        for(entry in group){
                            val item=records[entry.cid]?:continue
                            if(store.manualCategory(account,item.cid,item.hash)!=null)continue
                            if(!item.completedProof||item.key!=entry.key||item.hash!=entry.hash||item.name!=entry.name||
                                entry.parent !in allowed||entry.parent==target||
                                (item.parent!=entry.parent&&item.pendingCategoryParent!=entry.parent))continue
                            val child=list(entry.parent).singleOrNull{it.fileId.isBlank()&&it.categoryId==item.cid&&it.name==item.name&&
                                DirectoryScope.childFolder(entry.parent,it.categoryId,it.parentId)}?:continue
                            if(!occupied.add(child.name.lowercase(java.util.Locale.ROOT)))continue
                            ready.add(item to entry)
                        }
                        if(ready.isEmpty()||!allowMove()||PreviewUse.videoBusy())continue
                        session.requireValid()
                        for((item,entry) in ready)store.categoryUpdate(item,entry.parent,false,item.magnetName,target)
                        val body=mutableMapOf("pid" to target)
                        ready.forEachIndexed{idx,pair->body["fid[$idx]"]=pair.first.cid}
                        try{repo.move(body)}catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;if(DirectoryRequestGuard.stop(e))throw e;UnifiedLog.event("magnet","category_history_move_unconfirmed",error=e)}
                        session.requireValid()
                        val after=directEntries(session,target)
                        parents[target]=after
                        for((item,entry) in ready){
                            val matched=after.singleOrNull{it.fileId.isBlank()&&it.categoryId==item.cid&&it.name==item.name&&
                                DirectoryScope.childFolder(target,it.categoryId,it.parentId)}
                            if(matched!=null){
                                store.categoryUpdate(item,target,true,item.magnetName,null).also{if(layout.archiveLtx&&layout.classifyTemp)store.enqueueExistingLtx(it)};moved++
                            }
                            parents.remove(entry.parent)
                            github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(entry.parent)
                        }
                        github.zerorooot.nap511.data.local.cache.FileCacheManager.notifyRemoteRefresh(target)
                    }
                }
                UnifiedLog.event("magnet","category_history_moved",code=moved)
                moved
            }
        }
    suspend fun reconcileCategories(account:String,maxPages:Int=20,allowMove:suspend ()->Boolean={true},maxRecords:Int=Int.MAX_VALUE):Int{
        val plan=previewCategoryRepair(account,allowMove,knownOnly=true,historyPages=maxPages,maxRecords=maxRecords,includeVerified=false)
        return applyCategoryRepair(account,plan,allowMove)
    }

}
