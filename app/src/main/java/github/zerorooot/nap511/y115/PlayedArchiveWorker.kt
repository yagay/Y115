package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A persisted, account-scoped file operation, independent of the originating Activity. */
@HiltWorker
class PlayedArchiveWorker @AssistedInject constructor(
    @Assisted context:Context, @Assisted params:WorkerParameters,
    private val repo:FileRepository, private val settings:SettingsRepository
):CoroutineWorker(context,params) {
    private fun defer():Result = if(runAttemptCount<3) Result.retry() else Result.success()
    override suspend fun doWork():Result {
        val account=inputData.getString("account").orEmpty()
        if(account.isBlank())return Result.success()
        if(!AccountRuntime.awaitReady())return defer()
        val state=settings.settingUiStateFlow.first{it.isLoaded}
        if(state.uid!=account||UserSessionManager.uid!=account||!state.magnetAutoArchivePlayed)return Result.success()
        val store=PreviewStore(applicationContext)
        if(store.pendingPlayed(account).isEmpty())return Result.success()
        if(PreviewUse.videoBusy()||TransferGuard.active(applicationContext,account))return defer()
        val service=PreviewRepository(repo,store).apply{layout=state.cloudLayout()}
        UnifiedLog.event("magnet","played_worker_start",code=runAttemptCount)
        return try{
            val moved=service.archivePlayed(account,allowMove={
                val current=settings.settingUiStateFlow.value
                current.isLoaded&&current.uid==account&&current.magnetAutoArchivePlayed&&
                    current.cloudLayout()==state.cloudLayout()&&!PreviewUse.videoBusy()&&
                    !TransferGuard.active(applicationContext,account)
            })
            val remaining=store.pendingPlayed(account).size
            UnifiedLog.event("magnet","played_worker_moved",code=moved)
            UnifiedLog.event("magnet","played_worker_pending",code=remaining)
            if(remaining>0&&settings.settingUiStateFlow.value.magnetAutoArchivePlayed)defer() else Result.success()
        }catch(e:CancellationException){
            UnifiedLog.event("magnet","played_worker_cancelled")
            throw e
        }catch(e:Exception){
            UnifiedLog.event("magnet","played_worker_failed",error=e)
            defer()
        }
    }

    companion object {
        const val TAG="y115-played-archive"
        fun name(account:String):String = TAG+"-"+MessageDigest.getInstance("SHA-256")
            .digest(account.toByteArray()).take(16).joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt() and 255)}

        fun schedule(context:Context,account:String) {
            if(account.isBlank()||UserSessionManager.uid!=account)return
            runCatching {
                if(PreviewStore(context).pendingPlayed(account).isEmpty())return
                val request=OneTimeWorkRequestBuilder<PlayedArchiveWorker>()
                    .setInputData(workDataOf("account" to account))
                    .addTag(TAG)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,15,TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(name(account),ExistingWorkPolicy.KEEP,request)
                UnifiedLog.event("magnet","played_worker_scheduled")
            }.onFailure{UnifiedLog.event("magnet","played_worker_schedule_failed",error=it)}
        }
    }
}
