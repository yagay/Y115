package github.zerorooot.nap511.y115

/** Bounded, synchronized LRU; expiry is measured from insertion, not from last access. */
class ExpiringCache<K,V>(private val capacity:Int,private val ttlMs:Long,private val now:()->Long) {
    init {require(capacity>0 && ttlMs>0)}
    private data class Entry<V>(val value:V,val time:Long)
    private val values=LinkedHashMap<K,Entry<V>>(16,0.75f,true)
    @Synchronized fun get(key:K):V? {
        val item=values[key]?:return null
        val elapsed=now()-item.time
        if(elapsed<0 || elapsed>=ttlMs){values.remove(key);return null}
        return item.value
    }
    @Synchronized fun put(key:K,value:V){
        values[key]=Entry(value,now())
        while(values.size>capacity)values.remove(values.keys.first())
    }
    @Synchronized fun remove(key:K){values.remove(key)}
    @Synchronized fun clear(){values.clear()}
}
