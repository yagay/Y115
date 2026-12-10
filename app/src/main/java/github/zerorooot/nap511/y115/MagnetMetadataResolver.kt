package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.util.formatFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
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
    suspend fun fetch(link:String):LocalMagnetMetadata = fetchLock.withLock {
        val hash=MagnetIdentity.hash(link)
        require(hash.isNotBlank()) { "暂仅支持有效的 BTIH 磁力" }
        withContext(Dispatchers.IO) {
            val account=UserSessionManager.uid
            check(account.isNotBlank() && !AccountRuntime.switching.get()){"请先登录115"}
            val key="$account:$hash"
            cached(account,hash)?.let{return@withContext it}
            val dir=File(context.cacheDir,"y115-dht-"+UUID.randomUUID())
            check(dir.mkdirs()) { "无法创建临时解析目录" }
            var manager:SessionManager?=null
            try {
                val pack=SettingsPack()
                pack.setEnableDht(true)
                pack.setEnableLsd(false)
                pack.setMaxMetadataSize(4*1024*1024)
                pack.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(),false)
                pack.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(),false)
                val session=SessionManager()
                manager=session
                session.start(SessionParams(pack))
                // Hash only: do not forward arbitrary trackers, peers, display names or web seeds.
                val data=runInterruptible { session.fetchMagnet("magnet:?xt=urn:btih:$hash",45,dir) }
                    ?: error("45秒内未获得磁力元数据；可能没有在线节点，或网络限制DHT")
                ensureActive()
                require(data.size in 2..(5*1024*1024)) { "元数据大小异常" }
                check(TorrentInfoHash.read(data)==hash) { "元数据与磁力不匹配" }
                val torrent=TorrentInfo(data)
                check(torrent.isValid && torrent.numFiles() in 1..5000 && torrent.totalSize()>=0) { "种子清单无效或超过5000项" }
                check(UserSessionManager.uid==account && !AccountRuntime.switching.get()){"账号已切换"}
                // The info hash was checked against the exact metadata before reading file paths.
                val names=buildList{
                    add(torrent.name())
                    val files=torrent.files()
                    for(i in 0 until torrent.numFiles())add(files.filePath(i))
                }
                runCatching{
                    SessionGuard.capture(account).requireValid()
                    MagnetIndex.get(context).recordResolvedMetadata(account,hash,MagnetLtxGate.matches(names))
                }.onFailure{UnifiedLog.event("magnet_index","ltx_metadata_failed",error=it)}
                LocalMagnetMetadata(hash,data,torrent.numFiles(),torrent.totalSize(),torrent.name(),MagnetLtxGate.matches(names)).also {
                    metadataCache.put(key,it.copy(bytes=it.bytes.copyOf()))
                }
            } catch(e:LinkageError) {
                throw IllegalStateException("DHT原生库不可用，请使用已有种子或云下载")
            } finally {
                try { manager?.stop() } catch(_:Exception) { } catch(_:LinkageError) { }
                dir.deleteRecursively()
            }
        }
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
        private val fetchLock=Mutex()
        // Maximum four verified seeds, up to 5 MiB each, no disk persistence.
        private val metadataCache=ExpiringCache<String,LocalMagnetMetadata>(4,15*60*1000L,android.os.SystemClock::elapsedRealtime)
    }
}
