package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class PrefixPolicyTest {
    private val tag="\"v1\""
    private val range="bytes 0-2097151/4194304"
    @Test fun acceptsPartial(){assertNotNull(PrefixPolicy.initial(206,range,tag,null,"video/mp4"))}
    @Test fun rejectsFull(){assertNull(PrefixPolicy.initial(200,range,tag,null,"video/mp4"))}
    @Test fun rejectsWeakTag(){assertNull(PrefixPolicy.initial(206,range,"W/\"v1\"",null,"video/mp4"))}
    @Test fun rejectsManifest(){assertNull(PrefixPolicy.initial(206,range,tag,null,"application/vnd.apple.mpegurl"))}
    @Test fun rejectsEncoded(){assertNull(PrefixPolicy.initial(206,range,tag,"gzip","video/mp4"))}
    @Test fun validJoin(){assertTrue(PrefixPolicy.join("bytes 2097152-4194303/4194304",tag,null,tag,4194304,2097152,-1))}
    @Test fun wrongEntity(){assertFalse(PrefixPolicy.join("bytes 2097152-4194303/4194304","\"v2\"",null,tag,4194304,2097152,-1))}
    @Test fun wrongRange(){assertFalse(PrefixPolicy.join("bytes 2097153-4194303/4194304",tag,null,tag,4194304,2097152,-1))}
    @Test fun bound(){assertEquals(0,PrefixPolicy.cachedBytes(0,100,2097152,4194304));assertEquals(2097152,PrefixPolicy.cachedBytes(0,-1,2097152,4194304))}
}
