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
        if(!AccountRuntime.awaitReady()) return Result.retry()
        if (PreviewUse.busy()) return Result.success()
        val state = settings.settingUiStateFlow.first { it.isLoaded }
        if (state.uid.isBlank() || state.cookie.isBlank()) return Result.success()
        if (UserSessionManager.uid != state.uid) delay(1500)
        if (UserSessionManager.uid != state.uid) return Result.retry()
        if (TransferGuard.active(applicationContext,state.uid)) return Result.success()
        val store = PreviewStore(applicationContext)
        val days = CloudDirectoryPolicy.retention(state.magnetRetentionDays,store.retention(state.uid))
        val cutoff = System.currentTimeMillis() - days * 86400000L
        val service = PreviewRepository(repo, store).apply{layout=state.cloudLayout()}
        for (item in store.records(state.uid).filter{state.magnetAutoEmptyCleanup||(days>0&&it.touched<cutoff)}.take(100)) {
            val current=settings.settingUiStateFlow.value
            if (PreviewUse.busy() || UserSessionManager.uid != state.uid || current.magnetRetentionDays!=state.magnetRetentionDays || current.magnetAutoEmptyCleanup!=state.magnetAutoEmptyCleanup || CloudDirectoryPolicy.retention(current.magnetRetentionDays,store.retention(state.uid))!=days || TransferGuard.active(applicationContext,state.uid)) break
            try {
                if(state.magnetAutoEmptyCleanup&&service.cleanupEmpty(item))continue
                if(days>0&&item.touched<cutoff)service.cleanup(item,automatic=true,retentionDays=days)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { return Result.retry() }
        }
        return Result.success()
    }
    companion object {
        fun schedule(context: Context) {
            val work = PeriodicWorkRequestBuilder<PreviewCleanupWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("y115-preview-cleanup", ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
