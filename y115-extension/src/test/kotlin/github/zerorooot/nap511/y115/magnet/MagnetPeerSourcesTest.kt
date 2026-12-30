package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Test

class MagnetPeerSourcesTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"
    private val prefix = "magnet:?xt=urn:btih:$hash"

    @Test fun retainsTrackerQueriesAndDirectPeerAddresses() {
        val sources = MagnetPeerSources.from(
            "$prefix&TR=https%3A%2F%2Ftracker.example%2Fa%3Fkey%3Dx%2By%26tag%3Dz" +
                "&tr=udp://tracker.example:6969/a&tr=udp://tracker.example:6969/a" +
                "&x.pe=192.0.2.1:6881&x.pe=%5B2001%3Adb8%3A%3A1%5D%3A6882&x.pe=peer.example:6883",
        )
        assertEquals(
            listOf("https://tracker.example/a?key=x+y&tag=z", "udp://tracker.example:6969/a"),
            sources.trackers,
        )
        assertEquals(
            listOf(
                MagnetPeerSources.Peer("192.0.2.1", 6881),
                MagnetPeerSources.Peer("2001:db8::1", 6882),
                MagnetPeerSources.Peer("peer.example", 6883),
            ),
            sources.peers,
        )
        assertEquals(
            "$prefix&tr=https%3A%2F%2Ftracker.example%2Fa%3Fkey%3Dx%2By%26tag%3Dz" +
                "&tr=udp%3A%2F%2Ftracker.example%3A6969%2Fa&x.pe=192.0.2.1:6881&x.pe=[2001:db8::1]:6882",
            sources.metadataUri(hash, listOf("192.0.2.1:6881", "[2001:db8::1]:6882")),
        )
    }

    @Test fun malformedAndUnrelatedParametersKeepTheDhtOnlyPath() {
        val sources = MagnetPeerSources.from(
            "$prefix&tr=%ZZ&tr=file:///tmp/a&x.pe=peer.example:70000&x.pe=peer.example:1/path" +
                "&ws=https://seed.example/file&dn=Example&xt=urn:btih:other",
        )
        assertEquals(emptyList<String>(), sources.trackers)
        assertEquals(emptyList<MagnetPeerSources.Peer>(), sources.peers)
        assertEquals(prefix, sources.metadataUri(hash, emptyList()))
    }
}
