package github.zerorooot.nap511.y115

import github.zerorooot.nap511.y115.MagnetMetadataNegotiation.Offer
import org.junit.Assert.assertEquals
import org.junit.Test

class MagnetMetadataNegotiationTest {
    @Test fun distinguishesAdvertisedDisabledAndAbsentExtensions() {
        assertEquals(Offer.ADVERTISED, MagnetMetadataNegotiation.read("{ 'm': { 'ut_metadata': 2, 'ut_pex': 1 } }"))
        assertEquals(Offer.NOT_ADVERTISED, MagnetMetadataNegotiation.read("{ 'm': { 'ut_metadata': 0 } }"))
        assertEquals(Offer.NOT_ADVERTISED, MagnetMetadataNegotiation.read("{ 'm': { 'ut_pex': 1 } }"))
    }

    @Test fun doesNotTreatUnreadableHandshakeAsUnsupported() {
        assertEquals(Offer.UNREADABLE, MagnetMetadataNegotiation.read("truncated handshake"))
        assertEquals(Offer.UNREADABLE, MagnetMetadataNegotiation.read("{ 'm': { 'ut_metadata': 'invalid' } }"))
    }
}
