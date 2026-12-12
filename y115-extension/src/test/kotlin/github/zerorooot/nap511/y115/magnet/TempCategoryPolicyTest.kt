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
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category("$link&dn=Example&tr=https%3A%2F%2Fltx.example"))
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category(link))
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category("$link&dn=%GG"))
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category("$link&dn=LTX&dn=Other"))
    }
    @Test fun preservesPositiveEvidenceFromEitherName(){
        assertEquals("LTX",TempCategoryPolicy.category(link,"Example LTX"))
        assertEquals("LTX",TempCategoryPolicy.category("$link&dn=LTX","Example"))
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category(link,"Example"))
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category(link,"磁力 012345678901"))
        assertEquals(TempCategoryPolicy.UNKNOWN,TempCategoryPolicy.category(link,"Y115-preview-abc"))
    }
    @Test fun automaticReclassificationOnlyPromotesLtx(){
        assertNull(TempCategoryPolicy.automaticSkip(null,false,true))
        assertEquals(CategorySkip.NO_LTX_EVIDENCE,TempCategoryPolicy.automaticSkip(null,false,false))
        assertEquals(CategorySkip.ALREADY_LTX,TempCategoryPolicy.automaticSkip(null,true,false))
        assertEquals(CategorySkip.ALREADY_LTX,TempCategoryPolicy.automaticSkip(null,true,true))
        assertEquals(CategorySkip.MANUAL,TempCategoryPolicy.automaticSkip(TempCategoryPolicy.OTHER,false,true))
        assertEquals(CategorySkip.MANUAL,TempCategoryPolicy.automaticSkip(TempCategoryPolicy.LTX,false,true))
        assertEquals("未发现 LTX 证据，保留原位",FolderCategoryResult(skipped=CategorySkip.NO_LTX_EVIDENCE).message)
    }
}
