package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class CategoryDiscovery(val offset:Int=0,val total:Int?=null,val seen:Set<String> = emptySet(),
    val files:Int=0,val excluded:Int=0,val invalid:Int=0,val occupied:Int=0,val previouslyChecked:Int=0,
    val checkedIds:Set<String> = emptySet(),val complete:Boolean=false,val restartRequired:Boolean=false)
internal data class CategoryRegistration(val requested:Int,val excluded:Int,val duplicate:Int,val invalid:Int,val occupied:Int)
internal data class CategoryJobFolder(val cid:String,val name:String,val recheck:Boolean?=null,val parent:String?=null,val nested:Boolean?=null)
internal data class CategoryContainerScan(val cid:String,val offset:Int=0,val total:Int?=null,val seen:Set<String> = emptySet(),val children:List<CategoryJobFolder> = emptyList(),val files:Int=0,val matchedFiles:Int=0)
internal data class CategoryJobResult(val cid:String,val name:String,val status:String,val message:String){
    val needsReview get()=status=="archive_pending"||status=="failed"||status=="unverified"||status=="container_pending"||(status=="skipped"&&message.contains("未发现 LTX"))
}
internal data class CategoryJob(val id:String,val account:String,val parent:String,val layout:CloudDirectoryLayout,
    val category:String?,val folders:List<CategoryJobFolder>,val results:List<CategoryJobResult> = emptyList(),
    val state:String="queued",val current:String="",val currentCid:String="",val notice:String="",
    val archiveDone:Int?=null,val archiveTotal:Int?=null,val discovery:CategoryDiscovery?=null,val registration:CategoryRegistration?=null,val recheckManual:Boolean?=null,val nestedRoot:Boolean?=null,val containerScan:CategoryContainerScan?=null,val historyAttempted:Boolean?=null){
    val discovering get()=discovery?.complete==false
    val terminal get()=state=="done"||state=="review"||state=="cancelled"
    val active get()=state=="queued"||state=="running"
    val unresolved get()=results.count{it.needsReview}
    val remaining get()=(folders.size-results.size).coerceAtLeast(0)
}
internal class CategoryJobs(private val context:Context){
    private val prefs=context.applicationContext.getSharedPreferences("y115_category_jobs",0)
    private val gson=Gson()
    private fun key(account:String)="jobs_"+account
    fun list(account:String):List<CategoryJob> = synchronized(lock){
        runCatching{gson.fromJson(prefs.getString(key(account),"[]"),Array<CategoryJob>::class.java).toList()}.getOrDefault(emptyList())
    }
    private fun save(account:String,rows:List<CategoryJob>){
        check(prefs.edit().putString(key(account),gson.toJson(rows)).commit()){"分类任务保存失败"}
        changes.value=changes.value+1
    }
    fun migrate(account:String)=synchronized(lock){
        if(account.isBlank()||prefs.getBoolean("foreground_v3_"+account,false))return@synchronized
        val rows=list(account).map{job->
            when{
                job.active->job.copy(state="paused",notice="旧后台任务已停止，可在前台继续")
                job.state=="done"&&(job.unresolved>0||job.remaining>0)->job.copy(state="review",notice="旧任务有未完成或待核实项目")
                else->job
            }
        }
        save(account,rows)
        check(prefs.edit().putBoolean("foreground_v3_"+account,true).commit())
    }
    private fun occupied(rows:List<CategoryJob>,except:String?=null):Set<String> = rows.filter{!it.terminal&&it.id!=except}.flatMap{job->
        val finished=job.results.map{it.cid}.toHashSet();job.folders.filter{it.cid !in finished}.map{it.cid}
    }.toSet()
    fun submit(request:BatchCategoryRequest,category:String?,scope:BatchCategoryScope=BatchCategoryScope.SELECTED,recheckManual:Boolean=false):CategoryJob?=synchronized(lock){
        migrate(request.account)
        val rows=list(request.account)
        if(scope!=BatchCategoryScope.SELECTED&&rows.any{!it.terminal&&it.parent==request.parentCid})return@synchronized null
        val occupied=occupied(rows)
        val unique=request.folders.distinctBy{it.categoryId}
        val valid=unique.filter{DirectoryScope.validId(it.categoryId)&&it.categoryId!="0"}
        val selected=valid.filter{it.categoryId !in occupied}.map{CategoryJobFolder(it.categoryId,it.name,parent=request.parentCid,nested=request.nested)}
        val full=scope!=BatchCategoryScope.SELECTED
        if(!full&&selected.isEmpty())return@synchronized null
        val checked=if(scope==BatchCategoryScope.MISSING)rows.filter{it.parent==request.parentCid&&it.layout==request.layout&&it.category==category}.flatMap{it.results}.filter{!it.needsReview&&it.status!="expanded"&&!(recheckManual&&it.status=="skipped")}.map{it.cid}.toSet() else emptySet()
        val job=CategoryJob(java.util.UUID.randomUUID().toString(),request.account,request.parentCid,request.layout,category,
            if(full)emptyList() else selected,discovery=if(full)CategoryDiscovery(checkedIds=checked) else null,
            registration=if(full)null else CategoryRegistration(request.folders.size+request.excluded,request.excluded,request.folders.size-unique.size,unique.size-valid.size,valid.size-selected.size),recheckManual=recheckManual,nestedRoot=request.nested)
        save(request.account,listOf(job)+rows)
        opened.value=job.id
        job
    }
    fun supplement(account:String,id:String){
        val old=list(account).firstOrNull{it.id==id}?:return
        if(!old.terminal)return
        val job=submit(BatchCategoryRequest(account,old.parent,old.layout,emptyList(),0,old.nestedRoot==true),old.category,BatchCategoryScope.MISSING,old.recheckManual==true)
        if(job!=null)CategoryForegroundService.start(context,account)
        else update(account,id){it.copy(notice="当前目录已有未结束任务，请先继续或停止该任务")}
    }
    fun discoverPage(account:String,id:String,expected:CategoryDiscovery,page:github.zerorooot.nap511.data.model.FilesBean):CategoryJob?=synchronized(lock){
        update(account,id){job->
            if(!job.active||job.discovery!=expected)return@update job
            val rows=page.fileBeanList
            val total=page.count
            // Use the raw server cursor if supplied. A mismatch means we cannot prove full coverage.
            val next=expected.offset+rows.size
            val keys=rows.map{if(it.fileId.isNotBlank())"f:"+it.fileId else "d:"+it.categoryId}
            val validPage=total>=0&&(expected.total==null||expected.total==total)&&next<=total&&
                (rows.isNotEmpty()||next==total)&&keys.distinct().size==keys.size&&keys.none{it in expected.seen}&&
                (page.physicalOffset<=0||page.physicalOffset==next)
            if(!validPage)return@update job.copy(state="paused",notice="目录分页数量或内容已变化，未开始移动；请重新读取目录",discovery=expected.copy(restartRequired=true))
            val blockedIds=occupied(list(account),id)
            val additions=mutableListOf<CategoryJobFolder>()
            var files=expected.files;var excluded=expected.excluded;var invalid=expected.invalid;var busy=expected.occupied;var checked=expected.previouslyChecked
            for(row in rows){
                when{
                    row.fileId.isNotBlank()->files++
                    !DirectoryScope.childFolder(job.parent,row.categoryId,row.parentId)->invalid++
                    row.categoryId in expected.checkedIds&&row.name !in job.layout.categoryDirectories()&&!row.name.startsWith("Y115-batch-",true)->checked++
                    row.categoryId in blockedIds->busy++
                    else->additions.add(CategoryJobFolder(row.categoryId,row.name,parent=job.parent,nested=job.nestedRoot==true))
                }
            }
            val done=next==total
            val scan=expected.copy(offset=next,total=total,seen=expected.seen+keys,files=files,excluded=excluded,invalid=invalid,occupied=busy,previouslyChecked=checked,complete=done)
            job.copy(folders=job.folders+additions,discovery=scan,notice=if(done)"目录清单读取完成，开始分类" else "正在读取目录清单 $next/$total")
        }
    }
    /** A container is inspected but never moved as a unit. Commit page cursor and children together. */
    fun expandContainer(account:String,id:String,folder:CategoryJobFolder,expected:CategoryContainerScan,page:github.zerorooot.nap511.data.model.FilesBean,matchedFiles:Int,directCategory:Boolean):CategoryJob?=synchronized(lock){
        update(account,id){job->
            if(!job.active||job.currentCid!=folder.cid)return@update job
            val rows=page.fileBeanList
            val next=expected.offset+rows.size
            val keys=rows.map{if(it.fileId.isNotBlank())"f:"+it.fileId else "d:"+it.categoryId}
            val ok=page.count>=0&&(expected.total==null||expected.total==page.count)&&next<=page.count&&
                (rows.isNotEmpty()||next==page.count)&&keys.distinct().size==keys.size&&keys.none{it in expected.seen}&&
                rows.all{if(it.fileId.isBlank())DirectoryScope.childFolder(folder.cid,it.categoryId,it.parentId)
                    else DirectoryScope.validId(it.fileId)&&it.fileId!="0"&&DirectoryScope.fileBelongs(folder.cid,it.parentId,it.categoryId)}
            if(!ok)return@update job.copy(state="paused",containerScan=null,notice="子目录清单发生变化，继续时从该容器首页重新读取")
            val children=rows.filter{it.fileId.isBlank()}.map{CategoryJobFolder(it.categoryId,it.name,parent=folder.cid,nested=!directCategory)}
            val scan=expected.copy(offset=next,total=page.count,seen=expected.seen+keys,children=expected.children+children,
                files=expected.files+rows.count{it.fileId.isNotBlank()},matchedFiles=expected.matchedFiles+matchedFiles)
            if(next<page.count)return@update job.copy(containerScan=scan,notice="正在展开容器 $next/${page.count}")
            val known=job.folders.map{it.cid}.toHashSet()
            val busy=occupied(list(account),id)
            val additions=scan.children.distinctBy{it.cid}.filter{it.cid !in known&&it.cid !in busy}
            val occupiedCount=scan.children.count{it.cid in busy}
            val pending=scan.files>0||occupiedCount>0
            val message="容器已检查，登记子任务 ${additions.size} 个；直接文件 ${scan.files} 个（精确磁力身份 ${scan.matchedFiles} 个，保留原位）"+
                if(occupiedCount>0)"；其他任务占用 $occupiedCount 个" else ""
            job.copy(folders=job.folders+additions,containerScan=null,current="",currentCid="",notice="",
                results=(job.results+CategoryJobResult(folder.cid,folder.name,if(pending)"container_pending" else "expanded",message)).distinctBy{it.cid})
        }
    }
    fun update(account:String,id:String,change:(CategoryJob)->CategoryJob):CategoryJob?=synchronized(lock){
        val rows=list(account);val index=rows.indexOfFirst{it.id==id};if(index<0)return@synchronized null
        val updated=change(rows[index]);if(updated!=rows[index])save(account,rows.toMutableList().apply{set(index,updated)});updated
    }
    fun control(account:String,id:String,state:String){
        update(account,id){job->
            if(job.terminal)job else if(state=="queued"&&job.discovery?.restartRequired==true){
                job.copy(state=state,folders=emptyList(),discovery=CategoryDiscovery(checkedIds=job.discovery.checkedIds),notice="重新读取目录清单")
            }else job.copy(state=state,notice=when(state){"paused"->"暂停：当前操作结束后生效";"cancelled"->"已取消，已完成移动保留";else->""})
        }
        if(state=="queued"){
            opened.value=id
            CategoryForegroundService.start(context,account)
        }
    }
    fun recheckArchive(account:String,id:String){
        update(account,id){job->
            if(job.active||!job.layout.archiveLtx||job.category==TempCategoryPolicy.OTHER)return@update job
            val retry=job.results.filter{it.status in listOf("success","moved","already","archive_pending")||it.status=="skipped"&&it.message.contains("已在 LTX")}.map{it.cid}.toSet()
            if(retry.isEmpty())return@update job
            job.copy(state="queued",results=job.results.filterNot{it.cid in retry},folders=job.folders.map{if(it.cid in retry)it.copy(recheck=true)else it},notice="重新核实旧版 LTX 视频归档",archiveDone=null,archiveTotal=null)
        }
        opened.value=id
        if(list(account).any{it.id==id&&it.active})CategoryForegroundService.start(context,account)
    }
    fun retryUnresolved(account:String,id:String){
        update(account,id){job->
            if(job.active)return@update job
            val retry=job.results.filter{it.needsReview}.map{it.cid}.toSet()
            if(retry.isEmpty()&&job.remaining==0&&!job.discovering)return@update job
            job.copy(state="queued",results=job.results.filterNot{it.cid in retry},
                folders=job.folders.map{if(it.cid in retry)it.copy(recheck=true)else it},notice="重新核实未完成项目")
        }
        opened.value=id
        if(list(account).any{it.id==id&&it.active})CategoryForegroundService.start(context,account)
    }
    companion object{
        private val lock=Any()
        val changes=MutableStateFlow(0L)
        val opened=MutableStateFlow<String?>(null)
        fun ownsArchive(context:Context,account:String,cid:String):Boolean=CategoryJobs(context).list(account).any{job->
            job.active&&job.layout.archiveLtx&&job.category!=TempCategoryPolicy.OTHER&&job.folders.any{it.cid==cid}&&job.results.none{it.cid==cid}
        }
        fun retireLegacy(context:Context,account:String){
            if(account.isBlank())return
            CategoryJobs(context).migrate(account)
            val wm=WorkManager.getInstance(context)
            wm.cancelUniqueWork("y115-category-job-"+account)
            wm.cancelUniqueWork("y115-category-job-v2-"+account)
        }
    }
}

/** Keep the old worker class loadable for persisted WorkManager rows; never perform classification in it. */
@HiltWorker
class CategoryBackgroundWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result=Result.success()
}

/** Owned by the user-started classification foreground service, not an Activity or WorkManager. */
internal object CategoryForegroundRunner{
    private val execution=Mutex()
    suspend fun run(context:Context,account:String,repo:FileRepository,settings:SettingsRepository)=execution.withLock{
        val jobs=CategoryJobs(context)
        jobs.migrate(account)
        while(true){
            val job=jobs.list(account).lastOrNull{it.active}
            if(job==null)return@withLock
            fun current()=jobs.list(account).firstOrNull{it.id==job.id}
            fun note(state:String,message:String){jobs.update(account,job.id){if(it.active)it.copy(state=state,notice=message)else it}}
            suspend fun blocker():String?{
                val state=settings.settingUiStateFlow.value
                return when{
                    current()?.active!=true->"任务已暂停或取消"
                    !AccountRuntime.ready.value||!state.isLoaded->"等待账号初始化"
                    state.uid!=account||UserSessionManager.uid!=account||AccountRuntime.switching.get()->"账号已切换"
                    state.cookie.isBlank()||UserSessionManager.cookie.isBlank()->"等待登录"
                    state.cloudLayout()!=job.layout->"目录设置已变化"
                    DirectoryRequestGuard.blocked()->"115接口限流，等待恢复"
                    PreviewUse.busy()->"等待播放器或磁力详情关闭"
                    TransferGuard.active(context,account)->"等待文件传输结束"
                    else->null
                }
            }
            suspend fun safe()=current()?.state=="running"&&blocker()==null
            try{
                val blocked=blocker()
                if(blocked!=null){
                    if(current()?.active!=true)continue
                    if(blocked in listOf("账号已切换","目录设置已变化","等待登录"))note("paused",blocked)
                    else {note("queued",blocked);delay(2500)}
                    continue
                }
                note("running","正在核实目录")
                val discovery=current()?.discovery
                if(discovery!=null&&!discovery.complete){
                    try{
                        val session=SessionGuard.capture(account)
                        val page=withContext(Dispatchers.IO+MaintenanceBudget(account,false,4)+DirectoryBudget(4)){
                            repo.getFiles(cid=job.parent,limit=200,offset=discovery.offset,fcMix=1,order="file_name",asc=1)
                        }
                        session.requireValid()
                        if(!safe())continue
                        val path=page.path
                        val temp=path.firstOrNull{it.name==job.layout.temp&&path.any{root->root.cid==it.pid&&root.name==job.layout.root&&root.pid=="0"}}
                        check(page.isSuccess&&DirectoryScope.matches(job.parent,page.cid,path.lastOrNull()?.cid)&&temp!=null&&
                            path.indexOfFirst{it.cid==job.parent}>=path.indexOfFirst{it.cid==temp.cid}){"目录读取失败或已离开临时分类范围"}
                        jobs.discoverPage(account,job.id,discovery,page)
                        UnifiedLog.event("magnet","category_discovery_page",code=page.fileBeanList.size)
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        if(current()?.active!=true)continue
                        if(AccountLoginGate.isRejection(e)){note("paused","登录失效，登录后继续读取目录")}
                        else if(DirectoryRequestGuard.stop(e)||e is MagnetPriorityDeferred){note("queued","等待目录接口恢复");delay(3000)}
                        else note("paused","目录读取暂停："+(e.message?.take(120)?:LogSafety.errorType(e)))
                    }
                    delay(750)
                    continue
                }
                val folder=current()?.let{j->val done=j.results.map{it.cid}.toHashSet();j.folders.firstOrNull{it.cid !in done}}
                if(folder==null){
                    jobs.update(account,job.id){if(it.active)it.copy(state=if(it.unresolved>0||(it.discovery?.invalid?:0)>0||(it.discovery?.occupied?:0)>0||(it.registration?.invalid?:0)>0||(it.registration?.occupied?:0)>0)"review" else "done",current="",currentCid="",notice=if(it.unresolved>0||(it.discovery?.invalid?:0)>0||(it.discovery?.occupied?:0)>0||(it.registration?.invalid?:0)>0||(it.registration?.occupied?:0)>0)"本轮检查结束，仍有待核实或未登记项目" else "本轮已登记项目检查结束，请查看目录统计及实际移动数量")else it}
                    continue
                }
                val resumed=current()?.currentCid==folder.cid||folder.recheck==true
                jobs.update(account,job.id){if(it.active)it.copy(current=folder.name,currentCid=folder.cid,notice="正在核实目录并分类",archiveDone=null,archiveTotal=null)else it}
                val store=PreviewStore(context)
                val service=PreviewRepository(repo,store).apply{layout=job.layout}
                try{
                    // Shared, finite history fallback for the entire job, not one history sweep per folder.
                    suspend fun refreshHistory():Boolean{
                        if(current()?.historyAttempted==true||!safe())return false
                        jobs.update(account,job.id){it.copy(historyAttempted=true,notice="补查最近两页已完成磁力历史")}
                        try{
                            val session=SessionGuard.capture(account)
                            withContext(Dispatchers.IO+MaintenanceBudget(account,false,6)+DirectoryBudget(6)){
                                val sign=DirectoryRequestGuard.auxiliary{repo.getOfflineSign()}.sign
                                session.requireValid()
                                if(sign.isNotBlank())for(pageNumber in 1..2){
                                    if(!safe())break
                                    val response=DirectoryRequestGuard.auxiliary{repo.getOfflineTaskList(account,sign,pageNumber,github.zerorooot.nap511.data.model.OfflineTaskType.CompletedList)}
                                    session.requireValid()
                                    if(!response.state)break
                                    store.index.saveCloudHistory(account,github.zerorooot.nap511.data.model.OfflineTaskType.CompletedList,response.tasks)
                                    UnifiedLog.event("magnet","category_history_fallback_page",code=pageNumber)
                                    if(MagnetRoutePolicy.pageFinished(pageNumber,response.page,response.pageCount,response.tasks.size))break
                                }
                            }
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){if(AccountLoginGate.isRejection(e)||DirectoryRequestGuard.stop(e)||e is MagnetPriorityDeferred)throw e;UnifiedLog.event("magnet","category_history_fallback_failed",error=e)}
                        return true
                    }
                    val parent=folder.parent?:job.parent
                    val explicitContainer=folder.name in job.layout.categoryDirectories()||folder.name.startsWith("Y115-batch-",true)||store.batchReceipts(account).any{it.root==folder.cid}
                    var reverse=store.reverseMagnets(account,folder.cid,true)
                    val nested=folder.nested==true
                    if(reverse.isEmpty()&&!explicitContainer&&nested&&refreshHistory())reverse=store.reverseMagnets(account,folder.cid,true)
                    val exactNested=store.activeRecords(account).any{it.cid==folder.cid&&it.submitted&&it.completedProof}||store.index.cloudHistory(account,resource=folder.cid,completedOnly=true).any{it.task.status==2&&it.task.fileId==folder.cid&&it.task.wpPathId!=folder.cid}
                    val container=explicitContainer||reverse.size>1||(nested&&!exactNested)
                    if(container){
                        val scan=current()?.containerScan?.takeIf{it.cid==folder.cid}?:CategoryContainerScan(folder.cid)
                        val session=SessionGuard.capture(account)
                        val page=withContext(Dispatchers.IO+MaintenanceBudget(account,false,4)+DirectoryBudget(4)){
                            repo.getFiles(cid=folder.cid,limit=200,offset=scan.offset,fcMix=1,order="file_name",asc=1)
                        }
                        session.requireValid()
                        if(!safe())continue
                        val path=page.path;val last=path.lastOrNull()
                        val temp=path.firstOrNull{it.name==job.layout.temp&&path.any{root->root.cid==it.pid&&root.name==job.layout.root&&root.pid=="0"}}
                        check(page.isSuccess&&last!=null&&last.name==folder.name&&last.pid==parent&&temp!=null&&folder.cid!=temp.cid&&DirectoryScope.matches(folder.cid,page.cid,last.cid)){"容器位置无法核实，保留原位"}
                        val matched=page.fileBeanList.count{it.fileId.isNotBlank()&&it.pickCode.isNotBlank()&&store.index.reverseHashes(account,it.fileId,false,it.pickCode).size==1}
                        jobs.expandContainer(account,job.id,folder,scan,page,matched,last.pid==temp.cid&&last.name in job.layout.categoryDirectories())
                        UnifiedLog.event("magnet","category_container_page",code=page.fileBeanList.size)
                        delay(750);continue
                    }
                    suspend fun classify()=withContext(Dispatchers.IO+MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                        service.classifySelectedFolder(account,folder.cid,folder.name,job.category,expectedParent=if(resumed)null else parent,allowMove={safe()},scheduleArchive=false,recheckManual=job.recheckManual==true,evidenceScope=job.id)
                    }
                    var result=classify()
                    if(result.skipped==CategorySkip.NO_LTX_EVIDENCE&&refreshHistory())result=classify()
                    var status=when(result.skipped){
                        CategorySkip.NO_LTX_EVIDENCE->"unverified"
                        CategorySkip.ALREADY_LTX->"already"
                        CategorySkip.MANUAL->"skipped"
                        null->if(result.moved)"moved" else "already"
                    }
                    var message=result.message
                    val wantsArchive=job.layout.classifyTemp&&job.layout.archiveLtx&&(result.category==TempCategoryPolicy.LTX||result.skipped==CategorySkip.ALREADY_LTX)
                    if(wantsArchive){
                        note("running","文件夹已分类，正在归档视频")
                        var record=store.activeRecords(account).firstOrNull{it.cid==folder.cid&&it.name==folder.name}
                        if(record?.completedProof!=true&&refreshHistory()){
                            // Classification may already have moved this directory: recover only by exact CID.
                            val live=withContext(Dispatchers.IO+MaintenanceBudget(account,false,4)+DirectoryBudget(4)){repo.getFiles(cid=folder.cid,limit=1,fcMix=1)}
                            val actual=live.path.lastOrNull()
                            if(live.isSuccess&&actual!=null&&actual.name==folder.name&&DirectoryScope.matches(folder.cid,live.cid,actual.cid))record=store.recoverLtxRecord(account,folder.cid,folder.name,actual.pid)?:record
                        }
                        val archiveRecord=record
                        if(archiveRecord!=null&&folder.recheck!=true&&store.ltxArchiveCompleted(archiveRecord,job.layout)){
                            message+="；视频归档已完成（本地核验记录）"
                        }else if(archiveRecord==null||!store.enqueueExistingLtx(archiveRecord,schedule=false,layout=job.layout,recheck=folder.recheck==true)){
                            status="archive_pending";message+=if(archiveRecord==null)"；未找到精确下载资源 CID 对应磁力，已尝试本地历史修复；保留原视频" else "；磁力已知，但缺少该 CID 的下载完成凭证或存在手动其他分类"
                        }else{
                            var stalls=0
                            var finished=false
                            var archiveError:String?=null
                            while(safe()&&!finished){
                                val before=store.ltxJournal(archiveRecord)
                                val destinationBefore=LtxDestinationNames.progress()
                                try{
                                    finished=withContext(Dispatchers.IO+MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                                        service.archiveCompletedLtx(archiveRecord,allowMove={safe()},onProgress={done,total->
                                            jobs.update(account,job.id){it.copy(archiveDone=done,archiveTotal=total,notice="正在核实视频归档 $done/$total")}
                                        })
                                    }
                                }catch(e:CancellationException){throw e}
                                catch(e:Exception){
                                    if(DirectoryRequestGuard.blocked()||AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred||!safe())throw e
                                    archiveError=e.message?.take(150)?:LogSafety.errorType(e)
                                    UnifiedLog.event("magnet","category_archive_deferred",error=e)
                                    val stage=when(e.message){
                                        "LTX 移动后文件身份待核实"->"identity_after_move"
                                        "LTX 源文件身份待核实"->"identity_resume"
                                        "LTX 源文件位置变化，保留待处理"->"location_resume"
                                        "LTX 文件关联身份无效"->"link_identity"
                                        "LTX 视频大小待核实"->"link_size"
                                        "LTX 视频元数据保存失败"->"link_database"
                                        "LTX 断点保存失败"->"journal_write"
                                        "LTX 归档完成状态保存失败"->"receipt_write"
                                        else->"other"
                                    }
                                    UnifiedLog.event("magnet","category_archive_reason_"+stage,error=e)
                                    if(!DirectoryRequestGuard.stop(e))break
                                }
                                if(finished)break
                                val advanced=before!=store.ltxJournal(archiveRecord)||destinationBefore!=LtxDestinationNames.progress()
                                if(advanced)archiveError=null
                                stalls=if(advanced)0 else stalls+1
                                if(stalls>=2){archiveError=archiveError?:"归档连续两轮无进展，保留断点";break}
                                delay(1000)
                            }
                            if(!safe())throw DirectoryScanStopped("归档已暂停，返回后继续")
                            if(finished){
                                val snapshot=current()
                                message+="；视频归档已核实 ${snapshot?.archiveDone?:0}/${snapshot?.archiveTotal?:0}（含已存在或按冲突策略处理）"
                            }else{
                                status="archive_pending";message+="；视频归档未完成："+(archiveError?:"待继续核实")
                            }
                        }
                    }
                    jobs.update(account,job.id){it.copy(current="",currentCid="",notice="",archiveDone=null,archiveTotal=null,results=(it.results+CategoryJobResult(folder.cid,folder.name,status,message)).distinctBy{r->r.cid})}
                    UnifiedLog.event("magnet","category_foreground_processed")
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    val reason=blocker()
                    if(current()?.active!=true)continue
                    if(AccountLoginGate.isRejection(e)||reason in listOf("账号已切换","目录设置已变化","等待登录")){
                        note("paused",reason?:"登录失效，登录后继续");continue
                    }
                    if(reason!=null||DirectoryRequestGuard.stop(e)||e is MagnetPriorityDeferred){
                        note("queued",reason?:e.message?.take(120)?:"等待请求预算恢复")
                        delay(3000);continue
                    }
                    jobs.update(account,job.id){it.copy(current="",currentCid="",notice="",results=(it.results+CategoryJobResult(folder.cid,folder.name,"failed",e.message?.take(180)?:LogSafety.errorType(e))).distinctBy{r->r.cid})}
                }
                delay(750)
            }catch(e:CancellationException){
                note("queued","分类服务已中断，打开应用后可继续")
                throw e
            }catch(e:Exception){
                note("paused","分类暂停："+(e.message?.take(120)?:LogSafety.errorType(e)))
                UnifiedLog.event("magnet","category_foreground_failed",error=e)
            }
        }
    }
}
