package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class OpenAuthorizationPolicyTest{
    @Test fun pkceVector(){assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",OpenAuthorizationPolicy.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))}
    @Test fun randomVerifier(){val a=OpenAuthorizationPolicy.verifier();val b=OpenAuthorizationPolicy.verifier();assertEquals(43,a.length);assertNotEquals(a,b);assertTrue(a.matches(Regex("[A-Za-z0-9_-]+")))}
    @Test fun ranges(){assertEquals(0L..2L,OpenAuthorizationPolicy.proofRange("0-2",3));assertNull(OpenAuthorizationPolicy.proofRange("2-3",3));assertNull(OpenAuthorizationPolicy.proofRange("2-1",3));assertNull(OpenAuthorizationPolicy.proofRange("0-99999999",100000000))}
    @Test fun proof(){assertEquals("A9993E364706816ABA3E25717850C26C9CD0D89D",OpenAuthorizationPolicy.proof("xabcx".byteInputStream(),1L..3L) {})}
    @Test fun terminal(){assertTrue(OpenAuthorizationPolicy.terminal(40140137));assertTrue(OpenAuthorizationPolicy.terminal(40140116));assertFalse(OpenAuthorizationPolicy.terminal(40140125))}
}
