package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class OfflineQueuePolicyTest {
    private val a="magnet:?xt=urn:btih:"+"a".repeat(40)
    @Test fun trimsAndDeduplicates(){assertEquals(listOf("https://example.org/a"),OfflineQueuePolicy.normalize(listOf(""," https://example.org/a ","https://example.org/a")))}
    @Test fun sameHash(){assertEquals(listOf(a),OfflineQueuePolicy.normalize(listOf(a,a+"&dn=example")))}
    @Test fun preservesUnrelated(){assertEquals(listOf("https://example.org/b"),OfflineQueuePolicy.remaining(listOf(a,"https://example.org/b"),listOf(a+"&dn=other")))}
    @Test fun ed2kIdentityPreservesOriginalAndDoesNotDependOnName(){
        val hash="a".repeat(32)
        val a="ed2k://|file|A%20B+name.mp4|123|$hash|/"
        val b="ed2k://|file|renamed.mp4|123|${hash.uppercase()}|/"
        assertEquals(listOf(a),OfflineQueuePolicy.normalize(listOf(a,b)))
        assertEquals("A B+name.mp4",OfflineLink.parse(a)?.name)
        assertEquals(a,OfflineLink.parse(a)?.original)
        assertNull(OfflineLink.parse("ed2k://|file|a|0|bad|/"))
    }
    @Test fun ed2kHistoryIdentityIsIndependentOfMagnetAndSize(){
        val hash="a".repeat(32)
        val first=Ed2kHistoryPolicy.identity("ed2k://|file|same|100|$hash|/")!!
        assertNotEquals(first.key,Ed2kHistoryPolicy.identity("ed2k://|file|same|101|$hash|/")!!.key)
        assertEquals(first.key,Ed2kHistoryPolicy.key("ED2K:"+hash.uppercase()+":100"))
        assertEquals(first.key,Ed2kHistoryPolicy.key(first.original))
        assertNull(Ed2kHistoryPolicy.key(hash))
        assertNull(Ed2kHistoryPolicy.key("ed2k:$hash:-1"))
        assertNull(Ed2kHistoryPolicy.identity(a))
        assertNull(Ed2kHistoryPolicy.identity("https://example.org/same"))
        assertTrue(Ed2kHistoryPolicy.canBind("123","456"))
        assertFalse(Ed2kHistoryPolicy.canBind("456","456"))
        assertFalse(Ed2kHistoryPolicy.canBind("0","456"))
        assertFalse(Ed2kHistoryPolicy.canBind("","456"))
    }
    @Test fun ed2kBridgeRequiresExpectedPackageAndUid(){
        assertTrue(Ed2kHistoryPolicy.authorized("com.yagay.yjavdb",listOf("com.yagay.yjavdb"),false))
        assertFalse(Ed2kHistoryPolicy.authorized("com.yagay.yjavdb",listOf("other"),false))
        assertFalse(Ed2kHistoryPolicy.authorized("com.yagay.yjavdb",listOf("com.yagay.yjavdb"),true))
        assertTrue(Ed2kHistoryPolicy.authorized("com.yagay.javdb115",listOf("com.yagay.javdb115"),true))
        assertFalse(Ed2kHistoryPolicy.authorized(null,emptyList(),false))
    }
    @Test fun urlQueryAndMagnetMetadataArePreserved(){
        val url="https://example.org/a;b?x=1&dn=a%2Bb&token=xyz"
        val magnet=a+"&dn=test&tr=http%3A%2F%2Fexample.org"
        assertEquals(listOf(url,magnet),OfflineQueuePolicy.normalize(listOf(url,magnet)))
    }
    @Test fun customClassificationRuleRequiresKnownSizeWhenLimited(){
        val rule=OfflineClassificationRule("Video","movie,film","123",minMb=2,maxMb=4)
        assertTrue(rule.matches("FILM.mp4",3L*1024*1024))
        assertFalse(rule.matches("FILM.mp4",null))
        assertFalse(rule.matches("movie.mp4",5L*1024*1024))
        assertFalse(rule.copy(enabled=false).matches("movie.mp4",3L*1024*1024))
    }
}
