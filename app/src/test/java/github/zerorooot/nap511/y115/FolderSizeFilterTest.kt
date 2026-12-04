package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class FolderSizeFilterTest{
    @Test fun preservesFoldersAndDisabledFilter(){
        assertTrue(FolderSizeFilter.visible(true,"0",500))
        assertTrue(FolderSizeFilter.visible(false,"unknown",0))
    }
    @Test fun appliesExactBinarySizeBoundary(){
        assertFalse(FolderSizeFilter.visible(false,"104857599",100))
        assertTrue(FolderSizeFilter.visible(false,"104857600",100))
        assertFalse(FolderSizeFilter.visible(false,"invalid",100))
        assertTrue(FolderSizeFilter.visible(false,"9223372036854775807",500))
    }
}
