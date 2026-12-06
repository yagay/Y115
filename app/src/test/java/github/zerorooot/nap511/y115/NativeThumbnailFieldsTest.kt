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
    @Test fun appFieldsAndParentAreRecognized(){
        val root=JsonParser.parseString("""{"state":true,"cid":"42","data":[{"fid":"11","pc":"abc","pid":"42","fc":1,"v_img":"https://img.115.com/native.jpg","video_img_url":"https://img.115.com/preview.jpg","u":""},{"fid":"12","pc":"def","pid":"43","v_img":"https://img.115.com/wrong.jpg"}]}""").asJsonObject
        val page=NativeThumbnailFields.page(root,"42")
        assertTrue(page.accepted)
        assertEquals(2,page.rawCount)
        assertEquals(listOf("https://img.115.com/native.jpg","https://img.115.com/preview.jpg"),page.rows.single().urls)
    }
    @Test fun nativeThumbQueryUsesSha1Only(){
        val sha="0123456789abcdef0123456789abcdef01234567"
        val root=JsonParser.parseString("""{"state":1,"data":[{"fid":"11","pc":"abc","pid":"42","sha1":"$sha","thumb":"?key=sample"}]}""").asJsonObject
        assertEquals("https://imgjump.115.com?key=sample&size=0&sha1=$sha",NativeThumbnailFields.rows(root,"42").single().urls.single())
    }
    @Test fun nestedAppListAndFailedResponse(){
        val root=JsonParser.parseString("""{"state":true,"data":{"cid":"42","list":[{"file_id":"11","pick_code":"abc","parent_id":"42","video_img_url":"https://img.115.com/preview.jpg"}]}}""").asJsonObject
        assertEquals(1,NativeThumbnailFields.rows(root,"42").size)
        root.addProperty("state",false)
        assertFalse(NativeThumbnailFields.page(root,"42").accepted)
    }
}
