package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class LtxArchivePolicyTest {
    @Test fun strictThresholdAndVideoOnly(){
        val limit=LtxArchivePolicy.MIN_BYTES
        assertFalse(LtxArchivePolicy.accepts(limit.toString(),"a.mp4",true))
        assertTrue(LtxArchivePolicy.accepts((limit+1).toString(),"a.mp4",true))
        assertFalse(LtxArchivePolicy.accepts((limit+1).toString(),"a.txt",false))
        assertFalse(LtxArchivePolicy.accepts("unknown","a.mp4",true))
    }
}
