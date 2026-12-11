package github.zerorooot.nap511.y115

/** Bounded metadata-only lookup. No media download or automatic cloud fallback. */
data class DhtMetadataPolicy(val timeoutSeconds:Int=DEFAULT_TIMEOUT,val retries:Int=DEFAULT_RETRIES) {
    val timeout get()=timeoutLimit(timeoutSeconds)
    val attempts get()=retryLimit(retries)+1
    val maximumSeconds get()=timeout*attempts+(attempts-1)*2
    companion object {
        const val DEFAULT_TIMEOUT=60
        const val DEFAULT_RETRIES=1
        const val MAX_PARALLEL=3
        fun timeoutLimit(value:Int)=value.coerceIn(15,60)
        fun retryLimit(value:Int)=value.coerceIn(0,2)
    }
}
