package github.zerorooot.nap511.y115

internal class MagnetPriorityDeferred:java.io.IOException("磁力解析优先，后台同步暂缓")

/** Account-scoped priority for active foreground/queued parsing, never a global network block. */
internal object MagnetParsePriority {
    private val lock=Any()
    private val counts=mutableMapOf<String,Int>()
    fun active(account:String)=synchronized(lock){(counts[account]?:0)>0}
    fun enter(account:String){synchronized(lock){counts[account]=(counts[account]?:0)+1}}
    fun leave(account:String){synchronized(lock){
        val n=(counts[account]?:0)-1
        if(n>0)counts[account]=n else counts.remove(account)
    }}
}
