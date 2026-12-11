package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale

data class LocalMagnetMetadata(val hash:String,val bytes:ByteArray,val files:Int,val size:Long,val name:String?=null,val hasLtx:Boolean=false)

/** Explicit metadata-only operation. No media downloads, no user-provided tracker URLs,
 * no 115 credentials passed into the native library. A separate upload requires confirmation. */
class MagnetMetadataResolver(private val context:Context,private val repo:FileRepository) {
    // Compatibility adapter: local metadata lookup is not a 115 operation.
    @Suppress("UNUSED_PARAMETER")
    fun cached(account:String,hash:String):LocalMagnetMetadata?=MagnetMetadataService.cached(hash)
    @Suppress("UNUSED_PARAMETER")
    suspend fun fetch(link:String,policy:DhtMetadataPolicy=DhtMetadataPolicy(),account:String=UserSessionManager.uid):LocalMagnetMetadata=
        MagnetMetadataService.fetch(context,link,policy)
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
}
