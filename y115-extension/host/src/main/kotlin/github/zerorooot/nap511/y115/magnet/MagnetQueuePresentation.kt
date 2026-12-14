package github.zerorooot.nap511.y115

enum class MagnetActionReason {
    HISTORY_LOCATION, HISTORY_QUERY, NO_RESOURCE, HISTORY_DISABLED, ARCHIVE_RECOVERY, ACTIVE_CLOUD, BATCH_REJECTED, BATCH_UNCONFIRMED, UNKNOWN
}

enum class MagnetStatusTone { NORMAL, SUCCESS, WORKING, WARNING, ERROR }

/** Shared by the floating Android view and the full Compose queue. */
object MagnetQueuePresentation {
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
