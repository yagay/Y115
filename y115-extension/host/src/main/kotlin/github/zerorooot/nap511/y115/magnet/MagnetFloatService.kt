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
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlin.math.abs

/** A small user-controlled overlay, independent from the parse worker and Activity lifecycle. */
class MagnetFloatService:Service(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private val queue by lazy{MagnetParseQueue(applicationContext)}
    private val position by lazy{getSharedPreferences("y115_magnet_float",MODE_PRIVATE)}
    private val wm by lazy{getSystemService(WINDOW_SERVICE) as WindowManager}
    private var bubble:TextView?=null
    private var params:WindowManager.LayoutParams?=null
    private var panel:LinearLayout?=null
    private var cleanupDialog:AlertDialog?=null
    private var lastDialogDismissedAt=-1L

    private fun trackPanelDialog(dialog:AlertDialog){
        cleanupDialog=dialog
        dialog.setOnDismissListener{
            // ACTION_OUTSIDE can be delivered after the dialog's button handler.
            lastDialogDismissedAt=android.os.SystemClock.uptimeMillis()
            if(cleanupDialog===dialog)cleanupDialog=null
        }
    }
    private fun canCollapseFromOutside(eventTime:Long)=
        cleanupDialog==null && eventTime>lastDialogDismissedAt && !bubbleTouchActive

    private var panelParams:WindowManager.LayoutParams?=null
    private var listView:ListView?=null
    private var listAdapter:QueueAdapter?=null
    private var panelSummary:TextView?=null
    private var filterButtons:Map<MagnetQueueFilter,TextView> = emptyMap()
    private var panelEmpty:TextView?=null
    private var renderedFilter:MagnetQueueFilter?=null
    private var panelLimit=100
    private var loadMoreButton:TextView?=null
    private var expanded=false
    private var bubbleTouchActive=false
    private var panelOpeningDetail=false
    private var lastPanelBounds:List<Int>?=null
    private var account=""
    private var lastNotificationText:String?=null
    private var foreground=false
    private var idleHide:Job?=null
    private var lastProgressRefresh=0L
    private var observer:Job?=null
    private var visibility:Job?=null
    private var monitor:Job?=null
    private fun dp(value:Int)=(resources.displayMetrics.density*value+0.5f).toInt()

    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(account!=UserSessionManager.uid){expanded=false;removePanel()}
        account=UserSessionManager.uid
        if(account.isBlank()||!Settings.canDrawOverlays(this)){showFallback(this);stopSelf();return START_NOT_STICKY}
        queue.reconcileLocalHistory(account)
        if(!promote(snapshot(this,account))){showFallback(this);stopSelf();return START_NOT_STICKY}
        // Legacy OPEN_PANEL intents now open the same unified workbench.
        if(intent?.action==ACTION_OPEN_PANEL){
            runCatching{startActivity(MagnetActivity.resumeIntent(this))}
        }
        running=true
        getSystemService(NotificationManager::class.java).cancel(FALLBACK)
        idleHide?.cancel();idleHide=null
        observer?.cancel()
        observer=scope.launch{MagnetParseQueue.changes.combine(OfflineUrlQueue.changes){_,_->Unit}.collect{render()}}
        visibility?.cancel()
        visibility=scope.launch{activityMode.collect{mode->
            if(mode!=0){expanded=false;panelOpeningDetail=false;removePanel()}
            render()
        }}
        monitor?.cancel()
        monitor=scope.launch{
            while(isActive){
                delay(3000)
                if(UserSessionManager.uid!=account||!Settings.canDrawOverlays(this@MagnetFloatService)){stopSelf();break}
                render()
                val now=android.os.SystemClock.elapsedRealtime()
                if((!MaintenanceReads.minimal(account)||panel!=null)&&now-lastProgressRefresh>=(if(MaintenanceReads.minimal(account))120000L else 30000L)){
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
        if(pending>0){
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
        if(locked||PreviewUse.videoBusy()||activityMode.value==1){
            expanded=false;removePanel();removeBubble();return
        }
        if(activityMode.value==2){expanded=false;removePanel()}
        // Do not resurrect the old magnet-only overlay panel.
        expanded=false
        removePanel()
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
                    expanded=false;removePanel();collapseRequests.value=collapseRequests.value+1
                }else{
                    expanded=false;panelOpeningDetail=false;removePanel()
                    try{startActivity(MagnetActivity.resumeIntent(this@MagnetFloatService))}
                    catch(e:Exception){UnifiedLog.event("offline","float_open_failed",error=e);showFallback(this@MagnetFloatService)}
                }
            }
        }
        var startX=0;var startY=0;var downX=0f;var downY=0f;var dragging=false;var longPressed=false
        val longPress=Runnable{if(!dragging&&view.isAttachedToWindow){longPressed=true;view.performLongClick()}}
        val slop=ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener{v,event->
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{bubbleTouchActive=true;startX=lp.x;startY=lp.y;downX=event.rawX;downY=event.rawY;dragging=false;longPressed=false;view.postDelayed(longPress,ViewConfiguration.getLongPressTimeout().toLong());true}
                MotionEvent.ACTION_MOVE->{
                    val dx=event.rawX-downX;val dy=event.rawY-downY
                    if(longPressed)return@setOnTouchListener true
                    if(abs(dx)>slop||abs(dy)>slop){dragging=true;view.removeCallbacks(longPress)}
                    if(dragging){
                        if(expanded){expanded=false;removePanel()}
                        val edge=bounds()
                        lp.x=(startX+dx.toInt()).coerceIn(0,edge.first)
                        lp.y=(startY+dy.toInt()).coerceIn(dp(32).coerceAtMost(edge.second),edge.second)
                        runCatching{wm.updateViewLayout(v,lp)}
                    }
                    true
                }
                MotionEvent.ACTION_UP->{
                    bubbleTouchActive=false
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
                MotionEvent.ACTION_CANCEL->{bubbleTouchActive=false;view.removeCallbacks(longPress);true}
                else->false
            }
        }
        try{wm.addView(view,lp);bubble=view;params=lp}
        catch(e:Exception){UnifiedLog.event("magnet_float","overlay_failed",error=e);showFallback(this);stopSelf()}
    }
    private fun closeFloatingIcon(){
        expanded=false;panelOpeningDetail=false;expandAfterDetail=false
        removePanel();removeBubble()
        hide(this)
    }
    // A separate bounded TYPE_APPLICATION_OVERLAY window. No Activity or full-screen scrim.
    private fun surface(color:Int,radius:Int=18)=GradientDrawable().apply{
        setColor(color);cornerRadius=dp(radius).toFloat()
        setStroke(dp(1),0x335F6368)
    }
    private val dark get()=(resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES
    private fun label(value:String,sp:Float=13f)=TextView(this).apply{
        text=value;textSize=sp;setTextColor(if(dark)Color.rgb(232,234,237)else Color.rgb(32,33,36))
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun smallButton(value:String,action:()->Unit)=label(value,12f).apply{
        gravity=Gravity.CENTER;setPadding(dp(8),dp(6),dp(8),dp(6));minHeight=dp(36)
        isClickable=true;setOnClickListener{action()}
    }
    private fun status(item:MagnetQueueItem)=MagnetQueuePresentation.label(item)
    private fun scheduleQueue(){
        val uid=account
        scope.launch{
            try{MagnetParseQueue.schedule(applicationContext,uid)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){UnifiedLog.event("magnet_float","queue_schedule_failed",error=e);Toast.makeText(this@MagnetFloatService,"队列已保存，请稍后重试",Toast.LENGTH_SHORT).show()}
        }
    }
    private fun openItem(id:String){
        if(account!=UserSessionManager.uid)return
        val item=queue.find(account,id)?:return
        if(item.pending)return
        if(MagnetQueuePresentation.canRestart(item)){
            queue.start(account,id);scheduleQueue();return
        }
        panelOpeningDetail=true;expanded=false;removePanel()
        try{startActivity(MagnetActivity.queueItemIntent(this,account,id))}
        catch(e:Exception){
            panelOpeningDetail=false;expanded=true;render()
            showFallback(this);UnifiedLog.event("magnet_float","open_item_failed",error=e)
        }
    }
    private fun taskActions(id:String){
        if(cleanupDialog!=null||account!=UserSessionManager.uid||!Settings.canDrawOverlays(this))return
        val uid=account
        val revision=UserSessionManager.revision.value
        val item=queue.find(uid,id)?:return
        val actions=MagnetQueuePresentation.actions(item)
        val dialog=AlertDialog.Builder(this,if(dark)android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(MagnetQueuePresentation.title(item))
            .setItems(actions.map{it.title}.toTypedArray()){whichDialog,which->
                whichDialog.dismiss()
                if(account==uid&&UserSessionManager.uid==uid&&UserSessionManager.revision.value==revision){
                    val current=queue.find(uid,id)
                    val action=actions[which]
                    if(current!=null&&current.hash==item.hash&&action in MagnetQueuePresentation.actions(current)){
                        if(!MagnetQueueActionSupport.perform(this,current,action)){
                            when(action){
                                MagnetQueueAction.RESTART,MagnetQueueAction.OPEN->openItem(id)
                                MagnetQueueAction.REMOVE->{
                                    // The menu has closed before opening the destructive confirmation.
                                    if(cleanupDialog!=null)cleanupDialog=null
                                    confirmCleanup("移除磁力任务？",MagnetQueuePresentation.title(current)+"\n仅移除本地任务，不删除网盘文件。"){queue.remove(uid,id)}
                                }
                                else->Unit
                            }
                        }
                    }
                }
            }.setNegativeButton("取消",null).create()
        trackPanelDialog(dialog)
        try{dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);dialog.show()}
        catch(e:Exception){cleanupDialog=null;UnifiedLog.event("magnet_float","task_menu_failed",error=e)}
    }
    private fun confirmCleanup(title:String,detail:String,action:()->Unit){
        if(cleanupDialog!=null||!Settings.canDrawOverlays(this))return
        val uid=account
        val revision=UserSessionManager.revision.value
        val dialog=AlertDialog.Builder(this,if(dark)android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(title).setMessage(detail).setNegativeButton("取消",null)
            .setPositiveButton("确认"){_,_->
                if(account==uid&&UserSessionManager.uid==uid&&UserSessionManager.revision.value==revision)action()
            }.create()
        trackPanelDialog(dialog)
        try{dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);dialog.show()}
        catch(e:Exception){cleanupDialog=null;UnifiedLog.event("magnet_float","cleanup_confirm_failed",error=e)}
    }
    private inner class QueueAdapter:BaseAdapter(){
        private var rows=emptyList<MagnetQueueItem>()
        fun submit(items:List<MagnetQueueItem>,resetScroll:Boolean=false){
            val next=items
            if(rows==next&&!resetScroll)return
            val list=listView
            val first=list?.firstVisiblePosition?:0
            val anchor=rows.getOrNull(first)?.id
            val offset=list?.getChildAt(0)?.top?:0
            // Detach the old list selection before notifying: cleanup may remove its last row.
            list?.clearChoices()
            rows=next;notifyDataSetChanged()
            if(!resetScroll&&first>0&&anchor!=null){
                val index=rows.indexOfFirst{it.id==anchor}
                if(index>=0)list?.setSelectionFromTop(index,offset)
            }else list?.setSelection(0)
        }
        override fun getCount()=rows.size
        override fun getItem(position:Int)=rows[position]
        override fun getItemId(position:Int)=rows.getOrNull(position)?.id?.hashCode()?.toLong() ?: android.widget.AdapterView.INVALID_ROW_ID
        override fun getView(position:Int,convertView:View?,parent:ViewGroup?):View{
            val item=getItem(position)
            val row=LinearLayout(this@MagnetFloatService).apply{
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(10),dp(6),dp(4),dp(6));minimumHeight=dp(60)
            }
            val body=LinearLayout(this@MagnetFloatService).apply{
                orientation=LinearLayout.VERTICAL
                addView(label(MagnetQueuePresentation.title(item),14f).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
                addView(label(status(item),11f).apply{
                    maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                    setTextColor(MagnetQueuePresentation.color(MagnetQueuePresentation.tone(item),dark))
                })
                if(item.state==MagnetQueueState.RUNNING||item.waitingCloud)addView(ProgressBar(this@MagnetFloatService,null,android.R.attr.progressBarStyleHorizontal).apply{
                    val percent=item.downloadPercent
                    isIndeterminate=percent==null
                    if(percent!=null){max=100;progress=percent}
                },LinearLayout.LayoutParams(-1,dp(3)))
                isClickable=!item.pending
                if(!item.pending)setOnClickListener{openItem(item.id)}
            }
            row.addView(body,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(smallButton("⋮"){taskActions(item.id)}.apply{contentDescription="更多磁力任务操作";textSize=20f},LinearLayout.LayoutParams(dp(42),dp(42)))
            return row
        }
    }
    private fun createPanel(){
        val root=object:LinearLayout(this){
            override fun dispatchTouchEvent(event:MotionEvent):Boolean{
                if(event.actionMasked==MotionEvent.ACTION_OUTSIDE){
                    // Observe a tap outside this window without consuming the underlying app's touch.
                    // Defer briefly so a tap on our own bubble remains a single toggle.
                    val observedPanel=this
                    val touchTime=event.eventTime
                    if(canCollapseFromOutside(touchTime))postDelayed({
                        if(panel===observedPanel&&expanded&&canCollapseFromOutside(touchTime)){
                            expanded=false
                            render()
                        }
                    },80L)
                    return true
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply{
            orientation=LinearLayout.VERTICAL
            background=surface(if(dark)0xF526282D.toInt() else 0xF5FAFAFA.toInt())
            elevation=dp(8).toFloat();clipToOutline=true
            setPadding(dp(8),dp(6),dp(8),dp(6))
        }
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        header.addView(label("磁力任务",16f).apply{typeface=android.graphics.Typeface.DEFAULT_BOLD},LinearLayout.LayoutParams(0,dp(36),1f))
        header.addView(smallButton("收起"){expanded=false;render()})
        root.addView(header)
        panelSummary=label("",11f).apply{setPadding(dp(6),0,dp(6),dp(4))}
        root.addView(panelSummary)
        // Inline, horizontally scrollable filters stay inside the panel window:
        // selecting a status cannot trigger its outside-touch dismissal.
        val filters=LinearLayout(this).apply{
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
        }
        filterButtons=MagnetQueueFilter.entries.associateWith{filter->
            smallButton(filter.label){
                MagnetQueueFilter.save(this@MagnetFloatService,account,filter)
                render()
            }.apply{
                maxLines=1
                contentDescription="筛选 ${filter.label}，长按清理"
                setOnLongClickListener{
                    queue.requestCleanup(this@MagnetFloatService,scope,account,filter){title,detail,action->
                        if(panel!=null)confirmCleanup(title,detail,action)
                    }
                    true
                }
                val params=LinearLayout.LayoutParams(-2,dp(34)).apply{marginEnd=dp(4)}
                filters.addView(this,params)
            }
        }
        root.addView(HorizontalScrollView(this).apply{
            isHorizontalScrollBarEnabled=false
            addView(filters)
        },LinearLayout.LayoutParams(-1,dp(38)))
        val adapter=QueueAdapter()
        val list=ListView(this).apply{
            this.adapter=adapter;divider=android.graphics.drawable.ColorDrawable(0x22666666);dividerHeight=dp(1)
            isVerticalScrollBarEnabled=true;cacheColorHint=Color.TRANSPARENT
            setOnItemClickListener{_,_,index,_->openItem(adapter.getItem(index).id)}
        }
        val listArea=FrameLayout(this).apply{
            addView(list,FrameLayout.LayoutParams(-1,-1))
            panelEmpty=label("当前筛选没有任务",12f).apply{gravity=Gravity.CENTER;visibility=View.GONE}
            addView(panelEmpty,FrameLayout.LayoutParams(-1,-1))
        }
        root.addView(listArea,LinearLayout.LayoutParams(-1,0,1f))
        loadMoreButton=smallButton("加载更多"){panelLimit+=100;render()}
        root.addView(loadMoreButton!!,LinearLayout.LayoutParams(-1,dp(36)))
        val footer=LinearLayout(this).apply{
            gravity=Gravity.END
            addView(smallButton("刷新"){queue.resetRefresh(account);scheduleQueue()})
            addView(smallButton("完整列表"){
                expanded=false;removePanel()
                runCatching{startActivity(MagnetActivity.resumeIntent(this@MagnetFloatService))}
                    .onFailure{showFallback(this@MagnetFloatService)}
            })
        }
        root.addView(footer)
        val lp=WindowManager.LayoutParams(dp(300),dp(350),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,PixelFormat.TRANSLUCENT).apply{gravity=Gravity.TOP or Gravity.LEFT}
        panel=root;panelParams=lp;listView=list;listAdapter=adapter
        positionPanel()
        try{wm.addView(root,lp)}
        catch(e:Exception){removePanel();expanded=false;UnifiedLog.event("magnet_float","panel_failed",error=e);showFallback(this)}
    }
    private fun positionPanel(){
        val lp=panelParams?:return
        val anchor=params?:return
        val edge=bounds()
        val screenWidth=edge.first+dp(54)
        val screenHeight=edge.second+dp(54)
        val gap=dp(6)
        val top=dp(32).coerceAtMost(edge.second)
        val above=(anchor.y-top-gap).coerceAtLeast(0)
        val below=(screenHeight-anchor.y-dp(54)-gap).coerceAtLeast(0)
        val beside=maxOf(above,below)<dp(210)&&screenWidth>dp(260)
        val width=minOf(dp(340),(screenWidth-dp(if(beside)72 else 16)).coerceAtLeast(dp(180)))
        val height=minOf(dp(410),if(beside)(screenHeight-top-dp(8)).coerceAtLeast(dp(120)) else maxOf(above,below).coerceAtLeast(dp(110)))
        val x=if(beside){if(anchor.x<edge.first/2)anchor.x+dp(54)+gap else anchor.x-width-gap}
            else if(anchor.x<edge.first/2)dp(8) else screenWidth-width-dp(8)
        val y=if(beside)(anchor.y-height/2).coerceIn(top,(screenHeight-height).coerceAtLeast(top))
            else if(below>=above)anchor.y+dp(54)+gap else anchor.y-height-gap
        val geometry=listOf(x.coerceIn(0,(screenWidth-width).coerceAtLeast(0)),y.coerceIn(top,(screenHeight-height).coerceAtLeast(top)),width,height)
        if(lastPanelBounds==geometry)return
        lastPanelBounds=geometry
        lp.x=geometry[0];lp.y=geometry[1];lp.width=geometry[2];lp.height=geometry[3]
        panel?.takeIf{it.isAttachedToWindow}?.let{runCatching{wm.updateViewLayout(it,lp)}}
    }
    private fun updatePanel(items:List<MagnetQueueItem>){
        if(panel==null)return
        val count=items.count{it.pending||it.waitingCloud}
        val selected=MagnetQueueFilter.read(this,account)
        if(renderedFilter!=selected)panelLimit=100
        val counts=queue.counts(account)
        val shown=queue.page(account,selected,panelLimit)
        val matching=counts[selected]?:0
        val total=counts[MagnetQueueFilter.ALL]?:0
        panelSummary?.text="显示 "+shown.size+"/"+matching+" 个 · 共 "+total+" · "+count+" 个处理中"+if(count>0)" · "+progressLabel(items) else ""
        loadMoreButton?.apply{
            visibility=if(shown.size<matching)View.VISIBLE else View.GONE
            text="加载更多（剩余 "+(matching-shown.size)+" 条）"
        }
        filterButtons.forEach{(filter,button)->
            val active=filter==selected
            button.text=filter.label+" ("+(counts[filter]?:0)+")"
            button.isSelected=active
            button.setTextColor(if(active)Color.WHITE else if(dark)0xFFE8EAED.toInt() else 0xFF202124.toInt())
            button.background=surface(if(active)0xFF2969C9.toInt() else if(dark)0xFF36383D.toInt() else 0xFFECEEF1.toInt(),10)
        }
        panelEmpty?.apply{
            text=if(total==0)"暂无磁力任务" else "当前分类暂无任务"
            visibility=if(shown.isEmpty())View.VISIBLE else View.GONE
        }
        listAdapter?.submit(shown,renderedFilter!=selected)
        renderedFilter=selected
        positionPanel()
    }
    private fun removePanel(){
        cleanupDialog?.dismiss();cleanupDialog=null
        panel?.let{runCatching{wm.removeViewImmediate(it)}}
        panel=null;panelParams=null;panelSummary=null;listView=null;listAdapter=null;lastPanelBounds=null
        filterButtons=emptyMap();panelEmpty=null;renderedFilter=null;loadMoreButton=null;panelLimit=100
    }
    private fun removeBubble(){
        bubbleTouchActive=false
        bubble?.let{runCatching{wm.removeViewImmediate(it)}}
        bubble=null;params=null
    }
    override fun onDestroy(){
        running=false
        scope.cancel();removePanel();removeBubble()
        stopForeground(STOP_FOREGROUND_REMOVE);foreground=false
        showFallback(this)
        super.onDestroy()
    }
    companion object{
        private const val CHANNEL="y115_magnet_float"
        private const val ACTION_OPEN_PANEL="y115.magnet.OPEN_PANEL"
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
        private var expandAfterDetail=false
        fun setListVisible(visible:Boolean,overlayDetail:Boolean=false){activityMode.value=if(!visible)0 else if(overlayDetail)2 else 1}
        fun returnToOverlayList(){expandAfterDetail=false}
        fun clearReturnToOverlayList(){expandAfterDetail=false}
        fun refreshFallback(context:Context){if(!running)showFallback(context)}
        fun permissionIntent(context:Context)=Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+context.packageName))
        fun hasPermission(context:Context)=Settings.canDrawOverlays(context)
        private fun startService(context:Context,open:Boolean=false):Boolean{
            if(!hasPermission(context)){showFallback(context);return false}
            return try{
                val intent=Intent(context,MagnetFloatService::class.java)
                if(open)intent.action=ACTION_OPEN_PANEL
                ContextCompat.startForegroundService(context,intent)
                true
            }catch(e:Exception){UnifiedLog.event("magnet_float","start_failed",error=e);showFallback(context);false}
        }
        fun entryIntent(context:Context)=Intent(context,MagnetQueueEntryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        fun openPanel(context:Context):Boolean{
            if(UserSessionManager.uid.isBlank()||PreviewUse.videoBusy())return false
            return runCatching{context.startActivity(MagnetActivity.resumeIntent(context));true}.getOrDefault(false)
        }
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
