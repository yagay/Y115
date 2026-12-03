package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class MediaInfoPolicyTest {
    @Test fun realDimensions(){assertEquals("1920 × 1080",MediaInfoPolicy.resolution(1920,1080));assertEquals("未知",MediaInfoPolicy.resolution(-1,1080))}
    @Test fun frameRate(){assertEquals("29.97 fps",MediaInfoPolicy.frameRate(29.97f));assertEquals("未知",MediaInfoPolicy.frameRate(Float.NaN));assertEquals("未知",MediaInfoPolicy.frameRate(-1f))}
    @Test fun bitrates(){assertEquals("2.5 Mbps",MediaInfoPolicy.bitrate(2500000));assertEquals("128 kbps",MediaInfoPolicy.bitrate(128000));assertEquals("未知",MediaInfoPolicy.bitrate(-1))}
    @Test fun duration(){assertEquals("01:01:01",MediaInfoPolicy.time(3661000));assertEquals("未知",MediaInfoPolicy.time(Long.MIN_VALUE+1))}
    @Test fun codecWhitelist(){assertEquals("H.265 / HEVC",MediaInfoPolicy.codec("video/hevc"));assertEquals("unknown",MediaInfoPolicy.codecId("private-token"))}
}
