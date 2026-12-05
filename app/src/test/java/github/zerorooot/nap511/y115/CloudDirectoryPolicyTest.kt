package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class CloudDirectoryPolicyTest {
    @Test fun classificationCanBeDisabled(){
        val link="magnet:?xt=urn:btih:0123456789012345678901234567890123456789&dn=LTX"
        assertEquals("LTX",CloudDirectoryLayout().tempCategory(link))
        assertNull(CloudDirectoryLayout(classifyTemp=false).tempCategory(link))
    }
    @Test fun defaultLayoutIsValid(){CloudDirectoryLayout().validate()}
    @Test fun invalidNames(){listOf("",".","..","a/b","a\\b"," a").forEach{assertFalse(CloudDirectoryPolicy.validName(it))}}
    @Test fun rejectsDuplicateChildrenAndRootSave(){
        assertTrue(runCatching{CloudDirectoryLayout(temp="A",played="a").validate()}.isFailure)
        assertTrue(runCatching{CloudDirectoryLayout(manualCid="0").validate()}.isFailure)
    }
    @Test fun preservesLegacyRetention(){assertEquals(7,CloudDirectoryPolicy.retention(-1,7));assertEquals(0,CloudDirectoryPolicy.retention(0,7));assertEquals(30,CloudDirectoryPolicy.retention(90,0))}
}
