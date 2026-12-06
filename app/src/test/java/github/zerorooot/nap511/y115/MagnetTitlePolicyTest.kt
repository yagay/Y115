package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class MagnetTitlePolicyTest{
    private val hash="0123456789abcdef0123456789abcdef01234567"
    @Test fun realTitleSourcesHaveStablePriority(){
        val file=listOf(MagnetTitleFile("small.txt",10,false),MagnetTitleFile("movie-LTX.mp4",100,true))
        assertEquals("movie-LTX.mp4",MagnetTitlePolicy.choose(hash,files=file).name)
        assertEquals("torrent",MagnetTitlePolicy.choose(hash,seed="torrent",link="link",files=file).name)
        assertEquals("cloud",MagnetTitlePolicy.choose(hash,cloud="cloud",seed="torrent",files=file).name)
        assertEquals("cloud",MagnetTitlePolicy.choose(hash,previous=MagnetTitle("cloud",4),files=file).name)
    }
    @Test fun rejectHashAndInternalFolderNames(){
        assertEquals(0,MagnetTitlePolicy.choose(hash,cloud="Y115-preview-abcdef",seed=hash,link="磁力 "+hash.take(12)).rank)
        assertEquals("valid name",MagnetTitlePolicy.choose(hash,cloud=hash,link="valid name").name)
    }
    @Test fun emptyCompletedTasksKeepRetryingButNamedReadyTasksStop(){
        assertTrue(MagnetTitlePolicy.refreshDue(true,4,20,0,100))
        assertFalse(MagnetTitlePolicy.refreshDue(false,4,0,0,100))
        assertFalse(MagnetTitlePolicy.refreshDue(false,1,4,0,100))
        assertFalse(MagnetTitlePolicy.refreshDue(true,0,1,100,101))
    }
}
