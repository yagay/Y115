package github.zerorooot.nap511.y115

enum class MagnetActionReason {
    HISTORY_LOCATION, HISTORY_QUERY, NO_RESOURCE, HISTORY_DISABLED, ARCHIVE_RECOVERY, ACTIVE_CLOUD, BATCH_REJECTED, BATCH_UNCONFIRMED, UNKNOWN
}

enum class MagnetStatusTone { NORMAL, SUCCESS, WORKING, WARNING, ERROR }

/** Shared by the floating Android view and the full Compose queue. */
object MagnetQueuePresentation {
    fun taskName(item:MagnetQueueItem):String?{
        if(item.state!=MagnetQueueState.SKIPPED)return item.title
        return MagnetTitlePolicy.valid(item.hash,item.title)
            ?:MagnetLtxGate.seedTitle(item.hash,item.seed)
            ?:MagnetTitlePolicy.valid(item.hash,MagnetIdentity.displayName(item.link))
    }
    fun title(item:MagnetQueueItem)=taskName(item)?:"未获取到文件名"

    fun unresolvedReason(cloudChecked:Boolean,localConflict:Boolean,historyPages:Int):MagnetActionReason =
        when {
            localConflict -> MagnetActionReason.HISTORY_LOCATION
            !cloudChecked -> MagnetActionReason.HISTORY_QUERY
            historyPages==0 -> MagnetActionReason.HISTORY_DISABLED
            else -> MagnetActionReason.NO_RESOURCE
        }
    fun actionLabel(reason:MagnetActionReason)=when(reason){
        MagnetActionReason.HISTORY_LOCATION->"历史文件位置异常 · 点击处理"
        MagnetActionReason.HISTORY_QUERY->"历史查询未完成 · 点击处理"
        MagnetActionReason.NO_RESOURCE->"本次未找到已有资源 · 等待确认"
        MagnetActionReason.HISTORY_DISABLED->"历史检查已关闭 · 等待确认"
        MagnetActionReason.ARCHIVE_RECOVERY->"发现归档关联 · 点击核实"
        MagnetActionReason.ACTIVE_CLOUD->"同一磁力正在云下载 · 点击查看"
        MagnetActionReason.BATCH_REJECTED->"批量提交未成功 · 点击处理"
        MagnetActionReason.BATCH_UNCONFIRMED->"批量提交待核实 · 点击处理"
        MagnetActionReason.UNKNOWN->"需要确认 · 点击处理"
    }
    fun reason(item:MagnetQueueItem):MagnetActionReason =
        item.actionReason ?: when{
            item.localConflict -> MagnetActionReason.HISTORY_LOCATION
            !item.cloudChecked -> MagnetActionReason.HISTORY_QUERY
            else -> MagnetActionReason.NO_RESOURCE
        }
    /** Explicit retry uses the normal queue, including the current LTX and duplicate-download checks. */
    fun canRestart(item:MagnetQueueItem):Boolean=item.state in setOf(MagnetQueueState.MANUAL,MagnetQueueState.FAILED,MagnetQueueState.LTX_UNVERIFIED,MagnetQueueState.SKIPPED)
    internal fun actions(item:MagnetQueueItem):List<MagnetQueueAction> = buildList{
        add(MagnetQueueAction.COPY_LINK);add(MagnetQueueAction.COPY_NAME);add(MagnetQueueAction.COPY_HASH);add(MagnetQueueAction.COPY_STATUS);add(MagnetQueueAction.SHARE_LINK)
        if(!item.pending)add(if(canRestart(item))MagnetQueueAction.RESTART else MagnetQueueAction.OPEN)
        if(item.state!=MagnetQueueState.RUNNING)add(MagnetQueueAction.REMOVE)
    }
    fun label(item:MagnetQueueItem):String = when(item.state){
        MagnetQueueState.MANUAL->"待解析 · 点击开始"
        MagnetQueueState.QUEUED->"等待解析"
        MagnetQueueState.WAITING_LOGIN->item.detail.ifBlank{"等待登录115"}
        MagnetQueueState.LTX_UNVERIFIED->item.detail.ifBlank{"待验证 LTX · 点击重试"}+if(item.nextRetryAt>0)" · 自动重试 "+(item.retryCount+1)+"/"+MagnetTaskPolicy.MAX_AUTOMATIC_RETRIES else ""
        MagnetQueueState.RUNNING->"解析中 · "+item.detail
        MagnetQueueState.FAILED->"解析失败 · 点击重试"
        MagnetQueueState.SKIPPED->item.detail.ifBlank{"已跳过"}+" · 点击重新加载"
        MagnetQueueState.ACTION->actionLabel(reason(item))
        MagnetQueueState.INDEXED->"已有索引资源 · 点击查看"
        MagnetQueueState.LOCAL_EXISTING->"本地已有 · 已下载历史 · 点击查看"
        else->item.detail+(item.downloadPercent?.let{" · $it%"}.orEmpty())
    }
    fun tone(item:MagnetQueueItem):MagnetStatusTone=when{
        item.state==MagnetQueueState.WAITING_LOGIN||item.state==MagnetQueueState.LTX_UNVERIFIED->MagnetStatusTone.WARNING
        item.state==MagnetQueueState.FAILED||item.stage==MagnetTaskStage.CLOUD_FAILED||item.stage==null&&item.detail.contains("失败")->MagnetStatusTone.ERROR
        item.state==MagnetQueueState.ACTION->when(reason(item)){
            MagnetActionReason.NO_RESOURCE,MagnetActionReason.HISTORY_DISABLED,MagnetActionReason.ARCHIVE_RECOVERY->MagnetStatusTone.WARNING
            MagnetActionReason.ACTIVE_CLOUD->MagnetStatusTone.WORKING
            else->MagnetStatusTone.ERROR
        }
        item.active->MagnetStatusTone.WORKING
        item.completionKnown||item.stage==MagnetTaskStage.CLOUD_READY||item.state==MagnetQueueState.INDEXED||item.state==MagnetQueueState.LOCAL_EXISTING||
            item.state==MagnetQueueState.CLOUD&&item.detail.startsWith("已有云资源")||
            item.state==MagnetQueueState.MANAGED&&item.detail.startsWith("已取得文件")->MagnetStatusTone.SUCCESS
        else->MagnetStatusTone.NORMAL
    }
    fun color(tone:MagnetStatusTone,dark:Boolean):Int=when(tone){
        MagnetStatusTone.SUCCESS->if(dark)0xFF77D9A2.toInt() else 0xFF18794E.toInt()
        MagnetStatusTone.WORKING->if(dark)0xFF8AB4F8.toInt() else 0xFF2463B5.toInt()
        MagnetStatusTone.WARNING->if(dark)0xFFFFB86B.toInt() else 0xFFAA5300.toInt()
        MagnetStatusTone.ERROR->if(dark)0xFFFF8078.toInt() else 0xFFC62828.toInt()
        MagnetStatusTone.NORMAL->if(dark)0xFF9AA0A6.toInt() else 0xFF666A70.toInt()
    }
}


internal enum class MagnetQueueAction(val title:String){
    COPY_LINK("复制磁力链接"),COPY_NAME("复制磁力名称"),COPY_HASH("复制 Info Hash"),COPY_STATUS("复制任务状态"),
    SHARE_LINK("分享磁力链接"),RESTART("重新加载"),OPEN("查看 / 处理任务"),REMOVE("移除任务")
}
internal object MagnetQueueActionSupport{
    fun perform(context:android.content.Context,item:MagnetQueueItem,action:MagnetQueueAction):Boolean{
        val value=when(action){
            MagnetQueueAction.COPY_LINK->item.link
            MagnetQueueAction.COPY_NAME->MagnetQueuePresentation.taskName(item).orEmpty()
            MagnetQueueAction.COPY_HASH->item.hash
            MagnetQueueAction.COPY_STATUS->MagnetQueuePresentation.label(item)
            MagnetQueueAction.SHARE_LINK->item.link
            else->return false
        }
        try{
            if(value.isBlank()){
                android.widget.Toast.makeText(context,"没有可用内容",android.widget.Toast.LENGTH_SHORT).show();return true
            }
            if(action==MagnetQueueAction.SHARE_LINK){
                val send=android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT,value)
                val chooser=android.content.Intent.createChooser(send,"分享磁力链接")
                if(context !is android.app.Activity)chooser.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(chooser)
            }else{
                val clipboard=context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(action.title,value))
                android.widget.Toast.makeText(context,"已"+action.title,android.widget.Toast.LENGTH_SHORT).show()
            }
        }catch(e:Exception){
            UnifiedLog.event("magnet_queue","task_action_failed",error=e)
            android.widget.Toast.makeText(context,"操作失败，请在完整列表重试",android.widget.Toast.LENGTH_SHORT).show()
        }
        return true
    }
}
