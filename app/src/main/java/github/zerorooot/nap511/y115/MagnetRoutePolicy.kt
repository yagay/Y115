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
    fun directCloud(cloudFirst:Boolean,autoConfirm:Boolean)=cloudFirst&&autoConfirm
    // Five pages are only a quick discovery budget; explicit automatic submission
    // follows the real server page count, with a separate pathological-response limit.
    const val QUICK_PAGES=5
    const val FULL_PAGES=200
    fun pageLimit(complete:Boolean)=if(complete)FULL_PAGES else QUICK_PAGES
    fun pageFinished(requested:Int,reported:Int,pageCount:Int,itemCount:Int):Boolean {
        check(requested>0&&itemCount>=0){"离线任务分页无效"}
        check(reported<=0||reported==requested){"服务器返回了不同的离线任务页"}
        if(itemCount==0){
            check(pageCount<=0||requested>=pageCount){"离线任务列表提前结束"}
            return true
        }
        return pageCount>0&&requested>=pageCount
    }
}
