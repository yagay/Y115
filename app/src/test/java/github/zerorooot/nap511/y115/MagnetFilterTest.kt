package github.zerorooot.nap511.y115

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MagnetFilterTest {
    @Test fun exactBoundary() { assertTrue(MagnetFilter.matches("film.MKV", 100L*1048576, 100, true)) }
    @Test fun belowBoundary() { assertFalse(MagnetFilter.matches("film.MKV", 100L*1048576-1, 100, true)) }
    @Test fun excludeImages() { assertFalse(MagnetFilter.matches("photo.jpg", 500L*1048576, 100, true)) }
    @Test fun allowAllTypes() { assertTrue(MagnetFilter.matches("photo.jpg", 500L*1048576, 100, false)) }
    @Test fun serverVideoFlag() { assertTrue(MagnetFilter.matches("unknown", 500L*1048576, 100, true, true)) }
    @Test fun noMinimum() { assertTrue(MagnetFilter.matches("clip.mp4", 0, 0, true)) }
    @Test fun unknownSize() { assertFalse(MagnetFilter.matches("clip.mp4", -1, 0, true)) }
}
