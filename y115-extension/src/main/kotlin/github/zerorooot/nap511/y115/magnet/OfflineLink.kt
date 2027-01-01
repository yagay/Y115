package github.zerorooot.nap511.y115

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

enum class OfflineProtocol { MAGNET, ED2K, HTTP, HTTPS, FTP }
data class OfflineLink(val original:String,val protocol:OfflineProtocol,val key:String,val name:String?,val size:Long?=null){
    companion object {
        fun parse(value:String):OfflineLink? {
            var link=value.trim()
            if(link.matches(Regex("(?i)[0-9a-f]{40}|[a-z2-7]{32}")))link="magnet:?xt=urn:btih:"+link
            if(link.any{it.code<32})return null
            val scheme=link.substringBefore(':').lowercase(Locale.ROOT)
            if(scheme=="magnet"){
                val hash=MagnetIdentity.hash(link).takeIf{it.isNotBlank()}?:return null
                return OfflineLink(link,OfflineProtocol.MAGNET,"magnet:"+hash,MagnetIdentity.displayName(link))
            }
            if(scheme=="ed2k"){
                val fields=link.split('|')
                if(fields.size<6||!fields[0].equals("ed2k://",true)||!fields[1].equals("file",true)||fields.last()!="/"||
                    fields[2].isBlank())return null
                val size=fields[3].toLongOrNull()?.takeIf{it>=0}?:return null
                val hash=fields[4].lowercase(Locale.ROOT).takeIf{it.matches(Regex("[0-9a-f]{32}"))}?:return null
                // ED2K names are URI-escaped, not form-encoded: '+' is a literal plus.
                return OfflineLink(link,OfflineProtocol.ED2K,"ed2k:"+hash+":"+size,decode(fields[2]),size)
            }
            val protocol=when(scheme){"http"->OfflineProtocol.HTTP;"https"->OfflineProtocol.HTTPS;"ftp"->OfflineProtocol.FTP;else->return null}
            val uri=runCatching{URI(link)}.getOrNull()?:return null
            if(uri.host.isNullOrBlank())return null
            // Do not normalize path, query, credentials, signed parameters or case.
            val key=scheme+":"+link.substringAfter(':')
            return OfflineLink(link,protocol,key,uri.rawPath?.substringAfterLast('/')?.takeIf{it.isNotBlank()}?.let(::decode))
        }
        private fun decode(value:String)=runCatching{URLDecoder.decode(value.replace("+","%2B"),"UTF-8")}.getOrDefault(value)
    }
}
