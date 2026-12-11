package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class MagnetBatchPolicyTest {
    @Test fun rejectSharedRoot(){
        assertFalse(MagnetBatchPolicy.distinctResource("123","123"))
        assertFalse(MagnetBatchPolicy.distinctResource("123","0"))
        assertTrue(MagnetBatchPolicy.distinctResource("123","456"))
    }
}
