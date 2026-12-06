package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineTask
import org.junit.Assert.*
import org.junit.Test

class CompletedMagnetEvidenceTest {
    private val hash="0123456789abcdef0123456789abcdef01234567"
    private val alias="1111111111111111111111111111111111111111"
    @Test fun completedTasksPreserveServerAndOriginalHash() {
        val task=OfflineTask(infoHash=hash.uppercase(),status=2,url="magnet:?xt=urn:btih:"+alias)
        assertEquals(setOf(hash,alias),CompletedMagnetEvidence.hashes(listOf(task,task)))
    }
    @Test fun acceptedPendingFailedOrInvalidTasksNeverBecomeCompletion() {
        assertTrue(CompletedMagnetEvidence.hashes(listOf(
            OfflineTask(infoHash=hash,status=0),
            OfflineTask(infoHash=hash,status=1),
            OfflineTask(infoHash=hash,status=-1),
            OfflineTask(infoHash="invalid",status=2,url="magnet:?xt=urn:btih:"+alias))).isEmpty())
    }
}
