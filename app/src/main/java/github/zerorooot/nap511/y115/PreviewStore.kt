package github.zerorooot.nap511.y115

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class PreviewRecord(val account: String, val key: String, val hash: String, val cid: String,
    val parent: String, val name: String, val created: Long, val touched: Long, val submitted: Boolean = false)

object PreviewUse {
    private val videos = AtomicInteger()
    private val screens = AtomicInteger()
    fun videoOpened() { videos.incrementAndGet() }
    fun videoClosed() { videos.updateAndGet { (it - 1).coerceAtLeast(0) } }
    fun screenOpened() { screens.incrementAndGet() }
    fun screenClosed() { screens.updateAndGet { (it - 1).coerceAtLeast(0) } }
    fun videoBusy() = videos.get() > 0
    fun busy() = videoBusy() || screens.get() > 0
}

object MagnetIdentity {
    fun hash(link: String): String {
        val raw = link.substringAfter('?').split('&').firstOrNull {
            it.startsWith("xt=urn:btih:", true)
        }?.substringAfterLast(':')?.uppercase(Locale.ROOT) ?: return ""
        if (raw.matches(Regex("[0-9A-F]{40}"))) return raw.lowercase(Locale.ROOT)
        if (!raw.matches(Regex("[A-Z2-7]{32}"))) return ""
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var bits = 0; var buffer = 0
        val bytes = ArrayList<Int>()
        for (ch in raw) {
            buffer = (buffer shl 5) or alphabet.indexOf(ch)
            bits += 5
            if (bits >= 8) { bits -= 8; bytes.add((buffer shr bits) and 255) }
        }
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

class PreviewStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("y115_previews", 0)
    private val gson = Gson()
    private fun read(): List<PreviewRecord> = try {
        gson.fromJson<List<PreviewRecord>>(prefs.getString("records", "[]"),
            object : TypeToken<List<PreviewRecord>>() {}.type) ?: emptyList()
    } catch (_: Exception) { emptyList() }
    fun records(account: String) = synchronized(lock) { read().filter { it.account == account }.sortedByDescending { it.touched } }
    fun put(item: PreviewRecord) = synchronized(lock) {
        val list = read().filterNot { it.account == item.account && it.cid == item.cid } + item
        check(prefs.edit().putString("records", gson.toJson(list)).commit()) { "临时目录记录保存失败" }
    }
    fun remove(item: PreviewRecord) = synchronized(lock) {
        prefs.edit().putString("records", gson.toJson(read().filterNot { it.account == item.account && it.cid == item.cid })).commit()
    }
    fun retention(account: String) = prefs.getInt("retention_$account", 0).coerceIn(0, 30)
    fun setRetention(account: String, days: Int) { prefs.edit().putInt("retention_$account", days.coerceIn(0, 30)).apply() }
    companion object { private val lock = Any() }
}
