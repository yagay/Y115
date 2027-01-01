package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineTask
import org.junit.Assert.*
import org.junit.Test

class OfflineFloatingIdentityTest {
    @Test fun urlAttemptIdentityIsStableAndDoesNotExposeLink(){
        val link="https://example.test/download?token=private"
        val row=OfflineUrlItem(link,link,"download","0",attemptId="a")
        assertTrue(row.active)
        assertEquals("HTTPS",row.protocolLabel)
        assertEquals(row.floatId,row.copy(state=OfflineUrlState.DOWNLOADING,progress=42).floatId)
        assertNotEquals(row.floatId,row.copy(attemptId="b").floatId)
        assertFalse(row.floatId.contains("private"))
        assertFalse(row.copy(state=OfflineUrlState.COMPLETED).active)
        assertFalse(row.copy(state=OfflineUrlState.FAILED).active)
    }

    @Test fun seedAssociationRequiresExactTorrentIdentity(){
        val hash="0123456789abcdef0123456789abcdef01234567"
        val link="magnet:?xt=urn:btih:$hash"
        val row=OfflineUrlItem(link,"bt:$hash","BT","0",state=OfflineUrlState.VERIFY,seedSubmission=true)
        assertEquals("BT",row.protocolLabel)
        assertTrue(matches(row,OfflineTask(infoHash=hash)))
        assertTrue(matches(row,OfflineTask(url=link)))
        assertFalse(matches(row,OfflineTask(infoHash="a".repeat(40))))
        assertFalse(matches(row,OfflineTask(infoHash=hash,url="https://example.test/file")))
    }
    @Test fun explicitFileSelectionOverridesAutomaticSubmit(){
        assertTrue(MagnetRoutePolicy.directCloud(true,true))
        assertFalse(MagnetRoutePolicy.directCloud(true,true,selectionOnly=true))
    }

    @Test fun freshAttemptDoesNotBindHistoricalCompletion(){
        val link="https://example.test/file"
        val now=1_800_000_000_000L
        val row=OfflineUrlItem(link,OfflineLink.parse(link)!!.key,"download","1",submittedAt=now,freshAccepted=true)
        assertFalse(matches(row,OfflineTask(url=link,addTime=now/1000-600,status=2)))
        assertTrue(matches(row,OfflineTask(url=link,addTime=now/1000,status=2)))
        assertFalse(matches(row,OfflineTask(url=link,status=2)))
        assertTrue(matches(row.copy(duplicateReceipt=true),OfflineTask(url=link,addTime=now/1000-600,status=2)))
    }

    @Test fun receiptHashCannotBeOverriddenBySameLink(){
        val link="ed2k://|file|example.mp4|123|0123456789abcdef0123456789abcdef|/"
        val row=OfflineUrlItem(link,OfflineLink.parse(link)!!.key,"download","1",serverHash="receipt")
        assertFalse(matches(row,OfflineTask(url=link,infoHash="different")))
        assertTrue(matches(row,OfflineTask(infoHash="receipt")))
        assertFalse(matches(row,OfflineTask(infoHash="0123456789abcdef0123456789abcdef")))
    }
    @Test fun retryRequiresTerminalOrRepeatedlyUnresolvedState(){
        val link="https://example.test/file"
        val row=OfflineUrlItem(link,OfflineLink.parse(link)!!.key,"download","1",state=OfflineUrlState.VERIFY)
        assertFalse(row.mayRetry)
        assertTrue(row.copy(lookupAttempts=5).mayRetry)
        assertTrue(row.copy(state=OfflineUrlState.FAILED).mayRetry)
        assertFalse(row.copy(state=OfflineUrlState.FAILED,seedSubmission=true).mayRetry)
    }
    @Test fun duplicateWaitsForUserDecision(){
        val link="https://example.test/file"
        val row=OfflineUrlItem(link,OfflineLink.parse(link)!!.key,"download","1",state=OfflineUrlState.VERIFY,duplicateReceipt=true)
        assertTrue(row.duplicateNeedsDecision)
        assertFalse(row.active)
        assertTrue(row.mayRetry)
        assertFalse(row.copy(seedSubmission=true).mayRetry)
        assertTrue(row.copy(manualDuplicateCheck=true).active)
        assertFalse(row.copy(manualDuplicateCheck=true).mayRetry)
        assertTrue(row.copy(duplicateReceipt=false,detail="10008 任务已存在，等待关联").duplicateNeedsDecision)
    }
}
