package github.zerorooot.nap511.y115

import org.libtorrent4j.AlertListener
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.DhtOutgoingGetPeersAlert
import org.libtorrent4j.alerts.DhtReplyAlert
import org.libtorrent4j.alerts.PeerLogAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TrackerReplyAlert
import java.util.concurrent.atomic.AtomicInteger

/** Collect libtorrent alerts synchronously, retaining only counters for this torrent attempt. */
internal class DhtLookupDiagnostics(private val hash: String) : AlertListener {
    private val id = nextId.incrementAndGet()
    private val counts = events.associateWith { 0 }.toMutableMap()

    override fun types(): IntArray = alertTypes

    @Synchronized
    override fun alert(alert: Alert<*>) {
        if (alert is DhtOutgoingGetPeersAlert) {
            if (alert.infoHash().toHex().equals(hash, ignoreCase = true)) count("dht_queries")
            return
        }
        if (alert !is TorrentAlert<*>) return
        val handle = alert.handle()
        if (!handle.isValid || !handle.infoHash().toHex().equals(hash, ignoreCase = true)) return
        when (alert.type()) {
            AlertType.DHT_REPLY -> count("dht_peers_reported", (alert as DhtReplyAlert).numPeers())
            AlertType.TRACKER_REPLY -> count("tracker_peers_reported", (alert as TrackerReplyAlert).numPeers())
            AlertType.TRACKER_ERROR -> count("tracker_errors")
            AlertType.PEER_CONNECT -> count("peer_connections")
            AlertType.PEER_DISCONNECTED -> count("peer_disconnects")
            AlertType.PEER_ERROR -> count("peer_errors")
            AlertType.METADATA_RECEIVED -> count("metadata_received")
            AlertType.METADATA_FAILED -> count("metadata_failed")
            AlertType.PEER_LOG -> inspectPeerLog(alert as PeerLogAlert)
            else -> Unit
        }
    }

    private fun inspectPeerLog(alert: PeerLogAlert) {
        val incoming = alert.direction() == PeerLogAlert.Direction.INCOMING_MESSAGE
        when (alert.eventType()) {
            "EXTENDED_HANDSHAKE" -> if (incoming) {
                count("extension_handshakes")
                if (metadataExtension.containsMatchIn(alert.logMessage())) count("ut_metadata_advertisements")
            }
            "UT_METADATA" -> when {
                incoming && alert.logMessage().startsWith("type: 1 piece:") -> count("ut_metadata_blocks")
                incoming && alert.logMessage().startsWith("type: 2 piece:") -> count("ut_metadata_rejections")
                alert.direction() == PeerLogAlert.Direction.OUTGOING_MESSAGE &&
                    alert.logMessage().startsWith("type: 0 (request) piece:") -> count("ut_metadata_requests")
            }
        }
    }

    private fun count(event: String, amount: Int = 1) {
        counts[event] = counts.getValue(event) + amount.coerceAtLeast(0)
    }

    fun begin(attempt: Int, trackers: Int, directPeers: Int) {
        event("attempt", attempt)
        event("trackers", trackers)
        event("direct_peers", directPeers)
    }

    @Synchronized
    fun finish(elapsed: Long) {
        for ((name, total) in counts) event(name, total)
        UnifiedLog.event("magnet_dht_lookup", "lookup_${id}_finished", elapsed = elapsed)
    }

    private fun event(name: String, total: Int) {
        UnifiedLog.event("magnet_dht_lookup", "lookup_${id}_$name", code = total)
    }

    companion object {
        private val nextId = AtomicInteger()
        private val metadataExtension = Regex("""['"]ut_metadata['"]\s*:\s*[1-9]\d*""")
        private val alertTypes = listOf(
            AlertType.DHT_OUTGOING_GET_PEERS, AlertType.DHT_REPLY,
            AlertType.TRACKER_REPLY, AlertType.TRACKER_ERROR,
            AlertType.PEER_CONNECT, AlertType.PEER_DISCONNECTED, AlertType.PEER_ERROR, AlertType.PEER_LOG,
            AlertType.METADATA_RECEIVED, AlertType.METADATA_FAILED,
        ).map { it.swig() }.toIntArray()
        private val events = listOf(
            "dht_queries", "dht_peers_reported", "tracker_peers_reported", "tracker_errors",
            "peer_connections", "peer_disconnects", "peer_errors", "extension_handshakes",
            "ut_metadata_advertisements", "ut_metadata_requests", "ut_metadata_blocks", "ut_metadata_rejections",
            "metadata_received", "metadata_failed",
        )
    }
}
