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
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import javax.inject.Inject
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlin.math.abs

/** A small user-controlled overlay, independent from the parse worker and Activity lifecycle. */
@AndroidEntryPoint
class MagnetFloatService:Service(){
    @Inject lateinit var repo: FileRepository
    @Inject lateinit var settings: SettingsRepository
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private val queue by lazy{MagnetParseQueue(applicationContext)}
    private val position by lazy{getSharedPreferences("y115_magnet_float",MODE_PRIVATE)}
    private val wm by lazy{getSystemService(WINDOW_SERVICE) as WindowManager}
    private var bubble:TextView?=null
    private var account=""
    private var lastNotificationText:String?=null
    private var foreground=false
    private var idleHide:Job?=null
    private var lastProgressRefresh=0L
    private var observer:Job?=null
    private var visibility:Job?=null
    private var monitor:Job?=null
    private fun dp(value:Int)=(resources.displayMetrics.density*value+0.5f).toInt()


    private var workbench: OfflineWorkbenchWindow? = null
    private var incoming = emptyList<OfflineLink>()
    private var incomingCid: String? = null
    private var submitting = false
    private var displayedTasks = emptyList<String>()
    private val draftPreferences by lazy { getSharedPreferences("y115_offline_draft_mode", MODE_PRIVATE) }

    private fun openWorkbench() {
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked || PreviewUse.videoBusy()) return
        val existing = workbench
        if (existing != null) {
            renderDraft()
            return
        }
        try {
            workbench = OfflineWorkbenchWindow(
                this, wm,
                onClose = { closeWorkbench(); render() },
                onDetails = { openFullWorkbench(false) },
                onConfirm = ::confirmDraft,
                onAdvanced = { openFullWorkbench(true, it) },
                onCancel = { incoming = emptyList(); incomingCid = null; renderDraft() }
            )
            displayedTasks = emptyList()
            workbench?.showTasks(emptyList())
            renderDraft()
            render()
        } catch (e: Exception) {
            UnifiedLog.event("offline", "overlay_workbench_failed", error = e)
            openFullWorkbench(incoming.isNotEmpty())
        }
    }

    private fun renderDraft() {
        val config = settings.settingUiStateFlow.value.takeIf { it.isLoaded && it.uid == account }
        workbench?.showDraft(incoming, config, incomingCid, draftPreferences.getBoolean(account, false))
        if (submitting) workbench?.busy(true)
    }

    private fun closeWorkbench() {
        workbench?.close()
        workbench = null
    }

    private fun openFullWorkbench(withDraft: Boolean, direct: Boolean? = null) {
        val intent = if (withDraft) {
            MagnetActivity.intent(this, incoming.map { it.original }, incomingCid, external = true)
                .apply { if (direct != null) putExtra("directOffline", direct) }
        } else MagnetActivity.resumeIntent(this)
        try {
            startActivity(intent)
            if (withDraft) {
                incoming = emptyList()
                incomingCid = null
            }
            closeWorkbench()
        } catch (e: Exception) {
            UnifiedLog.event("offline", "open_full_workbench_failed", error = e)
            workbench?.message("暂时无法打开完整任务台")
            showFallback(this)
        }
    }

    private fun confirmDraft(direct: Boolean) {
        if (submitting || incoming.isEmpty()) return
        val uid = account
        val staged = incoming
        val cid = incomingCid
        submitting = true
        workbench?.busy(true)
        scope.launch {
            try {
                val config = settings.settingUiStateFlow.value
                check(config.isLoaded && config.uid == uid)
                val session = SessionGuard.capture(uid)
                session.requireValid()
                val (urls, magnets) = enqueueOfflineWorkbenchLinks(
                    applicationContext, repo, config, uid, staged.map { it.original }, cid, 0, direct
                )
                if (session.valid() && !config.effectiveLtxOnly && staged.any { it.protocol == OfflineProtocol.MAGNET }) {
                    draftPreferences.edit().putBoolean(uid, direct).apply()
                }
                if (incoming === staged) {
                    incoming = emptyList()
                    incomingCid = null
                }
                workbench?.message(if (urls + magnets == 0) "已有相同任务" else "已加入 ${urls + magnets} 条任务")
                if (magnets > 0) MagnetParseQueue.schedule(applicationContext, uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UnifiedLog.event("offline", "overlay_enqueue_failed", error = e)
                workbench?.message("无法提交或调度，请查看任务列表")
            } finally {
                submitting = false
                workbench?.busy(false)
                renderDraft()
                render()
            }
        }
    }

    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        val currentAccount=UserSessionManager.uid
        if(account!=currentAccount){closeWorkbench();incoming=emptyList();incomingCid=null}
        account=currentAccount
        if(account.isBlank()||!Settings.canDrawOverlays(this)){showFallback(this);stopSelf();return START_NOT_STICKY}
        queue.reconcileLocalHistory(account)
        if(!promote(snapshot(this,account))){showFallback(this);stopSelf();return START_NOT_STICKY}
        running=true
        if(intent?.action==ACTION_WORKBENCH){
            val links=MagnetImportPayload.read(this,intent).mapNotNull(OfflineLink::parse)
            MagnetImportPayload.consume(this,intent)
            if(links.isNotEmpty()){
                incoming=links.distinctBy{it.key}
                incomingCid=intent.getStringExtra("cid")?.takeIf(DirectoryScope::validId)
            }
            openWorkbench()
        }
        getSystemService(NotificationManager::class.java).cancel(FALLBACK)
        idleHide?.cancel();idleHide=null
        observer?.cancel()
        observer=scope.launch{MagnetParseQueue.changes.combine(OfflineUrlQueue.changes){_,_->Unit}.collect{render()}}
        visibility?.cancel()
        visibility=scope.launch{activityMode.combine(settings.settingUiStateFlow){_,_->Unit}.collect{renderDraft();render()}}
        monitor?.cancel()
        monitor=scope.launch{
            while(isActive){
                delay(3000)
                if(UserSessionManager.uid!=account||!Settings.canDrawOverlays(this@MagnetFloatService)){stopSelf();break}
                render()
                val now=android.os.SystemClock.elapsedRealtime()
                if(!MaintenanceReads.minimal(account)&&now-lastProgressRefresh>=30000L){
                    lastProgressRefresh=now
                    try{
                        if(queue.activeItems(account).any{it.waitingCloud})MagnetParseQueue.refreshVisible(applicationContext,account)
                        if(OfflineUrlQueue(applicationContext).activeItems(account).isNotEmpty())OfflineUrlQueue.schedule(applicationContext,account)
                    }
                    catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("magnet_float","progress_refresh_failed",error=e)}
                }
            }
        }
        render()
        return START_NOT_STICKY
    }

    private fun promote(status:FloatingStatus):Boolean{
        return try{
            val note=notification(this,status,true)
            if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION,note)
            foreground=true
            true
        }catch(e:Exception){
            UnifiedLog.event("magnet_float","foreground_failed",error=e)
            false
        }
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
        val status=snapshot(this,account)
        val total=status.total
        val pending=status.activeIds.size
        val progress=status.progress
        if(!Settings.canDrawOverlays(this)){showFallback(this);stopSelf();return}
        val notificationText=status.notificationText
        val manager=getSystemService(NotificationManager::class.java)
        if(pending>0||workbench!=null){
            // A foreground service must have a notification on Android. Do not create a second one.
            if(!foreground&&!promote(status)){showFallback(this);stopSelf();return}
            manager.cancel(FALLBACK)
            if(lastNotificationText!=notificationText){
                lastNotificationText=notificationText
                runCatching{manager.notify(NOTIFICATION,notification(this,status,true))}
            }
        }else{
            // Completed tasks remain in the queue; only the foreground/notification is retired.
            if(foreground){stopForeground(STOP_FOREGROUND_REMOVE);foreground=false}
            lastNotificationText=null
            manager.cancel(NOTIFICATION);manager.cancel(FALLBACK)
        }
        // Keep the floating icon visible while the user has not explicitly closed it.
        idleHide?.cancel();idleHide=null
        val locked=getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if(locked||PreviewUse.videoBusy()){
            closeWorkbench();removeBubble();return
        }
        workbench?.let { window ->
            val urls=OfflineUrlQueue(this).items(account).asReversed().take(30).map{
                it.title+" · "+if(it.duplicateNeedsDecision)"任务已存在（10008）" else it.state.label
            }
            val magnets=queue.page(account,MagnetQueueFilter.ALL,30,newest=true).map{
                it.title+" · "+MagnetQueuePresentation.label(it)
            }
            val rows=urls+magnets
            if(rows!=displayedTasks){displayedTasks=rows;window.showTasks(rows)}
            removeBubble()
            return
        }
        if(activityMode.value==1){removeBubble();return}
        if(bubble==null)createBubble()
        bubble?.apply{
            text=if(pending>0)"$pending/$total\n$progress" else "Y"+(if(total>999)"999+" else total.toString())
            textSize=if(pending>0)11f else 15f
            contentDescription="Y115 离线任务，"+status.notificationText+"，点击打开任务台，长按关闭"
            background=GradientDrawable().apply{
                shape=GradientDrawable.OVAL
                setColor(if(pending>0)Color.rgb(41,105,201)else Color.rgb(38,116,92))
                setStroke(dp(2),if(pending>0)0xFFB7D6FF.toInt() else Color.WHITE)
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
            setLineSpacing(0f,1f);maxLines=2;includeFontPadding=false
            setOnLongClickListener{closeFloatingIcon();true}
            typeface=android.graphics.Typeface.DEFAULT_BOLD
            elevation=dp(6).toFloat();isClickable=true
            setOnClickListener{
                if(activityMode.value==2){
                    collapseRequests.value=collapseRequests.value+1
                }else{
                    openWorkbench()
                }
            }
        }
        var startX=0;var startY=0;var downX=0f;var downY=0f;var dragging=false;var longPressed=false
        val longPress=Runnable{if(!dragging&&view.isAttachedToWindow){longPressed=true;view.performLongClick()}}
        val slop=ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener{v,event->
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{startX=lp.x;startY=lp.y;downX=event.rawX;downY=event.rawY;dragging=false;longPressed=false;view.postDelayed(longPress,ViewConfiguration.getLongPressTimeout().toLong());true}
                MotionEvent.ACTION_MOVE->{
                    val dx=event.rawX-downX;val dy=event.rawY-downY
                    if(longPressed)return@setOnTouchListener true
                    if(abs(dx)>slop||abs(dy)>slop){dragging=true;view.removeCallbacks(longPress)}
                    if(dragging){
                        val edge=bounds()
                        lp.x=(startX+dx.toInt()).coerceIn(0,edge.first)
                        lp.y=(startY+dy.toInt()).coerceIn(dp(32).coerceAtMost(edge.second),edge.second)
                        runCatching{wm.updateViewLayout(v,lp)}
                    }
                    true
                }
                MotionEvent.ACTION_UP->{
                    view.removeCallbacks(longPress)
                    if(longPressed)return@setOnTouchListener true
                    if(dragging){
                        val edge=bounds()
                        lp.x=if(lp.x<edge.first/2)0 else edge.first
                        runCatching{wm.updateViewLayout(v,lp)}
                        position.edit().putInt("x",lp.x).putInt("y",lp.y).apply()
                    }else v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL->{view.removeCallbacks(longPress);true}
                else->false
            }
        }
        try{wm.addView(view,lp);bubble=view}
        catch(e:Exception){UnifiedLog.event("magnet_float","overlay_failed",error=e);showFallback(this);stopSelf()}
    }
    private fun closeFloatingIcon(){
        removeBubble()
        hide(this)
    }
    private fun removeBubble(){
        bubble?.let{runCatching{wm.removeViewImmediate(it)}}
        bubble=null
    }
    override fun onDestroy(){
        running=false
        scope.cancel();closeWorkbench();removeBubble()
        stopForeground(STOP_FOREGROUND_REMOVE);foreground=false
        showFallback(this)
        super.onDestroy()
    }
    companion object{
        private const val ACTION_WORKBENCH="y115.offline.SHOW_WORKBENCH"
        private const val CHANNEL="y115_magnet_float"
        private const val NOTIFICATION=71046
        private const val FALLBACK=71047
        @Volatile private var running=false
        private val mainHandler by lazy{Handler(Looper.getMainLooper())}
        private val lastAutoAttempt=mutableMapOf<String,Long>()
        private val pendingUpdates=mutableSetOf<String>()
        private val delayedUpdates=mutableSetOf<String>()
        private val updateLock=Any()
        private fun hiddenPrefs(context:Context)=context.applicationContext.getSharedPreferences("y115_magnet_float",Context.MODE_PRIVATE)
        private fun hiddenKey(account:String)="hidden_active_"+account
        private fun progressLabel(items:List<MagnetQueueItem>):String{
            val running=items.filter{it.state==MagnetQueueState.RUNNING}
            if(running.size>1)return "解析"+running.size
            val runningTask=running.firstOrNull()
            if(runningTask!=null)return if(runningTask.stage==MagnetTaskStage.SUBMITTING||runningTask.stage==MagnetTaskStage.READY_TO_SUBMIT)"提交" else "解析"
            val download=items.firstOrNull{it.waitingCloud}
            if(download!=null)return download.downloadPercent?.let{"$it%"}?:"云端"
            return if(items.any{it.pending})"等待" else "完成"
        }
        private data class FloatingStatus(val total:Int,val activeIds:Set<String>,val progress:String,val protocols:String){
            val notificationText get()="共 $total 个任务 · ${activeIds.size} 个处理中 · $progress"+protocols.takeIf{it.isNotBlank()}?.let{" · "+it}.orEmpty()
        }
        private fun snapshot(context:Context,account:String):FloatingStatus{
            val queue=MagnetParseQueue(context)
            val magnets=queue.activeItems(account).filter{it.active}
            val urlQueue=OfflineUrlQueue(context)
            val active=urlQueue.activeItems(account)
            val ids=magnets.map{it.id}.toSet()+active.map{it.floatId}
            val known= magnets.mapNotNull{it.downloadPercent}+active.filter{it.state==OfflineUrlState.DOWNLOADING}.mapNotNull{it.progress?.coerceIn(0,100)}
            val progress=when{
                ids.isEmpty()->"完成"
                ids.size>1&&known.size==ids.size->"均${known.average().toInt()}%"
                ids.size>1->"${ids.size}项"
                magnets.isNotEmpty()->progressLabel(magnets)
                else->active.singleOrNull()?.let{row->when(row.state){
                    OfflineUrlState.QUEUED->"等待"
                    OfflineUrlState.VERIFY->"核验"
                    OfflineUrlState.DOWNLOADING->row.progress?.coerceIn(0,100)?.let{"$it%"}?:"云端"
                    else->row.state.label
                }}?:"等待"
            }
            val groups=active.groupingBy{it.protocolLabel}.eachCount().toMutableMap()
            if(magnets.isNotEmpty())groups["MAGNET"]=(groups["MAGNET"]?:0)+magnets.size
            return FloatingStatus(queue.count(account)+urlQueue.count(account),ids,progress,
                groups.toSortedMap().entries.joinToString(" · "){"${it.key} ${it.value}"})
        }
        /** Always hop off the publishing queue lock before reading both queues. */
        @Suppress("UNUSED_PARAMETER")
        fun onQueueChanged(context:Context,account:String,items:List<MagnetQueueItem>)=onAnyQueueChanged(context,account)
        fun onAnyQueueChanged(context:Context,account:String){
            if(account.isBlank())return
            val app=context.applicationContext
            synchronized(updateLock){if(!pendingUpdates.add(account))return}
            mainHandler.post{
                synchronized(updateLock){pendingUpdates.remove(account)}
                if(UserSessionManager.uid!=account)return@post
                runCatching{reconcileVisibility(app,account)}.onFailure{UnifiedLog.event("offline","float_update_failed",error=it)}
            }
        }
        private fun reconcileVisibility(context:Context,account:String){
            val status=snapshot(context,account)
            val prefs=hiddenPrefs(context)
            val old=prefs.getStringSet(hiddenKey(account),emptySet()).orEmpty().toSet()
            val hidden=old.intersect(status.activeIds)
            if(hidden!=old)prefs.edit().putStringSet(hiddenKey(account),hidden).apply()
            if(running)return
            showFallback(context)
            if(status.activeIds.any{it !in hidden}&&hasPermission(context)){
                val now=android.os.SystemClock.elapsedRealtime()
                val last=lastAutoAttempt[account]
                if(last!=null&&now-last<5000L){
                    if(delayedUpdates.add(account))mainHandler.postDelayed({
                        delayedUpdates.remove(account)
                        onAnyQueueChanged(context,account)
                    },5000L-(now-last))
                    return
                }
                lastAutoAttempt[account]=now
                startService(context)
            }
        }
        // 0: other apps, 1: ordinary workbench, 2: detail opened from overlay.
        private val activityMode=MutableStateFlow(0)
        val collapseRequests=MutableStateFlow(0L)
        fun setListVisible(visible:Boolean,overlayDetail:Boolean=false){activityMode.value=if(!visible)0 else if(overlayDetail)2 else 1}
        fun refreshFallback(context:Context){if(!running)showFallback(context)}
        fun permissionIntent(context:Context)=Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+context.packageName))
        fun hasPermission(context:Context)=Settings.canDrawOverlays(context)
        fun showWorkbench(context:Context,links:List<String> = emptyList(),cid:String? = null):Boolean{
            if(UserSessionManager.uid.isBlank()||!hasPermission(context)||PreviewUse.videoBusy())return false
            val intent=Intent(context,MagnetFloatService::class.java).setAction(ACTION_WORKBENCH)
            return runCatching{
                MagnetImportPayload.put(context,intent,links)
                intent.putExtra("cid",cid)
                ContextCompat.startForegroundService(context,intent)
                true
            }.getOrElse{
                MagnetImportPayload.consume(context,intent)
                UnifiedLog.event("offline","overlay_start_failed",error=it)
                false
            }
        }
        private fun startService(context:Context):Boolean{
            if(!hasPermission(context)){showFallback(context);return false}
            return try{
                val intent=Intent(context,MagnetFloatService::class.java)
                ContextCompat.startForegroundService(context,intent)
                true
            }catch(e:Exception){UnifiedLog.event("magnet_float","start_failed",error=e);showFallback(context);false}
        }
        fun entryIntent(context:Context)=Intent(context,MagnetQueueEntryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        fun show(context:Context){
            val account=UserSessionManager.uid
            if(account.isBlank()||(MagnetParseQueue(context).count(account)==0&&OfflineUrlQueue(context).items(account).isEmpty()))return
            hiddenPrefs(context).edit().remove(hiddenKey(account)).apply()
            startService(context)
        }
        fun hide(context:Context){
            val account=UserSessionManager.uid
            if(account.isNotBlank()){
                val active=snapshot(context,account).activeIds
                hiddenPrefs(context).edit().putStringSet(hiddenKey(account),active).apply()
            }
            context.stopService(Intent(context,MagnetFloatService::class.java))
            showFallback(context)
        }
        private fun notification(context:Context,status:FloatingStatus,floating:Boolean):Notification{
            val manager=context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Y115 离线任务",NotificationManager.IMPORTANCE_LOW))
            val intent=PendingIntent.getActivity(context,NOTIFICATION,entryIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(context,CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Y115 离线任务")
                .setContentText(status.notificationText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(status.notificationText+" · 点击查看"))
                .setContentIntent(intent).setOnlyAlertOnce(true).setOngoing(floating)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
        }
        @SuppressLint("MissingPermission")
        fun showFallback(context:Context){
            val manager=context.getSystemService(NotificationManager::class.java)
            val account=UserSessionManager.uid
            // Remove the legacy restore notification too, including on upgrade/account switch.
            manager.cancel(71045)
            if(account.isBlank()||!manager.areNotificationsEnabled()){manager.cancel(FALLBACK);return}
            val status=snapshot(context,account)
            if(status.activeIds.isEmpty()){manager.cancel(FALLBACK);return}
            runCatching{manager.notify(FALLBACK,notification(context,status,false))}
        }
    }
}
