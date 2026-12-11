package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.repository.FileRepository

/** Read-only task page discovery and exact matching; never submits or deletes a task. */
internal class OfflineHistoryService(private val repo:FileRepository,private val readBatch:MagnetReadBatch?=null){
    suspend fun existingTasks(account:String,hash:String,activeFirst:Boolean=false,
        onProgress:(Int,Int)->Unit={_,_->},
        maxPages:Int=MagnetRoutePolicy.DEFAULT_HISTORY_PAGES,requireComplete:Boolean=false,includeFailed:Boolean=false,
        allowShared:Boolean=true,typesOverride:List<OfflineTaskType>?=null):List<PreviewTaskState> {
        val session=SessionGuard.capture(account)
        require(hash.matches(Regex("[0-9a-fA-F]{40}")))
        val limit=MagnetRoutePolicy.historyPageLimit(maxPages)
        if(limit==0){
            check(!requireComplete){"历史检查已关闭，无法自动确认旧记录失效"}
            UnifiedLog.event("magnet","history_check_disabled")
            return emptyList()
        }
        UnifiedLog.event("magnet","history_check_budget",code=limit)
        val shared=if(allowShared&&!requireComplete&&!includeFailed)readBatch?:MagnetReadBatch.shared(repo,account) else null
        val sign=if(shared==null)repo.getOfflineSign().sign else ""
        check(shared!=null||sign.isNotBlank()) { "无法获取115签名" }
        val matches=mutableListOf<PreviewTaskState>()
        // Active tasks first for submissions, completed tasks first for read-only discovery.
        val types=typesOverride?:((if(activeFirst)listOf(OfflineTaskType.DownloadingList,OfflineTaskType.CompletedList)
            else listOf(OfflineTaskType.CompletedList,OfflineTaskType.DownloadingList))+(if(includeFailed)listOf(OfflineTaskType.FailedList)else emptyList()))
        for(type in types) {
            val seen=mutableSetOf<List<String>>()
            var finished=false
            for(page in 1..limit) {
                session.requireValid()
                val result=shared?.page(type,page)?:repo.getOfflineTaskList(account,sign,page,type)
                session.requireValid()
                check(result.state) { "读取离线任务失败" }
                UnifiedLog.event("magnet",if(type==OfflineTaskType.DownloadingList)"check_active_page" else "check_completed_page",code=page)
                if(page==1)UnifiedLog.event("magnet","check_page_count",code=result.pageCount)
                onProgress(page,result.pageCount)
                val isLast=MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size)
                matches.addAll(result.tasks.filter{it.infoHash.equals(hash,true)}.map{PreviewTaskState(it,type,page)})
                if(matches.isNotEmpty()){finished=true;break}
                if(result.tasks.isNotEmpty()){
                    val fingerprint=result.tasks.map{it.infoHash.lowercase(java.util.Locale.ROOT)+":"+it.fileId+":"+it.wpPathId+":"+it.addTime}.sorted()
                    if(!seen.add(fingerprint)){
                        UnifiedLog.event("magnet","check_repeated_page",code=page)
                        error("服务器重复返回同一任务页，请重新查询")
                    }
                }
                if(isLast){finished=true;break}
            }
            if(matches.isNotEmpty())break
            if(!finished){
                // The configured cap is intentional, not a network/pagination failure.
                UnifiedLog.event("magnet","check_page_limit",code=limit)
                check(!requireComplete){"历史任务检查未完成，请手动确认重新下载"}
            }
        }
        session.requireValid()
        return matches.distinctBy { it.task.infoHash+":"+it.task.fileId+":"+it.task.wpPathId+":"+it.type.name }
    }

    suspend fun batchHistory(account:String,hashes:Set<String>,maxPages:Int,includeFailed:Boolean=false,allowShared:Boolean=false):Map<String,List<PreviewTaskState>>{
        val session=SessionGuard.capture(account)
        val limit=MagnetRoutePolicy.historyPageLimit(maxPages)
        if(limit==0){UnifiedLog.event("magnet_batch","history_disabled");return emptyMap()}
        val shared=readBatch.takeIf{allowShared}
        val sign=if(shared==null)repo.getOfflineSign().sign else ""
        check(shared!=null||sign.isNotBlank()){"无法获取115签名"}
        val matches=linkedMapOf<String,MutableList<PreviewTaskState>>()
        val types=listOf(OfflineTaskType.DownloadingList,OfflineTaskType.CompletedList)+
            if(includeFailed)listOf(OfflineTaskType.FailedList)else emptyList()
        for(type in types){
            val seen=mutableSetOf<List<String>>()
            for(page in 1..limit){
                session.requireValid()
                val result=shared?.page(type,page)?:repo.getOfflineTaskList(account,sign,page,type)
                session.requireValid()
                check(result.state){"读取离线任务失败"}
                val last=MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size)
                if(result.tasks.isNotEmpty())check(seen.add(result.tasks.map{it.infoHash+":"+it.fileId+":"+it.wpPathId+":"+it.addTime}.sorted())){"历史任务分页重复"}
                for(task in result.tasks){
                    val hash=task.infoHash.lowercase(java.util.Locale.ROOT)
                    if(hash in hashes)matches.getOrPut(hash){mutableListOf()}.add(PreviewTaskState(task,type,page))
                }
                UnifiedLog.event("magnet_batch","history_page",code=page)
                if(last||!includeFailed&&matches.keys.containsAll(hashes))break
            }
            if(!includeFailed&&matches.keys.containsAll(hashes))break
        }
        return matches
    }


}
