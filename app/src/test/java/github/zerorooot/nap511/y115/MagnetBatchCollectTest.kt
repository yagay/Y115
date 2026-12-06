package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class MagnetBatchCollectTest{
    @Test fun collectionIsBoundedAndSkipsFullOrEmptyQueue(){
        assertTrue(MagnetBatchPolicy.collectNeeded(1,10))
        assertTrue(MagnetBatchPolicy.collectNeeded(9,10))
        assertFalse(MagnetBatchPolicy.collectNeeded(0,10))
        assertFalse(MagnetBatchPolicy.collectNeeded(10,10))
        assertFalse(MagnetBatchPolicy.collectNeeded(20,10))
        assertFalse(MagnetBatchPolicy.collectNeeded(1,1))
        assertEquals(2500L,MagnetBatchPolicy.COLLECT_MS)
    }
}
