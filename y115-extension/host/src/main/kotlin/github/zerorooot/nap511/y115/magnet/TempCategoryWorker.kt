package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Opt-in old-download maintenance. Retains pending records and never relaxes deletion proof. */
@HiltWorker
class TempCategoryWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        if(!AccountRuntime.awaitReady())return Result.success()
        val state=settings.settingUiStateFlow.first{it.isLoaded}
        val account=state.uid
        val manual=inputData.getBoolean("manual",false)
        if(account.isBlank()||state.cookie.isBlank()||UserSessionManager.uid!=account||
            inputData.getString("account")?.let{it!=account}==true||!manual&&!enabled(applicationContext,account))return Result.success()
        val store=PreviewStore(applicationContext)
        val prefs=applicationContext.getSharedPreferences(PREFS,0)
        suspend fun safe():Boolean{
            val current=settings.settingUiStateFlow.value
            return current.uid==account&&UserSessionManager.uid==account&&current.cloudLayout()==state.cloudLayout()&&
                (manual||enabled(applicationContext,account))&&!DirectoryRequestGuard.blocked()&&!PreviewUse.busy()&&
                !MagnetParsePriority.active(account)&&!TransferGuard.active(applicationContext,account)
        }
        if(!safe())return Result.success()
        val candidates=store.activeRecords(account).filter{it.oldCleanupKeys.orEmpty().isNotEmpty()&&it.submitted&&it.freshDownload}
            .sortedBy{prefs.getLong("next_"+account+"_"+it.key,0L)}
        var checked=0
        var deleted=0
        return try{withContext(MaintenanceBudget(account,!manual,if(manual)24 else 8)+DirectoryBudget(if(manual)24 else 8)){
            val service=PreviewRepository(repo,store,MagnetReadBatch.shared(repo,account)).apply{layout=state.cloudLayout()}
            for(item in candidates.filter{manual||MaintenanceReadPolicy.due(System.currentTimeMillis(),prefs.getLong("next_"+account+"_"+it.key,0L))}.take(if(manual)2 else 1)){
                if(!safe())break
                val key=account+"_"+item.key
                // Persist before I/O, so interruption or process death cannot trigger a retry storm.
                check(prefs.edit().putLong("next_"+key,System.currentTimeMillis()+MaintenanceReadPolicy.FAILURE_DELAY_MS)
                    .putString("status_"+key,"待核实").commit()){"无法保存清理检查状态"}
                checked++
                setProgress(workDataOf("checked" to checked,"pending" to candidates.size,"deleted" to deleted))
                val moved=service.cleanupReplaced(item,allowDelete={safe()})
                deleted+=moved
                val remaining=store.latest(item)?.oldCleanupKeys.orEmpty().size
                prefs.edit().putString("status_"+key,if(remaining==0)"已完成" else "待核实（保留文件）").apply()
                if(remaining==0)prefs.edit().remove("next_"+key).apply()
            }
            Result.success(workDataOf("checked" to checked,"deleted" to deleted,"pending" to store.activeRecords(account).count{it.oldCleanupKeys.orEmpty().isNotEmpty()}))
        }}catch(e:CancellationException){throw e}
        catch(e:Exception){
            UnifiedLog.event("magnet","cleanup_maintenance_stopped",error=e)
            Result.success(workDataOf("checked" to checked,"deleted" to deleted,"paused" to true,
                "pending" to store.activeRecords(account).count{it.oldCleanupKeys.orEmpty().isNotEmpty()}))
        }
    }
    companion object{
        private const val PREFS="y115_cleanup_maintenance"
        const val PERIODIC="y115-temp-category-periodic"
        const val IMMEDIATE="y115-temp-category-now"
        const val MANUAL="y115-temp-category-manual"
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun enabled(context:Context,account:String)=account.isNotBlank()&&MaintenanceReads.automaticAllowed(account)&&context.getSharedPreferences(PREFS,0).getBoolean("auto_"+account,false)
        fun setEnabled(context:Context,account:String,value:Boolean){
            if(account.isBlank())return
            context.getSharedPreferences(PREFS,0).edit().putBoolean("auto_"+account,value).apply()
            schedule(context)
        }
        fun schedule(context:Context,immediate:Boolean=false){
            val manager=WorkManager.getInstance(context)
            val account=UserSessionManager.uid
            LtxArchiveWorker.schedule(context,account,immediate)
            // Cancel legacy startup-triggered work even after an upgrade.
            manager.cancelUniqueWork(IMMEDIATE)
            if(!enabled(context,account)){manager.cancelUniqueWork(PERIODIC);return}
            manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<TempCategoryWorker>(6,TimeUnit.HOURS)
                    .setInitialDelay(6,TimeUnit.HOURS).setConstraints(constraints()).setInputData(workDataOf("account" to account)).build())
        }
        fun manual(context:Context,account:String):Operation=WorkManager.getInstance(context).enqueueUniqueWork(MANUAL,ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<TempCategoryWorker>().setConstraints(constraints())
                .setInputData(workDataOf("manual" to true,"account" to account)).build())
    }
}
