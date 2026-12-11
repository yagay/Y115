package github.zerorooot.nap511.data.network.client

import github.zerorooot.nap511.y115.AccountLoginGate
import github.zerorooot.nap511.y115.LoginRequiredException
import okhttp3.Interceptor
import okhttp3.Response
import org.json.JSONObject

/** Classify only explicit auth rejection for the exact active 115 credential.
 * Do not mistake HTTP 403/rate limits, third party sites or transient failures for logout. */
internal object OneOneFiveSessionInterceptor:Interceptor {
    override fun intercept(chain:Interceptor.Chain):Response{
        val request=chain.request()
        val host=request.url.host
        val uid=UserSessionManager.uid
        val cookie=UserSessionManager.cookie
        val revision=UserSessionManager.revision.value
        val authenticated=(host=="115.com"||host.endsWith(".115.com")||host=="115cdn.com"||host.endsWith(".115cdn.com"))&&
            uid.isNotBlank()&&cookie.isNotBlank()&&request.header("Cookie")==cookie
        val response=chain.proceed(request)
        if(!authenticated)return response
        val rejected=response.code==401||(
            response.isSuccessful&&response.header("Content-Type").orEmpty().contains("json",true)&&
            runCatching{
                val body=JSONObject(response.peekBody(64*1024L).string())
                val state=body.opt("state")
                val failed=state==false||state is Number&&state.toInt()==0||state=="0"||state=="false"
                failed&&AccountLoginGate.explicitLoginRejection(
                    listOf("message","msg","error","error_msg").joinToString(" "){body.optString(it,"")})
            }.getOrDefault(false))
        if(rejected){
            response.close()
            AccountLoginGate.noteRejected(uid,revision)
            throw LoginRequiredException()
        }
        return response
    }
}
