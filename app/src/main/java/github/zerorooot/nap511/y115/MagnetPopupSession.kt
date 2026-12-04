package github.zerorooot.nap511.y115

import android.content.Context
import android.net.Uri

/** Process-local presence only; no resource or account identifiers. */
object MagnetPopupSession{
    val URI:Uri=Uri.parse("content://com.yagay.y115.magnetindex/popup")
    @Volatile var minimized:Boolean=false
        private set
    fun set(context:Context,value:Boolean){
        if(minimized==value)return
        minimized=value
        runCatching{context.contentResolver.notifyChange(URI,null)}
    }
}
