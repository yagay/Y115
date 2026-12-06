package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class TempCategoryPolicyTest {
    @Test fun completedTaskUsesActualNamesAndPaths(){
        assertEquals("LTX",TempCategoryPolicy.completedCategory("Example",listOf("folder/Example-ltx.mp4"),true))
        assertEquals("LTX",TempCategoryPolicy.completedCategory("Example LTX",emptyList(),false))
        assertEquals("其他",TempCategoryPolicy.completedCategory("Example",listOf("Example.mp4"),true))
        assertNull(TempCategoryPolicy.completedCategory("Example",emptyList(),false))
        assertNull(TempCategoryPolicy.completedCategory(null,emptyList(),true))
    }
    private val link="magnet:?xt=urn:btih:0123456789012345678901234567890123456789"
    @Test fun classifiesOnlyDisplayName(){
        assertEquals("LTX",TempCategoryPolicy.category("$link&dn=Example-%4c%54%58"))
        assertEquals("LTX",TempCategoryPolicy.category("$link&dn=Example-ltx"))
        assertEquals("其他",TempCategoryPolicy.category("$link&dn=Example&tr=https%3A%2F%2Fltx.example"))
        assertEquals("其他",TempCategoryPolicy.category(link))
        assertEquals("其他",TempCategoryPolicy.category("$link&dn=%GG"))
        assertEquals("其他",TempCategoryPolicy.category("$link&dn=LTX&dn=Other"))
    }
    @Test fun prefersResolvedName(){
        assertEquals("LTX",TempCategoryPolicy.category(link,"Example LTX"))
        assertEquals("其他",TempCategoryPolicy.category("$link&dn=LTX","Example"))
    }
}
