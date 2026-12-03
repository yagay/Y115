package github.zerorooot.nap511.y115

/** Only a server-returned completed task with a concrete non-root resource ID may enter read-only playback. */
object MagnetRoutePolicy {
    fun candidates(current:String,records:List<Pair<String,String>>):List<String> =
        records.sortedBy{if(it.second==current)0 else 1}.map{it.first}.distinct()
    fun readableTask(completed:Boolean,status:Int,fileId:String):Boolean =
        completed&&status==2&&fileId!="0"&&DirectoryScope.validId(fileId)
    fun maySubmit(lookupSucceeded:Boolean,existingResource:Boolean):Boolean =
        lookupSucceeded&&!existingResource
    fun autoLink(links:List<String>,enabled:Boolean,armed:Boolean):String? =
        links.singleOrNull()?.takeIf{enabled&&armed&&MagnetIdentity.hash(it).isNotBlank()}
    fun preferCloud(enabled:Boolean,lookupSucceeded:Boolean,localConflict:Boolean):Boolean =
        enabled&&maySubmit(lookupSucceeded,localConflict)
    fun autoConfirm(enabled:Boolean,lookupSucceeded:Boolean,localConflict:Boolean):Boolean =
        enabled&&maySubmit(lookupSucceeded,localConflict)
}
