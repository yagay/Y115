package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest

class UploadFingerprintTest {
    private fun sha(data:ByteArray)=MessageDigest.getInstance("SHA-1").digest(data).joinToString(""){"%02x".format(it.toInt() and 255)}
    @Test fun fullAndPrefix(){
        val data=ByteArray(150000){(it%251).toByte()}
        val fp=UploadFingerprint.read(data.inputStream(),data.size.toLong())
        assertEquals(sha(data),fp.sha1);assertEquals(sha(data.copyOfRange(0,131072)),fp.preid)
    }
    @Test fun empty(){val fp=UploadFingerprint.read(byteArrayOf().inputStream(),0);assertEquals(sha(byteArrayOf()),fp.sha1);assertEquals(fp.sha1,fp.preid)}
    @Test fun exactMatch(){val fp=UploadFingerprint.read("test".byteInputStream(),4);assertTrue(fp.matches("a","a",4L,fp.sha1.uppercase()));assertFalse(fp.matches("a","b",4L,fp.sha1));assertFalse(fp.matches("a","a",5L,fp.sha1));assertFalse(fp.matches("a","a",4L,""))}
    @Test(expected=IOException::class) fun shortFile(){UploadFingerprint.read("a".byteInputStream(),2)}
    @Test(expected=IOException::class) fun changedSameSize(){val fp=UploadFingerprint.read("abc".byteInputStream(),3);VerifiedUploadSource("abd".byteInputStream(),fp).use{it.readBytes()}}
    @Test fun unchangedSource(){val fp=UploadFingerprint.read("abc".byteInputStream(),3);assertArrayEquals("abc".toByteArray(),VerifiedUploadSource("abc".byteInputStream(),fp).use{it.readBytes()})}
}
