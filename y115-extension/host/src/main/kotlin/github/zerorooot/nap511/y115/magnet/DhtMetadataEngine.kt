package github.zerorooot.nap511.y115

import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException

enum class DhtFailureReason(val description:String){
    NO_NODES("未观察到可用DHT节点，可能是网络限制"),
    TIMEOUT("DHT等待超时，未获取元数据"),
    EARLY_FAILURE("DHT未返回元数据"),
    NATIVE_UNAVAILABLE("DHT原生库不可用"),
    NATIVE_FAILURE("DHT运行异常"),
    INVALID_METADATA("元数据校验失败"),
    TEMP_DIRECTORY("无法创建解析临时目录")
}
class DhtMetadataException(val reason:DhtFailureReason):IOException(reason.description)

/** A single warmed native session, at most three distinct hashes at a time.
 * Only the normalized info hash and validated peer sources are passed to libtorrent.
 * libtorrent's fetchMagnet manages metadata-only torrents and removes them on return.
 * Session teardown is serialized with leases and never occurs during an active fetch. */
internal object DhtMetadataEngine {
    private val lifecycle=Mutex()
    private val slots=Semaphore(DhtMetadataPolicy.MAX_PARALLEL)
    private val cleanupScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var manager:SessionManager?=null
    private var leases=0
    private var idleClose:Job?=null

    private fun stop(session:SessionManager){
        try{session.stop()}catch(e:Exception){UnifiedLog.event("magnet_dht","session_stop_failed",error=e)}
        catch(e:LinkageError){UnifiedLog.event("magnet_dht","session_stop_failed",error=e)}
    }

    private suspend fun acquire():SessionManager=lifecycle.withLock{
        idleClose?.cancel()
        idleClose=null
        manager?.let{leases++;UnifiedLog.event("magnet_dht","session_reused",code=leases);return@withLock it}
        val start=SystemClock.elapsedRealtime()
        val session=try{
            val pack=SettingsPack()
            pack.setEnableDht(true)
            pack.setEnableLsd(false)
            pack.setMaxMetadataSize(4*1024*1024)
            pack.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(),false)
            pack.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(),false)
            SessionManager().also{created->
                try{
                    created.start(SessionParams(pack))
                    val mask = settings_pack.int_types.alert_mask.swigValue()
                    val existing = created.settings().getInteger(mask)
                    created.applySettings(SettingsPack().setInteger(mask, existing or Alert.PEER_LOG_NOTIFICATION.to_int()))
                }
                catch(e:Exception){stop(created);throw e}
                catch(e:LinkageError){stop(created);throw e}
            }
        }catch(e:LinkageError){
            UnifiedLog.event("magnet_dht","native_unavailable",error=e)
            throw DhtMetadataException(DhtFailureReason.NATIVE_UNAVAILABLE)
        }catch(e:Exception){
            UnifiedLog.event("magnet_dht","session_start_failed",error=e)
            throw DhtMetadataException(DhtFailureReason.NATIVE_FAILURE)
        }
        manager=session
        leases=1
        UnifiedLog.event("magnet_dht","session_started",elapsed=SystemClock.elapsedRealtime()-start)
        session
    }

    private suspend fun release(session:SessionManager)=lifecycle.withLock{
        check(manager===session&&leases>0)
        leases--
        if(leases==0){
            // Keep DHT routing information briefly between queue entries, not an always-on service.
            idleClose=cleanupScope.launch{
                delay(60_000L)
                lifecycle.withLock{
                    if(leases==0&&manager===session){
                        manager=null
                        idleClose=null
                        stop(session)
                        UnifiedLog.event("magnet_dht","session_idle_closed")
                    }
                }
            }
        }
        Unit
    }

    private fun nodes(session:SessionManager):Int =
        try{session.dhtNodes().coerceIn(0L,Int.MAX_VALUE.toLong()).toInt()}
        catch(_:Exception){-1}catch(_:LinkageError){-1}

    private fun resolvePeers(sources: MagnetPeerSources): List<String> =
        sources.peers.flatMap { peer ->
            try {
                InetAddress.getAllByName(peer.host).map { address ->
                    val host = address.hostAddress
                    if (':' in host) "[$host]:${peer.port}" else "$host:${peer.port}"
                }
            } catch (_: UnknownHostException) {
                UnifiedLog.event("magnet_dht", "direct_peer_resolution_failed")
                emptyList()
            }
        }.distinct()

    suspend fun fetch(hash:String,sources:MagnetPeerSources,dir:File,policy:DhtMetadataPolicy):ByteArray=slots.withPermit{
        val endpoints = runInterruptible(Dispatchers.IO) { resolvePeers(sources) }
        val uri = sources.metadataUri(hash, endpoints)
        val session=acquire()
        try{
            var reason=DhtFailureReason.EARLY_FAILURE
            for(attempt in 1..policy.attempts){
                currentCoroutineContext().ensureActive()
                val start=SystemClock.elapsedRealtime()
                UnifiedLog.event("magnet_dht","attempt_start",code=attempt)
                UnifiedLog.event("magnet_dht","nodes_before",code=nodes(session))
                val data=try{
                    val diagnostics = if (UnifiedLog.enabled) DhtLookupDiagnostics(hash) else null
                    diagnostics?.let {
                        it.begin(session, attempt, sources.trackers.size, endpoints.size)
                        session.addListener(it)
                    }
                    try {
                        coroutineScope {
                            val sampler = diagnostics?.let { lookup ->
                                launch(Dispatchers.IO) {
                                    while (isActive) {
                                        delay(2_000L)
                                        lookup.samplePeers(session)
                                    }
                                }
                            }
                            try {
                                runInterruptible { session.fetchMagnet(uri,policy.timeout,dir) }
                            } finally {
                                sampler?.cancel()
                            }
                        }
                    } finally {
                        diagnostics?.let {
                            session.removeListener(it)
                            it.finish(SystemClock.elapsedRealtime() - start)
                        }
                    }
                }
                    catch(e:CancellationException){throw e}
                    catch(e:LinkageError){
                        UnifiedLog.event("magnet_dht","native_unavailable",error=e)
                        throw DhtMetadataException(DhtFailureReason.NATIVE_UNAVAILABLE)
                    }catch(e:Exception){
                        UnifiedLog.event("magnet_dht","native_fetch_failed",error=e)
                        throw DhtMetadataException(DhtFailureReason.NATIVE_FAILURE)
                    }
                currentCoroutineContext().ensureActive()
                val elapsed=SystemClock.elapsedRealtime()-start
                val count=nodes(session)
                UnifiedLog.event("magnet_dht","nodes_after",code=count,elapsed=elapsed)
                if(data!=null){
                    UnifiedLog.event("magnet_dht","metadata_received",code=data.size,elapsed=elapsed)
                    return@withPermit data
                }
                reason=when{
                    elapsed<policy.timeout*1000L-1000L->DhtFailureReason.EARLY_FAILURE
                    count==0->DhtFailureReason.NO_NODES
                    else->DhtFailureReason.TIMEOUT
                }
                UnifiedLog.event("magnet_dht","attempt_"+reason.name.lowercase(),code=attempt,elapsed=elapsed)
                if(attempt<policy.attempts)delay(2000L)
            }
            throw DhtMetadataException(reason)
        }finally{withContext(NonCancellable){release(session)}}
    }
}
