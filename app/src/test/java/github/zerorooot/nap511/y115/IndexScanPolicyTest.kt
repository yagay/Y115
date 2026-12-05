package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Test

class IndexScanPolicyTest {
    @Test fun automaticVerificationNeverReadsHistory(){
        assertEquals(0,IndexScanPolicy.historyBudget(false,200))
        assertEquals(0,IndexScanPolicy.historyBudget(false,3))
    }
    @Test fun manualDiscoveryHonorsConfiguredBudget(){
        assertEquals(3,IndexScanPolicy.historyBudget(true,3))
        assertEquals(0,IndexScanPolicy.historyBudget(true,0))
        assertEquals(200,IndexScanPolicy.historyBudget(true,500))
    }
    @Test fun progressUsesBoundedPageTotal(){
        assertEquals(3,IndexScanPolicy.progressTotal(200,3))
        assertEquals(2,IndexScanPolicy.progressTotal(2,3))
        assertEquals(3,IndexScanPolicy.progressTotal(0,3))
    }
    @Test fun unknownAndAmbiguousFoldersRemainPending(){
        val targets=setOf("one","two","three")
        assertEquals(2,IndexScanPolicy.pendingCount(targets,mapOf("one" to setOf("a"),"two" to setOf("b","c"))))
    }
}
