package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class TorrentInfoHashTest {
    private val info = "d4:name4:test6:lengthi12ee"
    private fun hash(s:String)=MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    @Test fun exactInfoBytes(){assertEquals(hash(info),TorrentInfoHash.read("d4:info${info}e".toByteArray()))}
    @Test fun otherMetadataIgnored(){assertEquals(hash(info),TorrentInfoHash.read("d8:announce3:abc4:info${info}e".toByteArray()))}
    @Test(expected=IllegalArgumentException::class) fun missingInfo(){TorrentInfoHash.read("de".toByteArray())}
    @Test(expected=IllegalArgumentException::class) fun truncated(){TorrentInfoHash.read("d4:info".toByteArray())}
    @Test(expected=IllegalArgumentException::class) fun duplicate(){TorrentInfoHash.read("d4:info${info}4:info${info}e".toByteArray())}
}
