package github.zerorooot.nap511.y115

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class NativeThumbnailFieldsTest {
    @Test fun readsOnlyNativeImageFields(){
        val root=JsonParser.parseString("""{"state":true,"cid":"42","data":[{"fid":"11","pc":"abc","cid":"42","u":"","thumb":"https://img.115.com/test.jpg","v_img":"not_a_url","video_url":"https://cdn.115.com/movie.mp4"}]}""").asJsonObject
        val rows=NativeThumbnailFields.rows(root,"42")
        assertEquals(1,rows.size)
        assertEquals("11",rows.single().fileId)
        assertEquals("abc",rows.single().pickCode)
        assertEquals(listOf("https://img.115.com/test.jpg"),rows.single().urls)
        assertTrue(NativeThumbnailFields.rows(root,"43").isEmpty())
    }
    @Test fun rejectsNonImageIdentifiersAndUnsafeUrls(){
        assertNull(NativeThumbnailFields.url("123"))
        assertNull(NativeThumbnailFields.url("http://img.115.com/test"))
        assertNull(NativeThumbnailFields.url("https://user:pass@img.115.com/test"))
        assertEquals("https://img.115.com/a",NativeThumbnailFields.url("//img.115.com/a"))
    }
    @Test fun rejectsMismatchedRows(){
        val root=JsonParser.parseString("""{"state":true,"cid":"42","data":[{"fid":"11","pc":"abc","cid":"43","u":"https://img.115.com/test"}]}""").asJsonObject
        assertTrue(NativeThumbnailFields.rows(root,"42").isEmpty())
    }
}
