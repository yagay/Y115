package github.zerorooot.nap511.y115

import java.net.URLDecoder
import java.util.Locale

/** Normalize a v1 magnet info hash (hex or base32), without resolving metadata. */
object MagnetIdentity {
    /** Only decoded display-name parameters count; never inspect trackers or the hash. */
    fun displayName(link:String):String? {
        if(!link.startsWith("magnet:?",ignoreCase=true))return null
        val names=link.substringAfter('?').split('&').mapNotNull { part ->
            val eq=part.indexOf('=')
            if(eq<=0||!part.substring(0,eq).equals("dn",true))return@mapNotNull null
            try{URLDecoder.decode(part.substring(eq+1),"UTF-8").trim().takeIf{it.isNotBlank()}}
            catch(_:IllegalArgumentException){null}
        }.distinct()
        return names.singleOrNull()
    }
    fun hash(link: String): String {
        if (!link.startsWith("magnet:?", ignoreCase = true)) return ""
        val raw = link.substringAfter('?').split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0 || !part.substring(0, eq).equals("xt", true)) return@mapNotNull null
            val value = try { URLDecoder.decode(part.substring(eq + 1), "UTF-8") } catch (_: IllegalArgumentException) { return@mapNotNull null }
            if (value.startsWith("urn:btih:", true)) value.substringAfterLast(':') else null
        }.firstOrNull()?.uppercase(Locale.ROOT) ?: return ""
        if (raw.matches(Regex("[0-9A-F]{40}"))) return raw.lowercase(Locale.ROOT)
        if (!raw.matches(Regex("[A-Z2-7]{32}"))) return ""
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var bits = 0
        var buffer = 0
        val bytes = ArrayList<Int>()
        for (ch in raw) {
            buffer = (buffer shl 5) or alphabet.indexOf(ch)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                bytes.add((buffer shr bits) and 255)
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
