package github.zerorooot.nap511.y115
import android.content.Context
import androidx.concurrent.futures.await
import androidx.work.*
import com.google.gson.Gson
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.worker.OfflineTaskWorker
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

object OfflineQueue {
    private val lock=Mutex()
    suspend fun <T> serialized(block:suspend ()->T):T=lock.withLock{block()}
    suspend fun schedule(context:Context,settings:SettingsRepository,additional:List<String>,delayMinutes:Long):Int=serialized {
        check(AccountRuntime.awaitReady()){"账号初始化或切换中"}
        val account=UserSessionManager.uid
        val session=SessionGuard.capture(account)
        val manager=WorkManager.getInstance(context)
        val jobs=manager.getWorkInfosByTag(ConfigKeyUtil.OFFLINE_TASK_WORKER).await()
        check(jobs.none{it.state==WorkInfo.State.RUNNING}){"已有离线提交正在运行，请完成后再操作"}
        val current=settings.getDataSuspend(ConfigKeyUtil.CURRENT_OFFLINE_TASK,"").lines()
        val links=OfflineQueuePolicy.normalize(current+additional)
        check(links.isNotEmpty()){"没有待提交的离线链接"}
        val cid=settings.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_CID,"").ifBlank{"0"}
        val path=settings.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_PATH,"/根目录/云下载").substringAfterLast("/")
        val json=Gson().toJson(links)
        check(json.toByteArray(Charsets.UTF_8).size<=7000){"待提交链接过多，请分批处理"}
        session.requireValid()
        settings.saveData(ConfigKeyUtil.CURRENT_OFFLINE_TASK,links.joinToString("\n"))
        for(work in jobs.filter{it.state==WorkInfo.State.ENQUEUED||it.state==WorkInfo.State.BLOCKED})
            manager.cancelWorkById(work.id).result.await()
        session.requireValid()
        val request=OneTimeWorkRequestBuilder<OfflineTaskWorker>()
            .setInputData(workDataOf("list" to json,"account" to account,"cid" to cid,"path" to path,"directoryPolicyV2" to true))
            .addTag(ConfigKeyUtil.OFFLINE_TASK_WORKER).addTag("account:$account")
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(delayMinutes.coerceIn(0,1440),TimeUnit.MINUTES).build()
        manager.enqueue(request).result.await()
        links.size
    }
}
