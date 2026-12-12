package github.zerorooot.nap511.y115

import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.gson.GsonBuilder
import org.json.JSONArray
import org.json.JSONObject

object DiagnosticReport {
    private val sections=setOf("magnet","player","transfer")
    private val states=setOf("existing_task","managed_hit","existing_playable","seed_hit","metadata_unavailable","dht_hit","dht_failed","selected_submit","prepared","prefix_ready","prefix_hit","hls_ready","hls_hit","hls_skipped","play_error","download_complete","upload_complete","instant_complete","upload_verified","upload_skipped","failed","retry","cancelled")
    private val lock=Any()
    fun event(context:Context,section:String,state:String) {
        if(section !in sections || state !in states)return
        UnifiedLog.event(section,state)
        synchronized(lock) {
            val prefs=context.applicationContext.getSharedPreferences("y115_diagnostic_events",0)
            val old=runCatching{JSONArray(prefs.getString("events","[]"))}.getOrElse{JSONArray()}
            val next=JSONArray()
            for(i in (old.length()-99).coerceAtLeast(0) until old.length()) old.optJSONObject(i)?.let{next.put(it)}
            next.put(JSONObject().put("time",System.currentTimeMillis()).put("section",section).put("state",state))
            prefs.edit().putString("events",next.toString()).apply()
        }
    }
    fun share(context:Context,section:String,stats:Map<String,String>) {
        val version=runCatching { context.packageManager.getPackageInfo(context.packageName,0).versionName }.getOrNull().orEmpty()
        val history=synchronized(lock) {
            val prefs=context.applicationContext.getSharedPreferences("y115_diagnostic_events",0)
            runCatching{JSONArray(prefs.getString("events","[]"))}.getOrElse{JSONArray()}
        }
        val events=(0 until history.length()).mapNotNull{history.optJSONObject(it)}.mapNotNull{
            val group=it.optString("section");val state=it.optString("state")
            if(group in sections && state in states) mapOf("time" to it.optLong("time"),"section" to group,"state" to state) else null
        }
        val safeStats=stats.filterValues{it.matches(Regex("[0-9]{1,12}|true|false|[A-Z_]{1,32}"))}
        val json=GsonBuilder().setPrettyPrinting().create().toJson(mapOf("application" to "Y115","version" to version,
            "androidSdk" to Build.VERSION.SDK_INT,"abis" to Build.SUPPORTED_ABIS.toList(),"section" to section,
            "statistics" to safeStats,"events" to events))
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,json),"分享诊断摘要"))
    }
}
