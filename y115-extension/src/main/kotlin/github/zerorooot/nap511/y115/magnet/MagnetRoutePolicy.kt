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
    /** Failure or an incomplete scan is not proof of deletion. */
    fun mayReplaceHistory(explicit:Boolean,allMissing:Boolean,completeHistory:Boolean,hasPending:Boolean)=
        explicit||(allMissing&&completeHistory&&!hasPending)
    fun confirmedMissing(state:Boolean,errNo:Int,error:String):Boolean =
        !state&&errNo!=0&&error.trim().trimEnd('。','！','!') in setOf("文件不存在","文件夹不存在","目录不存在","该文件不存在","该文件夹不存在","该目录不存在")
    fun duplicateTaskError(message:String):Boolean = Regex("(^|[^0-9])10008([^0-9]|$)").containsMatchIn(message)||
        listOf("任务已存在","任务已经存在","任务重复","重复任务").any{message.contains(it)}
    /** Cleanup is confined to the exact older folder IDs explicitly selected at retry time. */
    fun mayDeleteReplaced(newHash:String,newCid:String,oldHash:String,oldCid:String,oldSuperseded:Boolean,oldSubmitted:Boolean,confirmed:Boolean):Boolean =
        newHash.isNotBlank()&&newHash.equals(oldHash,true)&&newCid!=oldCid&&newCid!="0"&&oldCid!="0"&&
        DirectoryScope.validId(newCid)&&DirectoryScope.validId(oldCid)&&oldSuperseded&&oldSubmitted&&confirmed
    fun directCloud(cloudFirst:Boolean,autoConfirm:Boolean,selectionOnly:Boolean=false)=!selectionOnly&&cloudFirst&&autoConfirm
    /** Explicit dedicated actions override the general workbench preference. */
    fun draftDirectMode(explicit:Boolean?,remembered:Boolean)=explicit?:remembered
    // User-selected budget per cloud task category. Zero explicitly skips historical discovery.
    const val DEFAULT_HISTORY_PAGES=3
    const val MAX_HISTORY_PAGES=200
    fun historyPageLimit(requested:Int)=requested.coerceIn(0,MAX_HISTORY_PAGES)
    fun localTerminalEvidence(cachedCompleted:Boolean,managedCompleted:Boolean)=cachedCompleted||managedCompleted
    data class RedownloadChecks(val preflight:Boolean=false,val duplicate:Boolean=false,val pages:Int=0){
        val preflightPages:Int get()=if(preflight)historyPageLimit(pages)else 0
        val duplicatePages:Int get()=if(duplicate)historyPageLimit(pages)else 0
    }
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
