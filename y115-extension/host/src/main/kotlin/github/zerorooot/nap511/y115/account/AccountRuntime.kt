package github.zerorooot.nap511.y115

import android.content.Context
import androidx.concurrent.futures.await
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.WorkQuery
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object AccountRuntime {
    val ready=MutableStateFlow(false)
    val startupError=MutableStateFlow(false)
    val switching=AtomicBoolean(false)
    @Volatile var namespace="guest"
        private set
    fun setNamespace(uid:String) {
        namespace=if(uid.isBlank()) "guest-"+java.util.UUID.randomUUID().toString() else MessageDigest.getInstance("SHA-256")
            .digest(uid.toByteArray()).take(16).joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
    }
    suspend fun awaitReady():Boolean {
        ready.first{it}
        return !startupError.value && !switching.get()
    }
    suspend fun ensureIdle(context:Context) {
        check(!PreviewUse.busy()){"请关闭视频播放器及磁力窗口后再切换账号"}
        val states=listOf(WorkInfo.State.ENQUEUED,WorkInfo.State.RUNNING,WorkInfo.State.BLOCKED)
        val jobs=WorkManager.getInstance(context).getWorkInfos(WorkQuery.Builder.fromStates(states).build()).await()
        check(jobs.none { work ->
            work.tags.none{it.endsWith(".PreviewCleanupWorker") || it.endsWith(".MagnetIndexWorker") ||
                it.endsWith(".MagnetParseWorker") || it.endsWith(".CloudHistoryWorker") ||
                it.endsWith(".OfflineUrlWorker") || it.endsWith(".TempCategoryWorker") || it==PlayedArchiveWorker.TAG} || work.state==WorkInfo.State.RUNNING
        }){"仍有后台上传、下载、离线或解压任务；请完成或取消后再切换"}
        check(UserSessionManager.uid.isNotBlank() || jobs.none{it.state==WorkInfo.State.RUNNING}){"后台任务尚未停止"}
    }
}
