package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class MagnetQueueFilterTest{
    private fun item(state:MagnetQueueState,detail:String="",reason:MagnetActionReason?=null)=
        MagnetQueueItem(state.name,"link","hash","title","0",state,detail,actionReason=reason)
    @Test fun groupsAreExclusiveAndCountsIncludeAll(){
        val items=listOf(
            item(MagnetQueueState.ACTION,reason=MagnetActionReason.NO_RESOURCE),
            item(MagnetQueueState.CLOUD,"云任务完成，等待文件同步"),
            item(MagnetQueueState.CLOUD,"已有云资源 · 点击查看"),
            item(MagnetQueueState.INDEXED),
            item(MagnetQueueState.RUNNING),
            item(MagnetQueueState.FAILED),
            item(MagnetQueueState.MANUAL),
            item(MagnetQueueState.SEED)
        )
        val counts=MagnetQueueFilter.counts(items)
        assertEquals(items.size,counts[MagnetQueueFilter.ALL])
        assertEquals(items.size,MagnetQueueFilter.entries.filter{it!=MagnetQueueFilter.ALL}.sumOf{counts[it]?:0})
        assertEquals(1,counts[MagnetQueueFilter.ACTION])
        assertEquals(1,counts[MagnetQueueFilter.DOWNLOADING])
        assertEquals(1,counts[MagnetQueueFilter.CLOUD])
        assertTrue(items.all{MagnetQueueFilter.ALL.matches(it)})
    }
}
