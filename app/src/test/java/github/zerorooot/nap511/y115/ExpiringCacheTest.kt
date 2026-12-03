package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class ExpiringCacheTest {
    @Test fun expiryNotExtendedByRead(){var now=0L;val c=ExpiringCache<String,String>(2,30){now};c.put("a","x");now=29;assertEquals("x",c.get("a"));now=30;assertNull(c.get("a"))}
    @Test fun lru(){val c=ExpiringCache<String,Int>(2,30){0};c.put("a",1);c.put("b",2);assertEquals(1,c.get("a"));c.put("c",3);assertNull(c.get("b"));assertEquals(3,c.get("c"))}
    @Test fun invalidation(){val c=ExpiringCache<String,String>(2,30){0};c.put("a","x");c.remove("a");assertNull(c.get("a"));c.put("b","y");c.clear();assertNull(c.get("b"))}
    @Test fun clockReset(){var now=10L;val c=ExpiringCache<String,String>(2,30){now};c.put("a","x");now=9;assertNull(c.get("a"))}
    @Test fun replaceRenews(){var now=0L;val c=ExpiringCache<String,String>(1,30){now};c.put("a","x");now=20;c.put("a","y");now=40;assertEquals("y",c.get("a"))}
}
