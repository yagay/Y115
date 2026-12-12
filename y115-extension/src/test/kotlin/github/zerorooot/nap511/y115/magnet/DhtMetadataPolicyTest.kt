package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class DhtMetadataPolicyTest {
    @Test fun defaultsAndMaximumAreBounded(){
        val defaults=DhtMetadataPolicy()
        assertEquals(60,defaults.timeout)
        assertEquals(2,defaults.attempts)
        assertEquals(122,defaults.maximumSeconds)
        assertEquals(3,DhtMetadataPolicy.MAX_PARALLEL)
        assertEquals(184,DhtMetadataPolicy(999,999).maximumSeconds)
    }
    @Test fun noRetryAndMinimumTimeout(){
        val policy=DhtMetadataPolicy(-1,-1)
        assertEquals(15,policy.timeout)
        assertEquals(1,policy.attempts)
        assertEquals(15,policy.maximumSeconds)
    }
}
