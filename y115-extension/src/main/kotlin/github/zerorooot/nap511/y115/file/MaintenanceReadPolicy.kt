package github.zerorooot.nap511.y115

object MaintenanceReadPolicy {
    const val WINDOW_MS=10*60*1000L
    const val DEFAULT_LIMIT=12
    const val DEFAULT_BATCH=8
    const val FAILURE_DELAY_MS=6*60*60*1000L
    fun limit(value:Int)=value.coerceIn(4,24)
    fun available(now:Long,start:Long,used:Int,limit:Int):Boolean =
        now>=start && (now-start>=WINDOW_MS || used<limit(limit))
    fun due(now:Long,next:Long)=next<=now
}
