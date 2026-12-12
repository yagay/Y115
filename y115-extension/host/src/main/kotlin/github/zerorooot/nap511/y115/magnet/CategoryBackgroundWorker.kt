package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import com.google.gson.Gson
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal data class CategoryBackgroundFolder(val cid:String,val name:String)
internal data class CategoryBackgroundResult(val cid:String,val name:String,val state:String,val message:String)
internal data class CategoryBackgroundTask(
    val account:String,val parent:String,val layout:CloudDirectoryLayout,val target:String?,
    val folders:List<CategoryBackgroundFolder>,val results:List<CategoryBackgroundResult> = emptyList(),
    val state:String="等待",val current:String="",val notice:String=""
)
internal class CategoryBackgroundStore(context:Context){
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("y115_category_background",0)
    private val gson=Gson()
    fun read(account:String):CategoryBackgroundTask?=synchronized(lock){
        prefs.getString(account,null)?.let{gson.fromJson(it,CategoryBackgroundTask::class.java)}
    }
    private fun save(task:CategoryBackgroundTask){
        check(prefs.edit().putString(task.account,gson.toJson(task)).commit()){"后台任务保存失败"}
    }
    fun update(account:String,transform:(CategoryBackgroundTask)->CategoryBackgroundTask):CategoryBackgroundTask?=synchronized(lock){
        val old=read(account)?:return@synchronized null
        transform(old).also{save(it)}
    }
    fun submit(request:BatchCategoryRequest,target:String?){
        synchronized(lock){
            val old=read(request.account)
            check(old==null||old.state in listOf("完成","取消")){"已有分类后台任务，请先完成或取消"}
            val folders=request.folders.filter{DirectoryScope.validId(it.categoryId)&&it.categoryId!="0"&&it.fileId.isBlank()}
                .distinctBy{it.categoryId}.map{CategoryBackgroundFolder(it.categoryId,it.name)}
            check(folders.isNotEmpty()){"没有可分类的文件夹"}
            save(CategoryBackgroundTask(request.account,request.parentCid,request.layout,target,folders))
        }
        schedule(request.account)
    }
    fun pause(account:String){update(account){if(it.state in listOf("完成","取消"))it else it.copy(state="暂停")}}
    fun resume(account:String){
        update(account){if(it.state=="暂停")it.copy(state="等待",notice="") else it}
        schedule(account)
    }
    fun cancel(account:String){update(account){if(it.state=="完成")it else it.copy(state="取消")}}
    fun schedule(account:String){
        val request=OneTimeWorkRequestBuilder<CategoryBackgroundWorker>()
            .setInputData(workDataOf("account" to account))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        WorkManager.getInstance(app).enqueueUniqueWork("y115-category-background-"+account,ExistingWorkPolicy.KEEP,request)
    }
    companion object{private val lock=Any()}
}
@HiltWorker
class CategoryBackgroundWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted parameters:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,parameters){
    override suspend fun doWork():Result{
        val account=inputData.getString("account")?:return Result.success()
        val tasks=CategoryBackgroundStore(applicationContext)
        val task=tasks.read(account)?:return Result.success()
        if(task.state in listOf("暂停","取消","完成"))return Result.success()
        if(!AccountRuntime.awaitReady())return Result.retry()
        val state=settings.settingUiStateFlow.first{it.isLoaded}
        if(state.uid!=account||UserSessionManager.uid!=account||state.cookie.isBlank()||state.cloudLayout()!=task.layout){
            tasks.update(account){it.copy(state="暂停",notice="账号或目录设置已变化")};return Result.success()
        }
        val session=SessionGuard.capture(account)
        suspend fun safe():Boolean{
            val now=settings.settingUiStateFlow.value
            return tasks.read(account)?.state in listOf("等待","运行")&&session.valid()&&now.cloudLayout()==task.layout&&
                !PreviewUse.busy()&&!TransferGuard.active(applicationContext,account)&&!MagnetParsePriority.active(account)&&!DirectoryRequestGuard.blocked()
        }
        if(!safe())return Result.retry()
        val service=PreviewRepository(repo,PreviewStore(applicationContext)).apply{layout=task.layout}
        tasks.update(account){if(it.state=="等待")it.copy(state="运行")else it}
        return try{withContext(MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
            val done=task.results.map{it.cid}.toSet()
            for(folder in task.folders.filter{it.cid !in done}.take(3)){
                if(!safe())return@withContext if(tasks.read(account)?.state in listOf("暂停","取消"))Result.success()else Result.retry()
                tasks.update(account){it.copy(current=folder.name)}
                try{
                    val result=service.classifySelectedFolder(account,folder.cid,folder.name,task.target,expectedParent=task.parent,allowMove={safe()})
                    tasks.update(account){it.copy(results=it.results+CategoryBackgroundResult(folder.cid,folder.name,if(result.skipped!=null)"跳过"else "成功",result.message),current="")}
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(!safe()||DirectoryRequestGuard.stop(e)||AccountLoginGate.isRejection(e)||e is MagnetPriorityDeferred){
                        tasks.update(account){it.copy(current="",notice="操作条件变化或限流，保留待处理项")}
                        return@withContext if(tasks.read(account)?.state in listOf("暂停","取消"))Result.success()else Result.retry()
                    }
                    tasks.update(account){it.copy(results=it.results+CategoryBackgroundResult(folder.cid,folder.name,"失败",e.message?.take(180)?:LogSafety.errorType(e)),current="")}
                }
            }
            val latest=tasks.read(account)?:return@withContext Result.success()
            if(latest.state in listOf("暂停","取消"))return@withContext Result.success()
            if(latest.results.size>=latest.folders.size){
                tasks.update(account){if(it.state=="运行")it.copy(state="完成",current="",notice="")else it}
                Result.success()
            }else Result.retry()
        }}catch(e:CancellationException){throw e}
        catch(e:Exception){UnifiedLog.event("magnet","category_background_failed",error=e);Result.retry()}
    }
}
