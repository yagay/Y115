package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class CloudBackupCryptoTest {
    private val password="test-password-1234".toCharArray()
    @Test fun roundTripAndRandomNonce(){
        val plain="history-index".toByteArray()
        val first=CloudBackupCrypto.encrypt(plain,password,"account1","Y115")
        val second=CloudBackupCrypto.encrypt(plain,password,"account1","Y115")
        assertFalse(first.contentEquals(second))
        assertArrayEquals(plain,CloudBackupCrypto.decrypt(first,password,"account1","Y115"))
    }
    @Test fun wrongAccountWrongAppWrongPasswordAndTamperingRejected(){
        val bytes=CloudBackupCrypto.encrypt("history".toByteArray(),password,"account1","Y115")
        assertTrue(runCatching{CloudBackupCrypto.decrypt(bytes,password,"account2","Y115")}.isFailure)
        assertTrue(runCatching{CloudBackupCrypto.decrypt(bytes,password,"account1","YJavDB")}.isFailure)
        assertTrue(runCatching{CloudBackupCrypto.decrypt(bytes,"wrong-password-123".toCharArray(),"account1","Y115")}.isFailure)
        bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        assertTrue(runCatching{CloudBackupCrypto.decrypt(bytes,password,"account1","Y115")}.isFailure)
    }
    @Test fun boundedReadRejectsOversize(){
        assertTrue(runCatching{CloudBackupCrypto.readBounded(java.io.ByteArrayInputStream(ByteArray(11)),10)}.isFailure)
    }
}
