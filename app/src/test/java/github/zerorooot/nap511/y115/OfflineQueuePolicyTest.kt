package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class OfflineQueuePolicyTest {
    private val a="magnet:?xt=urn:btih:"+"a".repeat(40)
    @Test fun trimsAndDeduplicates(){assertEquals(listOf("https://example.org/a"),OfflineQueuePolicy.normalize(listOf(""," https://example.org/a ","https://example.org/a")))}
    @Test fun sameHash(){assertEquals(listOf(a),OfflineQueuePolicy.normalize(listOf(a,a+"&dn=example")))}
    @Test fun preservesUnrelated(){assertEquals(listOf("https://example.org/b"),OfflineQueuePolicy.remaining(listOf(a,"https://example.org/b"),listOf(a+"&dn=other")))}
}
