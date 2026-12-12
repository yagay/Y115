package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class DownloadRangePolicyTest {
    private val tag = "\"abc\""
    @Test fun validRange() { assertEquals(100L, DownloadRangePolicy.validatedTotal("bytes 50-99/100",50,tag,tag,100,50)) }
    @Test fun wrongOffset() { assertNull(DownloadRangePolicy.validatedTotal("bytes 40-99/100",50,tag,tag,100,60)) }
    @Test fun wrongEntity() { assertNull(DownloadRangePolicy.validatedTotal("bytes 50-99/100",50,tag,"\"def\"",100,50)) }
    @Test fun weakTag() { assertNull(DownloadRangePolicy.strongTag("W/\"abc\"")) }
    @Test fun invalidEnd() { assertNull(DownloadRangePolicy.validatedTotal("bytes 50-100/100",50,tag,tag,100,51)) }
    @Test fun wrongLength() { assertNull(DownloadRangePolicy.validatedTotal("bytes 50-99/100",50,tag,tag,100,45)) }
    @Test fun overflow() { assertNull(DownloadRangePolicy.validatedTotal("bytes 50-999999999999999999999/100",50,tag,tag,100,50)) }
    @Test fun wrongTotal() { assertNull(DownloadRangePolicy.validatedTotal("bytes 50-99/100",50,tag,tag,101,50)) }
}
