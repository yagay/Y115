package github.zerorooot.nap511.y115

object ThumbnailPresentation {
    fun progress(position:Long,total:Long):Float =
        if(position>0&&total>0)(position.toDouble()/total).coerceIn(0.0,1.0).toFloat() else 0f
    fun clock(seconds:Long):String {
        val n=seconds.coerceAtLeast(0)
        return if(n>=3600) "%d:%02d:%02d".format(java.util.Locale.ROOT,n/3600,n/60%60,n%60)
        else "%02d:%02d".format(java.util.Locale.ROOT,n/60,n%60)
    }
}

