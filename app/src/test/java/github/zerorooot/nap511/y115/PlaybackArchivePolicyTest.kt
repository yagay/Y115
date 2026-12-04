package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackArchivePolicyTest {
    private fun evidence(playing:Boolean=true,position:Long=1000,video:Boolean=true,loading:Boolean=false,identity:Boolean=true,source:Boolean=true)=
        PlaybackArchivePolicy.evaluate(playing,position,video,loading,identity,source)

    @Test fun actualPlaybackRequiresMatchingFileAndSource(){
        assertEquals(PlaybackArchiveDecision.CONFIRMED,evidence())
        assertEquals(PlaybackArchiveDecision.FILE_MISMATCH,evidence(identity=false))
        assertEquals(PlaybackArchiveDecision.SOURCE_MISMATCH,evidence(source=false))
    }

    @Test fun preloadingPausedAndUnpreparedMediaNeverCount(){
        assertEquals(PlaybackArchiveDecision.LOADING,evidence(loading=true))
        assertEquals(PlaybackArchiveDecision.NOT_PLAYING,evidence(playing=false))
        assertEquals(PlaybackArchiveDecision.NO_PROGRESS,evidence(position=0))
        assertEquals(PlaybackArchiveDecision.NO_VIDEO_TRACK,evidence(video=false))
    }
}
