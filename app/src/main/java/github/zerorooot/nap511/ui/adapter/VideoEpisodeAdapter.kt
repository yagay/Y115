package github.zerorooot.nap511.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.dispose
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.model.VideoBean
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Episode-only rows. Reuse existing file thumbnails; never resolve or download every video. */
class VideoEpisodeAdapter(
    private var videos:List<VideoBean>,
    private var selectedIndex:Int,
    private val onSelected:(Int)->Unit
):RecyclerView.Adapter<VideoEpisodeAdapter.Holder>(){
    class Holder(view:View):RecyclerView.ViewHolder(view){
        val cover:ImageView=view.findViewById(R.id.episode_cover)
        val name:TextView=view.findViewById(R.id.episode_name)
        val info:TextView=view.findViewById(R.id.episode_info)
        val playing:View=view.findViewById(R.id.episode_playing)
    }
    override fun onCreateViewHolder(parent:ViewGroup,viewType:Int)=Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_video_episode,parent,false))
    override fun getItemCount()=videos.size
    override fun onBindViewHolder(holder:Holder,position:Int){
        val item=videos[position]
        val selected=position==selectedIndex
        holder.name.text=item.name.ifBlank{"第 "+(position+1)+" 集"}
        holder.info.text=listOfNotNull("P"+(position+1),item.time.takeIf{it.isNotBlank()},
            if(item.isStar)"★" else null).joinToString("  ·  ")
        holder.playing.visibility=if(selected)View.VISIBLE else View.INVISIBLE
        holder.itemView.setBackgroundColor(if(selected)0x3342A5F5 else 0x00000000)
        holder.name.setTextColor(if(selected)0xFF8CC8FF.toInt() else 0xFFF1F1F1.toInt())
        holder.cover.dispose()
        holder.cover.setImageResource(R.drawable.ic_episode_video)
        val url=item.thumbUrl?.toHttpUrlOrNull()
        // Reuse only server-provided HTTPS thumbnails; no video stream decoding or credentials.
        if(url!=null&&url.isHttps){
            holder.cover.load(url.toString()){
                size(180,108)
                placeholder(R.drawable.ic_episode_video)
                error(R.drawable.ic_episode_video)
                fallback(R.drawable.ic_episode_video)
                crossfade(false)
            }
        }
        holder.itemView.setOnClickListener{
            val index=holder.bindingAdapterPosition
            if(index!=RecyclerView.NO_POSITION&&index in videos.indices)onSelected(index)
        }
    }
    override fun onViewRecycled(holder:Holder){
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
        videos=next.toList();selectedIndex=index
        notifyDataSetChanged()
    }
}
