package github.zerorooot.nap511.y115

import android.content.Context

/** User-confirmed directory hints are separate from automatically verified provenance.
 * Never export a manual hint as proof of a downloaded file. */
internal class MagnetLocationRepairStore(context:Context,private val account:String){
    private val prefs=context.applicationContext.getSharedPreferences("y115_location_repair_v1",0)
    private fun key(kind:String,hash:String):String{
        require(account.isNotBlank()&&hash.matches(Regex("[0-9a-f]{40}")))
        return "$kind:$account:$hash"
    }
    fun manualCid(hash:String):String?=prefs.getString(key("manual",hash),null)?.takeIf{DirectoryScope.validId(it)&&it!="0"}
    fun saveManual(hash:String,cid:String){
        require(DirectoryScope.validId(cid)&&cid!="0")
        check(prefs.edit().putString(key("manual",hash),cid).commit())
    }
    fun clearManual(hash:String){prefs.edit().remove(key("manual",hash)).apply()}
    fun record(hash:String,found:Boolean){
        val edit=prefs.edit()
        if(found)edit.remove(key("failed",hash)) else edit.putLong(key("failed",hash),System.currentTimeMillis())
        edit.apply()
    }
    fun lastFailure(hash:String):Long=prefs.getLong(key("failed",hash),0L)
}
