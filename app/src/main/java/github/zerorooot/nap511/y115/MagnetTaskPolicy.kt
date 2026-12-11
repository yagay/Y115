package github.zerorooot.nap511.y115
enum class MagnetTaskStage { DISCOVERY, METADATA, HISTORY, READY_TO_SUBMIT, SUBMITTING, CLOUD_PENDING, CLOUD_READY, CLOUD_FAILED }
enum class MagnetRetryReason { DHT_TIMEOUT, DHT_NO_NODES, DHT_NO_METADATA, NETWORK, RATE_LIMIT }
object MagnetTaskPolicy {
    const val MAX_AUTOMATIC_RETRIES=2
    fun nextRetryAt(reason:MagnetRetryReason?,attempt:Int,now:Long):Long {
        if(reason==null||attempt>=MAX_AUTOMATIC_RETRIES)return 0L
        return now+when(reason){
            MagnetRetryReason.RATE_LIMIT->15*60_000L
            else->if(attempt==0)5*60_000L else 20*60_000L
        }
    }
}
