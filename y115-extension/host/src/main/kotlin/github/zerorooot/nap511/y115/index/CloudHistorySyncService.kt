package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Persistent history traversal and checkpoints, independent of download submission. */
internal class CloudHistorySyncService(private val repo:FileRepository,private val store:PreviewStore){
    suspend fun syncCloudHistory(account:String,full:Boolean,allowSync:suspend ()->Boolean={true},
        onProgress:(String)->Unit={}):Int=cloudHistorySyncLock.withLock{
        val session=SessionGuard.capture(account)
        val index=store.index
        val maintenance=kotlinx.coroutines.currentCoroutineContext()[MaintenanceBudget]
        val incrementalPages=if(maintenance?.automatic==true)1 else 3
        var pagesRead=0
        val types=listOf(OfflineTaskType.CompletedList,OfflineTaskType.DownloadingList,OfflineTaskType.FailedList)
        val counts=if(full)try{repo.getOfflineTaskCount().takeIf{it.state}}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred||DirectoryRequestGuard.stop(e))throw e;null}else null
        session.requireValid()
        val expected=counts?.totalCount
        val details=mutableListOf<String>()
        fun fingerprint(tasks:List<OfflineTask>)=tasks.map{it.infoHash+":"+it.fileId+":"+it.wpPathId+":"+it.addTime}.sorted()
        suspend fun safe(){
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            check(allowSync()){"同步已暂停"}
            session.requireValid()
        }
        // Prefer the unfiltered modern list for complete history, not the old three filtered windows.
        var modernComplete=false
        var modernFailure=false
        if(full){
            val seen=mutableSetOf<List<String>>()
            val unique=mutableSetOf<String>()
            var page=index.historySyncPage(account,"all_v2").coerceAtLeast(1)
            if(page>1)page--
            val startPage=page
            var reportedTotal=0
            try{
                while(true){
                    safe()
                    val response=repo.getAllOfflineTaskList(account,page)
                    session.requireValid()
                    check(response.state){"新版全部历史接口不可用"}
                    check(response.tasks.isEmpty()||seen.add(fingerprint(response.tasks))){"新版接口分页重复"}
                    val groups=response.tasks.groupBy{task->when(task.status){
                        2->OfflineTaskType.CompletedList
                        3->OfflineTaskType.FailedList
                        else->OfflineTaskType.DownloadingList
                    }}
                    for((type,tasks) in groups)index.saveCloudHistory(account,type,tasks)
                    unique.addAll(fingerprint(response.tasks))
                    pagesRead++
                    reportedTotal=maxOf(reportedTotal,response.count,response.total)
                    val done=MagnetRoutePolicy.pageFinished(page,response.page,response.pageCount,response.tasks.size)
                    UnifiedLog.event("magnet_index","cloud_history_all_p${page}_pages${response.pageCount}_rows${response.tasks.size}_count${response.count}_total${response.total}",code=unique.size)
                    onProgress("全部任务：第 $page / ${response.pageCount.coerceAtLeast(page)} 页 · 本次读取 ${unique.size} · 本地 ${index.cloudHistoryCount(account)}")
                    if(done){
                        // A count mismatch cannot be treated as full coverage.
                        val minimum=maxOf(expected?:0,reportedTotal)
                        val sufficient=if(startPage==1)unique.size>=minimum else index.cloudHistoryRowCount(account)>=minimum
                        modernComplete=sufficient
                        index.setHistorySyncPage(account,"all_v2",1)
                        details.add("新版全部接口：${unique.size} 条"+if(startPage>1)"（续读）" else "")
                        if(!sufficient)details.add("新版返回数量低于报告总数")
                        break
                    }
                    index.setHistorySyncPage(account,"all_v2",page+1)
                    page++
                    kotlinx.coroutines.delay(500)
                }
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred)throw e;
                modernFailure=true
                UnifiedLog.event("magnet_index","cloud_history_alternate_unconfirmed",error=e)
                details.add("新版接口未完成：${LogSafety.errorType(e)}")
                // Once a page was saved, keep its cursor; a transient failure is not a reason
                // to start another large traversal immediately.
                if(pagesRead>0||!allowSync()||DirectoryRequestGuard.stop(e)){
                    index.saveHistorySyncSummary(account,details.joinToString("；")+"；已保存进度，未确认完整。")
                    throw e
                }
            }
        }
        if(!full||!modernComplete){
            for(type in types){
                var page=if(full)index.historySyncPage(account,type.name) else 1
                if(page==0)continue
                if(full&&page>1)page=(page-1).coerceAtLeast(1)
                val startPage=page
                val seen=mutableSetOf<List<String>>()
                val unique=mutableSetOf<String>()
                val label=when(type){OfflineTaskType.CompletedList->"已完成";OfflineTaskType.DownloadingList->"下载中";OfflineTaskType.FailedList->"失败"}
                val expectedType=when(type){OfflineTaskType.CompletedList->counts?.finishedCount;OfflineTaskType.DownloadingList->counts?.downloadingCount;OfflineTaskType.FailedList->counts?.failedCount}
                val sign=repo.getOfflineSign().sign
                check(sign.isNotBlank()){"无法读取云历史签名"}
                while(true){
                    safe()
                    val response=repo.getOfflineTaskList(account,sign,page,type)
                    session.requireValid()
                    check(response.state){"云历史读取失败，已保留同步进度"}
                    if(response.tasks.isNotEmpty()&&!seen.add(fingerprint(response.tasks))){
                        if(!full)error("云历史分页重复，已暂停")
                        details.add("$label：第 $page 页重复")
                        break
                    }
                    index.saveCloudHistory(account,type,response.tasks)
                    unique.addAll(fingerprint(response.tasks))
                    pagesRead++
                    val done=MagnetRoutePolicy.pageFinished(page,response.page,response.pageCount,response.tasks.size)
                    UnifiedLog.event("magnet_index","cloud_history_page_${type.name}_p${page}_pages${response.pageCount}_rows${response.tasks.size}_count${response.count}_total${response.total}",code=unique.size)
                    if(full)index.setHistorySyncPage(account,type.name,if(done)0 else page+1)
                    onProgress("$label：第 $page / ${response.pageCount.coerceAtLeast(page)} 页 · 本次读取 ${unique.size} · 本地 ${index.cloudHistoryCount(account)}")
                    if(done||!full&&page>=incrementalPages){
                        details.add("$label：${unique.size}/${expectedType?:"未知"}"+if(startPage>1)"（续读）" else "")
                        break
                    }
                    page++
                    kotlinx.coroutines.delay(500)
                }
            }
        }
        if(full){
            types.forEach{if(index.historySyncPage(account,it.name)==0)index.setHistorySyncPage(account,it.name,1)}
            val local=index.cloudHistoryCount(account)
            val summary="云端报告总数：${expected?:"未知"} · 本地不同磁力：$local · 磁力任务快照：${index.cloudHistoryRowCount(account)} · 电驴任务快照：${index.ed2kCloudHistoryRowCount(account)}；"+details.joinToString("；")+
                if(modernComplete)"。新版列表已遍历结束，历史可能仍随云端变化。" else "。未确认完整覆盖，不能以旧接口返回数作为全部历史。"
            index.saveHistorySyncSummary(account,summary)
            if(!modernComplete)error(if(modernFailure)"新版接口不可用，旧接口补充已保存" else "云历史覆盖不完整，已保存记录")
        }
        index.markHistorySynced(account)
        pagesRead
    }

    companion object{private val cloudHistorySyncLock=Mutex()}
}
