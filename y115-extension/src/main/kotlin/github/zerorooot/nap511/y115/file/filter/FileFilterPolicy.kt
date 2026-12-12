package github.zerorooot.nap511.y115

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

data class FileFilterState(val type:Int=0,val minimum:Int=0,val maximum:Int=0,val recursive:Boolean=false){
    val valid get()=type in 0..7&&FolderSizeFilter.valid(minimum,maximum)&&(type!=7||minimum==0&&maximum==0)
    val active get()=recursive||type!=0||minimum>0||maximum>0
    // Folders remain navigable when file filters are active, but bulk operations
    // must only select matching files (except explicit folder-only mode).
    val filesOnlySelection get()=type in 1..6||minimum>0||maximum>0
    // Size-limited queries prioritize small files, without changing display sorting.
    val preferSmallFiles get()=type!=7&&minimum==0&&maximum>0
    val sizeBounded get()=valid&&type!=7&&(minimum>0||maximum>0)
    val minimumBytes:Long? get()=minimum.takeIf{it>0}?.let{it*1048576L}
    val maximumBytes:Long? get()=maximum.takeIf{it>0}?.let{it*1048576L}
    val serverFileType:Int? get()=type.takeIf{it in 1..6}?:if(recursive)99 else null
    /** Maximum (including two-sided ranges): ascending. Minimum only: descending. */
    val sizeQueryAscending:Boolean? get()=if(sizeBounded)maximum>0 else null
    fun label()=listOfNotNull(FileFilterPolicy.name(type).takeIf{type!=0},
        FolderSizeFilter.label(minimum,maximum).takeIf{minimum>0||maximum>0}, "包含子文件夹".takeIf{recursive}).joinToString(" · ").ifBlank{"不限"}
}
object FileFilterPolicy{
    val types=listOf(0 to "全部",7 to "文件夹",4 to "视频",3 to "音频",2 to "图片",1 to "文档",6 to "软件",5 to "压缩")
    val presets=listOf(FileFilterState(),FileFilterState(minimum=100),FileFilterState(minimum=500),
        FileFilterState(minimum=1024),FileFilterState(minimum=1024,maximum=5120),FileFilterState(minimum=5120))
    fun name(type:Int)=types.firstOrNull{it.first==type}?.second?:"全部"
    private val images="gif jpg png jpeg bmp tif tiff svg pic heic dng webp avif".split(" ").toSet()
    private val audio="mp3 wma wav midi flac ram ra mid aac m4a ape au ogg aif aiff snd voc mpa cda tta tak mpc opus dts awb m3u m3u8".split(" ").toSet()
    private val docs="doc docx xls xlsx xlsm pdf ppt pptx wps dps et mdb reg txt rtf lrc sub srt ass ssa idx odt ods odp chm csv xml md json html htm log py js java kt c cpp h sh css epub mobi azw3".split(" ").toSet()
    private val software="apk apks xapk exe msi deb rpm dmg pkg appx msix iso".split(" ").toSet()
    private val archives="rar tar gz 7z zip part jar bz2 xz tgz zst".split(" ").toSet()
    fun matches(state:FileFilterState,folder:Boolean,name:String,ico:String,video:Boolean,bytes:String):Boolean{
        if(!state.valid)return false
        if(folder)return true
        if(state.type==7)return false
        val ext=ico.ifBlank{name.substringAfterLast('.', "")}.lowercase(Locale.ROOT)
        val fileExt=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        fun inSet(values:Set<String>)=ext in values||fileExt in values
        val matchesType=when(state.type){
            0->true;1->inSet(docs);2->inSet(images);3->inSet(audio)&&!video
            4->MagnetFilter.isVideo(name,video)||MagnetFilter.isVideo("x."+ext)
            5->inSet(archives);6->inSet(software);else->false
        }
        return matchesType&&FolderSizeFilter.visible(false,bytes,state.minimum,state.maximum)
    }
    fun parseSize(text:String,gb:Boolean):Int?{
        if(text.isBlank())return 0
        if(!text.matches(Regex("[0-9]+(\\.[0-9]{0,10})?"))||text.length>24)return null
        return runCatching{
            val n=BigDecimal(text).multiply(if(gb)BigDecimal(1024)else BigDecimal.ONE)
            if(n.signum()<0||n>BigDecimal(Int.MAX_VALUE))null
            else n.setScale(0,RoundingMode.HALF_UP).intValueExact().takeIf{it>0||n.signum()==0}
        }.getOrNull()
    }
    fun formatSize(mib:Int,gb:Boolean):String=if(mib==0)"" else if(gb)
        BigDecimal(mib).divide(BigDecimal(1024)).stripTrailingZeros().toPlainString() else mib.toString()
}
data class FileSearchRecord(val keyword:String,val filter:FileFilterState)
object FileHistoryPolicy{
    fun <T> recent(existing:List<T>,entry:T,limit:Int):List<T> =(listOf(entry)+existing.filterNot{it==entry}).take(limit)
}

/** Early termination is conditional, never inferred from one nonmatching row.
 * The caller supplies the unmodified server sequence, including prior pages,
 * excluding navigation folders. Unknown sizes and pinned files invalidate proof. */
data class SizeBoundaryDecision(val ordered:Boolean,val reached:Boolean)
object SizeBoundaryPolicy{
    fun evaluate(filter:FileFilterState,orderConfirmed:Boolean,sizes:List<Long?>):SizeBoundaryDecision{
        val ascending=filter.sizeQueryAscending?:return SizeBoundaryDecision(false,false)
        if(!orderConfirmed||sizes.isEmpty()||sizes.any{it==null||it<0})return SizeBoundaryDecision(false,false)
        val values=sizes.filterNotNull()
        val ordered=values.zipWithNext().all{(a,b)->if(ascending)a<=b else a>=b}
        if(!ordered)return SizeBoundaryDecision(false,false)
        val last=values.last()
        val reached=if(ascending)last>filter.maximum*1048576L else last<filter.minimum*1048576L
        return SizeBoundaryDecision(true,reached)
    }
}


/** Display progress is separate from the physical pagination cursor and the server's count. */
data class FilterPageProgress(val scanned:Int,val newMatches:Int?=null,val duplicatePage:Boolean=false)
object FilterPagePolicy {
    fun newIds(previous:Collection<String>,incoming:Collection<String>):Set<String>{
        val seen=previous.toHashSet()
        return incoming.filter{it.isNotBlank()&&it !in seen}.toSet()
    }
    fun repeated(previous:Collection<String>,incoming:Collection<String>):Boolean =
        incoming.isNotEmpty()&&newIds(previous,incoming).isEmpty()
    fun firstNewIndex(visible:List<String>,previous:Collection<String>,eligible:Collection<String>):Int{
        val added=newIds(previous,eligible)
        return visible.indexOfFirst{it in added}
    }
}
