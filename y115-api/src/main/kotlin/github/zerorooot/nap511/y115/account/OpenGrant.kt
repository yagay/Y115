package github.zerorooot.nap511.y115

/** Secrets intentionally have no data-class toString. Stored only in encrypted AccountVault. */
class OpenGrant(val uid:String,val appId:String,val access:String,val refresh:String,val expiresAt:Long,
    val refreshPending:Boolean=false){
    fun pending()=OpenGrant(uid,appId,access,refresh,expiresAt,true)
    fun usable(now:Long)=!refreshPending && access.isNotBlank() && expiresAt>now+60000
}
