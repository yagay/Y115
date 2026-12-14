package github.zerorooot.nap511.y115

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.EntryPointAccessors
import github.zerorooot.nap511.MainActivity
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.*

/** Only batch folder classification. Runs while the user has requested active work. */
class CategoryForegroundService:Service(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val jobs by lazy{CategoryJobs(applicationContext)}
    private var runner:Job?=null
    private var observer:Job?=null
    private var account=""
    private var generation=0
    override fun onBind(intent:Intent?):IBinder?=null

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        val uid=intent?.getStringExtra("account").orEmpty()
        if(uid.isBlank()||uid!=UserSessionManager.uid){
            if(runner?.isActive!=true)stopSelf(startId)
            return START_NOT_STICKY
        }
        if(intent?.action==ACTION_PAUSE){
            if(uid==account){
                jobs.list(uid).filter{it.active}.forEach{job->
                    jobs.update(uid,job.id){if(it.active)it.copy(state="paused",notice="已从通知栏暂停")else it}
                }
            }
            return START_NOT_STICKY
        }
        try{
            val notification=notification(uid)
            if(Build.VERSION.SDK_INT>=29)startForeground(NOTIFICATION,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIFICATION,notification)
        }catch(e:Exception){
            markPaused(applicationContext,uid,"无法启动分类前台服务，请返回应用继续")
            UnifiedLog.event("magnet","category_service_start_failed",error=e)
            stopSelf()
            return START_NOT_STICKY
        }
        if(account==uid&&runner?.isActive==true)return START_NOT_STICKY
        val token=++generation
        runner?.cancel();observer?.cancel()
        account=uid
        observer=scope.launch{
            while(isActive){
                runCatching{getSystemService(NotificationManager::class.java).notify(NOTIFICATION,notification(uid))}
                delay(1500)
            }
        }
        runner=scope.launch{
            try{
                val access=EntryPointAccessors.fromApplication(applicationContext,CategorySettingsAccess::class.java)
                do{
                    withContext(Dispatchers.IO){
                        CategoryForegroundRunner.run(applicationContext,uid,access.categoryFileRepository(),access.categorySettingsRepository())
                    }
                    // A new request can arrive while the previous invocation exits.
                }while(jobs.list(uid).any{it.active}&&UserSessionManager.uid==uid)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                markPaused(applicationContext,uid,"分类服务暂停："+(e.message?.take(100)?:LogSafety.errorType(e)))
                UnifiedLog.event("magnet","category_service_failed",error=e)
            }finally{
                if(generation==token){
                    observer?.cancel()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun notification(uid:String):Notification{
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Y115 批量分类",NotificationManager.IMPORTANCE_LOW))
        val job=jobs.list(uid).lastOrNull{it.active}
        val text=if(job==null)"正在结束分类服务" else if(job.discovering)"读取目录 "+job.discovery?.offset+"/"+(job.discovery?.total?:"?")+" · "+job.notice else "已检查 "+job.results.size+"/"+job.folders.size+" · "+(job.notice.takeIf{it.isNotBlank()}?:"分类中")
        val open=PendingIntent.getActivity(this,NOTIFICATION,Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val pause=PendingIntent.getService(this,NOTIFICATION+1,Intent(this,CategoryForegroundService::class.java)
            .setAction(ACTION_PAUSE).putExtra("account",uid),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Y115 批量分类").setContentText(text).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(if(job?.discovering==true)job.discovery?.total?:0 else job?.folders?.size?:0,if(job?.discovering==true)job.discovery?.offset?:0 else job?.results?.size?:0,job==null||job.discovering&&job.discovery?.total==null)
            .addAction(0,"暂停",pause).build()
    }
    // Android 15+ limits dataSync foreground services. Preserve the checkpoint and stop promptly.
    override fun onTimeout(startId:Int,fgsType:Int){
        if(account.isNotBlank())markPaused(applicationContext,account,"系统前台服务时间额度已用完，打开应用后继续")
        generation++
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy(){
        generation++
        scope.cancel()
        super.onDestroy()
    }
    companion object{
        private const val CHANNEL="y115_category_foreground"
        private const val NOTIFICATION=71058
        private const val ACTION_PAUSE="y115.category.PAUSE"
        private fun markPaused(context:Context,account:String,message:String){
            val store=CategoryJobs(context)
            store.list(account).filter{it.active}.forEach{job->
                store.update(account,job.id){if(it.active)it.copy(state="paused",notice=message)else it}
            }
        }
        fun start(context:Context,account:String){
            if(account.isBlank()||CategoryJobs(context).list(account).none{it.active})return
            try{
                ContextCompat.startForegroundService(context,Intent(context,CategoryForegroundService::class.java).putExtra("account",account))
            }catch(e:Exception){
                markPaused(context,account,"系统限制启动分类服务，请在应用内点击继续")
                UnifiedLog.event("magnet","category_service_launch_failed",error=e)
            }
        }
    }
}
