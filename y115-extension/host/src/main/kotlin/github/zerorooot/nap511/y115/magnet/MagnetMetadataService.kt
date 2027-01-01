package github.zerorooot.nap511.y115

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.util.UUID

/** Public hash-verified metadata only. Never accesses an account, cookie, cloud API or index. */
internal object MagnetMetadataService {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lock=Any()
    private data class Flight(val work:Deferred<LocalMagnetMetadata>,var waiters:Int)
    private val flights=mutableMapOf<String,Flight>()
    private val hashLocks=Array(64){Mutex()}
    private val cache=ExpiringCache<String,LocalMagnetMetadata>(8,30*60*1000L,android.os.SystemClock::elapsedRealtime)

    fun cached(hash:String):LocalMagnetMetadata? {
        val value=cache.get(hash)?:return null
        if(TorrentInfoHash.read(value.bytes)!=hash){cache.remove(hash);return null}
        return value.copy(bytes=value.bytes.copyOf())
    }

    suspend fun fetch(context:Context,link:String,policy:DhtMetadataPolicy):LocalMagnetMetadata{
        val hash=MagnetIdentity.hash(link)
        require(hash.isNotBlank()){"暂仅支持有效的 BTIH 磁力"}
        cached(hash)?.let{return it}
        val app=context.applicationContext
        val flight=synchronized(lock){
            flights[hash]?.also{it.waiters++;UnifiedLog.event("magnet_dht","joined_inflight")}
                ?:Flight(scope.async(start=CoroutineStart.LAZY){resolve(app,hash,MagnetPeerSources.from(link),policy)},1).also{flights[hash]=it}
        }
        try{
            val result=flight.work.await()
            return result.copy(bytes=result.bytes.copyOf())
        }finally{
            synchronized(lock){
                flight.waiters--
                if(flight.waiters==0&&flights[hash]===flight){
                    flights.remove(hash)
                    if(!flight.work.isCompleted)flight.work.cancel()
                }
            }
        }
    }

    private suspend fun resolve(context:Context,hash:String,sources:MagnetPeerSources,policy:DhtMetadataPolicy):LocalMagnetMetadata =
        hashLocks[(hash.hashCode() and Int.MAX_VALUE)%hashLocks.size].withLock{
            cached(hash)?.let{return@withLock it}
            val dir=File(context.cacheDir,"y115-dht-"+UUID.randomUUID())
            if(!dir.mkdirs())throw DhtMetadataException(DhtFailureReason.TEMP_DIRECTORY)
            val start=android.os.SystemClock.elapsedRealtime()
            try{
                val data=DhtMetadataEngine.fetch(hash,sources,dir,policy)
                currentCoroutineContext().ensureActive()
                val metadata=try{
                    check(data.size in 2..(5*1024*1024)&&TorrentInfoHash.read(data)==hash)
                    val torrent=TorrentInfo(data)
                    check(torrent.isValid&&torrent.numFiles() in 1..5000&&torrent.totalSize()>=0)
                    val names=buildList{
                        add(torrent.name())
                        val files=torrent.files()
                        for(i in 0 until torrent.numFiles())add(files.filePath(i))
                    }
                    val name=MagnetTitlePolicy.metadataName(hash,torrent.name()){
                        val files=torrent.files()
                        List(torrent.numFiles()){i->MagnetTitleFile(names[i+1],files.fileSize(i),false)}
                    }
                    LocalMagnetMetadata(hash,data,torrent.numFiles(),torrent.totalSize(),name,MagnetLtxGate.matches(names),names)
                }catch(e:LinkageError){throw DhtMetadataException(DhtFailureReason.NATIVE_UNAVAILABLE)}
                catch(e:Exception){throw DhtMetadataException(DhtFailureReason.INVALID_METADATA)}
                cache.put(hash,metadata.copy(bytes=metadata.bytes.copyOf()))
                UnifiedLog.event("magnet_dht","metadata_verified",code=metadata.files,elapsed=android.os.SystemClock.elapsedRealtime()-start)
                metadata
            }catch(e:DhtMetadataException){
                UnifiedLog.event("magnet_dht","failed_"+e.reason.name.lowercase(),elapsed=android.os.SystemClock.elapsedRealtime()-start)
                throw e
            }finally{dir.deleteRecursively()}
        }
}
