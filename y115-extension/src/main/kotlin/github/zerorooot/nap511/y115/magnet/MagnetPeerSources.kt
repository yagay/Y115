package github.zerorooot.nap511.y115

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** Select the peer-discovery parameters that are safe to pass to a metadata-only torrent. */
data class MagnetPeerSources(val trackers: List<String>, val peers: List<Peer>) {
    data class Peer(val host: String, val port: Int)

    fun metadataUri(hash: String, endpoints: List<String>): String = buildString {
        append("magnet:?xt=urn:btih:").append(hash)
        for (tracker in trackers) append("&tr=").append(URLEncoder.encode(tracker, "UTF-8"))
        // libtorrent parses x.pe as a literal socket address without URL-decoding it.
        for (endpoint in endpoints) append("&x.pe=").append(endpoint)
    }

    companion object {
        fun from(link: String): MagnetPeerSources {
            val trackers = linkedSetOf<String>()
            val peers = linkedSetOf<Peer>()
            for (parameter in link.substringAfter('?', "").split('&')) {
                val name = parameter.substringBefore('=').lowercase(Locale.ROOT)
                if (name != "tr" && name != "x.pe") continue
                val value = runCatching {
                    URLDecoder.decode(parameter.substringAfter('=', "").replace("+", "%2B"), "UTF-8")
                }.getOrNull() ?: continue
                val uri = runCatching { URI(if (name == "tr") value else "peer://$value") }.getOrNull()
                    ?: continue
                val host = uri.host?.removeSurrounding("[", "]") ?: continue
                if (name == "tr") {
                    if (uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https", "udp")) trackers.add(value)
                } else if (uri.port in 1..65535 && uri.rawUserInfo == null && uri.rawPath.isEmpty() &&
                    uri.rawQuery == null && uri.rawFragment == null) {
                    peers.add(Peer(host, uri.port))
                }
            }
            return MagnetPeerSources(trackers.toList(), peers.toList())
        }
    }
}
