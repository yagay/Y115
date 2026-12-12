package github.zerorooot.nap511.y115

internal object LtxArchivePolicy {
    const val MIN_BYTES=300L*1024*1024
    fun accepts(size:String,name:String,video:Boolean,minMb:Int=300):Boolean =
        (size.toLongOrNull()?:0L)>minMb.coerceIn(0,1000000).toLong()*1024*1024 && MagnetFilter.isVideo(name,video)
}
