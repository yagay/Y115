package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.util.formatFileSize
import java.util.Locale

/** Account-local index of previously uploaded and hash-verified seeds. No tracker or third party receives magnets. */
class SeedIndex(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("y115_seed_index",0)
    private fun valid(s:String) = s.matches(Regex("[0-9a-fA-F]{40}"))
    private fun key(account:String,hash:String) = "$account:${hash.lowercase(Locale.ROOT)}"
    fun put(account:String,hash:String,sha:String) {
        require(account.isNotBlank() && valid(hash) && valid(sha))
        synchronized(lock) {
            val k=key(account,hash)
            val old=prefs.all.keys.filter { it.startsWith("$account:") && it != k }
            val editor=prefs.edit()
            if(old.size>=500) old.take(old.size-499).forEach{editor.remove(it)}
            editor.putString(k,sha.lowercase(Locale.ROOT)).apply()
        }
    }
    fun sha(account:String,hash:String):String? = if(account.isBlank() || !valid(hash)) null
        else prefs.getString(key(account,hash),null)?.takeIf(::valid)
    suspend fun resolve(repo:FileRepository,account:String,hash:String):TorrentFileBean? {
        val sha = sha(account,hash) ?: return null
        check(UserSessionManager.uid == account && UserSessionManager.cookie.isNotBlank()) { "账号已切换或未登录" }
        val sign = repo.getOfflineSign().sign
        check(sign.isNotBlank()) { "无法获取115签名" }
        val bean = repo.getOfflineTorrentTaskList(sha,sign,account)
        check(UserSessionManager.uid == account) { "账号已切换" }
        if(!bean.state || !bean.infoHash.equals(hash,true) || bean.torrentFileListWeb.isEmpty()) return null
        return bean.copy(fileSizeString=bean.fileSize.formatFileSize(),
            torrentFileListWeb=bean.torrentFileListWeb.map { it.copy(sizeString=it.size.formatFileSize()) })
    }
    companion object { private val lock=Any() }
}
