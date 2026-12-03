package github.zerorooot.nap511.ui.activity.helper

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import github.zerorooot.nap511.R
import github.zerorooot.nap511.ui.adapter.VideoOptionAdapter
import github.zerorooot.nap511.ui.player.MyGSYVideoPlayer
import github.zerorooot.nap511.ui.viewmodel.VideoViewModel
import github.zerorooot.nap511.y115.QualityPolicy
import github.zerorooot.nap511.y115.UnifiedLog
import androidx.recyclerview.widget.RecyclerView
import tv.danmaku.ijk.media.exo2.Exo2PlayerManager

/** Actual supported Media3 video tracks; no guessed resolution or server URL rewriting. */
@OptIn(UnstableApi::class)
class VideoQualityController(private val view:MyGSYVideoPlayer,private val vm:VideoViewModel){
    private data class Choice(val group:Tracks.Group,val index:Int,val format:QualityPolicy.Format)
    private var ready=false
    private var selectedHeight:Int?=null
    private var openAfterSwitch=false
    private var lastApplied:TrackSelectionOverride?=null
    private var lastPlayer:ExoPlayer?=null
    private var lastLabel=""
    private var rows=listOf<String>()
    private var choices=listOf<Choice>()
    private var lastSource=""
    private val adapter=VideoOptionAdapter(emptyList(),-1){index,_->
        if(index==rows.lastIndex && rows.lastOrNull()=="媒体信息 · 查看当前播放参数"){
            view.openDrawer(MyGSYVideoPlayer.DrawerType.MEDIA_INFO,"媒体信息")
            return@VideoOptionAdapter
        }
        when(index){
            0->{
                selectedHeight=null
                openAfterSwitch=false
                vm.selectPlaybackSource("original",view.currentPositionWhenPlaying)
                view.hideAllDrawers()
            }
            1->{
                if(source()!="transcode"){
                    selectedHeight=null
                    openAfterSwitch=true
                    vm.selectPlaybackSource("transcode",view.currentPositionWhenPlaying)
                    view.hideAllDrawers()
                }else{
                    selectedHeight=null
                    lastApplied=null
                    refresh()
                    view.hideAllDrawers()
                }
            }
            else->{
                val choice=choices.getOrNull(index-2)
                if(choice!=null&&source()=="transcode"&&ready){
                    selectedHeight=choice.format.resolution
                    lastApplied=null
                    refresh()
                    view.hideAllDrawers()
                }
            }
        }
    }
    private fun player():ExoPlayer?=(view.gsyVideoManager.player as? Exo2PlayerManager)?.mediaPlayer as? ExoPlayer
    private fun source()=vm.uiState.value.videoInfo?.sourceMode.orEmpty()
    fun show(rv:RecyclerView){
        refresh()
        updateRows()
        rv.adapter=adapter
    }
    fun beforeSourceChange(episode:Boolean){
        ready=false;lastApplied=null;lastPlayer=null;choices=emptyList()
        if(episode){selectedHeight=null;openAfterSwitch=false}
        // The old decoder's tracks must not be shown during a new source load.
        view.setQualityText("画质")
        updateRows()
    }
    fun prepared(){
        ready=true
        refresh()
    }
    fun refresh(){
        if(!ready)return
        val p=player()?:return
        if(p!==lastPlayer){lastPlayer=p;lastApplied=null}
        val source=source()
        if(source!=lastSource){lastSource=source;lastLabel=""}
        val format=p.videoFormat
        val actual=if(format!=null)QualityPolicy.Format(format.width,format.height,format.bitrate).resolution else 0
        val label=if(source=="original")"原画" else QualityPolicy.label(actual)
        view.setQualityText(label)
        val diagnostic=source+":"+actual+":"+(format?.bitrate?:-1)
        if(diagnostic!=lastLabel){
            lastLabel=diagnostic
            UnifiedLog.event("player",if(source=="original")"original_resolution" else "transcode_resolution",code=actual)
            if(format!=null&&format.bitrate>0)UnifiedLog.event("player","video_bitrate",code=format.bitrate)
        }
        if(source=="transcode"){
            choices=QualityPolicy.choices(p.currentTracks.groups.filter{it.type==C.TRACK_TYPE_VIDEO}.flatMap{group->
                (0 until group.length).filter{group.isTrackSupported(it)}.map{index->
                    val f=group.getTrackFormat(index)
                    Choice(group,index,QualityPolicy.Format(f.width,f.height,f.bitrate))
                }
            }){it.format}
            val chosen=if(selectedHeight==null)choices.firstOrNull() else choices.firstOrNull{it.format.resolution==selectedHeight}
            if(chosen!=null){
                val override=TrackSelectionOverride(chosen.group.mediaTrackGroup,chosen.index)
                if(override!=lastApplied){
                    val parameters=p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                        .setOverrideForType(override).build()
                    p.trackSelectionParameters=parameters
                    lastApplied=override
                    UnifiedLog.event("player","quality_selected",code=chosen.format.resolution)
                }
            }
            if(openAfterSwitch&&choices.isNotEmpty()){
                openAfterSwitch=false
                if(view.currentDrawerType!=MyGSYVideoPlayer.DrawerType.QUALITY)view.openDrawer(MyGSYVideoPlayer.DrawerType.QUALITY,"视频画质")
            }
        }else choices=emptyList()
        updateRows()
    }
    private fun updateRows(){
        val next=listOf("原画（原始文件）",if(source()=="transcode")"最高可用转码画质" else "转码 · 加载可用画质")+
            choices.map{QualityPolicy.label(it.format.resolution)}+listOf("媒体信息 · 查看当前播放参数")
        val index=when{
            source()=="original"->0
            source()=="transcode"&&selectedHeight==null->1
            source()=="transcode"->choices.indexOfFirst{it.format.resolution==selectedHeight}.let{if(it<0)-1 else it+2}
            else->-1
        }
        if(rows!=next){rows=next;adapter.updateData(rows,index)}else adapter.updateSelectedIndex(index)
    }
}
