package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

@HiltWorker
class MagnetIndexWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val index=MagnetIndex.get(applicationContext)
        val manualRebuild=inputData.getBoolean("manual_rebuild",false)
        val action=if(manualRebuild)"重建" else "复核"
        var account=""
        var latest=MagnetIndexProgress("正在初始化账号")
        suspend fun publish(progress:MagnetIndexProgress){
            latest=progress.copy(verified=if(account.isBlank())0 else index.verifiedCount(account))
            setProgress(latest.data())
        }
        fun finish(progress:MagnetIndexProgress,failed:Boolean=false):Result{
            if(account.isNotBlank()&&UserSessionManager.uid==account)index.saveOutcome(account,progress)
            return if(failed)Result.failure(progress.data()) else Result.success(progress.data())
        }
        try{
            if(!index.enabled())return@withContext finish(MagnetIndexProgress("联动已关闭"))
            publish(latest)
            if(!AccountRuntime.awaitReady()){
                return@withContext finish(MagnetIndexProgress(action+"失败",reason="账号初始化失败或正在切换"),true)
            }
            val state=settings.settingUiStateFlow.first{it.isLoaded}
            account=state.uid
            if(account.isBlank()||UserSessionManager.uid!=account||state.cookie.isBlank()){
                return@withContext finish(MagnetIndexProgress(action+"失败",reason="请先登录115账号"),true)
            }
            val service=PreviewRepository(repo,PreviewStore(applicationContext)).apply{layout=state.cloudLayout()}
            index.markAttempted(account)
            val historyBudget=IndexScanPolicy.historyBudget(manualRebuild,state.magnetHistoryPages)
            index.migrateCompletedPreviews(account)
            // Independent of folder discovery: completed tasks may have already been moved.
            // Manual rebuild honors the configured history budget; periodic verification reads one page.
            val completionPages=if(manualRebuild)historyBudget else 1
            if(completionPages>0){
                val session=SessionGuard.capture(account)
                val sign=repo.getOfflineSign().sign
                if(sign.isNotBlank()){
                    val seen=mutableSetOf<List<String>>()
                    for(page in 1..completionPages){
                        session.requireValid()
                        if(!index.enabled())break
                        val result=repo.getOfflineTaskList(account,sign,page,github.zerorooot.nap511.data.model.OfflineTaskType.CompletedList)
                        session.requireValid()
                        if(!result.state)break
                        publish(MagnetIndexProgress("恢复已完成任务记录",done=page,total=completionPages))
                        val fingerprint=result.tasks.map{it.infoHash}.sorted()
                        if(!seen.add(fingerprint)||MagnetRoutePolicy.pageFinished(page,result.page,result.pageCount,result.tasks.size))break
                    }
                }
            }
            val report=service.rebuildMagnetIndex(account,historyBudget,index.scanParallelism()){publish(it)}
            if(report.complete)index.markRebuilt(account)
            val final=MagnetIndexProgress(if(report.complete)action+"完成" else action+"结束（部分待核实）",
                checked=report.checked,unresolved=report.unresolved,errors=report.errors,
                verified=index.verifiedCount(account),reason=report.reason)
            UnifiedLog.event("magnet_index",if(report.complete)"rebuild_complete" else "rebuild_partial",code=final.verified)
            finish(final)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            UnifiedLog.event("magnet_index","rebuild_failed",error=e)
            finish(latest.copy(stage=action+"失败",reason=when{
                !index.enabled()->"联动已关闭"
                account.isNotBlank()&&UserSessionManager.uid!=account->"账号已切换"
                e is java.io.IOException->"网络请求失败，请检查网络后重试"
                else->"索引或云端读取失败："+LogSafety.errorType(e)
            }),true)
        }
    }
    companion object{
        const val PERIODIC="y115-magnet-index-periodic"
        const val IMMEDIATE="y115-magnet-index-rebuild"
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun schedule(context:Context,immediate:Boolean=false,manualRebuild:Boolean=false):Operation?{
            if(!MagnetIndex.get(context).enabled())return null
            val manager=WorkManager.getInstance(context)
            manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<MagnetIndexWorker>(6,TimeUnit.HOURS).setInitialDelay(6,TimeUnit.HOURS).setConstraints(constraints()).build())
            return if(immediate)manager.enqueueUniqueWork(IMMEDIATE,ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<MagnetIndexWorker>().setInputData(workDataOf("manual_rebuild" to manualRebuild)).setConstraints(constraints()).build()) else null
        }
        fun cancelRebuild(context:Context)=WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE)
        fun cancel(context:Context){
            val manager=WorkManager.getInstance(context)
            manager.cancelUniqueWork(PERIODIC);manager.cancelUniqueWork(IMMEDIATE)
        }
    }
}
