package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineUrlSubmitResponse
import org.junit.Assert.*
import org.junit.Test

class MagnetBatchPolicyTest {
    @Test fun partialAndUnorderedResults(){
        val a="a".repeat(40);val b="b".repeat(40);val c="c".repeat(40)
        val response=OfflineUrlSubmitResponse(state=true,result=listOf(
            OfflineUrlSubmitResponse(state=false,infoHash=b),
            OfflineUrlSubmitResponse(state=true,infoHash=a)))
        val result=MagnetBatchPolicy.outcomes(setOf(a,b,c),response)
        assertEquals(BatchSubmitOutcome.ACCEPTED,result[a])
        assertEquals(BatchSubmitOutcome.REJECTED,result[b])
        assertEquals(BatchSubmitOutcome.UNKNOWN,result[c])
        assertEquals(BatchSubmitOutcome.UNKNOWN,MagnetBatchPolicy.outcomes(setOf(a),OfflineUrlSubmitResponse(state=true))[a])
    }
    @Test fun rejectSharedRoot(){
        assertFalse(MagnetBatchPolicy.distinctResource("123","123"))
        assertFalse(MagnetBatchPolicy.distinctResource("123","0"))
        assertTrue(MagnetBatchPolicy.distinctResource("123","456"))
    }
}
