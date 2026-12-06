package github.zerorooot.nap511.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.graphics.Bitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import github.zerorooot.nap511.ui.components.item.FileThumbnail
import github.zerorooot.nap511.ui.theme.Nap511Theme
import github.zerorooot.nap511.y115.ThumbnailPresentation
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.model.VideoBean

/** Visible episode rows reuse cloud-list thumbnail cache, then request only missing metadata. */
class VideoEpisodeAdapter(
    private var videos:List<VideoBean>,
    private var selectedIndex:Int,
    private val renderedFrame:(String)->Bitmap?,
    private val onSelected:(Int)->Unit
):RecyclerView.Adapter<VideoEpisodeAdapter.Holder>(){
    inner class Holder(view:View):RecyclerView.ViewHolder(view){
        val cover:ComposeView=view.findViewById(R.id.episode_cover)
        val bound=mutableStateOf<VideoBean?>(null)
        val attached=mutableStateOf(false)
        init{
            cover.id=View.generateViewId()
            cover.setContent{
                Nap511Theme(darkTheme=true){
                    if(attached.value)bound.value?.let{item->
                        FileThumbnail(iconRes=R.drawable.ic_episode_video,modifier=Modifier.fillMaxSize(),
                            thumbUrl=item.thumbUrl.orEmpty(),cacheKey=item.fileId,pickCode=item.pickCode,isVideo=true,
                            isStar=item.isStar,videoDuration=item.time.ifBlank{item.totalSeconds.takeIf{it>0}?.let{ThumbnailPresentation.clock(it)}.orEmpty()},
                            playProgress=ThumbnailPresentation.progress(item.currentDuration.toLong(),item.totalSeconds),
                            allowFrame=true,renderedFrame={renderedFrame(item.pickCode)})
                    }
                }
            }
        }
        val name:TextView=view.findViewById(R.id.episode_name)
        val info:TextView=view.findViewById(R.id.episode_info)
        val playing:View=view.findViewById(R.id.episode_playing)
        val position:TextView=view.findViewById(R.id.episode_position)
    }
    override fun onCreateViewHolder(parent:ViewGroup,viewType:Int)=Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_video_episode,parent,false))
    override fun getItemCount()=videos.size
    override fun onBindViewHolder(holder:Holder,position:Int){
        val item=videos[position]
        val selected=position==selectedIndex
        holder.name.text=item.name.ifBlank{"第 "+(position+1)+" 集"}
        holder.info.text=listOfNotNull("P"+(position+1),item.time.takeIf{it.isNotBlank()}?:item.totalSeconds.takeIf{it>0}?.let{ThumbnailPresentation.clock(it)},
            if(item.isStar)"★" else null).joinToString("  ·  ")
        holder.playing.visibility=if(selected)View.VISIBLE else View.INVISIBLE
        holder.itemView.setBackgroundColor(if(selected)0x3342A5F5 else 0x00000000)
        holder.name.setTextColor(if(selected)0xFF8CC8FF.toInt() else 0xFFF1F1F1.toInt())
        val seconds=item.currentDuration.toLong().coerceAtLeast(0)
        val total=item.totalSeconds
        val percent=(ThumbnailPresentation.progress(seconds,total)*100).toInt()
        holder.position.visibility=if(seconds>0)View.VISIBLE else View.GONE
        holder.position.text=if(total>0&&percent>=100)"已播放完毕" else
            "已播放 "+ThumbnailPresentation.clock(seconds)+(if(total>0)" · "+percent+"%" else "")
        holder.bound.value=item
        holder.itemView.setOnClickListener{
            val index=holder.bindingAdapterPosition
            if(index!=RecyclerView.NO_POSITION&&index in videos.indices)onSelected(index)
        }
    }
    override fun onViewAttachedToWindow(holder:Holder){
        super.onViewAttachedToWindow(holder)
        holder.attached.value=true
    }
    override fun onViewDetachedFromWindow(holder:Holder){
        holder.attached.value=false
        super.onViewDetachedFromWindow(holder)
    }
    override fun onViewRecycled(holder:Holder){
        holder.attached.value=false
        holder.bound.value=null
        super.onViewRecycled(holder)
    }
    fun updateSelectedIndex(index:Int){
        val old=selectedIndex
        if(old==index)return
        selectedIndex=index
        if(old in videos.indices)notifyItemChanged(old)
        if(index in videos.indices)notifyItemChanged(index)
    }
    fun updateData(next:List<VideoBean>,index:Int){
        if(videos==next){updateSelectedIndex(index);return}
        val old=videos
        val oldIndex=selectedIndex
        val result=DiffUtil.calculateDiff(object:DiffUtil.Callback(){
            override fun getOldListSize()=old.size
            override fun getNewListSize()=next.size
            override fun areItemsTheSame(a:Int,b:Int)=old[a].pickCode==next[b].pickCode&&old[a].fileId==next[b].fileId
            override fun areContentsTheSame(a:Int,b:Int)=old[a]==next[b]&&(a==oldIndex)==(b==index)
        },false)
        videos=next.toList();selectedIndex=index
        result.dispatchUpdatesTo(this)
    }
}
