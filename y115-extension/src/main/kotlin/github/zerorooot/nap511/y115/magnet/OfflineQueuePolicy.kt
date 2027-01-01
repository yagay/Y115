package github.zerorooot.nap511.y115
object OfflineQueuePolicy {
    private fun key(link:String)=OfflineLink.parse(link)?.key?:link
    fun normalize(values:Iterable<String>):List<String> = values.mapNotNull{OfflineLink.parse(it)?.original}.distinctBy(::key)
    fun remaining(pending:Iterable<String>,submitted:Iterable<String>):List<String>{
        val sent=normalize(submitted).map(::key).toSet()
        return normalize(pending).filter{key(it) !in sent}
    }
}
