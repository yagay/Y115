package github.zerorooot.nap511.ui.activity

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.concurrent.futures.await
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import com.elvishew.xlog.XLog
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import github.zerorooot.nap511.R
import github.zerorooot.nap511.platform.PlatformConstants
import github.zerorooot.nap511.platform.ToastProvider
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.util.handleText
import github.zerorooot.nap511.worker.OfflineTaskWorker
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

@AndroidEntryPoint
class OfflineTaskActivity : ComponentActivity() {

    companion object {
        const val ACTION_START_IMMEDIATELY =
            "github.zerorooot.nap511.ACTION_START_OFFLINE_IMMEDIATELY"
    }

    @Inject
    lateinit var fileRepository: github.zerorooot.nap511.data.repository.FileRepository

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var toastProvider: ToastProvider

    @SuppressLint("EnqueueWork")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncoming(intent)
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }
    private var incomingJobs=0
    private fun handleIncoming(intent:Intent){
        if (intent.action == ACTION_START_IMMEDIATELY) {
            startOfflineTaskImmediately()
            return
        }

        val dataUri: Uri? = intent?.data
        if (dataUri == null && intent.action !in setOf(Intent.ACTION_PROCESS_TEXT,Intent.ACTION_SEND)) {
            XLog.w("OfflineTaskActivity 未接收到任何链接数据 intent: $intent")
            finishAndRemoveTask()
            return
        }

        if(dataUri?.scheme=="nap511"&&dataUri.host=="command"&&dataUri.getQueryParameter("resume")=="magnet"){
            if(github.zerorooot.nap511.y115.MagnetPopupSession.minimized||github.zerorooot.nap511.y115.MagnetParseQueue(this).count(github.zerorooot.nap511.data.network.client.UserSessionManager.uid)>0||github.zerorooot.nap511.y115.OfflineUrlQueue(this).items(github.zerorooot.nap511.data.network.client.UserSessionManager.uid).isNotEmpty()){
                startActivity(github.zerorooot.nap511.y115.MagnetFloatService.entryIntent(this))
            }
            finishAndRemoveTask()
            return
        }
        var textToHandle: String? = null
        var tag = "未知"

        val scheme = dataUri?.scheme ?: "未知"
        when (scheme) {
            "magnet", "ftp", "ed2k", "http", "https" -> {
                textToHandle = dataUri.toString()
                tag = scheme
            }

            "nap511" -> {
                val encoded = dataUri?.getQueryParameter("param") ?: ""
                textToHandle = Uri.decode(encoded)
                tag = scheme
            }
        }

        if (intent.action == Intent.ACTION_PROCESS_TEXT) {
            intent.getStringExtra(Intent.EXTRA_PROCESS_TEXT)?.let {
                textToHandle = it
                tag = "EXTRA_PROCESS_TEXT"
            }
        }

        if(intent.action==Intent.ACTION_SEND)textToHandle=intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val links=textToHandle.orEmpty().handleText().toList()
        if(links.isEmpty()){
            toastProvider.showToast("没有识别到有效离线链接")
            finishAndRemoveTask()
            return
        }
        val cid=intent.getStringExtra("cid")
        incomingJobs++
        lifecycleScope.launch{
            try{
                kotlinx.coroutines.withTimeoutOrNull(5000L){github.zerorooot.nap511.y115.AccountRuntime.awaitReady()}
                if(!github.zerorooot.nap511.y115.MagnetFloatService.showWorkbench(this@OfflineTaskActivity,links,cid)){
                    startActivity(github.zerorooot.nap511.y115.MagnetActivity.intent(this@OfflineTaskActivity,links,cid,external=true))
                }
            }finally{
                incomingJobs--
                if(incomingJobs==0)finishAndRemoveTask()
            }
        }
    }

    private fun startOfflineTaskImmediately() {
        lifecycleScope.launch {
            try {
                val count=github.zerorooot.nap511.y115.OfflineQueue.schedule(this@OfflineTaskActivity,settingsRepository,emptyList(),0)
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(PlatformConstants.NOTIFICATION_ID_OFFLINE_PENDING)
                toastProvider.showToast("已安排 $count 条离线链接")
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){toastProvider.showToast(e.message?:"离线任务安排失败")}
            finally{finishAndRemoveTask()}
        }
    }
    private fun handleText(text:String,tag:String) {
        lifecycleScope.launch {
            try {
                val links=text.handleText().filterNot{it.startsWith("magnet:",true)}
                if(links.isEmpty()){toastProvider.showToast("没有可提交的普通离线链接");return@launch}
                val time=settingsRepository.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_TIME,"5").toLongOrNull()?.coerceIn(0,1440)?:5
                val count=github.zerorooot.nap511.y115.OfflineQueue.schedule(this@OfflineTaskActivity,settingsRepository,links,time)
                val path=settingsRepository.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_PATH,"/根目录/云下载")
                toastProvider.showToast("已安排 $count 条链接，$time 分钟后开始离线下载")
                showPendingNotification(path,path.substringAfterLast("/"),count)
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){toastProvider.showToast(e.message?:"离线任务安排失败")}
            finally{finishAndRemoveTask()}
        }
    }

    @SuppressLint("MissingPermission")
    private fun showPendingNotification(allPath: String, path: String, count: Int) {
        val notificationManager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        val channelId = "offline_pending_channel"
        val channel = NotificationChannel(
            channelId,
            "离线任务待下载通知",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "离线任务等待下载的通知"
        }
        notificationManager.createNotificationChannel(channel)

        val intent = Intent(this, OfflineTaskActivity::class.java).apply {
            action = ACTION_START_IMMEDIATELY
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("点我下载到'$path'")
            .setContentText("将${count}个链接添加到'${allPath}'目录下")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(PlatformConstants.NOTIFICATION_ID_OFFLINE_PENDING, notification)
    }

}
