package github.zerorooot.nap511.y115
object OfflineQueuePolicy {
    private fun key(link:String)=MagnetIdentity.hash(link).ifBlank{link}
    fun normalize(values:Iterable<String>):List<String> = values.map{it.trim()}.filter{it.isNotBlank()}.distinctBy(::key)
    fun remaining(pending:Iterable<String>,submitted:Iterable<String>):List<String>{
        val sent=normalize(submitted).map(::key).toSet()
        return normalize(pending).filter{key(it) !in sent}
    }
}
