package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class LtxConflictPolicyTest {
    @Test fun contentRequiresValidShaAndSize(){
        val sha="a".repeat(40)
        assertTrue(LtxConflictPolicy.sameContent(sha,sha.uppercase(),"100","100"))
        assertFalse(LtxConflictPolicy.sameContent(sha,sha,"100","101"))
        assertFalse(LtxConflictPolicy.sameContent("","","100","100"))
    }
    @Test fun namesPreserveExtension(){
        assertEquals("video [abcdef12].mp4",LtxConflictPolicy.candidate("video.mp4","abcdef1234",LtxConflictPolicy.SMART,1))
        assertEquals("video [abcdef12-2].mp4",LtxConflictPolicy.candidate("video.mp4","abcdef1234",LtxConflictPolicy.HASH,2))
        assertEquals("video [2].mp4",LtxConflictPolicy.candidate("video.mp4","abcdef1234",LtxConflictPolicy.NUMBER,2))
    }
}
