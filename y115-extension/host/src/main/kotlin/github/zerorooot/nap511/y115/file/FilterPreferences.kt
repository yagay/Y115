package github.zerorooot.nap511.y115
import android.content.Context
data class FilterOptions(val videoOnly:Boolean=true,val minMiB:Int=100)
class FilterPreferences(context:Context) {
    private val prefs=context.applicationContext.getSharedPreferences("y115_filter",0)
    fun read()=FilterOptions(prefs.getBoolean("video_only",true),prefs.getInt("min_mib",100).coerceIn(0,500))
    fun write(videoOnly:Boolean,minMiB:Int){prefs.edit().putBoolean("video_only",videoOnly).putInt("min_mib",minMiB.coerceIn(0,500)).apply()}
}
