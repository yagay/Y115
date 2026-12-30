package github.zerorooot.nap511.y115

import org.libtorrent4j.AlertListener
import org.libtorrent4j.Operation
import org.libtorrent4j.SessionManager
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.CloseReason
import org.libtorrent4j.alerts.DhtOutgoingGetPeersAlert
import org.libtorrent4j.alerts.DhtGetPeersReplyAlert
import org.libtorrent4j.alerts.DhtReplyAlert
import org.libtorrent4j.alerts.PeerLogAlert
import org.libtorrent4j.alerts.PeerAlert
import org.libtorrent4j.alerts.PeerDisconnectedAlert
import org.libtorrent4j.alerts.PeerErrorAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TrackerReplyAlert
import org.libtorrent4j.swig.peer_info
import org.libtorrent4j.swig.settings_pack
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Observe one metadata fetch and queue fresh, torrent-local peer candidates. */
internal class DhtLookupDiagnostics(private val hash: String) : AlertListener {
    private val id = nextId.incrementAndGet()
    private val counts = events.associateWith { 0 }.toMutableMap()
    private val closeCounts = mutableMapOf<String, Int>()
    private val blocks = MagnetMetadataBlocks()
    private val metadataPeers = mutableSetOf<String>()
    private val triedPeers = mutableSetOf<String>()
    private val candidates = linkedMapOf<String, TcpEndpoint>()
    private var alternateRequested = false
    private var lastDiscoveryMs = -DISCOVERY_INTERVAL_MS

    override fun types(): IntArray = alertTypes

    @Synchronized
    override fun alert(alert: Alert<*>) {
        if (alert.type() == AlertType.ALERTS_DROPPED) {
            count("session_alert_drop_notices")
            return
        }
        if (alert is DhtOutgoingGetPeersAlert) {
            if (alert.infoHash().toHex().equals(hash, ignoreCase = true)) count("dht_queries")
            return
        }
        if (alert is DhtGetPeersReplyAlert) {
            if (alert.infoHash().toHex().equals(hash, ignoreCase = true)) {
                count("alternate_dht_replies")
                for (peer in alert.peers()) {
                    if (candidates.size >= 64) break
                    val endpoint = peer.toString()
                    if (endpoint !in triedPeers) candidates.putIfAbsent(endpoint, peer)
                }
            }
            return
        }
        if (alert !is TorrentAlert<*>) return
        val handle = alert.handle()
        if (!handle.isValid || !handle.infoHash().toHex().equals(hash, ignoreCase = true)) return
        when (alert.type()) {
            AlertType.DHT_REPLY -> count("dht_peers_reported", (alert as DhtReplyAlert).numPeers())
            AlertType.TRACKER_REPLY -> count("tracker_peers_reported", (alert as TrackerReplyAlert).numPeers())
            AlertType.TRACKER_ERROR -> count("tracker_errors")
            AlertType.PEER_CONNECT -> {
                count("peer_connections")
                triedPeers.add((alert as PeerAlert<*>).endpoint().toString())
            }
            AlertType.PEER_DISCONNECTED -> {
                alert as PeerDisconnectedAlert
                count("peer_disconnects")
                metadataPeerLost(alert)
                recordClose(alert.operation(), alert.reason(), alert.error().value)
            }
            AlertType.PEER_ERROR -> {
                alert as PeerErrorAlert
                count("peer_errors")
                metadataPeerLost(alert)
                recordClose(alert.operation(), null, alert.error().value)
            }
            AlertType.METADATA_RECEIVED -> count("metadata_received")
            AlertType.METADATA_FAILED -> count("metadata_failed")
            AlertType.PEER_LOG -> {
                count("peer_log_events")
                try {
                    inspectPeerLog(alert as PeerLogAlert)
                } catch (_: RuntimeException) {
                    count("peer_log_decode_errors")
                }
            }
            else -> Unit
        }
    }

    private fun inspectPeerLog(alert: PeerLogAlert) {
        val direction = alert.direction()
        val incoming = direction == PeerLogAlert.Direction.INCOMING_MESSAGE
        val outgoing = direction == PeerLogAlert.Direction.OUTGOING_MESSAGE
        // The Java binding exposes lower-case SWIG enum names, not the native log labels.
        when (alert.eventType().lowercase(Locale.ROOT)) {
            "handshake" -> when {
                outgoing -> count("bt_handshakes_sent")
                direction == PeerLogAlert.Direction.INCOMING &&
                    alert.logMessage().startsWith("received peer_id:") -> count("bt_handshake_peer_ids_received")
                incoming && alert.logMessage().startsWith("connection ready") -> count("bt_handshakes_ready")
            }
            "no_handshake" -> count("bt_handshake_timeout_logs")
            "extended_handshake" -> when {
                outgoing -> count("extension_handshakes_sent")
                incoming -> {
                    count("extension_handshakes")
                    when (MagnetMetadataNegotiation.read(alert.logMessage())) {
                        MagnetMetadataNegotiation.Offer.ADVERTISED -> {
                            count("ut_metadata_advertisements")
                            blocks.advertise(alert.logMessage())
                            metadataPeers.add(alert.endpoint().toString())
                        }
                        MagnetMetadataNegotiation.Offer.NOT_ADVERTISED -> count("ut_metadata_not_advertised")
                        MagnetMetadataNegotiation.Offer.UNREADABLE -> count("ut_metadata_offer_unreadable")
                    }
                }
            }
            "ut_metadata" -> {
                val message = alert.logMessage()
                val piece = MagnetMetadataBlocks.pieceNumber(message)
                when {
                    incoming && message.startsWith("type: 1 piece:") -> {
                        count("ut_metadata_blocks")
                        if (piece != null) blocks.receive(piece)
                    }
                    incoming && message.startsWith("type: 2 piece:") -> {
                        count("ut_metadata_rejections")
                        if (piece != null) blocks.reject(piece)
                        val endpoint = alert.endpoint().toString()
                        metadataPeers.remove(endpoint)
                        triedPeers.add(endpoint)
                        alternateRequested = true
                    }
                    outgoing && message.startsWith("type: 0 (request) piece:") -> {
                        count("ut_metadata_requests")
                        metadataPeers.add(alert.endpoint().toString())
                    }
                    else -> count("ut_metadata_other_events")
                }
            }
        }
    }

    private fun metadataPeerLost(alert: PeerAlert<*>) {
        val endpoint = alert.endpoint().toString()
        triedPeers.add(endpoint)
        if (metadataPeers.remove(endpoint)) {
            count("metadata_peer_disconnects")
            alternateRequested = true
        }
        if (metadataPeers.isEmpty()) alternateRequested = true
    }

    fun refreshPeers(session: SessionManager, elapsedMs: Long, retryWindow: Int?): Boolean {
        try {
            val infoHash = Sha1Hash.parseHex(hash)
            val handle = session.find(infoHash) ?: return false
            if (!handle.isValid) return false
            val (query, freshPeers) = synchronized(this) {
                if (retryWindow != null) {
                    event("retry_window", retryWindow)
                    event("retry_observed_unique_blocks", blocks.receivedCount)
                    alternateRequested = true
                }
                val query = alternateRequested && elapsedMs - lastDiscoveryMs >= DISCOVERY_INTERVAL_MS
                if (query) {
                    alternateRequested = false
                    lastDiscoveryMs = elapsedMs
                    count("alternate_dht_queries")
                }
                candidates.entries.removeAll { it.key in triedPeers }
                val fresh = candidates.entries.take(8).map { it.key to it.value }
                for ((endpoint, _) in fresh) {
                    candidates.remove(endpoint)
                    triedPeers.add(endpoint)
                }
                query to fresh.map { it.second }
            }
            if (query) {
                session.swig().dht_get_peers(infoHash.swig())
                handle.forceReannounce()
            }
            for (peer in freshPeers) handle.swig().connect_peer(peer.swig())
            synchronized(this) { count("alternate_peer_connect_requests", freshPeers.size) }
            return true
        } catch (_: RuntimeException) {
            synchronized(this) { count("alternate_peer_errors") }
            return false
        }
    }

    private fun recordClose(operation: Operation, reason: CloseReason?, error: Int) {
        if (operation in handshakeOperations || reason != null && reason in handshakeCloseReasons) {
            count("handshake_close_events")
        }
        val phase = operation.name.lowercase(Locale.ROOT)
        val cause = reason?.name?.lowercase(Locale.ROOT) ?: "peer_error"
        val key = "close_${phase}_${cause}_${error}"
        closeCounts[key] = (closeCounts[key] ?: 0) + 1
    }

    private fun count(event: String, amount: Int = 1) {
        counts[event] = counts.getValue(event) + amount.coerceAtLeast(0)
    }

    fun begin(session: SessionManager, attempt: Int, trackers: Int, directPeers: Int) {
        event("attempt", attempt)
        event("trackers", trackers)
        event("direct_peers", directPeers)
        val maskState = try {
            val mask = session.settings().getInteger(settings_pack.int_types.alert_mask.swigValue())
            if (mask and Alert.PEER_LOG_NOTIFICATION.to_int() != 0) 1 else 0
        } catch (_: RuntimeException) {
            -1
        }
        event("peer_log_mask_enabled", maskState)
    }

    fun samplePeers(session: SessionManager) {
        try {
            val handle = session.find(Sha1Hash.parseHex(hash)) ?: return
            if (!handle.isValid) return
            val flags = handle.peerInfo().map { it.flags() }
            val completed = flags.filter { it and pendingHandshakeFlags == 0 }
            synchronized(this) {
                count("peer_snapshots")
                peak("snapshot_pending_handshake_peak", flags.size - completed.size)
                peak("snapshot_handshake_complete_peak", completed.size)
                peak("snapshot_extensions_supported_peak", completed.count { it and supportsExtensionsFlag != 0 })
            }
        } catch (_: RuntimeException) {
            synchronized(this) { count("peer_snapshot_errors") }
        }
    }

    private fun peak(event: String, value: Int) {
        counts[event] = maxOf(counts.getValue(event), value)
    }

    @Synchronized
    fun finish(elapsed: Long) {
        for ((name, total) in counts) event(name, total)
        for ((name, total) in closeCounts) event(name, total)
        event("metadata_total_blocks", blocks.totalBlocks ?: -1)
        event("metadata_size_conflict", if (blocks.conflictingSize) 1 else 0)
        event("metadata_unique_wire_blocks", blocks.receivedCount)
        event("metadata_duplicate_blocks", blocks.duplicateCount)
        val missing = blocks.missingRanges
        event("metadata_missing_blocks", missing?.sumOf { it.last - it.first + 1 } ?: -1)
        emitRanges("received", blocks.receivedRanges)
        emitRanges("duplicate", blocks.duplicateRanges)
        emitRanges("rejected", blocks.rejectedRanges)
        emitRanges("missing", missing.orEmpty())
        if (counts.getValue("snapshot_handshake_complete_peak") > 0 &&
            counts.getValue("bt_handshakes_ready") == 0) {
            event("bt_handshake_log_missing_with_ready_peers", 1)
        }
        UnifiedLog.event("magnet_dht_lookup", "lookup_${id}_finished", elapsed = elapsed)
    }

    private fun emitRanges(kind: String, ranges: List<IntRange>) {
        for (range in ranges) event("metadata_${kind}_from_${range.first}", range.last)
    }

    private fun event(name: String, total: Int) {
        UnifiedLog.event("magnet_dht_lookup", "lookup_${id}_$name", code = total)
    }

    companion object {
        private const val DISCOVERY_INTERVAL_MS = 10_000L
        private val nextId = AtomicInteger()
        private val pendingHandshakeFlags = peer_info.connecting.to_int() or peer_info.handshake.to_int()
        private val supportsExtensionsFlag = peer_info.supports_extensions.to_int()
        private val handshakeOperations = setOf(Operation.HANDSHAKE, Operation.SSL_HANDSHAKE, Operation.ENCRYPTION)
        private val handshakeCloseReasons = setOf(
            CloseReason.TIMED_OUT_HANDSHAKE, CloseReason.INVALID_INFO_HASH, CloseReason.ENCRYPTION_ERROR,
        )
        private val alertTypes = listOf(
            AlertType.DHT_OUTGOING_GET_PEERS, AlertType.DHT_REPLY, AlertType.DHT_GET_PEERS_REPLY,
            AlertType.TRACKER_REPLY, AlertType.TRACKER_ERROR,
            AlertType.PEER_CONNECT, AlertType.PEER_DISCONNECTED, AlertType.PEER_ERROR, AlertType.PEER_LOG,
            AlertType.METADATA_RECEIVED, AlertType.METADATA_FAILED, AlertType.ALERTS_DROPPED,
        ).map { it.swig() }.toIntArray()
        private val events = listOf(
            "dht_queries", "dht_peers_reported", "tracker_peers_reported", "tracker_errors",
            "peer_connections", "peer_disconnects", "peer_errors", "extension_handshakes",
            "ut_metadata_advertisements", "ut_metadata_requests", "ut_metadata_blocks", "ut_metadata_rejections",
            "metadata_received", "metadata_failed", "peer_log_events", "peer_log_decode_errors",
            "bt_handshakes_sent", "bt_handshake_peer_ids_received", "bt_handshakes_ready",
            "bt_handshake_timeout_logs", "handshake_close_events", "extension_handshakes_sent",
            "ut_metadata_not_advertised", "ut_metadata_offer_unreadable", "ut_metadata_other_events",
            "session_alert_drop_notices", "peer_snapshots", "peer_snapshot_errors",
            "snapshot_pending_handshake_peak", "snapshot_handshake_complete_peak", "snapshot_extensions_supported_peak",
            "metadata_peer_disconnects", "alternate_dht_queries", "alternate_dht_replies",
            "alternate_peer_connect_requests", "alternate_peer_errors",
        )
    }
}
