package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class HlsWarmPolicyTest {
    private val base="https://example.org/video/index.m3u8"
    private val vod="#EXTM3U\n#EXTINF:6,\nfirst.ts\n#EXT-X-ENDLIST"
    @Test fun vod(){assertEquals(HlsWarmPolicy.Plan.Segment("https://example.org/video/first.ts"),HlsWarmPolicy.plan(base,vod))}
    @Test fun highestVariant(){val master="#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=200\nb.m3u8";assertEquals(HlsWarmPolicy.Plan.Variant("https://example.org/video/b.m3u8"),HlsWarmPolicy.plan(base,master))}
    @Test fun liveRejected(){assertNull(HlsWarmPolicy.plan(base,vod.replace("#EXT-X-ENDLIST","")))}
    @Test fun encryptedRejected(){assertNull(HlsWarmPolicy.plan(base,vod.replace("#EXTINF","#EXT-X-KEY:METHOD=AES-128,URI=key\n#EXTINF")))}
    @Test fun rangeRejected(){assertNull(HlsWarmPolicy.plan(base,vod.replace("first.ts","#EXT-X-BYTERANGE:100@0\nfirst.ts")))}
    @Test fun mapRejected(){assertNull(HlsWarmPolicy.plan(base,vod.replace("#EXTINF","#EXT-X-MAP:URI=init.mp4\n#EXTINF")))}
    @Test fun sameOrigin(){assertNull(HlsWarmPolicy.sameOrigin(base,"https://elsewhere.test/first.ts"));assertNull(HlsWarmPolicy.sameOrigin(base,"http://example.org/first.ts"));assertNull(HlsWarmPolicy.sameOrigin(base,"https://example.org:444/first.ts"))}
    @Test fun transportStream(){val bytes=ByteArray(188*3);for(i in bytes.indices step 188)bytes[i]=0x47;assertTrue(HlsWarmPolicy.transportStream(bytes));bytes[188]=0;assertFalse(HlsWarmPolicy.transportStream(bytes))}
    @Test fun cacheFreshness(){assertEquals(30000L,HlsWarmPolicy.freshness("private,max-age=120",1,0));assertEquals(1000L,HlsWarmPolicy.freshness("max-age=2",1,0));assertEquals(0L,HlsWarmPolicy.freshness("max-age=2",2,0))}
    @Test fun cacheRestrictions(){assertEquals(0L,HlsWarmPolicy.freshness("max-age=120,no-store",0,0));assertEquals(0L,HlsWarmPolicy.freshness("no-cache,max-age=120",0,0));assertEquals(0L,HlsWarmPolicy.freshness("private",0,0))}
}
