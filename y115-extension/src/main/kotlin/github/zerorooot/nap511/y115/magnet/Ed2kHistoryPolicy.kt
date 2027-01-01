package github.zerorooot.nap511.y115

/** ED2K history must use its own protocol identity and a non-root resource ID. */
object Ed2kHistoryPolicy {
    fun identity(link:String):OfflineLink?=OfflineLink.parse(link)?.takeIf{it.protocol==OfflineProtocol.ED2K}
    fun canBind(resource:String,parent:String):Boolean=
        resource!="0"&&resource!=parent&&DirectoryScope.validId(resource)
}
