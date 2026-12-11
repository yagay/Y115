package github.zerorooot.nap511.y115

import android.content.Context

/** Display-only mutually exclusive status groups. Never used for worker or deletion decisions. */
enum class MagnetQueueFilter(val label:String){
    ALL("全部"),
    ACTION("待确认"),
    LOCAL_EXISTING("本地已有"),
    DOWNLOADING("云下载/同步"),
    PARSING("解析中"),
    CLOUD("已有云资源"),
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
