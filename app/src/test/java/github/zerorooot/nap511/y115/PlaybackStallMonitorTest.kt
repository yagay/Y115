package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test
class PlaybackStallMonitorTest{
    private val playing=PlaybackStallMonitor.Mode.PLAYING
    private val idle=PlaybackStallMonitor.Mode.IDLE
    private val buffering=PlaybackStallMonitor.Mode.BUFFERING
    @Test fun detectsNoVideoFramesEvenWhenClockMoves(){
        val m=PlaybackStallMonitor()
        assertNull(m.sample(0,playing,0,1))
        for(i in 1..11)assertNull(m.sample(i*1000L,playing,i*1000L,1))
        assertEquals(PlaybackStallMonitor.Fault.FRAMES_STALLED,m.sample(12000,playing,12000,1))
        assertNull(m.sample(13000,playing,13000,1))
    }
    @Test fun detectsFrozenClockAndBufferTimeout(){
        val m=PlaybackStallMonitor()
        m.sample(0,playing,1000,1)
        assertEquals(PlaybackStallMonitor.Fault.POSITION_STALLED,m.sample(12000,playing,1000,1))
        m.sample(13000,buffering,1000,1)
        assertEquals(PlaybackStallMonitor.Fault.BUFFER_TIMEOUT,m.sample(38000,buffering,1000,1))
    }
    @Test fun ignoresPauseAndResetsOnSeek(){
        val m=PlaybackStallMonitor()
        m.sample(0,playing,0,0)
        assertNull(m.sample(15000,idle,0,0))
        assertNull(m.sample(30000,playing,0,0))
        assertNull(m.sample(44000,playing,90000,2))
        assertNull(m.sample(45000,playing,91000,3))
    }
}
