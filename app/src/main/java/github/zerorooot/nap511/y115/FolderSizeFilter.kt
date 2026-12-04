package github.zerorooot.nap511.y115

/** Display-only size filter. Preserve directory navigation and raw pagination counts. */
object FolderSizeFilter {
    const val MAX_MIB=500
    fun normalize(value:Int)=value.coerceIn(0,MAX_MIB)
    fun visible(folder:Boolean,bytes:String,minimum:Int):Boolean =
        folder||normalize(minimum)==0||(bytes.toLongOrNull()?:-1L)>=normalize(minimum)*1048576L
}
