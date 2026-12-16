package github.zerorooot.nap511.y115

/** Display evidence only: never changes the info hash or uses a filename as a torrent identity. */
data class MagnetTitle(val name:String,val rank:Int)
data class MagnetTitleFile(val name:String,val size:Long,val video:Boolean)
object MagnetTitlePolicy{
    const val FALLBACK=0
    const val FILE=1
    const val LINK=2
    const val SEED=3
    const val CLOUD=4
    fun valid(hash:String,value:String?):String?{
        val name=value?.trim()?.replace(Regex("[\\p{Cc}\\p{Cf}]")," ")?.trim().orEmpty()
        if(name.isBlank()||name.startsWith("Y115-preview-",true)||name.startsWith("Y115-batch-",true)||name.startsWith("magnet:",true))return null
        val raw=name.removePrefix("磁力 ").trim()
        if(raw.equals(hash,true)||raw.length>=8&&hash.startsWith(raw,true)||raw.matches(Regex("[0-9a-fA-F]{40}")))return null
        return name.take(160)
    }
    fun metadataName(hash:String,seed:String?,files:()->List<MagnetTitleFile>):String?{
        valid(hash,seed)?.let{return it}
        val entries=files().map{
            val name=it.name.substringAfterLast('/').substringAfterLast('\\')
            it.copy(name=name,video=MagnetFilter.isVideo(name))
        }
        return choose(hash,files=entries).takeIf{it.rank==FILE}?.name
    }
    fun choose(hash:String,previous:MagnetTitle?=null,cloud:String?=null,seed:String?=null,
        link:String?=null,files:List<MagnetTitleFile> = emptyList()):MagnetTitle{
        val file=files.asSequence().filter{valid(hash,it.name)!=null}
            .sortedWith(compareByDescending<MagnetTitleFile>{it.video}.thenByDescending{it.size}.thenBy{it.name})
            .firstOrNull()?.name
        val candidates=listOfNotNull(
            valid(hash,cloud)?.let{MagnetTitle(it,CLOUD)},
            valid(hash,seed)?.let{MagnetTitle(it,SEED)},
            valid(hash,link)?.let{MagnetTitle(it,LINK)},
            previous?.let{p->valid(hash,p.name)?.let{MagnetTitle(it,p.rank.coerceIn(FILE,CLOUD))}},
            valid(hash,file)?.let{MagnetTitle(it,FILE)})
        return candidates.maxByOrNull{it.rank}?:MagnetTitle("磁力 "+hash.take(12),FALLBACK)
    }
    /** A detail header uses only names belonging to the current hash.
     * An inferred file name is explicitly labelled as such, not as a verified torrent name. */
    fun detailLabel(title:MagnetTitle):String=when(title.rank){
        FALLBACK->"磁力名称：尚未取得（"+title.name+"）"
        FILE->"参考文件名："+title.name
        else->"磁力名称："+title.name
    }
    fun refreshDue(waiting:Boolean,rank:Int,checks:Int,last:Long,now:Long):Boolean{
        if(!waiting&&(rank>=CLOUD||checks>=4))return false
        val delay=(15000L*(1L shl checks.coerceIn(0,8))).coerceAtMost(30*60*1000L)
        return last<=0L||now<last||now-last>=delay
    }
}
