package github.zerorooot.nap511.ui.activity.helper

import android.graphics.Color
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.RecyclerView
import github.zerorooot.nap511.ui.player.MyGSYVideoPlayer
import github.zerorooot.nap511.ui.viewmodel.VideoViewModel
import github.zerorooot.nap511.y115.MediaInfoPolicy as F
import github.zerorooot.nap511.y115.UnifiedLog
import tv.danmaku.ijk.media.exo2.Exo2PlayerManager

/** Input stream format from Media3, not cloud metadata or screen size.
 * Format bitrate and frame rate are declared values, not measured instantaneous rates.
 */
@OptIn(UnstableApi::class)
class VideoMediaInfoController(private val view:MyGSYVideoPlayer,private val vm:VideoViewModel){
    private data class Row(val label:String,val value:String)
    private val adapter=InfoAdapter()
    private var ready=false
    private var lastFormatKey=""
    private fun player():ExoPlayer?=(view.gsyVideoManager.player as? Exo2PlayerManager)?.mediaPlayer as? ExoPlayer
    fun beforeSourceChange(){
        ready=false;lastFormatKey=""
        if(view.currentDrawerType==MyGSYVideoPlayer.DrawerType.MEDIA_INFO)render(null)
    }
    fun prepared(){ready=true;refresh()}
    fun failed(){ready=false;lastFormatKey="";if(view.currentDrawerType==MyGSYVideoPlayer.DrawerType.MEDIA_INFO)render(null)}
    fun show(rv:RecyclerView){
        rv.adapter=adapter
        render(if(ready)player() else null)
    }
    fun refresh(){
        val p=if(ready)player() else null
        if(p!=null){
            val v=p.videoFormat;val a=p.audioFormat
            if(v!=null||a!=null){
                val source=vm.uiState.value.videoInfo?.sourceMode
                val key=listOf(source,v?.width,v?.height,v?.frameRate,v?.bitrate,v?.sampleMimeType,a?.sampleMimeType,a?.sampleRate,a?.channelCount,a?.bitrate).joinToString(":")
                if(key!=lastFormatKey){
                    lastFormatKey=key
                    UnifiedLog.event("media_info",if(source=="original")"source_original" else if(source=="transcode")"source_transcode" else "source_unknown")
                    if(v!=null){
                        if(v.width>0)UnifiedLog.event("media_info","video_width",code=v.width)
                        if(v.height>0)UnifiedLog.event("media_info","video_height",code=v.height)
                        if(v.frameRate.isFinite()&&v.frameRate>0)UnifiedLog.event("media_info","video_fps_x100",code=(v.frameRate*100).toInt())
                        if(v.bitrate>0)UnifiedLog.event("media_info","video_bitrate_bps",code=v.bitrate)
                        UnifiedLog.event("media_info","video_codec_"+F.codecId(v.sampleMimeType))
                    }
                    if(a!=null){
                        UnifiedLog.event("media_info","audio_codec_"+F.codecId(a.sampleMimeType))
                        if(a.sampleRate>0)UnifiedLog.event("media_info","audio_sample_rate_hz",code=a.sampleRate)
                        if(a.channelCount>0)UnifiedLog.event("media_info","audio_channels",code=a.channelCount)
                        if(a.bitrate>0)UnifiedLog.event("media_info","audio_bitrate_bps",code=a.bitrate)
                    }
                }
            }
        }
        if(view.currentDrawerType==MyGSYVideoPlayer.DrawerType.MEDIA_INFO)render(p)
    }
    private fun render(p:ExoPlayer?){
        val v=p?.videoFormat
        val a=p?.audioFormat
        val source=if(p==null)"尚未准备完成" else when(vm.uiState.value.videoInfo?.sourceMode){
            "original"->"原画 · 原始文件直链"
            "transcode"->"115 转码"
            else->F.UNKNOWN
        }
        val rows=listOf(
            Row("播放来源",source),
            Row("视频分辨率",v?.let{F.resolution(it.width,it.height)}?:F.UNKNOWN),
            Row("视频编码",v?.let{F.codec(it.sampleMimeType)}?:F.UNKNOWN),
            Row("标称帧率",v?.let{F.frameRate(it.frameRate)}?:F.UNKNOWN),
            Row("标称视频码率",v?.let{F.bitrate(it.bitrate)}?:F.UNKNOWN),
            Row("音频编码",a?.let{F.codec(it.sampleMimeType)}?:F.UNKNOWN),
            Row("音频采样率",a?.sampleRate?.takeIf{it>0}?.let{"$it Hz"}?:F.UNKNOWN),
            Row("音频声道",a?.channelCount?.takeIf{it>0}?.toString()?:F.UNKNOWN),
            Row("标称音频码率",a?.let{F.bitrate(it.bitrate)}?:F.UNKNOWN),
            Row("总时长",p?.let{F.time(it.duration)}?:F.UNKNOWN),
            Row("当前进度",p?.let{F.time(it.currentPosition)}?:F.UNKNOWN),
            Row("已缓冲时长",p?.let{F.time(it.totalBufferedDuration)}?:F.UNKNOWN),
            Row("播放速度",p?.playbackParameters?.speed?.let{F.decimal(it.toDouble())+"×"}?:F.UNKNOWN),
            Row("说明","读取当前媒体轨道；未知表示媒体未提供参数。码率、帧率为标称信息，不代表实时实测。")
        )
        adapter.update(rows)
    }
    private class InfoAdapter:RecyclerView.Adapter<InfoAdapter.Holder>(){
        private var rows=listOf<Row>()
        class Holder(val container:LinearLayout,val title:TextView,val value:TextView):RecyclerView.ViewHolder(container)
        override fun onCreateViewHolder(parent:ViewGroup,viewType:Int):Holder{
            val c=parent.context
            val d=c.resources.displayMetrics.density
            fun dp(n:Int)=(n*d+0.5f).toInt()
            val container=LinearLayout(c).apply{
                orientation=LinearLayout.VERTICAL
                layoutParams=RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(dp(12),dp(7),dp(12),dp(7))
            }
            val title=TextView(c).apply{textSize=12f;setTextColor(Color.parseColor("#B3FFFFFF"))}
            val value=TextView(c).apply{textSize=15f;setTextColor(Color.WHITE);setPadding(0,dp(2),0,0)}
            container.addView(title);container.addView(value)
            return Holder(container,title,value)
        }
        override fun getItemCount()=rows.size
        override fun onBindViewHolder(holder:Holder,position:Int){
            val row=rows[position];holder.title.text=row.label;holder.value.text=row.value
        }
        fun update(next:List<Row>){
            val old=rows;rows=next
            if(old.size!=next.size){notifyDataSetChanged();return}
            next.indices.filter{old[it]!=next[it]}.forEach{notifyItemChanged(it)}
        }
    }
}
