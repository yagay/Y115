package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class FileFilterPolicyTest{
    @Test fun folderAndFileTypes(){
        assertTrue(FileFilterPolicy.matches(FileFilterState(7),true,"folder","",false,"0"))
        assertFalse(FileFilterPolicy.matches(FileFilterState(7),false,"a.mp4","mp4",true,"123"))
        for(type in 0..7){
            assertTrue(FileFilterPolicy.matches(FileFilterState(type),true,"folder","",false,"0"))
            assertEquals(type in 1..6,FileFilterState(type).filesOnlySelection)
        }
        assertTrue(FileFilterPolicy.matches(FileFilterState(4,100,500),true,"folder","",false,"0"))
        assertTrue(FileFilterState(4,100,500).filesOnlySelection)
        assertTrue(FileFilterState(minimum=100).filesOnlySelection)
        assertFalse(FileFilterState(7).filesOnlySelection)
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
    @Test fun scopeIsPartOfHistoryAndActiveFilter(){
        val current=FileFilterState(4,100)
        val recursive=current.copy(recursive=true)
        assertTrue(FileFilterState(recursive=true).active)
        assertTrue(recursive.label().contains("包含子文件夹"))
        assertEquals(listOf(recursive,current),FileHistoryPolicy.recent(listOf(current),recursive,10))
    }
    @Test fun maximumOnlyIsInclusiveAndPrefersSmallFiles(){
        val state=FileFilterState(maximum=300,recursive=true)
        assertTrue(state.valid)
        assertTrue(state.preferSmallFiles)
        assertTrue(FileFilterPolicy.matches(state,false,"a.mp4","mp4",true,"104857600"))
        assertTrue(FileFilterPolicy.matches(state,false,"a.mp4","mp4",true,"314572800"))
        assertFalse(FileFilterPolicy.matches(state,false,"a.mp4","mp4",true,"314572801"))
        assertFalse(FileFilterPolicy.matches(state,false,"a.mp4","mp4",true,"bad"))
        assertFalse(FileFilterState(minimum=300).preferSmallFiles)
        assertFalse(FileFilterState(minimum=100,maximum=300).preferSmallFiles)
    }
    @Test fun sortedSizeBoundary(){
        val max=FileFilterState(maximum=300)
        val min=FileFilterState(minimum=500)
        val range=FileFilterState(minimum=100,maximum=300)
        fun mib(vararg n:Long)=n.map{it*1048576L}
        assertEquals(true,max.sizeQueryAscending)
        assertEquals(false,min.sizeQueryAscending)
        assertEquals(true,range.sizeQueryAscending)
        assertNull(FileFilterState().sizeQueryAscending)
        assertEquals(SizeBoundaryDecision(true,false),SizeBoundaryPolicy.evaluate(max,true,mib(10,300)))
        assertEquals(SizeBoundaryDecision(true,true),SizeBoundaryPolicy.evaluate(max,true,mib(10,300,301)))
        assertEquals(SizeBoundaryDecision(true,false),SizeBoundaryPolicy.evaluate(min,true,mib(900,500)))
        assertEquals(SizeBoundaryDecision(true,true),SizeBoundaryPolicy.evaluate(min,true,mib(900,500,499)))
        assertEquals(SizeBoundaryDecision(true,true),SizeBoundaryPolicy.evaluate(range,true,mib(10,100,300,301)))
        assertEquals(SizeBoundaryDecision(false,false),SizeBoundaryPolicy.evaluate(max,true,mib(10,350,100)))
        assertEquals(SizeBoundaryDecision(false,false),SizeBoundaryPolicy.evaluate(max,false,mib(10,350)))
        assertEquals(SizeBoundaryDecision(false,false),SizeBoundaryPolicy.evaluate(max,true,listOf(10L,null,400L*1048576L)))
        assertEquals(SizeBoundaryDecision(false,false),SizeBoundaryPolicy.evaluate(max,true,emptyList()))
        // Cross-page inversion must not trigger a stop.
        assertFalse(SizeBoundaryPolicy.evaluate(max,true,mib(10,200,100,400)).reached)
    }
    @Test fun nativeRangeParametersUseLongBytesAndCorrectScope(){
        val max=FileFilterState(maximum=300,recursive=true)
        assertNull(max.minimumBytes)
        assertEquals(314572800L,max.maximumBytes)
        assertEquals(99,max.serverFileType)
        assertNull(FileFilterState(maximum=300).serverFileType)
        assertEquals(4,FileFilterState(type=4,maximum=300,recursive=true).serverFileType)
        assertEquals(5368709120L,FileFilterState(minimum=5120).minimumBytes)
        assertNull(FileFilterState(minimum=5120).maximumBytes)
    }
    @Test fun paginationDeltaUsesIdentityNotRawResponseCount(){
        assertEquals(setOf("c","d"),FilterPagePolicy.newIds(listOf("a","b"),listOf("b","c","c","d","")))
        assertTrue(FilterPagePolicy.repeated(listOf("a","b"),listOf("b","a","b")))
        assertFalse(FilterPagePolicy.repeated(listOf("a"),listOf("a","b")))
        assertFalse(FilterPagePolicy.repeated(listOf("a"),emptyList()))
        assertEquals(1,FilterPagePolicy.firstNewIndex(listOf("a","d","c","b"),listOf("a","b"),listOf("a","b","c","d")))
        assertEquals(-1,FilterPagePolicy.firstNewIndex(listOf("a","b"),listOf("a","b"),listOf("a","b")))
        assertEquals(-1,FilterPagePolicy.firstNewIndex(listOf("a","folder"),listOf("a"),listOf("a")))
    }
}
