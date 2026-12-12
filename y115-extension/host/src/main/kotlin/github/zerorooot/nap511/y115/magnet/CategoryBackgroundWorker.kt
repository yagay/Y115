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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import androidx.concurrent.futures.await
import kotlinx.coroutines.withContext

internal data class CategoryJobFolder(val cid:String,val name:String)
internal data class CategoryJobResult(val cid:String,val name:String,val status:String,val message:String)
internal data class CategoryJob(val id:String,val account:String,val parent:String,val layout:CloudDirectoryLayout,
    val category:String?,val folders:List<CategoryJobFolder>,val results:List<CategoryJobResult> = emptyList(),
    val state:String="queued",val current:String="",val currentCid:String="",val notice:String=""){
    val terminal get()=state=="done"||state=="cancelled"
    val active get()=state=="queued"||state=="running"
}
internal class CategoryJobs(private val context:Context){
    private val prefs=context.applicationContext.getSharedPreferences("y115_category_jobs",0)
    private val gson=Gson()
    private fun key(account:String)="jobs_"+account
    fun list(account:String):List<CategoryJob> = synchronized(lock){
        runCatching{gson.fromJson(prefs.getString(key(account),"[]"),Array<CategoryJob>::class.java).toList()}.getOrDefault(emptyList())
    }
    private fun save(account:String,rows:List<CategoryJob>){
        check(prefs.edit().putString(key(account),gson.toJson(rows)).commit()){"后台分类任务保存失败"}
    }
    fun submit(request:BatchCategoryRequest,category:String?):CategoryJob?=synchronized(lock){
        val rows=list(request.account)
        val occupied=rows.filterNot{it.terminal}.flatMap{job->job.folders.filter{f->job.results.none{it.cid==f.cid}}}.map{it.cid}.toSet()
        val folders=request.folders.distinctBy{it.categoryId}.filter{it.categoryId !in occupied&&DirectoryScope.validId(it.categoryId)&&it.categoryId!="0"}.map{CategoryJobFolder(it.categoryId,it.name)}
        if(folders.isEmpty())return@synchronized null
        val job=CategoryJob(java.util.UUID.randomUUID().toString(),request.account,request.parentCid,request.layout,category,folders)
        save(request.account,listOf(job)+rows)
        job
    }
    fun update(account:String,id:String,change:(CategoryJob)->CategoryJob):CategoryJob?=synchronized(lock){
        val rows=list(account);val index=rows.indexOfFirst{it.id==id};if(index<0)return@synchronized null
        val updated=change(rows[index]);save(account,rows.toMutableList().apply{set(index,updated)});updated
    }
    fun control(account:String,id:String,state:String){
        update(account,id){if(it.terminal)it else it.copy(state=state,notice=when(state){"paused"->"暂停：当前请求结束后生效";"cancelled"->"已取消，已完成移动保留";else->""})}
        if(state=="queued")schedule(context,account)
    }
    companion object{
        private val lock=Any()
        private fun workName(account:String)="y115-category-job-v2-"+account
        fun schedule(context:Context,account:String){
            if(account.isBlank())return
            val request=OneTimeWorkRequestBuilder<CategoryBackgroundWorker>()
                .setInputData(workDataOf("account" to account,"version" to 2))
                .setBackoffCriteria(BackoffPolicy.LINEAR,10,java.util.concurrent.TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(workName(account),ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
        suspend fun recover(context:Context,account:String){
            if(account.isBlank()||CategoryJobs(context).list(account).none{it.active})return
            val wm=WorkManager.getInstance(context)
            val existing=wm.getWorkInfosForUniqueWork(workName(account)).await()
            if(existing.none{!it.state.isFinished})schedule(context,account)
        }
        suspend fun schedulerState(context:Context,account:String):String{
            val works=WorkManager.getInstance(context).getWorkInfosForUniqueWork(workName(account)).await()
            return when{works.any{it.state==WorkInfo.State.RUNNING}->"执行中";works.any{it.state==WorkInfo.State.ENQUEUED}->"等待系统调度或网络";works.any{it.state==WorkInfo.State.BLOCKED}->"等待前序任务";else->"未运行"}
        }
    }
}
@HiltWorker
class CategoryBackgroundWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        // Retire obsolete retry chains after upgrade; persisted jobs are recovered by the v2 scheduler.
        if(inputData.getInt("version",0)!=2)return Result.success()
        val account=inputData.getString("account")?:return Result.success()
        val jobs=CategoryJobs(applicationContext)
        fun next()=jobs.list(account).lastOrNull{it.active}
        if(next()==null)return Result.success()
        val ready=kotlinx.coroutines.withTimeoutOrNull(30000L){AccountRuntime.awaitReady()}==true
        if(!ready){
            next()?.let{j->jobs.update(account,j.id){if(it.active)it.copy(state="queued",notice="等待账号初始化")else it}}
            return Result.retry()
        }
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        val deadline=android.os.SystemClock.elapsedRealtime()+6*60*1000L
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            val job=next()?:return Result.success()
            fun current()=jobs.list(account).firstOrNull{it.id==job.id}
            fun note(state:String,message:String){jobs.update(account,job.id){if(it.active)it.copy(state=state,notice=message)else it}}
            if(cfg.uid!=account||UserSessionManager.uid!=account){note("paused","账号变化，切回原账号后继续");continue}
            if(settings.settingUiStateFlow.value.cloudLayout()!=job.layout){note("paused","目录设置变化，请恢复原设置后继续");continue}
            suspend fun blocker():String?{
                val state=settings.settingUiStateFlow.value
                return when{
                    current()?.active!=true->"任务已暂停或取消"
                    state.uid!=account||UserSessionManager.uid!=account||AccountRuntime.switching.get()->"账号已切换"
                    state.cookie.isBlank()||UserSessionManager.cookie.isBlank()->"等待登录"
                    state.cloudLayout()!=job.layout->"目录设置已变化"
                    DirectoryRequestGuard.blocked()->"115接口限流，等待恢复"
                    PreviewUse.busy()->"等待播放器或磁力详情关闭"
                    TransferGuard.active(applicationContext,account)->"等待文件传输结束"
                    else->null
                }
            }
            suspend fun safe()=current()?.state=="running"&&blocker()==null
            val blocked=blocker()
            if(blocked!=null){
                if(current()?.active!=true)continue
                if(blocked=="账号已切换"||blocked=="目录设置已变化"||blocked=="等待登录"){note("paused",blocked);continue}
                note("queued",blocked)
                UnifiedLog.event("magnet","category_background_wait")
                return Result.retry()
            }
            note("running","正在核实目录")
            val service=PreviewRepository(repo,PreviewStore(applicationContext)).apply{layout=job.layout}
            val folder=current()?.let{j->j.folders.firstOrNull{f->j.results.none{it.cid==f.cid}}}
            if(folder==null){
                jobs.update(account,job.id){if(it.active)it.copy(state="done",current="",currentCid="",notice="分类完成")else it}
                continue
            }
            val resumed=current()?.currentCid==folder.cid
            jobs.update(account,job.id){if(it.active)it.copy(current=folder.name,currentCid=folder.cid,notice="正在核实目录并分类")else it}
            try{
                val result=withContext(MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                    service.classifySelectedFolder(account,folder.cid,folder.name,job.category,
                        expectedParent=if(resumed)null else job.parent,allowMove={safe()})
                }
                jobs.update(account,job.id){it.copy(current="",currentCid="",notice="",results=(it.results+CategoryJobResult(folder.cid,folder.name,if(result.skipped!=null)"skipped" else "success",result.message)).distinctBy{r->r.cid})}
                UnifiedLog.event("magnet","category_background_processed")
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                UnifiedLog.event("magnet","category_background_deferred",error=e)
                val reason=blocker()
                if(current()?.active!=true)continue
                if(reason!=null||DirectoryRequestGuard.stop(e)||AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred){
                    if(AccountLoginGate.isRejection(e)||reason=="账号已切换"||reason=="目录设置已变化"||reason=="等待登录"){
                        note("paused",reason?:"登录失效，登录后继续")
                        continue
                    }
                    note("queued",reason?:e.message?.take(120)?:"等待请求预算恢复")
                    return Result.retry()
                }
                jobs.update(account,job.id){it.copy(current="",currentCid="",notice="",results=(it.results+CategoryJobResult(folder.cid,folder.name,"failed",e.message?.take(180)?:LogSafety.errorType(e))).distinctBy{r->r.cid})}
            }
            if(current()?.let{it.active&&it.results.size>=it.folders.size}==true)
                jobs.update(account,job.id){if(it.active)it.copy(state="done",current="",currentCid="",notice="分类完成")else it}
            // Stay in the same work invocation for normal progress; no retry backoff between folders.
            delay(750)
        }
        if(next()!=null){
            next()?.let{j->jobs.update(account,j.id){if(it.active)it.copy(state="queued",notice="本轮时间结束，继续下一轮")else it}}
            CategoryJobs.schedule(applicationContext,account)
        }
        return Result.success()
    }
}
