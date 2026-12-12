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
        val historyOnly=inputData.getBoolean("history_only",false)
        val scopeOnly=inputData.getBoolean("scope_only",false)
        val latestHistory=inputData.getBoolean("latest_history",false)
        val automatic=!manualRebuild&&!historyOnly&&!scopeOnly&&!latestHistory
        val action=if(manualRebuild||scopeOnly)"目录同步" else "历史同步"
        var account=""
        var latest=MagnetIndexProgress("正在初始化账号",scoped=scopeOnly)
        val scopePrefs=applicationContext.getSharedPreferences("y115_cloud_history_settings",0)
        fun rememberScope(progress:MagnetIndexProgress){
            if(progress.scoped&&account.isNotBlank()&&UserSessionManager.uid==account){
                scopePrefs.edit().putString("scope_result_"+account,com.google.gson.Gson().toJson(progress))
                    .putLong("scope_result_time_"+account,System.currentTimeMillis()).apply()
            }
        }
        suspend fun publish(progress:MagnetIndexProgress){
            if(automatic&&account.isNotBlank()&&MagnetParsePriority.active(account))throw MagnetPriorityDeferred()
            latest=progress.copy(verified=if(account.isBlank())0 else index.verifiedCount(account))
            rememberScope(latest)
            setProgress(latest.data())
        }
        fun finish(progress:MagnetIndexProgress,failed:Boolean=false):Result{
            rememberScope(progress)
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
            if(automatic){
                if(!MaintenanceReads.automaticAllowed(account)||!scopePrefs.getBoolean("scope_auto_"+account,false)||scopePrefs.getBoolean("scope_paused_"+account,false)||
                    scopePrefs.getString("scope_"+account,"").isNullOrBlank()||MagnetParsePriority.active(account)||
                    DirectoryRequestGuard.blocked()||PreviewUse.busy()||TransferGuard.active(applicationContext,account)||
                    System.currentTimeMillis()<scopePrefs.getLong("scope_retry_after_"+account,0L))return@withContext Result.success()
                // A failed automatic run cannot restart on every launch or short WorkManager retry.
                scopePrefs.edit().putLong("scope_retry_after_"+account,System.currentTimeMillis()+MaintenanceReadPolicy.FAILURE_DELAY_MS).apply()
            }
            val service=PreviewRepository(repo,PreviewStore(applicationContext),if(automatic)MagnetReadBatch.shared(repo,account) else null).apply{layout=state.cloudLayout()}
            index.markAttempted(account)
            val rootConfig=applicationContext.getSharedPreferences("y115_cloud_history_settings",0)
                .getString("scope_"+account,"").orEmpty()
            val scoped=rootConfig.isNotBlank()
            if(automatic){
                publish(MagnetIndexProgress("正在准备指定目录同步",scoped=true))
                val outcome=withContext(MaintenanceBudget(account,true,8)){
                    ScopedMagnetSync(applicationContext,repo,index,account,rootConfig).run(false){publish(it)}
                }
                scopePrefs.edit().remove("scope_retry_after_"+account).apply()
                return@withContext finish(outcome.copy(verified=index.verifiedCount(account)))
            }
            if(scopeOnly){
                if(!scoped)return@withContext finish(MagnetIndexProgress("请先选择同步目录",scoped=true),true)
                publish(MagnetIndexProgress("正在准备指定目录同步",scoped=true))
                val outcome=withContext(MaintenanceBudget(account,false,24)){
                    ScopedMagnetSync(applicationContext,repo,index,account,rootConfig).run(true){publish(it)}
                }
                return@withContext finish(outcome.copy(verified=index.verifiedCount(account)))
            }
            val historyBudget=IndexScanPolicy.historyBudget(manualRebuild||historyOnly,state.magnetHistoryPages)
            index.migrateCompletedPreviews(account)
            val report=withContext(MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                service.syncMagnetHistory(account,if(historyOnly)historyBudget else 1,
                    incremental=false){publish(it)}
            }
            if(scoped&&!historyOnly&&!latestHistory&&!scopePrefs.getBoolean("scope_paused_"+account,false)&&(manualRebuild||inputData.getBoolean("scope_manual",false)||scopePrefs.getBoolean("scope_auto_"+account,false))){
                publish(MagnetIndexProgress("正在准备指定目录同步",scoped=true))
                val outcome=withContext(MaintenanceBudget(account,false,24)){
                    ScopedMagnetSync(applicationContext,repo,index,account,rootConfig).run(manualRebuild){publish(it)}
                }
                return@withContext finish(outcome.copy(verified=index.verifiedCount(account)))
            }
            if(report.complete)index.markRebuilt(account)
            val final=MagnetIndexProgress(if(report.complete)action+"完成" else action+"结束（部分待核实）",
                checked=report.checked,unresolved=report.unresolved,errors=report.errors,
                verified=index.verifiedCount(account),reason=if(!scoped&&manualRebuild)"请先配置同步根目录 CID" else report.reason)
            UnifiedLog.event("magnet_index",if(report.complete)"rebuild_complete" else "rebuild_partial",code=final.verified)
            finish(final)
        }catch(e:CancellationException){throw e}
        catch(e:MagnetPriorityDeferred){
            UnifiedLog.event("magnet_index","yielded_to_magnet_parse")
            Result.success()
        }
        catch(e:ScopedSyncPaused){
            finish(latest.copy(stage="目录同步已暂停",scoped=true,reason="已保存断点，点击继续同步"))
        }
        catch(e:Exception){
            UnifiedLog.event("magnet_index","rebuild_failed",error=e)
            finish(latest.copy(stage=if(latest.scoped)"目录同步中止" else action+"失败",reason=when{
                !index.enabled()->"联动已关闭"
                account.isNotBlank()&&UserSessionManager.uid!=account->"账号已切换"
                DirectoryRequestGuard.stop(e)->"目录接口暂停或本次预算用完；已保存进度，稍后继续"
                e is java.io.IOException->"网络请求失败，请检查网络后重试"
                else->"索引或云端读取失败："+LogSafety.errorType(e)
            }),true)
        }
    }
    companion object{
        const val PERIODIC="y115-magnet-index-periodic"
        const val IMMEDIATE="y115-magnet-index-rebuild"
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun schedule(context:Context,immediate:Boolean=false,manualRebuild:Boolean=false,historyOnly:Boolean=false,scopeOnly:Boolean=false,latestHistory:Boolean=false):Operation?{
            if(!MagnetIndex.get(context).enabled())return null
            val manager=WorkManager.getInstance(context)
            val account=UserSessionManager.uid
            val prefs=context.getSharedPreferences("y115_cloud_history_settings",0)
            val optedIn=MaintenanceReads.automaticAllowed(account)&&prefs.getBoolean("scope_auto_"+account,false)&&!prefs.getString("scope_"+account,"").isNullOrBlank()
            val minutes=prefs.getInt("scope_minutes_"+account,60).coerceIn(60,1440).toLong()
            if(optedIn)manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,PeriodicWorkRequestBuilder<MagnetIndexWorker>(minutes,TimeUnit.MINUTES).setInitialDelay(minutes,TimeUnit.MINUTES).setConstraints(constraints()).build())
            else manager.cancelUniqueWork(PERIODIC)
            val explicit=manualRebuild||historyOnly||scopeOnly||latestHistory
            return if(immediate&&explicit)manager.enqueueUniqueWork(IMMEDIATE,ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<MagnetIndexWorker>().setInputData(workDataOf("manual_rebuild" to manualRebuild,"history_only" to historyOnly,"scope_manual" to manualRebuild,"scope_only" to scopeOnly,"latest_history" to latestHistory)).setConstraints(constraints()).build()) else null
        }
        fun cancelRebuild(context:Context)=WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE)
        fun cancel(context:Context){
            val manager=WorkManager.getInstance(context)
            manager.cancelUniqueWork(PERIODIC);manager.cancelUniqueWork(IMMEDIATE)
        }
    }
}
