package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.util.formatFileSize
import java.util.Locale

/** Account-local index of previously uploaded and hash-verified seeds. No tracker or third party receives magnets. */
class SeedIndex(private val context: Context) {
    private val database=PreviewStateDatabase.get(context)
    private fun valid(s:String) = s.matches(Regex("[0-9a-fA-F]{40}"))
    fun put(account:String,hash:String,sha:String) {
        require(account.isNotBlank() && valid(hash) && valid(sha))
        database.putSeed(account,hash.lowercase(Locale.ROOT),sha.lowercase(Locale.ROOT))
    }
    fun sha(account:String,hash:String):String? = if(account.isBlank() || !valid(hash)) null
        else database.seed(account,hash.lowercase(Locale.ROOT))?.takeIf(::valid)
    suspend fun resolve(repo:FileRepository,account:String,hash:String):TorrentFileBean? {
        val sha = sha(account,hash) ?: return null
        val session=SessionGuard.capture(account)
        val sign = repo.getOfflineSign().sign
        check(sign.isNotBlank()) { "无法获取115签名" }
        val bean = repo.getOfflineTorrentTaskList(sha,sign,account)
        session.requireValid()
        if(!bean.state || !bean.infoHash.equals(hash,true) || bean.torrentFileListWeb.isEmpty()) return null
        // Evidence is persisted once, by MagnetLtxGate after verification.
        return bean.copy(fileSizeString=bean.fileSize.formatFileSize(),
            torrentFileListWeb=bean.torrentFileListWeb.map { it.copy(sizeString=it.size.formatFileSize()) })
    }
}
