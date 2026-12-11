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

    @Test fun maximumOnlyAndCombinedBounds(){
        assertTrue(FolderSizeFilter.visible(false,"104857600",0,100))
        assertFalse(FolderSizeFilter.visible(false,"104857601",0,100))
        assertFalse(FolderSizeFilter.visible(false,"invalid",0,100))
        assertTrue(FolderSizeFilter.visible(true,"0",100,200))
        assertFalse(FolderSizeFilter.visible(false,"104857599",100,200))
        assertTrue(FolderSizeFilter.visible(false,"104857600",100,200))
        assertTrue(FolderSizeFilter.visible(false,"209715200",100,200))
        assertFalse(FolderSizeFilter.visible(false,"209715201",100,200))
    }
    @Test fun largeBoundsAndInvalidRange(){
        assertEquals(2048,FolderSizeFilter.normalize(2048))
        assertTrue(FolderSizeFilter.visible(false,"2147483648",2048,2048))
        assertFalse(FolderSizeFilter.visible(false,"2147483649",0,2048))
        assertFalse(FolderSizeFilter.valid(200,100))
        assertFalse(FolderSizeFilter.visible(false,"157286400",200,100))
        assertTrue(FolderSizeFilter.valid(2048,0))
        assertTrue(FolderSizeFilter.visible(false,"9223372036854775807",0,0))
    }
}
