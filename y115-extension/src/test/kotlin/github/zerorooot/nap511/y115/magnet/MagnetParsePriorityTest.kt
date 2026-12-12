package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class MagnetParsePriorityTest {
    @Test fun leasesAreAccountScopedAndBalanced(){
        MagnetParsePriority.enter("test-a")
        MagnetParsePriority.enter("test-a")
        try{
            assertTrue(MagnetParsePriority.active("test-a"))
            assertFalse(MagnetParsePriority.active("test-b"))
            MagnetParsePriority.leave("test-a")
            assertTrue(MagnetParsePriority.active("test-a"))
        }finally{MagnetParsePriority.leave("test-a")}
        assertFalse(MagnetParsePriority.active("test-a"))
    }
}
