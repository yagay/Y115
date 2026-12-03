package github.zerorooot.nap511.y115

/** Only verified identity-encoded byte ranges of a single strong entity may be joined. */
object PrefixPolicy {
    const val LIMIT=2*1024*1024
    data class Range(val start:Long,val end:Long,val total:Long)
    fun range(value:String?):Range? {
        val match=Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(value.orEmpty())?:return null
        val a=match.groupValues[1].toLongOrNull()?:return null
        val b=match.groupValues[2].toLongOrNull()?:return null
        val t=match.groupValues[3].toLongOrNull()?:return null
        return if(a<=b&&b<t)Range(a,b,t) else null
    }
    fun initial(status:Int,range:String?,etag:String?,encoding:String?,contentType:String?):Range? {
        if(status!=206||DownloadRangePolicy.strongTag(etag)==null||!identity(encoding))return null
        val type=contentType.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
        if(!type.startsWith("video/")&&type!="application/octet-stream"&&type!="binary/octet-stream")return null
        val r=range(range)?:return null
        return r.takeIf{it.start==0L&&it.end==minOf(it.total,LIMIT.toLong())-1L&&it.total>it.end+1L}
    }
    fun identity(value:String?)=value.isNullOrBlank()||value.equals("identity",true)
    fun join(range:String?,tag:String?,encoding:String?,expectedTag:String,total:Long,offset:Long,length:Long):Boolean {
        val r=range(range)?:return false
        if(tag!=expectedTag||DownloadRangePolicy.strongTag(tag)==null||!identity(encoding)||r.start!=offset||r.total!=total)return false
        val available=total-offset
        val needed=if(length<0)available else minOf(length,available)
        return needed>0&&r.end-r.start+1==needed
    }
    fun cachedBytes(position:Long,length:Long,prefixSize:Int,total:Long):Int {
        if(position<0||position>=prefixSize||total<=prefixSize||length==0L)return 0
        val n=prefixSize-position
        // Fully cached requests bypass the optimization: validate the entity at every splice.
        return if(length>=0&&length<=n)0 else n.toInt()
    }
}
