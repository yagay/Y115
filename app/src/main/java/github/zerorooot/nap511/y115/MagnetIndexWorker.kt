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
import java.util.concurrent.TimeUnit

@HiltWorker
class MagnetIndexWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result{
        val index=MagnetIndex.get(applicationContext)
        if(!index.enabled())return Result.success()
        if(!AccountRuntime.awaitReady())return Result.retry()
        val state=settings.settingUiStateFlow.first{it.isLoaded}
        if(state.uid.isBlank()||UserSessionManager.uid!=state.uid||state.cookie.isBlank())return Result.success()
        return try{
            val service=PreviewRepository(repo,PreviewStore(applicationContext)).apply{layout=state.cloudLayout()}
            index.markAttempted(state.uid)
            val complete=service.rebuildMagnetIndex(state.uid)
            if(complete)index.markRebuilt(state.uid)
            if(complete||runAttemptCount>=2)Result.success() else Result.retry()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){UnifiedLog.event("magnet_index","rebuild_failed",error=e);if(runAttemptCount<2)Result.retry() else Result.failure()}
    }
    companion object{
        private const val PERIODIC="y115-magnet-index-periodic"
        private const val IMMEDIATE="y115-magnet-index-rebuild"
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun schedule(context:Context,immediate:Boolean=false){
            if(!MagnetIndex.get(context).enabled())return
            val manager=WorkManager.getInstance(context)
            manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<MagnetIndexWorker>(6,TimeUnit.HOURS).setInitialDelay(6,TimeUnit.HOURS).setConstraints(constraints()).build())
            if(immediate)manager.enqueueUniqueWork(IMMEDIATE,ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<MagnetIndexWorker>().setConstraints(constraints()).build())
        }
        fun cancel(context:Context){
            val manager=WorkManager.getInstance(context)
            manager.cancelUniqueWork(PERIODIC);manager.cancelUniqueWork(IMMEDIATE)
        }
    }
}
