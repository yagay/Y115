package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class MagnetRoutePolicyTest {
    @Test fun replacementCleanupTargetsOnlyOldConfirmedFolders(){
        fun allowed(oldHash:String="hash",oldCid:String="11",superseded:Boolean=true,submitted:Boolean=true,confirmed:Boolean=true)=
            MagnetRoutePolicy.mayDeleteReplaced("hash","22",oldHash,oldCid,superseded,submitted,confirmed)
        assertTrue(allowed())
        assertFalse(allowed(oldHash="other"))
        assertFalse(allowed(oldCid="22"))
        assertFalse(allowed(oldCid="0"))
        assertFalse(allowed(superseded=false))
        assertFalse(allowed(submitted=false))
        assertFalse(allowed(confirmed=false))
    }
    @Test fun duplicateTaskErrorsAreSpecific(){
        assertTrue(MagnetRoutePolicy.duplicateTaskError("任务添加失败，10008"))
        assertTrue(MagnetRoutePolicy.duplicateTaskError("任务已存在"))
        assertFalse(MagnetRoutePolicy.duplicateTaskError("网络错误"))
        assertFalse(MagnetRoutePolicy.duplicateTaskError("账号验证失败 911"))
        assertFalse(MagnetRoutePolicy.duplicateTaskError("100080"))
    }
    @Test fun preferredDestination(){assertEquals(listOf("2","1"),MagnetRoutePolicy.candidates("9",listOf("1" to "8","2" to "9")))}
    @Test fun deduplicates(){assertEquals(listOf("1"),MagnetRoutePolicy.candidates("9",listOf("1" to "8","1" to "9")))}
    @Test fun completedOnly(){assertTrue(MagnetRoutePolicy.readableTask(true,2,"123"));assertFalse(MagnetRoutePolicy.readableTask(false,2,"123"));assertFalse(MagnetRoutePolicy.readableTask(true,1,"123"))}
    @Test fun rootAndEmptyRejected(){assertFalse(MagnetRoutePolicy.readableTask(true,2,"0"));assertFalse(MagnetRoutePolicy.readableTask(true,2,""))}
    @Test fun cloudNeedsCheck(){assertTrue(MagnetRoutePolicy.maySubmit(true,false));assertFalse(MagnetRoutePolicy.maySubmit(false,false));assertFalse(MagnetRoutePolicy.maySubmit(true,true))}

    private val link="magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
    @Test fun automaticSingleOnly(){
        assertEquals(link,MagnetRoutePolicy.autoLink(listOf(link),true,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf(link,link),true,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf("magnet:?"),true,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf(link),false,true))
        assertNull(MagnetRoutePolicy.autoLink(listOf(link),true,false))
    }
    @Test fun cloudFirstNeedsVerifiedLookup(){
        assertTrue(MagnetRoutePolicy.preferCloud(true,true,false))
        assertFalse(MagnetRoutePolicy.preferCloud(true,false,false))
        assertFalse(MagnetRoutePolicy.preferCloud(true,true,true))
        assertFalse(MagnetRoutePolicy.preferCloud(false,true,false))
    }
    @Test fun autoConfirmRequiresExplicitSettingAndLookup(){
        assertTrue(MagnetRoutePolicy.autoConfirm(true,true,false))
        assertFalse(MagnetRoutePolicy.autoConfirm(false,true,false))
        assertFalse(MagnetRoutePolicy.autoConfirm(true,false,false))
        assertFalse(MagnetRoutePolicy.autoConfirm(true,true,true))
    }

    @Test fun directCloudNeedsBothSwitches(){
        assertTrue(MagnetRoutePolicy.directCloud(true,true))
        assertFalse(MagnetRoutePolicy.directCloud(true,false))
        assertFalse(MagnetRoutePolicy.directCloud(false,true))
    }
    @Test fun historyBudgetCanBeDisabledAndLimited(){
        assertEquals(0,MagnetRoutePolicy.historyPageLimit(0))
        assertEquals(0,MagnetRoutePolicy.historyPageLimit(-1))
        assertEquals(3,MagnetRoutePolicy.DEFAULT_HISTORY_PAGES)
        assertEquals(8,MagnetRoutePolicy.historyPageLimit(8))
        assertEquals(200,MagnetRoutePolicy.historyPageLimit(1000))
    }
    @Test fun localTerminalProofDoesNotDependOnHistoryScan(){
        assertTrue(MagnetRoutePolicy.localTerminalEvidence(true,false))
        assertTrue(MagnetRoutePolicy.localTerminalEvidence(false,true))
        assertFalse(MagnetRoutePolicy.localTerminalEvidence(false,false))
        assertEquals(0,MagnetRoutePolicy.RedownloadChecks().duplicatePages)
    }
    @Test fun redownloadChecksDefaultToNoNetworkHistory(){
        val defaults=MagnetRoutePolicy.RedownloadChecks()
        assertEquals(0,defaults.preflightPages)
        assertEquals(0,defaults.duplicatePages)
        val off=MagnetRoutePolicy.RedownloadChecks(false,false,200)
        assertEquals(0,off.preflightPages)
        assertEquals(0,off.duplicatePages)
        val zero=MagnetRoutePolicy.RedownloadChecks(true,true,0)
        assertEquals(0,zero.preflightPages)
        assertEquals(0,zero.duplicatePages)
    }
    @Test fun redownloadChecksUseIndependentSwitchesAndBoundedPages(){
        val pre=MagnetRoutePolicy.RedownloadChecks(true,false,4)
        assertEquals(4,pre.preflightPages)
        assertEquals(0,pre.duplicatePages)
        val duplicate=MagnetRoutePolicy.RedownloadChecks(false,true,7)
        assertEquals(0,duplicate.preflightPages)
        assertEquals(7,duplicate.duplicatePages)
        val limited=MagnetRoutePolicy.RedownloadChecks(true,true,1000)
        assertEquals(200,limited.preflightPages)
        assertEquals(200,limited.duplicatePages)
    }
    @Test fun paginationEndsAtServerPage(){
        assertFalse(MagnetRoutePolicy.pageFinished(5,5,9,20))
        assertTrue(MagnetRoutePolicy.pageFinished(9,9,9,3))
        assertTrue(MagnetRoutePolicy.pageFinished(1,1,0,0))
    }
    @Test fun badPageCannotBeTreatedAsComplete(){
        assertTrue(runCatching{MagnetRoutePolicy.pageFinished(2,1,10,20)}.isFailure)
        assertTrue(runCatching{MagnetRoutePolicy.pageFinished(2,2,10,0)}.isFailure)
    }

    @org.junit.Test fun historyReplacementRequiresEvidenceOrExplicitConfirmation(){
        org.junit.Assert.assertTrue(MagnetRoutePolicy.mayReplaceHistory(false,true,true,false))
        org.junit.Assert.assertFalse(MagnetRoutePolicy.mayReplaceHistory(false,false,true,false))
        org.junit.Assert.assertFalse(MagnetRoutePolicy.mayReplaceHistory(false,true,false,false))
        org.junit.Assert.assertFalse(MagnetRoutePolicy.mayReplaceHistory(false,true,true,true))
        org.junit.Assert.assertTrue(MagnetRoutePolicy.mayReplaceHistory(true,false,false,true))
        org.junit.Assert.assertTrue(MagnetRoutePolicy.confirmedMissing(false,1,"目录不存在"))
        org.junit.Assert.assertFalse(MagnetRoutePolicy.confirmedMissing(false,1,"网络异常"))
        org.junit.Assert.assertFalse(MagnetRoutePolicy.confirmedMissing(true,0,"目录不存在"))
    }
    @Test fun draftModeRestoresLastChoiceButHonorsDedicatedAction(){
        assertFalse(MagnetRoutePolicy.draftDirectMode(null,false))
        assertTrue(MagnetRoutePolicy.draftDirectMode(null,true))
        assertFalse(MagnetRoutePolicy.draftDirectMode(false,true))
        assertTrue(MagnetRoutePolicy.draftDirectMode(true,false))
    }
}
