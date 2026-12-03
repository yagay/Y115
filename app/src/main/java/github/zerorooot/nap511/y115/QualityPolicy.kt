package github.zerorooot.nap511.y115

object QualityPolicy {
    data class Format(val width:Int,val height:Int,val bitrate:Int){
        val resolution:Int get()=if(width>0&&height>0)minOf(width,height) else 0
    }
    fun <T> choices(items:List<T>,format:(T)->Format):List<T> =
        items.filter{format(it).resolution>0}.sortedWith(compareByDescending<T>{format(it).resolution}
            .thenByDescending{format(it).bitrate}.thenByDescending{maxOf(format(it).width,format(it).height)})
            .distinctBy{format(it).resolution}
    fun label(resolution:Int)=if(resolution>0)"${resolution}P" else "转码"
}
