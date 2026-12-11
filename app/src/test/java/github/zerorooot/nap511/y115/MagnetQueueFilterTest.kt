package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class MagnetQueueFilterTest{
    private fun item(state:MagnetQueueState,detail:String="",reason:MagnetActionReason?=null)=
        MagnetQueueItem(state.name,"link","hash","title","0",state,detail,actionReason=reason)
    @Test fun localHistoryIsNotPendingOrConfirmation(){
        val local=item(MagnetQueueState.ACTION,reason=MagnetActionReason.HISTORY_LOCATION).asLocalExisting()
        assertEquals(MagnetQueueFilter.LOCAL_EXISTING,MagnetQueueFilter.category(local))
        assertFalse(MagnetQueueFilter.ACTION.matches(local))
        assertTrue(MagnetQueueFilter.ALL.matches(local))
        assertFalse(local.active)
        assertFalse(local.needsRefresh)
        assertTrue(local.completionKnown)
        assertEquals(MagnetStatusTone.SUCCESS,MagnetQueuePresentation.tone(local))
    }
    @Test fun authenticationAndUnknownMetadataAreNotSkipped(){
        val waiting=item(MagnetQueueState.WAITING_LOGIN)
        val unknown=item(LtxDecision.UNKNOWN.blockedState())
        val absent=item(LtxDecision.NON_LTX.blockedState())
        assertEquals(MagnetQueueFilter.WAITING_LOGIN,MagnetQueueFilter.category(waiting))
        assertEquals(MagnetQueueFilter.LTX_UNVERIFIED,MagnetQueueFilter.category(unknown))
        assertEquals(MagnetQueueFilter.SKIPPED,MagnetQueueFilter.category(absent))
        assertFalse(waiting.pending)
        assertFalse(unknown.pending)
        assertEquals(MagnetStatusTone.WARNING,MagnetQueuePresentation.tone(waiting))
        assertEquals(MagnetStatusTone.WARNING,MagnetQueuePresentation.tone(unknown))
        assertTrue(AccountLoginGate.explicitLoginRejection("请先登录115"))
        assertFalse(AccountLoginGate.explicitLoginRejection("网络超时"))
        assertFalse(AccountLoginGate.explicitLoginRejection("接口限流"))
    }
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
