package github.zerorooot.nap511.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.ProgressBar
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import coil.load
import coil.dispose
import coil.imageLoader
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.util.getCoilCacheUrl
import github.zerorooot.nap511.y115.UnifiedLog
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Visible episode rows reuse cloud-list thumbnail cache, then request only missing metadata. */
class VideoEpisodeAdapter(
    private var videos:List<VideoBean>,
    private var selectedIndex:Int,
    private val requestCover:(String,Boolean)->Unit,
    private val onSelected:(Int)->Unit
):RecyclerView.Adapter<VideoEpisodeAdapter.Holder>(){
    class Holder(view:View):RecyclerView.ViewHolder(view){
        val cover:ImageView=view.findViewById(R.id.episode_cover)
        val name:TextView=view.findViewById(R.id.episode_name)
        val info:TextView=view.findViewById(R.id.episode_info)
        val playing:View=view.findViewById(R.id.episode_playing)
        val progress:ProgressBar=view.findViewById(R.id.episode_progress)
        val position:TextView=view.findViewById(R.id.episode_position)
        var boundCover:String?=null
    }
    override fun onCreateViewHolder(parent:ViewGroup,viewType:Int)=Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_video_episode,parent,false))
    override fun getItemCount()=videos.size
    private fun clock(seconds:Long):String {
        val n=seconds.coerceAtLeast(0)
        return if(n>=3600) "%d:%02d:%02d".format(java.util.Locale.ROOT,n/3600,n/60%60,n%60)
            else "%02d:%02d".format(java.util.Locale.ROOT,n/60,n%60)
    }
    override fun onBindViewHolder(holder:Holder,position:Int){
        val item=videos[position]
        val selected=position==selectedIndex
        holder.name.text=item.name.ifBlank{"第 "+(position+1)+" 集"}
        holder.info.text=listOfNotNull("P"+(position+1),item.time.takeIf{it.isNotBlank()}?:item.totalSeconds.takeIf{it>0}?.let{clock(it)},
            if(item.isStar)"★" else null).joinToString("  ·  ")
        holder.playing.visibility=if(selected)View.VISIBLE else View.INVISIBLE
        holder.itemView.setBackgroundColor(if(selected)0x3342A5F5 else 0x00000000)
        holder.name.setTextColor(if(selected)0xFF8CC8FF.toInt() else 0xFFF1F1F1.toInt())
        val seconds=item.currentDuration.toLong().coerceAtLeast(0)
        val total=item.totalSeconds
        val percent=if(total>0)(seconds.toDouble()/total*100).toInt().coerceIn(0,100) else 0
        holder.progress.visibility=if(seconds>0&&total>0)View.VISIBLE else View.GONE
        holder.progress.progress=percent
        holder.position.visibility=if(seconds>0)View.VISIBLE else View.GONE
        holder.position.text=if(total>0&&percent>=100)"已播放完毕" else
            "已播放 "+clock(seconds)+(if(total>0)" · "+percent+"%" else "")
        val generated=github.zerorooot.nap511.y115.EpisodeFrameCache.find(holder.cover.context,item)
        val coverKey=item.pickCode+"|"+item.fileId+"|"+item.thumbUrl.orEmpty()+"|"+generated?.absolutePath.orEmpty()
        if(holder.boundCover!=coverKey){
            holder.boundCover=coverKey
            holder.cover.dispose()
            holder.cover.setImageResource(R.drawable.ic_episode_video)
            val cached=getCoilCacheUrl(holder.cover.context.imageLoader,item.fileId)
            val raw=item.thumbUrl.orEmpty().trim().let{if(it.startsWith("//"))"https:"+it else it}
            val url=raw.toHttpUrlOrNull()
            // Existing cloud file thumbnails can be HTTP or protocol-relative; try HTTPS instead.
            val remote=url?.let{if(it.isHttps)it.toString() else it.newBuilder().scheme("https").build().toString()}
            val data=generated?:cached?.let{java.io.File(it)}?:remote
            if(data!=null){
                holder.cover.load(data){
                    size(180,108)
                    if(generated==null&&item.fileId.isNotBlank()){
                        memoryCacheKey(item.fileId)
                        diskCacheKey(item.fileId)
                    }
                    placeholder(R.drawable.ic_episode_video)
                    error(R.drawable.ic_episode_video)
                    crossfade(false)
                    listener(onSuccess={_,_->UnifiedLog.event("episode","cover_loaded")},
                        onError={_,_->
                            if(holder.boundCover==coverKey){
                                UnifiedLog.event("episode","cover_failed")
                                requestCover(item.pickCode,true)
                            }
                        })
                }
            }else{
                UnifiedLog.event("episode","cover_missing")
                requestCover(item.pickCode,false)
            }
        }
        holder.itemView.setOnClickListener{
            val index=holder.bindingAdapterPosition
            if(index!=RecyclerView.NO_POSITION&&index in videos.indices)onSelected(index)
        }
    }
    override fun onViewRecycled(holder:Holder){
        holder.boundCover=null
        holder.cover.dispose()
        holder.cover.setImageResource(R.drawable.ic_episode_video)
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
