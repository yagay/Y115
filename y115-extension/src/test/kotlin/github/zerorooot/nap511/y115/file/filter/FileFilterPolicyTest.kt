package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class FileFilterPolicyTest{
    @Test fun folderAndFileTypes(){
        assertTrue(FileFilterPolicy.matches(FileFilterState(7),true,"folder","",false,"0"))
        assertFalse(FileFilterPolicy.matches(FileFilterState(7),false,"a.mp4","mp4",true,"123"))
        assertFalse(FileFilterPolicy.matches(FileFilterState(4),true,"folder","",false,"0"))
        assertTrue(FileFilterPolicy.matches(FileFilterState(4,100,500),false,"a.mkv","",false,"104857600"))
        assertFalse(FileFilterPolicy.matches(FileFilterState(4,100,500),false,"a.mkv","",false,"104857599"))
        assertTrue(FileFilterPolicy.matches(FileFilterState(minimum=100),true,"folder","",false,"0"))
        assertFalse(FileFilterState(7,100).valid)
    }
    @Test fun unitRoundTripAndBounds(){
        listOf(1,100,500,1024,5120,Int.MAX_VALUE).forEach{
            assertEquals(it,FileFilterPolicy.parseSize(FileFilterPolicy.formatSize(it,true),true))
        }
        assertEquals(1536,FileFilterPolicy.parseSize("1.5",true))
        assertNull(FileFilterPolicy.parseSize("-1",false))
        assertNull(FileFilterPolicy.parseSize("99999999999",true))
        assertFalse(FileFilterState(4,500,100).valid)
    }
    @Test fun deduplicateHistoryByFullParameterSet(){
        val a=FileSearchRecord("test",FileFilterState(4,100))
        val b=FileSearchRecord("test",FileFilterState(4,500))
        assertEquals(listOf(a,b),FileHistoryPolicy.recent(listOf(b,a),a,100))
        assertEquals(listOf(a),FileHistoryPolicy.recent(listOf(b),a,1))
    }
}
