package github.zerorooot.nap511.y115

import com.google.gson.Gson
import github.zerorooot.nap511.data.model.OfflineUrlSubmitResponse
import org.junit.Assert.*
import org.junit.Test

class OfflineUrlSubmitResponseTest {
    @Test fun batchEnvelopeCanSucceedWhileMagnetFails(){
        val response=Gson().fromJson("""{"state":true,"result":[{"state":false,"errcode":10008,"error_msg":"任务已存在"}]}""",OfflineUrlSubmitResponse::class.java)
        assertTrue(response.state)
        val row=response.result!!.single()
        assertFalse(row.state)
        assertTrue(MagnetRoutePolicy.duplicateTaskError(row.failureMessage()))
    }
    @Test fun topLevelErrorAlsoPreservesNumericCode(){
        val response=Gson().fromJson("""{"state":false,"errno":911,"error_msg":"请验证账号"}""",OfflineUrlSubmitResponse::class.java)
        assertTrue(response.failureMessage().contains("911"))
        assertFalse(MagnetRoutePolicy.duplicateTaskError(response.failureMessage()))
    }
}
