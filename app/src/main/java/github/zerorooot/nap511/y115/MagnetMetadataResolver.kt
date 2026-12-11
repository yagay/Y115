package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

data class LocalMagnetMetadata(val hash:String,val bytes:ByteArray,val files:Int,val size:Long,val name:String?=null,val hasLtx:Boolean=false)

/** Explicit metadata-only operation. No media downloads, no user-provided tracker URLs,
 * no 115 credentials passed into the native library. A separate upload requires confirmation. */
class MagnetMetadataResolver(private val context:Context,private val repo:FileRepository) {
    fun cached(account:String,hash:String):LocalMagnetMetadata? {
        val session=SessionGuard.capture(account)
        val key="$account:$hash"
        val value=metadataCache.get(key)?:return null
        if(TorrentInfoHash.read(value.bytes)!=hash){metadataCache.remove(key);return null}
        session.requireValid()
        return value.copy(bytes=value.bytes.copyOf())
    }
    suspend fun fetch(link:String,policy:DhtMetadataPolicy=DhtMetadataPolicy(),account:String=UserSessionManager.uid):LocalMagnetMetadata=withContext(Dispatchers.IO){
        val hash=MagnetIdentity.hash(link)
        require(hash.isNotBlank()){"暂仅支持有效的 BTIH 磁力"}
        val guard=SessionGuard.capture(account)
        cached(account,hash)?.let{
            UnifiedLog.event("magnet_dht","metadata_cache_hit")
            return@withContext it
        }
        val requestKey=account+":"+UserSessionManager.revision.value+":"+hash
        var owner=false
        val flight=synchronized(flightLock){
            inFlight[requestKey]?:CompletableDeferred<LocalMagnetMetadata>().also{inFlight[requestKey]=it;owner=true}
        }
        if(!owner){
            UnifiedLog.event("magnet_dht","joined_inflight")
            val result=flight.await()
            guard.requireValid()
            return@withContext result.copy(bytes=result.bytes.copyOf())
        }
        // Also serialize identical hashes across session revisions/accounts in the native engine.
        val hashLock=hashLocks[(hash.hashCode() and Int.MAX_VALUE)%hashLocks.size]
        try{
            val result=hashLock.withLock{
            guard.requireValid()
            cached(account,hash)?.let{
                UnifiedLog.event("magnet_dht","metadata_cache_hit")
                return@withLock it
            }
            val key="$account:$hash"
            val dir=File(context.cacheDir,"y115-dht-"+UUID.randomUUID())
            if(!dir.mkdirs())throw DhtMetadataException(DhtFailureReason.TEMP_DIRECTORY)
            val start=android.os.SystemClock.elapsedRealtime()
            try{
                val data=DhtMetadataEngine.fetch(hash,dir,policy)
                ensureActive()
                val metadata=try{
                    check(data.size in 2..(5*1024*1024)&&TorrentInfoHash.read(data)==hash)
                    val torrent=TorrentInfo(data)
                    check(torrent.isValid&&torrent.numFiles() in 1..5000&&torrent.totalSize()>=0)
                    val names=buildList{
                        add(torrent.name())
                        val files=torrent.files()
                        for(i in 0 until torrent.numFiles())add(files.filePath(i))
                    }
                    LocalMagnetMetadata(hash,data,torrent.numFiles(),torrent.totalSize(),torrent.name(),MagnetLtxGate.matches(names))
                }catch(e:LinkageError){
                    throw DhtMetadataException(DhtFailureReason.NATIVE_UNAVAILABLE)
                }catch(e:Exception){
                    throw DhtMetadataException(DhtFailureReason.INVALID_METADATA)
                }
                // Transport is credential-free, but account-specific evidence must not cross a login change.
                guard.requireValid()
                try{
                    MagnetIndex.get(context).recordResolvedMetadata(account,hash,metadata.hasLtx)
                }catch(e:CancellationException){throw e}
                catch(e:Exception){UnifiedLog.event("magnet_index","ltx_metadata_failed",error=e)}
                guard.requireValid()
                metadataCache.put(key,metadata.copy(bytes=metadata.bytes.copyOf()))
                UnifiedLog.event("magnet_dht","metadata_verified",code=metadata.files,elapsed=android.os.SystemClock.elapsedRealtime()-start)
                metadata
            }catch(e:DhtMetadataException){
                UnifiedLog.event("magnet_dht","failed_"+e.reason.name.lowercase(),elapsed=android.os.SystemClock.elapsedRealtime()-start)
                throw e
            }finally{dir.deleteRecursively()}
            }
            guard.requireValid()
            flight.complete(result.copy(bytes=result.bytes.copyOf()))
            result
        }catch(t:Throwable){
            flight.completeExceptionally(t)
            throw t
        }finally{synchronized(flightLock){if(inFlight[requestKey]===flight)inFlight.remove(requestKey)}}
    }
    suspend fun uploadAndResolve(metadata:LocalMagnetMetadata,account:String,dest:String):TorrentFileBean {
        val session=SessionGuard.capture(account)
        require(DirectoryScope.validId(dest))
        check(TorrentInfoHash.read(metadata.bytes)==metadata.hash) { "元数据已变化" }
        val index=SeedIndex(context)
        index.resolve(repo,account,metadata.hash)?.let{return it}
        val file=withContext(Dispatchers.IO){File.createTempFile("y115-dht-", ".torrent",context.cacheDir)}
        try {
            val sha=withContext(Dispatchers.IO) {
                file.writeBytes(metadata.bytes)
                MessageDigest.getInstance("SHA-1").digest(metadata.bytes).joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
            }
            session.requireValid()
            val name="Y115-"+metadata.hash.take(16)+".torrent"
            val result=repo.uploadFile(file,dest,name,"application/x-bittorrent")
            check(result.state) { result.message.ifBlank{"上传种子失败，请检查网盘"} }
            session.requireValid()
            index.put(account,metadata.hash,sha)
            return index.resolve(repo,account,metadata.hash)
                ?: error("种子已上传，115尚未返回清单；请用已有资源查询重试")
        } finally { withContext(Dispatchers.IO){file.delete()} }
    }
    companion object {
        private val hashLocks=Array(64){Mutex()}
        private val flightLock=Any()
        private val inFlight=mutableMapOf<String,CompletableDeferred<LocalMagnetMetadata>>()
        // Maximum eight verified seeds, up to 5 MiB each; account-scoped, memory only.
        private val metadataCache=ExpiringCache<String,LocalMagnetMetadata>(8,30*60*1000L,android.os.SystemClock::elapsedRealtime)
    }
}
