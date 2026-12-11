package github.zerorooot.nap511.y115

/** Display-only inclusive size bounds in MiB. Zero disables either bound independently. */
object FolderSizeFilter {
    const val MAX_MIB=Int.MAX_VALUE
    fun normalize(value:Int)=value.coerceAtLeast(0)
    fun valid(minimum:Int,maximum:Int):Boolean =
        minimum>=0&&maximum>=0&&(maximum==0||minimum<=maximum)
    fun visible(folder:Boolean,bytes:String,minimum:Int,maximum:Int=0):Boolean {
        if(folder)return true
        val min=normalize(minimum)
        val max=normalize(maximum)
        if(min==0&&max==0)return true
        if(!valid(min,max))return false
        val size=bytes.toLongOrNull()?.takeIf{it>=0L}?:return false
        return (min==0||size>=min*1048576L)&&(max==0||size<=max*1048576L)
    }
    fun label(minimum:Int,maximum:Int):String=when {
        minimum>0&&maximum>0 -> "大小：$minimum–$maximum MB"
        minimum>0 -> "大小 ≥ $minimum MB"
        maximum>0 -> "大小 ≤ $maximum MB"
        else -> "不限大小"
    }
}
