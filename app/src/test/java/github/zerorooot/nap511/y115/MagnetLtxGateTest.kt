package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.model.TorrentFileListWeb
import org.junit.Assert.*
import org.junit.Test

class MagnetLtxGateTest {
    private val hash="0123456789abcdef0123456789abcdef01234567"
    private fun seed(name:String,paths:List<String>,count:Int=paths.size,identity:String=hash)=
        TorrentFileBean(state=true,infoHash=identity,torrentName=name,fileCount=count,
            torrentFileListWeb=paths.map{TorrentFileListWeb(path=it)})

    @Test fun matchesCaseAndFullWidth(){
        assertTrue(MagnetLtxGate.matches(listOf("example-lTx.mkv")))
        assertTrue(MagnetLtxGate.matches(listOf("ＬＴＸ")))
        assertFalse(MagnetLtxGate.matches(listOf("example.mkv")))
    }
    @Test fun verifiedNamesAndPaths(){
        assertEquals(LtxDecision.ALLOW,MagnetLtxGate.fromSeed(hash,seed("LTX release",listOf("video.mkv"))))
        assertEquals(LtxDecision.ALLOW,MagnetLtxGate.fromSeed(hash,seed("release",listOf("LTX/video.mkv"))))
        assertEquals(LtxDecision.NON_LTX,MagnetLtxGate.fromSeed(hash,seed("release",listOf("video.mkv"))))
    }
    @Test fun incompleteOrMismatchedSeedIsNotAuthority(){
        assertNull(MagnetLtxGate.fromSeed(hash,seed("release",listOf("video.mkv"),2)))
        assertNull(MagnetLtxGate.fromSeed(hash,seed("LTX",listOf("video.mkv"),identity="f".repeat(40))))
        assertNull(MagnetLtxGate.fromSeed(hash,null))
    }
}
