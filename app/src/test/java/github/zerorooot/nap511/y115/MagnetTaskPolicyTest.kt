package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class MagnetTaskPolicyTest {
    @Test fun retryIsBoundedAndNeverScheduledWithoutEvidence(){
        assertEquals(301000L,MagnetTaskPolicy.nextRetryAt(MagnetRetryReason.DHT_TIMEOUT,0,1000L))
        assertEquals(1201000L,MagnetTaskPolicy.nextRetryAt(MagnetRetryReason.DHT_NO_NODES,1,1000L))
        assertEquals(0L,MagnetTaskPolicy.nextRetryAt(MagnetRetryReason.DHT_TIMEOUT,2,1000L))
        assertEquals(0L,MagnetTaskPolicy.nextRetryAt(null,0,1000L))
    }
}
