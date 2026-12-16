package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Test
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.model.TorrentFileListWeb

class MagnetQueuePresentationTest {
    private fun item(state:MagnetQueueState,detail:String="",reason:MagnetActionReason?=null)=
        MagnetQueueItem("id","link","hash","title","0",state,detail,actionReason=reason)
    @Test fun taskActionsKeepCopyAvailableDuringParsing(){
        val running=MagnetQueuePresentation.actions(item(MagnetQueueState.RUNNING))
        assertEquals(true,MagnetQueueAction.COPY_LINK in running)
        assertEquals(true,MagnetQueueAction.COPY_HASH in running)
        assertEquals(false,MagnetQueueAction.REMOVE in running)
        assertEquals(false,MagnetQueueAction.RESTART in running)
        val skipped=MagnetQueuePresentation.actions(item(MagnetQueueState.SKIPPED))
        assertEquals(true,MagnetQueueAction.RESTART in skipped)
        assertEquals(true,MagnetQueueAction.REMOVE in skipped)
    }
    @Test fun skippedTitleUsesVerifiedMetadataAndNeverShowsHash(){
        val hash="0123456789abcdef0123456789abcdef01234567"
        val old=item(MagnetQueueState.SKIPPED).copy(hash=hash,title="磁力 "+hash.take(12))
        assertEquals("未获取到文件名",MagnetQueuePresentation.title(old))
        val seed=TorrentFileBean(state=true,infoHash=hash,torrentName=hash,fileCount=3,
            torrentFileListWeb=listOf(TorrentFileListWeb(size=500,path="readme.txt"),
                TorrentFileListWeb(size=10,path="folder/clip.mp4"),TorrentFileListWeb(size=100,path="folder/main.mkv")))
        assertEquals(LtxDecision.NON_LTX,MagnetLtxGate.fromSeed(hash,seed))
        assertEquals("main.mkv",MagnetQueuePresentation.title(old.copy(seed=seed)))
        assertEquals("未获取到文件名",MagnetQueuePresentation.title(old.copy(seed=seed.copy(infoHash="other"))))
        val named=old.named(seedName=MagnetLtxGate.seedTitle(hash,seed.copy(torrentName="真实名称")))
        assertEquals("真实名称",MagnetQueuePresentation.title(named))
        assertEquals(MagnetTitlePolicy.SEED,named.titleRank)
    }
    @Test fun skippedTaskCanBeRestarted(){
        val skipped=item(MagnetQueueState.SKIPPED,"已跳过 · 种子不含 LTX")
        assertEquals(true,MagnetQueuePresentation.canRestart(skipped))
        assertEquals("已跳过 · 种子不含 LTX · 点击重新加载",MagnetQueuePresentation.label(skipped))
        assertEquals(false,MagnetQueuePresentation.canRestart(item(MagnetQueueState.RUNNING)))
        assertEquals(false,MagnetQueuePresentation.canRestart(item(MagnetQueueState.MANAGED)))
    }
    @Test fun typedActionReasons(){
        assertEquals(MagnetActionReason.HISTORY_LOCATION,MagnetQueuePresentation.unresolvedReason(true,true,3))
        assertEquals(MagnetActionReason.HISTORY_QUERY,MagnetQueuePresentation.unresolvedReason(false,false,3))
        assertEquals(MagnetActionReason.HISTORY_DISABLED,MagnetQueuePresentation.unresolvedReason(true,false,0))
        assertEquals(MagnetActionReason.NO_RESOURCE,MagnetQueuePresentation.unresolvedReason(true,false,3))
    }
    @Test fun typedCloudStageDoesNotDependOnLocalizedText(){
        val waiting=item(MagnetQueueState.CLOUD,"translated").copy(stage=MagnetTaskStage.CLOUD_PENDING)
        val ready=item(MagnetQueueState.MANAGED,"translated").copy(stage=MagnetTaskStage.CLOUD_READY)
        val failure=item(MagnetQueueState.MANAGED,"translated").copy(stage=MagnetTaskStage.CLOUD_FAILED)
        assertEquals(true,waiting.waitingCloud)
        assertEquals(false,ready.waitingCloud)
        assertEquals(MagnetStatusTone.SUCCESS,MagnetQueuePresentation.tone(ready))
        assertEquals(MagnetStatusTone.ERROR,MagnetQueuePresentation.tone(failure))
    }
    @Test fun tonesDistinguishEvidenceAndWaiting(){
        assertEquals(MagnetStatusTone.SUCCESS,MagnetQueuePresentation.tone(item(MagnetQueueState.CLOUD,"已有云资源 · 点击查看")))
        assertEquals(MagnetStatusTone.WORKING,MagnetQueuePresentation.tone(item(MagnetQueueState.CLOUD,"云任务完成，等待文件同步")))
        assertEquals(MagnetStatusTone.ERROR,MagnetQueuePresentation.tone(item(MagnetQueueState.ACTION,reason=MagnetActionReason.HISTORY_LOCATION)))
        assertEquals(MagnetStatusTone.WARNING,MagnetQueuePresentation.tone(item(MagnetQueueState.ACTION,reason=MagnetActionReason.NO_RESOURCE)))
    }
}
