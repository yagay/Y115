package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class TempCategoryPolicyTest {
    private val link="magnet:?xt=urn:btih:0123456789012345678901234567890123456789"
    @Test fun classifiesOnlyDisplayName(){
        assertEquals("LTX",CloudDirectoryPolicy.tempCategory("$link&dn=Example-%4c%54%58"))
        assertEquals("LTX",CloudDirectoryPolicy.tempCategory("$link&dn=Example-ltx"))
        assertEquals("其他",CloudDirectoryPolicy.tempCategory("$link&dn=Example&tr=https%3A%2F%2Fltx.example"))
        assertEquals("其他",CloudDirectoryPolicy.tempCategory(link))
        assertEquals("其他",CloudDirectoryPolicy.tempCategory("$link&dn=%GG"))
        assertEquals("其他",CloudDirectoryPolicy.tempCategory("$link&dn=LTX&dn=Other"))
    }
    @Test fun prefersVerifiedNameAndSupportsLegacyLayout(){
        assertEquals("LTX",CloudDirectoryPolicy.tempCategory(link,"Example LTX"))
        assertEquals("其他",CloudDirectoryPolicy.tempCategory("$link&dn=LTX","Example"))
        assertNull(CloudDirectoryLayout(classifyTemp=false).tempCategory("$link&dn=LTX"))
        assertEquals("LTX",CloudDirectoryLayout().tempCategory("$link&dn=LTX"))
    }
}
