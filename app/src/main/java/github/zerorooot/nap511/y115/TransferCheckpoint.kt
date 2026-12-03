package github.zerorooot.nap511.y115

import android.content.Context

data class DownloadCheckpoint(val bytes: Long, val tag: String, val total: Long)

/** Keyed by a unique work ID, never a URL or account credential. */
class TransferCheckpoint(context: Context, private val id: String) {
    private val prefs = context.applicationContext.getSharedPreferences("y115_transfer_checkpoints",0)
    fun read(): DownloadCheckpoint? {
        val bytes = prefs.getLong("$id.bytes",0)
        val tag = DownloadRangePolicy.strongTag(prefs.getString("$id.tag",null)) ?: return null
        val total = prefs.getLong("$id.total",-1)
        return if (bytes > 0 && (total < 0 || bytes <= total)) DownloadCheckpoint(bytes,tag,total) else null
    }
    fun write(bytes: Long, tag: String, total: Long) {
        if (bytes > 0 && DownloadRangePolicy.strongTag(tag) != null) {
            check(prefs.edit().putLong("$id.bytes",bytes).putString("$id.tag",tag).putLong("$id.total",total).commit()) { "断点记录保存失败" }
        }
    }
    fun clear() { prefs.edit().remove("$id.bytes").remove("$id.tag").remove("$id.total").commit() }
}
