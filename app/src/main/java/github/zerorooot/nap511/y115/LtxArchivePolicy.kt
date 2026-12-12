package github.zerorooot.nap511.y115

internal object LtxArchivePolicy {
    const val MIN_BYTES=300L*1024*1024
    fun accepts(size:String,name:String,video:Boolean):Boolean =
        (size.toLongOrNull()?:0L)>MIN_BYTES && MagnetFilter.isVideo(name,video)
}
