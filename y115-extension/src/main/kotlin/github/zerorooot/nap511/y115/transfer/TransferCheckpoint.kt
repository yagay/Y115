package github.zerorooot.nap511.y115

import android.content.Context

data class DownloadCheckpoint(val bytes: Long, val tag: String, val total: Long)

/** Keyed by a unique work ID, never a URL or account credential. */
class TransferCheckpoint(context: Context, private val id: String) {
    private val prefs = context.applicationContext.getSharedPreferences("y115_transfer_checkpoints",0)
    fun completedBytes(): Long? = prefs.getLong("$id.complete",-1).takeIf { it >= 0 }
    fun started(): Boolean = prefs.getBoolean("$id.started",false)
    fun markStarted() { check(prefs.edit().putBoolean("$id.started",true).commit()) }
    fun complete(bytes: Long) {
        check(prefs.edit().putLong("$id.complete",bytes).remove("$id.bytes").remove("$id.tag").remove("$id.total").commit())
    }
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
    fun forget() { prefs.edit().remove("$id.started").remove("$id.complete").remove("$id.bytes").remove("$id.tag").remove("$id.total").commit() }
    fun clear() { prefs.edit().remove("$id.bytes").remove("$id.tag").remove("$id.total").commit() }
}
