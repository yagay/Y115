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
        fun schedule(context:Context,account:String){
            if(account.isBlank())return
            val request=OneTimeWorkRequestBuilder<CategoryBackgroundWorker>()
                .setInputData(workDataOf("account" to account))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("y115-category-job-"+account,ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
    }
}
@HiltWorker
class CategoryBackgroundWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        val account=inputData.getString("account")?:return Result.success()
        if(!AccountRuntime.awaitReady())return Result.retry()
        val cfg=settings.settingUiStateFlow.first{it.isLoaded}
        val jobs=CategoryJobs(applicationContext)
        val job=jobs.list(account).lastOrNull{it.active}?:return Result.success()
        fun current()=jobs.list(account).firstOrNull{it.id==job.id}
        fun pause(reason:String){jobs.update(account,job.id){if(it.active)it.copy(state="paused",notice=reason)else it}}
        if(cfg.uid!=account||UserSessionManager.uid!=account){pause("账号变化，切回原账号后继续");return Result.success()}
        if(cfg.cloudLayout()!=job.layout){pause("目录设置变化，请恢复原设置后继续");return Result.success()}
        suspend fun safe():Boolean{
            val state=settings.settingUiStateFlow.value
            return current()?.state=="running"&&state.uid==account&&UserSessionManager.uid==account&&state.cloudLayout()==job.layout&&
                !PreviewUse.busy()&&!TransferGuard.active(applicationContext,account)&&!MagnetParsePriority.active(account)&&!DirectoryRequestGuard.blocked()
        }
        jobs.update(account,job.id){if(it.active)it.copy(state="running")else it}
        return try{
            withContext(MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                val service=PreviewRepository(repo,PreviewStore(applicationContext)).apply{layout=job.layout}
                for(folder in job.folders.filter{f->job.results.none{it.cid==f.cid}}.take(3)){
                    if(!safe())break
                    val resumed=current()?.currentCid==folder.cid
                    jobs.update(account,job.id){it.copy(current=folder.name,currentCid=folder.cid)}
                    try{
                        val result=service.classifySelectedFolder(account,folder.cid,folder.name,job.category,
                            expectedParent=if(resumed)null else job.parent,allowMove={safe()})
                        jobs.update(account,job.id){it.copy(current="",currentCid="",results=(it.results+CategoryJobResult(folder.cid,folder.name,if(result.skipped!=null)"skipped" else "success",result.message)).distinctBy{r->r.cid})}
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        if(DirectoryRequestGuard.stop(e)||AccountLoginGate.isRejection(e)||!safe())throw e
                        jobs.update(account,job.id){it.copy(current="",currentCid="",results=(it.results+CategoryJobResult(folder.cid,folder.name,"failed",e.message?.take(180)?:LogSafety.errorType(e))).distinctBy{r->r.cid})}
                    }
                }
            }
            val after=current()
            if(after?.state=="running"){
                if(after.results.size>=after.folders.size)jobs.update(account,job.id){it.copy(state="done",current="",currentCid="")}
                else if(!safe()){pause("操作条件变化，点击继续恢复");return Result.success()}
                else {jobs.update(account,job.id){it.copy(state="queued")};return Result.retry()}
            }
            if(jobs.list(account).any{it.active})Result.retry()else Result.success()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            UnifiedLog.event("magnet","category_background_deferred",error=e)
            if(DirectoryRequestGuard.stop(e)&&!DirectoryRequestGuard.blocked()){
                jobs.update(account,job.id){if(it.active)it.copy(state="queued",notice="本轮请求额度用完，继续时恢复")else it}
                Result.retry()
            }else{pause("任务暂停："+(e.message?.take(120)?:LogSafety.errorType(e)));Result.success()}
        }
    }
}
