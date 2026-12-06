package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.officialVideoLabel

/** Preserve the native 115 directory entry (u/current_time/play_long), independent of playback source. */
fun FileBean.toPlaybackItem(parent:String=categoryId.ifBlank{parentId})=VideoBean(
    pickCode=pickCode,fileId=fileId,name=name,time=playLongString,isStar=isStar,
    thumbUrl=photoThumb.takeIf{it.isNotBlank()},currentDuration=currentPlayTime,
    totalSeconds=playLong.toLong().coerceAtLeast(0),parentCid=parent,officialVideoLabel=officialVideoLabel)

object ThumbnailPresentation {
    fun progress(position:Long,total:Long):Float =
        if(position>0&&total>0)(position.toDouble()/total).coerceIn(0.0,1.0).toFloat() else 0f
    fun clock(seconds:Long):String {
        val n=seconds.coerceAtLeast(0)
        return if(n>=3600) "%d:%02d:%02d".format(java.util.Locale.ROOT,n/3600,n/60%60,n%60)
        else "%02d:%02d".format(java.util.Locale.ROOT,n/60,n%60)
    }
}

