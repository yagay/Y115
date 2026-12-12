package github.zerorooot.nap511.y115
data class SelectableFile<K>(val id:K,val name:String,val bytes:Long,val video:Boolean=false,val eligible:Boolean=true)
object SelectionPolicy {
    /** Stable display-only partition; original file indices and submission/playback order are unchanged. */
    fun <T> selectedFirst(items:Iterable<T>,isSelected:(T)->Boolean):List<T> {
        val (selected,remaining)=items.partition(isSelected)
        return selected+remaining
    }
    fun <K> selected(item:SelectableFile<K>,minMiB:Int,videoOnly:Boolean,override:Boolean?=null):Boolean =
        item.eligible && (override ?: MagnetFilter.matches(item.name,item.bytes,minMiB,videoOnly,item.video))
    fun <K> defaults(items:Iterable<SelectableFile<K>>,minMiB:Int,videoOnly:Boolean,overrides:Map<K,Boolean> = emptyMap()):Set<K> =
        items.filter{selected(it,minMiB,videoOnly,overrides[it.id])}.mapTo(linkedSetOf()){it.id}
    fun <K> all(items:Iterable<SelectableFile<K>>):Set<K> = items.filter{it.eligible}.mapTo(linkedSetOf()){it.id}
    fun <K> inverse(items:Iterable<SelectableFile<K>>,current:Set<K>):Set<K> = all(items)-current
}
