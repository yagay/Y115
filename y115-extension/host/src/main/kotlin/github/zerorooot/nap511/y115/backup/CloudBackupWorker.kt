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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

@HiltWorker
class CloudBackupWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,private val repo:FileRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val account=inputData.getString("account").orEmpty()
        val prefs=applicationContext.getSharedPreferences("ysuite_cloud_backup",0)
        if(account.isBlank()||!prefs.getBoolean("$account:auto",false))return@withContext Result.success()
        if(withTimeoutOrNull(15000L){AccountRuntime.awaitReady()}!=true||UserSessionManager.uid!=account)return@withContext Result.retry()
        if(DirectoryRequestGuard.blocked()||MagnetParsePriority.active(account)||TransferGuard.active(applicationContext,account))
            return@withContext Result.retry()
        var failed=false
        for(name in CloudBackupService.APPS){
            if(!prefs.getBoolean("$account:auto",false)||UserSessionManager.uid!=account)break
            if(!prefs.getBoolean("$account:enabled:$name",name=="Y115"))continue
            try{
                val result=CloudBackupService(applicationContext,repo,account).backup(name){stage->setProgress(workDataOf("message" to stage))}
                prefs.edit().putString("$account:status:$name",result).apply()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                failed=true
                prefs.edit().putString("$account:status:$name","备份失败 · "+LogSafety.errorType(e)).apply()
                UnifiedLog.event("cloud_backup","automatic_failed",error=e)
            }
        }
        if(failed&&runAttemptCount<3)Result.retry() else Result.success()
    }
    companion object{
        fun schedule(context:Context,account:String){
            if(account.isBlank())return
            val prefs=context.getSharedPreferences("ysuite_cloud_backup",0)
            val manager=WorkManager.getInstance(context)
            val name="ysuite-backup-"+CloudBackupCrypto.digest(account.toByteArray()).take(24)
            if(!prefs.getBoolean("$account:auto",false)){manager.cancelUniqueWork(name);return}
            val interval=prefs.getInt("$account:interval",30).coerceIn(15,1440)
            val network=if(prefs.getBoolean("$account:wifi",false))NetworkType.UNMETERED else NetworkType.CONNECTED
            val request=PeriodicWorkRequestBuilder<CloudBackupWorker>(interval.toLong(),TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .setInputData(workDataOf("account" to account)).build()
            manager.enqueueUniquePeriodicWork(name,ExistingPeriodicWorkPolicy.UPDATE,request)
        }
    }
}
