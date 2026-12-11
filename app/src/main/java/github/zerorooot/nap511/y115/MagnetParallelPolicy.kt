package github.zerorooot.nap511.y115

object MagnetParallelPolicy {
    const val DEFAULT=3
    const val MAX=5
    fun limit(value:Int)=value.coerceIn(1,MAX)
    fun effective(value:Int,backoff:Boolean)=if(backoff)1 else limit(value)
    fun rateLimited(error:Throwable):Boolean =
        generateSequence(error){it.cause}.take(8).any{
            it is CloudReadDeferred || it is retrofit2.HttpException && it.code() in setOf(405,429,503)
        }
}
