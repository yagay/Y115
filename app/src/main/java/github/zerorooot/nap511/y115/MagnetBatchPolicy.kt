package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineUrlSubmitResponse

enum class BatchSubmitOutcome { UNKNOWN, ACCEPTED, REJECTED }
data class BatchDownloadReceipt(val hash:String,val root:String,val created:Long,
    val outcome:BatchSubmitOutcome=BatchSubmitOutcome.UNKNOWN,val resourceId:String?=null,
    val migrationCid:String?=null,val migrationParent:String?=null,val migrationName:String?=null,val convertedCid:String?=null){
    val playbackKey get()="batch:$hash:$root"
}

object MagnetBatchPolicy {
    const val DEFAULT=10
    const val MAX=20
    const val COLLECT_MS=2500L
    fun collectNeeded(queued:Int,target:Int)=queued in 1 until limit(target)
    fun limit(value:Int)=value.coerceIn(1,MAX)
    /** Never assume result order or treat a batch envelope as proof of individual acceptance. */
    fun outcomes(hashes:Set<String>,response:OfflineUrlSubmitResponse):Map<String,BatchSubmitOutcome>{
        val rows=response.result.orEmpty()
        return hashes.associateWith{hash->
            val matches=rows.filter{row->
                val explicit=row.infoHash?.trim()?.lowercase().orEmpty()
                val urlHash=row.url?.let(MagnetIdentity::hash).orEmpty()
                (explicit==hash||urlHash==hash)&&
                    (explicit.isBlank()||explicit==hash)&&(urlHash.isBlank()||urlHash==hash)
            }
            if(matches.size!=1)BatchSubmitOutcome.UNKNOWN
            else if(matches.single().state&&response.state)BatchSubmitOutcome.ACCEPTED
            else if(!matches.single().state)BatchSubmitOutcome.REJECTED
            else BatchSubmitOutcome.UNKNOWN
        }
    }
    fun distinctResource(root:String,resource:String)=DirectoryScope.validId(root)&&root!="0"&&
        DirectoryScope.validId(resource)&&resource!="0"&&resource!=root
}
