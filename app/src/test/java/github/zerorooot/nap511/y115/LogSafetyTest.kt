package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class LogSafetyTest {
    @Test fun rejectsFreeText(){assertEquals("unknown",LogSafety.symbol("Cookie: UID=secret"))}
    @Test fun hidesHost(){assertEquals("external",LogSafety.site("private.example"))}
    @Test fun safeOperation(){assertEquals("files",LogSafety.operation(listOf("files","secret-file"),null,null))}
    @Test fun rejectsArbitraryQuery(){assertEquals("other",LogSafety.operation(listOf("private"),"secret","token123"))}
}
