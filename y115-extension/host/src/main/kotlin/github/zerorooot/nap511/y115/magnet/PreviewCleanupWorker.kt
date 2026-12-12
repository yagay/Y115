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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

@HiltWorker
class PreviewCleanupWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val repo: FileRepository, private val settings: SettingsRepository
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if(!AccountRuntime.awaitReady()) return Result.success()
        if (PreviewUse.busy()) return Result.success()
        val state = settings.settingUiStateFlow.first { it.isLoaded }
        if (state.uid.isBlank() || state.cookie.isBlank()) return Result.success()
        if (UserSessionManager.uid != state.uid) delay(1500)
        if (UserSessionManager.uid != state.uid) return Result.success()
        if (TransferGuard.active(applicationContext,state.uid)) return Result.success()
        val store = PreviewStore(applicationContext)
        if(!state.magnetAutoEmptyCleanup||!MaintenanceReads.automaticAllowed(state.uid))return Result.success()
        val service = PreviewRepository(repo, store).apply{layout=state.cloudLayout()}
        val prefs=applicationContext.getSharedPreferences("y115_cleanup_maintenance",0)
        val now=System.currentTimeMillis()
        return kotlinx.coroutines.withContext(MaintenanceBudget(state.uid,true,8)+DirectoryBudget(8)){
        for (item in store.records(state.uid).filter{it.submitted&&it.completedProof}
            .filter{MaintenanceReadPolicy.due(now,prefs.getLong("empty_"+state.uid+"_"+it.key,0L))}
            .sortedBy{prefs.getLong("empty_"+state.uid+"_"+it.key,0L)}.take(2)) {
            val current=settings.settingUiStateFlow.value
            if (PreviewUse.busy() || UserSessionManager.uid != state.uid || !current.magnetAutoEmptyCleanup || !MaintenanceReads.automaticAllowed(state.uid) || TransferGuard.active(applicationContext,state.uid)) break
            try {
                prefs.edit().putLong("empty_"+state.uid+"_"+item.key,now+24*60*60*1000L).commit()
                service.cleanupEmpty(item)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                UnifiedLog.event("magnet","empty_cleanup_paused",error=e)
                return@withContext Result.success()
            }
        }
        Result.success()
        }
    }
    companion object {
        fun schedule(context: Context) {
            if(!MaintenanceReads.automaticAllowed(UserSessionManager.uid)){
                WorkManager.getInstance(context).cancelUniqueWork("y115-preview-cleanup")
                return
            }
            val work = PeriodicWorkRequestBuilder<PreviewCleanupWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("y115-preview-cleanup", ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
