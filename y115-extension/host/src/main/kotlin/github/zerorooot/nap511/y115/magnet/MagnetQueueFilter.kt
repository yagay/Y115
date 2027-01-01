package github.zerorooot.nap511.y115

import android.content.Context

import android.widget.Toast
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class QueueCleanup(val account:String,val filter:MagnetQueueFilter,val rows:Map<String,List<Long>>){
    val count=rows.values.sumOf{it.size}
}

internal fun MagnetParseQueue.requestCleanup(context:Context,scope:CoroutineScope,uid:String,filter:MagnetQueueFilter,
    confirm:(String,String,()->Unit)->Unit){
    val revision=UserSessionManager.revision.value
    fun valid()=uid.isNotBlank()&&UserSessionManager.uid==uid&&UserSessionManager.revision.value==revision
    if(!valid())return
    scope.launch{
        val plan=cleanupSnapshot(uid,filter)
        if(!valid())return@launch
        if(plan.count==0){
            Toast.makeText(context,"「${filter.label}」暂无可清理记录，进行中的任务会保留",Toast.LENGTH_SHORT).show()
            return@launch
        }
        confirm("清理「${filter.label}」任务？",
            "将移除该分类下全部页面的 ${plan.count} 条本地任务记录。保留排队、解析及云下载同步中的任务，不删除网盘文件或下载历史。"){
            if(valid())scope.launch{
                val removed=clearSnapshot(plan)
                if(valid())Toast.makeText(context,"已清理 ${removed} 条任务记录",Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/** The list and long-press cleanup share the same mutually exclusive groups. */
enum class MagnetQueueFilter(val label:String){
    ALL("全部"),
    ACTION("待确认"),
    LOCAL_EXISTING("本地已有"),
    DOWNLOADING("云下载/同步"),
    PARSING("排队/解析"),
    CLOUD("已完成/已有云资源"),
    INDEXED("已有索引资源"),
    FAILED("失败"),
    MANUAL("待解析"),
    SKIPPED("已跳过"),
    WAITING_LOGIN("等待登录"),
    LTX_UNVERIFIED("待验证 LTX"),
    OTHER("其他");

    fun matches(item:MagnetQueueItem)=this==ALL||this==category(item)

    companion object{
        fun category(item:MagnetQueueItem):MagnetQueueFilter=when{
            item.state==MagnetQueueState.WAITING_LOGIN->WAITING_LOGIN
            item.state==MagnetQueueState.LTX_UNVERIFIED->LTX_UNVERIFIED
            item.state==MagnetQueueState.SKIPPED->SKIPPED
            item.state==MagnetQueueState.ACTION->ACTION
            item.state==MagnetQueueState.LOCAL_EXISTING->LOCAL_EXISTING
            MagnetQueuePresentation.tone(item)==MagnetStatusTone.ERROR->FAILED
            item.pending->PARSING
            item.waitingCloud->DOWNLOADING
            item.state==MagnetQueueState.INDEXED->INDEXED
            item.state in listOf(MagnetQueueState.CLOUD,MagnetQueueState.MANAGED)&&
                MagnetQueuePresentation.tone(item)==MagnetStatusTone.SUCCESS->CLOUD
            item.state==MagnetQueueState.MANUAL->MANUAL
            else->OTHER
        }
        fun counts(items:List<MagnetQueueItem>):Map<MagnetQueueFilter,Int>{
            val grouped=items.groupingBy{category(it)}.eachCount()
            return entries.associateWith{if(it==ALL)items.size else grouped[it]?:0}
        }
        private fun prefs(context:Context)=context.applicationContext.getSharedPreferences("y115_magnet_queue_filter",Context.MODE_PRIVATE)
        fun read(context:Context,account:String):MagnetQueueFilter=
            if(account.isBlank())ALL else entries.firstOrNull{it.name==prefs(context).getString(account,null)}?:ALL
        fun save(context:Context,account:String,filter:MagnetQueueFilter){
            if(account.isNotBlank())prefs(context).edit().putString(account,filter.name).apply()
        }
    }
}
