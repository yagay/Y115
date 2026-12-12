package github.zerorooot.nap511.y115
import github.zerorooot.nap511.data.model.OfflineTask
import org.junit.Assert.*
import org.junit.Test
class HistoryCategoryPolicyTest{
    private val hash="0123456789abcdef0123456789abcdef01234567"
    private val record=PreviewRecord("a","k",hash,"12","9","Y115-preview-abc",1L,2L,submitted=true)
    @Test fun onlyCompletedHashAndExactIdMatch(){
        val task=OfflineTask(infoHash=hash,status=2,fileId="12",name="LTX")
        assertTrue(HistoryCategoryPolicy.matches(record,task))
        assertFalse(HistoryCategoryPolicy.matches(record,task.copy(fileId="13")))
        assertFalse(HistoryCategoryPolicy.matches(record,task.copy(status=1)))
        assertFalse(HistoryCategoryPolicy.matches(record.copy(superseded=true),task))
        assertFalse(HistoryCategoryPolicy.matches(record,task.copy(infoHash="1".repeat(40))))
    }
    @Test fun positiveEvidenceAndNoDowngrade(){
        assertTrue(HistoryCategoryPolicy.positive(record,null,true))
        assertTrue(HistoryCategoryPolicy.positive(record,OfflineTask(name="x-ltx"),false))
        assertEquals("LTX",HistoryCategoryPolicy.target(false,true))
        assertNull(HistoryCategoryPolicy.target(false,false))
        assertEquals("LTX",HistoryCategoryPolicy.target(true,false))
    }
}
