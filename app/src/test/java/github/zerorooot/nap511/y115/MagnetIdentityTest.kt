package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Test

class MagnetIdentityTest {
    private val hex = "0123456789abcdef0123456789abcdef01234567"
    @Test fun hexIsNormalized() { assertEquals(hex, MagnetIdentity.hash("magnet:?xt=urn:btih:" + hex.uppercase())) }
    @Test fun encodedXt() { assertEquals(hex, MagnetIdentity.hash("magnet:?dn=test&xt=urn%3Abtih%3A$hex")) }
    @Test fun base32Zero() { assertEquals("0".repeat(40), MagnetIdentity.hash("magnet:?xt=urn:btih:" + "A".repeat(32))) }
    @Test fun base32Ones() { assertEquals("f".repeat(40), MagnetIdentity.hash("magnet:?xt=urn:btih:" + "7".repeat(32))) }
    @Test fun base32Mixed() { assertEquals(hex, MagnetIdentity.hash("magnet:?xt=urn:btih:AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH")) }
    @Test fun invalid() { assertEquals("", MagnetIdentity.hash("magnet:?xt=urn:btih:broken")) }
    @Test fun wrongScheme() { assertEquals("", MagnetIdentity.hash("https://example.com/?xt=urn:btih:$hex")) }
    @Test fun unsupportedV2() { assertEquals("", MagnetIdentity.hash("magnet:?xt=urn:btmh:1220" + "0".repeat(64))) }
}
