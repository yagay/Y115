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

/** Only explicitly queued new downloads; no old history or full-drive maintenance. */
@HiltWorker
class LtxArchiveWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        if(!AccountRuntime.awaitReady())return Result.retry()
        val state=settings.settingUiStateFlow.first{it.isLoaded}
        val account=state.uid
        if(account.isBlank()||state.cookie.isBlank()||UserSessionManager.uid!=account||!state.cloudLayout().classifyTemp||
            inputData.getString("account")?.let{it!=account}==true)return Result.success()
        val store=PreviewStore(applicationContext)
        val pending=store.activeRecords(account).filter{it.completedProof&&store.ltxArchivePending(it)&&store.ltxArchiveDue(it)&&!CategoryJobs.ownsArchive(applicationContext,account,it.cid)}
            .sortedBy{store.ltxArchiveAttempt(it)}
        if(pending.isEmpty())return Result.success()
        suspend fun safe():Boolean{
            val current=settings.settingUiStateFlow.value
            return current.uid==account&&UserSessionManager.uid==account&&current.cloudLayout()==state.cloudLayout()&&
                !DirectoryRequestGuard.blocked()&&!PreviewUse.busy()&&!MagnetParsePriority.active(account)&&!TransferGuard.active(applicationContext,account)
        }
        if(!safe())return if(runAttemptCount<3)Result.retry() else Result.success()
        return try{
            val deadline=android.os.SystemClock.elapsedRealtime()+6*60*1000L
            val service=PreviewRepository(repo,store,MagnetReadBatch.shared(repo,account)).apply{layout=state.cloudLayout()}
            var remaining=false
            for(record in pending){
                if(!safe()||android.os.SystemClock.elapsedRealtime()>=deadline){remaining=true;break}
                if(CategoryJobs.ownsArchive(applicationContext,account,record.cid))continue
                store.markLtxArchiveAttempt(record)
                val before=store.ltxJournal(record)
                val destinationBefore=LtxDestinationNames.progress()
                try{
                    val finished=withContext(MaintenanceBudget(account,false,24)+DirectoryBudget(24)){
                        service.archiveCompletedLtx(record,allowMove={safe()&&!CategoryJobs.ownsArchive(applicationContext,account,record.cid)})
                    }
                    if(!finished){
                        val advanced=before!=store.ltxJournal(record)||destinationBefore!=LtxDestinationNames.progress()
                        store.ltxArchiveProgress(record,advanced)
                        if(advanced)remaining=true
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    val advanced=before!=store.ltxJournal(record)||destinationBefore!=LtxDestinationNames.progress()
                    store.ltxArchiveProgress(record,advanced)
                    if(DirectoryRequestGuard.blocked()||AccountLoginGate.isRejection(e))throw e
                    if(DirectoryRequestGuard.stop(e))remaining=true
                    UnifiedLog.event("magnet","ltx_task_deferred",error=e)
                    if(advanced)remaining=true
                }
            }
            if(remaining)Result.retry()else Result.success()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){UnifiedLog.event("magnet","ltx_archive_worker_failed",error=e);if(DirectoryRequestGuard.blocked())Result.success()else if(runAttemptCount<3)Result.retry()else Result.success()}
    }
    companion object{
        private const val PERIODIC="y115-ltx-archive-periodic"
        private const val IMMEDIATE="y115-ltx-archive-now"
        fun schedule(context:Context,account:String,immediate:Boolean=false){
            if(account.isBlank())return
            val manager=WorkManager.getInstance(context)
            val data=workDataOf("account" to account)
            val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<LtxArchiveWorker>(15,TimeUnit.MINUTES).setInputData(data).setConstraints(constraints).build())
            if(immediate)manager.enqueueUniqueWork(IMMEDIATE,ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LtxArchiveWorker>().setInputData(data).setConstraints(constraints).build())
        }
    }
}
