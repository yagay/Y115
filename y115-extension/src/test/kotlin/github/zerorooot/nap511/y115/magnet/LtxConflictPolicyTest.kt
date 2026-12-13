package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class LtxConflictPolicyTest {
    @Test fun contentRequiresValidShaAndSize(){
        val sha="a".repeat(40)
        assertTrue(LtxConflictPolicy.sameContent(sha,sha.uppercase(),"100","100"))
        assertFalse(LtxConflictPolicy.sameContent(sha,sha,"100","101"))
        assertFalse(LtxConflictPolicy.sameContent("","","100","100"))
    }
    @Test fun onlyExplicitNameConflictTriggersRename(){
        assertTrue(LtxConflictPolicy.isNameConflict("目标目录存在同名文件"))
        assertTrue(LtxConflictPolicy.isNameConflict("文件名已存在"))
        assertTrue(LtxConflictPolicy.isNameConflict("File name already exists"))
        assertFalse(LtxConflictPolicy.isNameConflict("移动操作尚未执行完成，请稍后再试"))
        assertFalse(LtxConflictPolicy.isNameConflict("操作失败"))
        assertFalse(LtxConflictPolicy.isNameConflict("同名检查网络超时"))
        assertFalse(LtxConflictPolicy.isNameConflict("HTTP 429"))
    }
    @Test fun namesPreserveExtension(){
        assertEquals("video [abcdef12].mp4",LtxConflictPolicy.candidate("video.mp4","abcdef1234",LtxConflictPolicy.SMART,1))
        assertEquals("video [abcdef12-2].mp4",LtxConflictPolicy.candidate("video.mp4","abcdef1234",LtxConflictPolicy.HASH,2))
        assertEquals("video [2].mp4",LtxConflictPolicy.candidate("video.mp4","abcdef1234",LtxConflictPolicy.NUMBER,2))
    }
}
