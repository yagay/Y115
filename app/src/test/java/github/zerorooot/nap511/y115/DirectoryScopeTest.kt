package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class DirectoryScopeTest {
    @Test fun exactPage(){assertTrue(DirectoryScope.matches("123","123","123"))}
    @Test fun fallbackBreadcrumb(){assertTrue(DirectoryScope.matches("123","","123"))}
    @Test fun rejectConflict(){assertFalse(DirectoryScope.matches("123","456","123"))}
    @Test fun rejectMissing(){assertFalse(DirectoryScope.matches("123","",null))}
    @Test fun root(){assertTrue(DirectoryScope.matches("0","0","0"))}
    @Test fun rejectAncestor(){assertFalse(DirectoryScope.childFolder("123","0","123"));assertFalse(DirectoryScope.childFolder("123","123","123"))}
    @Test fun childParent(){assertTrue(DirectoryScope.childFolder("123","456","123"));assertFalse(DirectoryScope.childFolder("123","456","789"))}
    @Test fun fileScope(){assertTrue(DirectoryScope.fileBelongs("123","","123"));assertFalse(DirectoryScope.fileBelongs("123","456","123"))}
}
