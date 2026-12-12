package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

@HiltWorker
class CloudHistoryWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val account=inputData.getString("account").orEmpty()
        val prefs=applicationContext.getSharedPreferences("y115_cloud_history_settings",0)
        suspend fun allowed()=MaintenanceReads.automaticAllowed(account)&&prefs.getBoolean("auto_"+account,false)&&
            UserSessionManager.uid==account&&!DirectoryRequestGuard.blocked()&&!MagnetParsePriority.active(account)&&!TransferGuard.active(applicationContext,account)
        if(!AccountRuntime.awaitReady()||!allowed())return@withContext Result.success()
        try{
            withContext(MaintenanceBudget(account,true,6)){
                PreviewRepository(repo,PreviewStore(applicationContext)).syncCloudHistory(account,false,allowSync={allowed()})
            }
            Result.success()
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            UnifiedLog.event("magnet_index","cloud_history_sync_failed",error=e)
            Result.success()
        }
    }
    companion object{
        fun schedule(context:Context,account:String,enabled:Boolean){
            if(account.isBlank())return
            val manager=WorkManager.getInstance(context)
            val name="y115-cloud-history-"+account
            if(!enabled||!MaintenanceReads.automaticAllowed(account)){manager.cancelUniqueWork(name);return}
            val request=PeriodicWorkRequestBuilder<CloudHistoryWorker>(6,TimeUnit.HOURS)
                .setInitialDelay(6,TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("account" to account)).build()
            manager.enqueueUniquePeriodicWork(name,ExistingPeriodicWorkPolicy.KEEP,request)
        }
    }
}
