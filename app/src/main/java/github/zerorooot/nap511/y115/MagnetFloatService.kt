package github.zerorooot.nap511.y115

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlin.math.abs

/** A small user-controlled overlay, independent from the parse worker and Activity lifecycle. */
class MagnetFloatService:Service(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val queue by lazy{MagnetParseQueue(applicationContext)}
    private val position by lazy{getSharedPreferences("y115_magnet_float",MODE_PRIVATE)}
    private val wm by lazy{getSystemService(WINDOW_SERVICE) as WindowManager}
    private var bubble:TextView?=null
    private var params:WindowManager.LayoutParams?=null
    private var account=""
    private var lastCounts:Pair<Int,Int>?=null
    private var observer:Job?=null
    private var visibility:Job?=null
    private var monitor:Job?=null
    private fun dp(value:Int)=(resources.displayMetrics.density*value+0.5f).toInt()

    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        account=UserSessionManager.uid
        if(account.isBlank()||!Settings.canDrawOverlays(this)){showFallback(this);stopSelf();return START_NOT_STICKY}
        try{
            val note=notification(this,queue.items(account),true)
            if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION,note)
        }catch(e:Exception){UnifiedLog.event("magnet_float","foreground_failed",error=e);showFallback(this);stopSelf();return START_NOT_STICKY}
        running=true
        observer?.cancel()
        observer=scope.launch{MagnetParseQueue.changes.collect{render()}}
        visibility?.cancel()
        visibility=scope.launch{listVisible.collect{render()}}
        monitor?.cancel()
        monitor=scope.launch{
            while(isActive){
                delay(3000)
                if(UserSessionManager.uid!=account||!Settings.canDrawOverlays(this@MagnetFloatService)){stopSelf();break}
                render()
            }
        }
        render()
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun bounds():Pair<Int,Int>{
        if(Build.VERSION.SDK_INT<30){
            val metrics=android.util.DisplayMetrics()
            wm.defaultDisplay.getMetrics(metrics)
            return (metrics.widthPixels-dp(54)).coerceAtLeast(0) to (metrics.heightPixels-dp(54)).coerceAtLeast(0)
        }
        val metrics=wm.currentWindowMetrics
        val insets=metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return (metrics.bounds.width()-insets.right-dp(54)).coerceAtLeast(0) to
            (metrics.bounds.height()-insets.bottom-dp(54)).coerceAtLeast(insets.top)
    }
    private fun render(){
        if(account.isBlank()||UserSessionManager.uid!=account){stopSelf();return}
        val items=queue.items(account)
        if(items.isEmpty()){stopSelf();return}
        if(!Settings.canDrawOverlays(this)){showFallback(this);stopSelf();return}
        val pending=items.count{it.pending||it.waitingCloud}
        val counts=items.size to pending
        if(lastCounts!=counts){
            lastCounts=counts
            runCatching{getSystemService(NotificationManager::class.java).notify(NOTIFICATION,notification(this,items,true))}
        }
        val locked=getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if(listVisible.value||locked){removeBubble();return}
        if(bubble==null)createBubble()
        bubble?.apply{
            text="Y"+(if(items.size>99)"99+" else items.size.toString())
            contentDescription="Y115 磁力任务，共 "+items.size+" 个，"+pending+" 个处理中，点击查看"
            background=GradientDrawable().apply{
                shape=GradientDrawable.OVAL
                setColor(if(pending>0)Color.rgb(41,105,201)else Color.rgb(38,116,92))
                setStroke(dp(2),Color.WHITE)
            }
        }
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun createBubble(){
        val size=dp(54)
        val bounds=bounds()
        val savedX=position.getInt("x",bounds.first)
        val savedY=position.getInt("y",dp(220))
        val lp=WindowManager.LayoutParams(size,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply{
            gravity=Gravity.TOP or Gravity.LEFT
            x=savedX.coerceIn(0,bounds.first)
            y=savedY.coerceIn(dp(32).coerceAtMost(bounds.second),bounds.second)
        }
        val view=TextView(this).apply{
            gravity=Gravity.CENTER;textSize=15f;setTextColor(Color.WHITE)
            typeface=android.graphics.Typeface.DEFAULT_BOLD
            elevation=dp(6).toFloat();isClickable=true
            setOnClickListener{
                runCatching{startActivity(MagnetActivity.resumeIntent(this@MagnetFloatService).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                    .onFailure{showFallback(this@MagnetFloatService)}
            }
        }
        var startX=0;var startY=0;var downX=0f;var downY=0f;var dragging=false
        val slop=ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener{v,event->
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{startX=lp.x;startY=lp.y;downX=event.rawX;downY=event.rawY;dragging=false;true}
                MotionEvent.ACTION_MOVE->{
                    val dx=event.rawX-downX;val dy=event.rawY-downY
                    if(abs(dx)>slop||abs(dy)>slop)dragging=true
                    if(dragging){
                        val edge=bounds()
                        lp.x=(startX+dx.toInt()).coerceIn(0,edge.first)
                        lp.y=(startY+dy.toInt()).coerceIn(dp(32).coerceAtMost(edge.second),edge.second)
                        runCatching{wm.updateViewLayout(v,lp)}
                    }
                    true
                }
                MotionEvent.ACTION_UP->{
                    if(dragging){
                        val edge=bounds()
                        lp.x=if(lp.x<edge.first/2)0 else edge.first
                        runCatching{wm.updateViewLayout(v,lp)}
                        position.edit().putInt("x",lp.x).putInt("y",lp.y).apply()
                    }else v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL->true
                else->false
            }
        }
        try{wm.addView(view,lp);bubble=view;params=lp}
        catch(e:Exception){UnifiedLog.event("magnet_float","overlay_failed",error=e);showFallback(this);stopSelf()}
    }
    private fun removeBubble(){
        bubble?.let{runCatching{wm.removeViewImmediate(it)}}
        bubble=null;params=null
    }
    override fun onDestroy(){
        running=false
        scope.cancel();removeBubble()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    companion object{
        private const val CHANNEL="y115_magnet_float"
        private const val NOTIFICATION=71046
        private const val FALLBACK=71047
        @Volatile private var running=false
        private val listVisible=MutableStateFlow(false)
        fun setListVisible(visible:Boolean){listVisible.value=visible}
        fun refreshFallback(context:Context){if(!running)showFallback(context)}
        fun permissionIntent(context:Context)=Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+context.packageName))
        fun hasPermission(context:Context)=Settings.canDrawOverlays(context)
        fun show(context:Context){
            if(UserSessionManager.uid.isBlank()||MagnetParseQueue(context).items(UserSessionManager.uid).isEmpty())return
            if(!hasPermission(context)){showFallback(context);return}
            try{
                ContextCompat.startForegroundService(context,Intent(context,MagnetFloatService::class.java))
                context.getSystemService(NotificationManager::class.java).cancel(FALLBACK)
            }catch(e:Exception){UnifiedLog.event("magnet_float","start_failed",error=e);showFallback(context)}
        }
        fun hide(context:Context){
            context.stopService(Intent(context,MagnetFloatService::class.java))
            showFallback(context)
        }
        private fun notification(context:Context,items:List<MagnetQueueItem>,floating:Boolean):Notification{
            val manager=context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Y115 磁力任务",NotificationManager.IMPORTANCE_LOW))
            val intent=PendingIntent.getActivity(context,NOTIFICATION,MagnetActivity.resumeIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val pending=items.count{it.pending||it.waitingCloud}
            return NotificationCompat.Builder(context,CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(if(floating)"Y115 磁力悬浮图标" else "Y115 磁力任务")
                .setContentText("共 "+items.size+" 个任务 · "+pending+" 个处理中 · 点击查看")
                .setContentIntent(intent).setOnlyAlertOnce(true).setOngoing(floating)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
        }
        @SuppressLint("MissingPermission")
        fun showFallback(context:Context){
            val manager=context.getSystemService(NotificationManager::class.java)
            val account=UserSessionManager.uid
            if(account.isBlank()||!manager.areNotificationsEnabled())return
            val items=MagnetParseQueue(context).items(account)
            if(items.isEmpty()){manager.cancel(FALLBACK);return}
            runCatching{manager.notify(FALLBACK,notification(context,items,false))}
        }
    }
}
