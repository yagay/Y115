package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class MagnetRoutePolicyTest {
    @Test fun preferredDestination(){assertEquals(listOf("2","1"),MagnetRoutePolicy.candidates("9",listOf("1" to "8","2" to "9")))}
    @Test fun deduplicates(){assertEquals(listOf("1"),MagnetRoutePolicy.candidates("9",listOf("1" to "8","1" to "9")))}
    @Test fun completedOnly(){assertTrue(MagnetRoutePolicy.readableTask(true,2,"123"));assertFalse(MagnetRoutePolicy.readableTask(false,2,"123"));assertFalse(MagnetRoutePolicy.readableTask(true,1,"123"))}
    @Test fun rootAndEmptyRejected(){assertFalse(MagnetRoutePolicy.readableTask(true,2,"0"));assertFalse(MagnetRoutePolicy.readableTask(true,2,""))}
    @Test fun cloudNeedsCheck(){assertTrue(MagnetRoutePolicy.maySubmit(true,false));assertFalse(MagnetRoutePolicy.maySubmit(false,false));assertFalse(MagnetRoutePolicy.maySubmit(true,true))}

    private val link="magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
    @Test fun automaticSingleOnly(){
        assertEquals(link,MagnetRoutePolicy.autoLink(listOf(link),true,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf(link,link),true,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf("magnet:?"),true,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf(link),false,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf(link),true,false))
    }
    @Test fun cloudFirstNeedsVerifiedLookup(){
        assertTrue(MagnetRoutePolicy.preferCloud(true,true,false))
        assertFalse(MagnetRoutePolicy.preferCloud(true,false,false))
        assertFalse(MagnetRoutePolicy.preferCloud(true,true,true))
        assertFalse(MagnetRoutePolicy.preferCloud(false,true,false))
    }
    @Test fun autoConfirmRequiresExplicitSettingAndLookup(){
        assertTrue(MagnetRoutePolicy.autoConfirm(true,true,false))
        assertFalse(MagnetRoutePolicy.autoConfirm(false,true,false))
        assertFalse(MagnetRoutePolicy.autoConfirm(true,false,false))
        assertFalse(MagnetRoutePolicy.autoConfirm(true,true,true))
    }
}
