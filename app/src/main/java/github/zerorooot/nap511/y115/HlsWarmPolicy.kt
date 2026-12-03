package github.zerorooot.nap511.y115

import java.net.URI
import java.util.Locale

/** Conservative VOD transport-stream discovery. Unsupported playlist features use normal playback. */
object HlsWarmPolicy {
    const val MANIFEST_LIMIT=256*1024
    const val SEGMENT_LIMIT=4*1024*1024
    sealed interface Plan {
        data class Variant(val uri:String):Plan
        data class Segment(val uri:String):Plan
    }
    fun sameOrigin(base:String,relative:String):String?=runCatching{
        val origin=URI(base)
        val target=origin.resolve(relative)
        fun port(u:URI)=if(u.port==-1)443 else u.port
        target.takeIf{origin.scheme.equals("https",true)&&it.scheme.equals("https",true)&&
            origin.host!=null&&it.host.equals(origin.host,true)&&port(it)==port(origin)&&
            it.userInfo==null&&it.fragment==null}?.toASCIIString()
    }.getOrNull()
    fun plan(base:String,manifest:String):Plan? {
        if(manifest.length>MANIFEST_LIMIT)return null
        val lines=manifest.trimStart('\uFEFF').lineSequence().map{it.trim()}.filter{it.isNotEmpty()}.toList()
        if(lines.firstOrNull()!="#EXTM3U"||lines.size>12000)return null
        val blocked=listOf("#EXT-X-KEY:","#EXT-X-SESSION-KEY:","#EXT-X-BYTERANGE:","#EXT-X-MAP:",
            "#EXT-X-PART:","#EXT-X-PRELOAD-HINT:","#EXT-X-SKIP:","#EXT-X-MEDIA:",
            "#EXT-X-I-FRAME-STREAM-INF:","#EXT-X-DEFINE:")
        if(lines.any{line->blocked.any{line.startsWith(it)}})return null
        val variants=lines.indices.filter{lines[it].startsWith("#EXT-X-STREAM-INF:")}
        if(variants.isNotEmpty()){
            if(variants.size>16||lines.any{it.startsWith("#EXTINF:")})return null
            val chosen=variants.mapNotNull{i->
                val attrs=lines[i].substringAfter(':')
                val bw=Regex("(?:^|,)BANDWIDTH=([0-9]+)(?:,|$)").find(attrs)?.groupValues?.get(1)?.toLongOrNull()
                    ?:return@mapNotNull null
                val uri=lines.getOrNull(i+1)?.takeUnless{it.startsWith("#")}?:return@mapNotNull null
                bw to uri
            }.maxByOrNull{it.first}?:return null
            return sameOrigin(base,chosen.second)?.let{Plan.Variant(it)}
        }
        if(lines.lastOrNull()!="#EXT-X-ENDLIST")return null
        val first=lines.indexOfFirst{it.startsWith("#EXTINF:")}
        if(first<0)return null
        val segment=lines.drop(first+1).firstOrNull{!it.startsWith("#")}?:return null
        return sameOrigin(base,segment)?.let{Plan.Segment(it)}
    }
    fun transportStream(bytes:ByteArray):Boolean =
        bytes.size>=188*3&&bytes.size<=SEGMENT_LIMIT&&bytes.size%188==0&&
            (0 until bytes.size step 188).all{bytes[it].toInt() and 255==0x47}
    /** No heuristic freshness: a response must explicitly permit reuse. */
    fun freshness(cacheControl:String?,age:Long,elapsed:Long):Long {
        if(age<0||elapsed<0)return 0
        val directives=cacheControl.orEmpty().split(',').map{it.trim().lowercase(Locale.ROOT)}
        if(directives.any{it.substringBefore('=') in setOf("no-store","no-cache")})return 0
        val max=directives.filter{it.startsWith("max-age=")}
        if(max.size!=1)return 0
        val seconds=max.single().substringAfter('=').trim('"').toLongOrNull()?.takeIf{it in 1..31536000}?:return 0
        return (seconds*1000L-age.coerceAtMost(31536000)*1000L-elapsed).coerceIn(0,30000)
    }
}
