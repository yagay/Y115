package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class DirectoryRequestGuardTest {
    @Test fun cooldownHonorsServerAndRejectsOnlyRelevantCodes(){
        assertEquals(300000L,DirectoryRequestGuard.cooldownMillis(405))
        assertEquals(120000L,DirectoryRequestGuard.cooldownMillis(429,"120"))
        assertEquals(60000L,DirectoryRequestGuard.cooldownMillis(503,"2"))
        assertEquals(0L,DirectoryRequestGuard.cooldownMillis(404))
    }
    @Test fun budgetStopsBeforeAdditionalNetworkRead(){
        val b=DirectoryBudget(2)
        b.take();b.take()
        try{b.take();fail("expected budget stop")}catch(e:DirectoryScanStopped){assertTrue(DirectoryRequestGuard.stop(e))}
    }
}
