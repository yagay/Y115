package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class MaintenanceReadPolicyTest {
    @Test fun sharedWindowAndClockRollback(){
        val start=1000000L
        assertTrue(MaintenanceReadPolicy.available(start,start,11,12))
        assertFalse(MaintenanceReadPolicy.available(start,start,12,12))
        assertTrue(MaintenanceReadPolicy.available(start+MaintenanceReadPolicy.WINDOW_MS,start,12,12))
        assertFalse(MaintenanceReadPolicy.available(start-1,start,0,12))
        assertEquals(4,MaintenanceReadPolicy.limit(0))
        assertEquals(24,MaintenanceReadPolicy.limit(99))
    }
    @Test fun cooldown(){assertFalse(MaintenanceReadPolicy.due(100,101));assertTrue(MaintenanceReadPolicy.due(101,101))}
}
