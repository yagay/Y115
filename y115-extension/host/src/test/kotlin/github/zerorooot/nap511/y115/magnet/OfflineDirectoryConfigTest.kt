package github.zerorooot.nap511.y115

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class OfflineDirectoryConfigTest {
    @Test fun legacyFolderMigratesWithoutRootFallback(){
        val cfg=parseOfflineDirectory("","123","我的网盘/临时下载")
        assertTrue(cfg.independent)
        assertEquals("123",cfg.configured("ED2K")?.cid)
        assertNull(parseOfflineDirectory("","0","根目录").global)
    }
    @Test fun protocolOverrideAndSwitchPreserveSettings(){
        val cfg=OfflineDirectoryConfig(global=OfflineFolder("123","默认目录"),
            protocols=mapOf("ED2K" to OfflineFolder("456","电驴"),"BT" to OfflineFolder("789","种子")))
        val restored=parseOfflineDirectory(Gson().toJson(cfg))
        assertEquals("456",restored.configured("ED2K")?.cid)
        assertEquals("789",restored.configured("BT")?.cid)
        assertEquals("123",restored.configured("HTTPS")?.cid)
        assertEquals("123",restored.copy(perProtocol=false).configured("ED2K")?.cid)
        assertEquals("456",restored.copy(independent=false).protocols["ED2K"]?.cid)
    }
}
