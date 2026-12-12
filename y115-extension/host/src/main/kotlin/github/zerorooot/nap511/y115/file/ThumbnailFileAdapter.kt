package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.officialVideoLabel

/** Preserve the native 115 directory entry (u/current_time/play_long), independent of playback source. */
fun FileBean.toPlaybackItem(parent:String=categoryId.ifBlank{parentId})=VideoBean(
    pickCode=pickCode,fileId=fileId,name=name,time=playLongString,isStar=isStar,
    thumbUrl=photoThumb.takeIf{it.isNotBlank()},currentDuration=currentPlayTime,
    totalSeconds=playLong.toLong().coerceAtLeast(0),parentCid=parent,officialVideoLabel=officialVideoLabel)
