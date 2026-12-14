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

internal data class CategoryJobFolder(val cid:String,val name:String,val recheck:Boolean?=null)
internal data class CategoryJobResult(val cid:String,val name:String,val status:String,val message:String){
    val needsReview get()=status=="archive_pending"||status=="failed"||status=="unverified"||(status=="skipped"&&message.contains("未发现 LTX"))
}
internal data class CategoryJob(val id:String,val account:String,val parent:String,val layout:CloudDirectoryLayout,
    val category:String?,val folders:List<CategoryJobFolder>,val results:List<CategoryJobResult> = emptyList(),
    val state:String="queued",val current:String="",val currentCid:String="",val notice:String="",
    val archiveDone:Int?=null,val archiveTotal:Int?=null){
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
    fun submit(request:BatchCategoryRequest,category:String?):CategoryJob?=synchronized(lock){
        migrate(request.account)
        val rows=list(request.account)
        val occupied=rows.filterNot{it.terminal}.flatMap{job->job.folders.filter{f->job.results.none{it.cid==f.cid}}}.map{it.cid}.toSet()
        val folders=request.folders.distinctBy{it.categoryId}.filter{it.categoryId !in occupied&&DirectoryScope.validId(it.categoryId)&&it.categoryId!="0"}.map{CategoryJobFolder(it.categoryId,it.name)}
        if(folders.isEmpty())return@synchronized null
        val job=CategoryJob(java.util.UUID.randomUUID().toString(),request.account,request.parentCid,request.layout,category,folders)
        save(request.account,listOf(job)+rows)
        opened.value=job.id
        job
    }
    fun update(account:String,id:String,change:(CategoryJob)->CategoryJob):CategoryJob?=synchronized(lock){
        val rows=list(account);val index=rows.indexOfFirst{it.id==id};if(index<0)return@synchronized null
        val updated=change(rows[index]);if(updated!=rows[index])save(account,rows.toMutableList().apply{set(index,updated)});updated
    }
    fun control(account:String,id:String,state:String){
        update(account,id){if(it.terminal)it else it.copy(state=state,notice=when(state){"paused"->"暂停：当前移动核实结束后生效";"cancelled"->"已取消，已完成移动保留";else->""})}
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
            if(retry.isEmpty()&&job.remaining==0)return@update job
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
                val folder=current()?.let{j->j.folders.firstOrNull{f->j.results.none{it.cid==f.cid}}}
                if(folder==null){
                    jobs.update(account,job.id){if(it.active)it.copy(state=if(it.unresolved>0)"review" else "done",current="",currentCid="",notice=if(it.unresolved>0)"本轮检查结束，仍有待核实或失败项目" else "本轮分类结束，请查看实际移动及跳过数量")else it}
                    continue
                }
                val resumed=current()?.currentCid==folder.cid||folder.recheck==true
                jobs.update(account,job.id){if(it.active)it.copy(current=folder.name,currentCid=folder.cid,notice="正在核实目录并分类",archiveDone=null,archiveTotal=null)else it}
                val store=PreviewStore(context)
                val service=PreviewRepository(repo,store).apply{layout=job.layout}
                try{
                    val result=withContext(Dispatchers.IO+MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                        service.classifySelectedFolder(account,folder.cid,folder.name,job.category,expectedParent=if(resumed)null else job.parent,allowMove={safe()},scheduleArchive=false)
                    }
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
                        val record=store.activeRecords(account).firstOrNull{it.cid==folder.cid&&it.name==folder.name}
                        if(record!=null&&folder.recheck!=true&&store.ltxArchiveCompleted(record,job.layout)){
                            message+="；视频归档已完成（本地核验记录）"
                        }else if(record==null||!store.enqueueExistingLtx(record,schedule=false,layout=job.layout,recheck=folder.recheck==true)){
                            status="archive_pending";message+=if(record==null)"；未找到精确下载资源 CID 对应磁力，已尝试本地历史修复；保留原视频" else "；磁力已知，但缺少该 CID 的下载完成凭证或存在手动其他分类"
                        }else{
                            var stalls=0
                            var finished=false
                            var archiveError:String?=null
                            while(safe()&&!finished){
                                val before=store.ltxJournal(record)
                                val destinationBefore=LtxDestinationNames.progress()
                                try{
                                    finished=withContext(Dispatchers.IO+MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                                        service.archiveCompletedLtx(record,allowMove={safe()},onProgress={done,total->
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
                                val advanced=before!=store.ltxJournal(record)||destinationBefore!=LtxDestinationNames.progress()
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
