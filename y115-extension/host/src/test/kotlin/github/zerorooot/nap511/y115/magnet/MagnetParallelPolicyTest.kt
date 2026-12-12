package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Test

class MagnetParallelPolicyTest{
    @Test fun boundedConcurrency(){
        assertEquals(3,MagnetParallelPolicy.DEFAULT)
        assertEquals(1,MagnetParallelPolicy.limit(0))
        assertEquals(5,MagnetParallelPolicy.limit(100))
        assertEquals(3,MagnetParallelPolicy.effective(3,false))
        assertEquals(1,MagnetParallelPolicy.effective(5,true))
    }
}
