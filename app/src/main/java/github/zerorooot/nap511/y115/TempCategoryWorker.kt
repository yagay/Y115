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

/** Account-scoped reconciliation of completed managed downloads, independent of the popup. */
@HiltWorker
class TempCategoryWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        if(!AccountRuntime.awaitReady())return Result.retry()
        val state=settings.settingUiStateFlow.first{it.isLoaded}
        val account=state.uid
        if(account.isBlank()||state.cookie.isBlank()||UserSessionManager.uid!=account)return Result.success()
        val store=PreviewStore(applicationContext)
        val records=store.records(account)
        val hasCleanup=records.any{!it.superseded&&it.oldCleanupKeys.orEmpty().isNotEmpty()}
        val pending=if(state.cloudLayout().classifyTemp)records.filter{!it.superseded&&it.completedProof&&store.ltxArchivePending(it)&&store.ltxArchiveDue(it)}.sortedBy{store.ltxArchiveAttempt(it)} else emptyList()
        if(!hasCleanup&&pending.isEmpty())return Result.success()
        suspend fun safe():Boolean{
            val current=settings.settingUiStateFlow.value
            return current.uid==account&&UserSessionManager.uid==account&&current.cloudLayout()==state.cloudLayout()&&
                !DirectoryRequestGuard.blocked()&&!PreviewUse.busy()&&!MagnetParsePriority.active(account)&&!TransferGuard.active(applicationContext,account)
        }
        if(!safe())return if(runAttemptCount<3)Result.retry()else Result.success()
        return try{withContext(DirectoryBudget(24)){
            val service=PreviewRepository(repo,store).apply{layout=state.cloudLayout()}
            var remaining=false
            for(record in pending.take(3)){
                if(!safe()){remaining=true;break}
                store.markLtxArchiveAttempt(record)
                val before=store.ltxJournal(record)
                try{
                    if(!service.archiveCompletedLtx(record,allowMove={safe()})){
                        val after=store.ltxJournal(record)
                        val advanced=before!=after
                        store.ltxArchiveProgress(record,advanced)
                        if(advanced)remaining=true
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    val advanced=before!=store.ltxJournal(record)
                    store.ltxArchiveProgress(record,advanced)
                    if(DirectoryRequestGuard.stop(e)||AccountLoginGate.isRejection(e))throw e
                    UnifiedLog.event("magnet","ltx_task_deferred",error=e)
                    if(advanced)remaining=true
                }
            }
            if(hasCleanup)service.cleanupReplacedForAccount(account,allowDelete={safe()})
            if((remaining||pending.size>3)&&runAttemptCount<3)return@withContext Result.retry()
            Result.success()
        }}catch(e:CancellationException){throw e}
        catch(e:Exception){UnifiedLog.event("magnet","temp_category_worker_failed",error=e);if(DirectoryRequestGuard.blocked())Result.success() else if(runAttemptCount<3)Result.retry()else Result.success()}
    }
    companion object{
        private const val PERIODIC="y115-temp-category-periodic"
        private const val IMMEDIATE="y115-temp-category-now"
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun schedule(context:Context,immediate:Boolean=false){
            runCatching{
                val manager=WorkManager.getInstance(context.applicationContext)
                manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<TempCategoryWorker>(15,TimeUnit.MINUTES).setConstraints(constraints()).build())
                if(immediate)manager.enqueueUniqueWork(IMMEDIATE,ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<TempCategoryWorker>().setConstraints(constraints()).build())
            }.onFailure{UnifiedLog.event("magnet","temp_category_schedule_failed",error=it)}
        }
    }
}
