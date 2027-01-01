package github.zerorooot.nap511.y115

/** ED2K history must use its own protocol identity and a non-root resource ID. */
object Ed2kHistoryPolicy {
    fun identity(link:String):OfflineLink?=OfflineLink.parse(link)?.takeIf{it.protocol==OfflineProtocol.ED2K}
    /** Canonical, protocol-qualified key. A bare 32-digit hash is intentionally invalid. */
    fun key(value:String):String?{
        identity(value)?.let{return it.key}
        val parts=value.split(':')
        if(parts.size!=3||!parts[0].equals("ed2k",true)||!parts[1].matches(Regex("[0-9a-fA-F]{32}")))return null
        val size=parts[2].toLongOrNull()?.takeIf{it>=0}?:return null
        return "ed2k:"+parts[1].lowercase(java.util.Locale.ROOT)+":"+size
    }
    fun authorized(caller:String?,uidPackages:Collection<String>,plugin:Boolean):Boolean=
        caller!=null&&caller in uidPackages&&(if(plugin)caller=="com.yagay.javdb115" else caller in setOf("com.yagay.yjavdb","com.yagay.yprojectjav"))
    fun canBind(resource:String,parent:String):Boolean=
        resource!="0"&&resource!=parent&&DirectoryScope.validId(resource)
}
