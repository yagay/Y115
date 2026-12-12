package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class OpenApiFailure(val code:Int):IOException("115开放平台请求失败（代码 $code）")

/** Fixed official endpoints, no Cookie, third-party token broker, embedded app credentials or raw logs. */
class OpenPlatform(context:Context){
    private val vault=AccountVault(context)
    private suspend fun request(url:String,body:RequestBody?=null,token:String?=null):JSONObject{
        val target=url.toHttpUrl()
        check(target.isHttps&&target.host in setOf("passportapi.115.com","qrcodeapi.115.com","proapi.115.com"))
        val builder=Request.Builder().url(target).header("User-Agent",ConfigKeyUtil.USER_AGENT)
        if(token!=null){require(token.isNotBlank());builder.header("Authorization","Bearer $token")}
        if(body!=null)builder.post(body) else builder.get()
        return suspendCancellableCoroutine{cont->
            val call=client.newCall(builder.build())
            cont.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException){
                    if(cont.isActive)cont.resumeWithException(IOException("开放平台网络请求失败"))
                }
                override fun onResponse(call:Call,response:Response){
                    try{
                        val json=response.use{res->
                            val source=res.body.source()
                            if(source.request(1024L*1024+1))throw IOException("开放平台响应过大")
                            val obj=JSONObject(source.readUtf8())
                            if(!res.isSuccessful)throw OpenApiFailure(obj.optInt("code",res.code))
                            obj
                        }
                        if(cont.isActive)cont.resume(json)
                    }catch(e:OpenApiFailure){if(cont.isActive)cont.resumeWithException(e)}
                    catch(_:Exception){if(cont.isActive)cont.resumeWithException(IOException("无法解析开放平台响应"))}
                }
            })
        }
    }
    private fun form(vararg values:Pair<String,String>)=FormBody.Builder().apply{values.forEach{add(it.first,it.second)}}.build()
    private fun data(obj:JSONObject):JSONObject {
        val state=obj.opt("state")
        if(state!=true&&state?.toString()!="1")throw OpenApiFailure(obj.optInt("code",-1))
        return obj.optJSONObject("data")?:throw IOException("开放平台响应缺少数据")
    }
    private fun grant(uid:String,appId:String,d:JSONObject):OpenGrant {
        val access=d.optString("access_token");val refresh=d.optString("refresh_token")
        val expires=d.optLong("expires_in",0)
        check(access.isNotBlank()&&refresh.isNotBlank()&&access.length<=16384&&refresh.length<=16384&&expires in 60..86400){"令牌响应无效"}
        return OpenGrant(uid,appId,access,refresh,System.currentTimeMillis()+expires*1000)
    }
    private suspend fun verify(g:OpenGrant,session:SessionGuard){
        val d=data(request("https://proapi.115.com/open/user/info",token=g.access))
        session.requireValid()
        check(d.optString("user_id")==g.uid){"扫码账号与当前115账号不一致，未保存授权"}
    }
    suspend fun authorize(uid:String,appId:String,onQr:(String)->Unit,onStatus:(String)->Unit)=lock.withLock{
        val session=SessionGuard.capture(uid)
        require(appId.matches(Regex("[A-Za-z0-9_-]{1,128}"))){"请输入已获批准的AppID"}
        val verifier=OpenAuthorizationPolicy.verifier()
        val d=data(request("https://passportapi.115.com/open/authDeviceCode",form("client_id" to appId,
            "code_challenge" to OpenAuthorizationPolicy.challenge(verifier),"code_challenge_method" to "sha256")))
        val device=d.optString("uid");val time=d.optString("time");val sign=d.optString("sign");val qr=d.optString("qrcode")
        check(device.isNotBlank()&&time.isNotBlank()&&sign.isNotBlank()&&qr.length in 1..2048){"二维码响应无效"}
        session.requireValid();onQr(qr)
        val poll="https://qrcodeapi.115.com/get/status/".toHttpUrl().newBuilder()
            .addQueryParameter("uid",device).addQueryParameter("time",time).addQueryParameter("sign",sign).build().toString()
        withTimeout(180000){
            var done=false
            while(!done){
                session.requireValid()
                val response=try{request(poll)}catch(e:OpenApiFailure){throw e}catch(e:IOException){delay(2000);continue}
                val state=response.opt("state")
                check(state==true||state?.toString()=="1"){"二维码失效，请重新生成"}
                when(response.optJSONObject("data")?.optInt("status",0)){
                    2->done=true
                    1->onStatus("已扫码，等待在115客户端确认")
                    -1,-2->error("授权已取消或过期")
                    else->onStatus("请使用115客户端扫码")
                }
                if(!done)delay(1500)
            }
        }
        onStatus("正在核对授权账号")
        session.requireValid()
        val g=grant(uid,appId,data(request("https://passportapi.115.com/open/deviceCodeToToken",form("uid" to device,"code_verifier" to verifier))))
        verify(g,session)
        withContext(Dispatchers.IO){session.requireValid();vault.saveOpenGrant(g)}
    }
    suspend fun token(uid:String,forceRefresh:Boolean=false):OpenGrant=lock.withLock{
        val session=SessionGuard.capture(uid)
        val old=withContext(Dispatchers.IO){vault.openGrant(uid)}?:error("请先在多账号管理中完成开放平台授权")
        check(!old.refreshPending){"上次刷新结果未知或授权失效，请重新扫码授权"}
        if(!forceRefresh&&old.usable(System.currentTimeMillis()))return@withLock old
        check(System.currentTimeMillis()>=old.expiresAt-86400000){"设备时间异常，请重新授权"}
        // Rotation is one-shot. Persist a pending flag before the request; no blind retry after a crash.
        withContext(Dispatchers.IO){vault.saveOpenGrant(old.pending())}
        session.requireValid()
        val next=try{
            grant(uid,old.appId,data(request("https://passportapi.115.com/open/refreshToken",form("refresh_token" to old.refresh))))
        }catch(e:OpenApiFailure){
            if(OpenAuthorizationPolicy.terminal(e.code))throw IllegalStateException("授权已失效，请重新扫码")
            throw e
        }
        // Save the rotated pair atomically even if the subsequent read-only account check fails.
        session.requireValid()
        withContext(NonCancellable+Dispatchers.IO){vault.saveOpenGrant(next.pending())}
        verify(next,session)
        withContext(NonCancellable+Dispatchers.IO){vault.saveOpenGrant(next)}
        next
    }
    suspend fun verifySaved(uid:String){
        val g=token(uid)
        verify(g,SessionGuard.capture(uid))
    }
    suspend fun remove(uid:String)=lock.withLock{
        SessionGuard.capture(uid).requireValid()
        withContext(Dispatchers.IO){vault.removeOpenGrant(uid)}
    }
    suspend fun instant(uid:String,cid:String,name:String,fingerprint:UploadFingerprint,source:()->java.io.InputStream):Boolean{
        val session=SessionGuard.capture(uid)
        require(DirectoryScope.validId(cid)&&name.isNotBlank()&&fingerprint.size>=0)
        val g=token(uid)
        verify(g,session)
        suspend fun init(signKey:String="",signVal:String=""):JSONObject {
            session.requireValid()
            val body=MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file_name",name).addFormDataPart("file_size",fingerprint.size.toString())
                .addFormDataPart("target","U_1_$cid").addFormDataPart("fileid",fingerprint.sha1.uppercase(java.util.Locale.ROOT))
                .addFormDataPart("preid",fingerprint.preid.uppercase(java.util.Locale.ROOT)).addFormDataPart("topupload","0")
            if(signKey.isNotEmpty()){body.addFormDataPart("sign_key",signKey);body.addFormDataPart("sign_val",signVal)}
            val result=data(request("https://proapi.115.com/open/upload/init",body.build(),g.access))
            session.requireValid()
            val target=result.optString("target")
            check(target.isBlank()||target=="U_1_$cid"){"上传目标响应不一致，请检查网盘"}
            return result
        }
        var result=init()
        if(result.optInt("status")==7&&result.optInt("code")==701){
            val range=OpenAuthorizationPolicy.proofRange(result.optString("sign_check"),fingerprint.size)
                ?:error("开放平台认证范围无效或过大")
            val key=result.optString("sign_key")
            check(key.isNotBlank()&&key.length<=4096){"认证标识无效"}
            val proof=withContext(Dispatchers.IO){
                val job=currentCoroutineContext()[Job]
                OpenAuthorizationPolicy.proof(source(),range){job?.ensureActive();session.requireValid()}
            }
            result=init(key,proof)
        }
        return when(result.optInt("status")){
            2->true
            1->false
            else->error("秒传未确认成功，请检查网盘后再选择上传方式")
        }
    }
    companion object{
        private val lock=Mutex()
        private val client=OkHttpClient.Builder().addInterceptor(github.zerorooot.nap511.y115.UnifiedLog.network("openapi")).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).connectTimeout(10,TimeUnit.SECONDS).readTimeout(35,TimeUnit.SECONDS)
            .callTimeout(40,TimeUnit.SECONDS).build()
    }
}
