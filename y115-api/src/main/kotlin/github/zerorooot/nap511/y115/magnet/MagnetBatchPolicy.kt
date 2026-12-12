package github.zerorooot.nap511.y115

enum class BatchSubmitOutcome { UNKNOWN, ACCEPTED, REJECTED }
data class BatchDownloadReceipt(val hash:String,val root:String,val created:Long,
    val outcome:BatchSubmitOutcome=BatchSubmitOutcome.UNKNOWN,val resourceId:String?=null,
    val migrationCid:String?=null,val migrationParent:String?=null,val migrationName:String?=null,val convertedCid:String?=null){
    val playbackKey get()="batch:$hash:$root"
}

/** Historical receipt compatibility only. No batch submission or conversion. */
object MagnetBatchPolicy {
    fun distinctResource(root:String,resource:String)=DirectoryScope.validId(root)&&root!="0"&&
        DirectoryScope.validId(resource)&&resource!="0"&&resource!=root
}
