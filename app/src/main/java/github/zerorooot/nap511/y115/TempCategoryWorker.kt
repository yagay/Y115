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
        val cutoff=System.currentTimeMillis()-48L*60*60*1000
        val historyRepair=state.magnetClassifyTemp&&store.autoCategoryRepair(account)
        val root=store.cloudDirectory(account,"0",state.cloudLayout().root)
        val temp=root?.let{store.cloudDirectory(account,it,state.cloudLayout().temp)}
        val other=temp?.let{store.cloudDirectory(account,it,TempCategoryPolicy.OTHER)}
        val ltxEvidence=if(historyRepair)store.index.ltxHashes(account) else emptySet()
        val hasCategory=state.magnetClassifyTemp&&records.any{it.submitted&&!it.superseded&&!it.classificationVerified&&it.created>=cutoff}
        val hasRepair=historyRepair&&records.any{it.submitted&&!it.superseded&&
            (!it.classificationVerified||(it.parent==other&&HistoryCategoryPolicy.positive(it,null,it.hash in ltxEvidence)))}
        if(!hasCleanup&&!hasCategory&&!hasRepair)return Result.success()
        suspend fun safe():Boolean{
            val current=settings.settingUiStateFlow.value
            return current.uid==account&&UserSessionManager.uid==account&&current.cloudLayout()==state.cloudLayout()&&
                !DirectoryRequestGuard.blocked()&&!PreviewUse.busy()&&!TransferGuard.active(applicationContext,account)
        }
        if(!safe())return if(runAttemptCount<3)Result.retry()else Result.success()
        return try{withContext(DirectoryBudget(24)){
            val service=PreviewRepository(repo,store).apply{layout=state.cloudLayout()}
            if(hasCleanup)service.cleanupReplacedForAccount(account,allowDelete={safe()})
            if((hasCategory||hasRepair)&&safe()){
                suspend fun classifySafe()=safe()&&(!hasRepair||store.autoCategoryRepair(account))
                val plan=service.previewCategoryRepair(account,allowMove={classifySafe()},knownOnly=true,historyPages=2,maxRecords=5,includeVerified=hasRepair,minCreated=if(hasRepair)0L else cutoff)
                service.applyCategoryRepair(account,plan,allowMove={classifySafe()})
            }
            Result.success()
        }}catch(e:CancellationException){throw e}
        catch(e:Exception){UnifiedLog.event("magnet","temp_category_worker_failed",error=e);if(DirectoryRequestGuard.stop(e))Result.success() else if(runAttemptCount<3)Result.retry()else Result.success()}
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
