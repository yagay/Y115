package github.zerorooot.nap511.y115

import android.content.Context
import android.os.SystemClock
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Memory-only complete TS objects. No playlist/key caching, no partial object splicing. */
object HlsWarmup {
    private data class Payload(val bytes:ByteArray,val type:String,val cacheControl:String,
        val age:Long,val received:Long,val freshness:Long,val session:SessionGuard)
    private val cache=ExpiringCache<String,Payload>(2,30000L,SystemClock::elapsedRealtime)
    private val lock=Mutex()
    private val client=OkHttpClient.Builder().addInterceptor(github.zerorooot.nap511.y115.UnifiedLog.network("hls")).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(5,TimeUnit.SECONDS).readTimeout(5,TimeUnit.SECONDS)
        .callTimeout(8,TimeUnit.SECONDS).build()
    private fun trusted(url:HttpUrl)=url.host=="115.com"||url.host.endsWith(".115.com")
    fun clear()=cache.clear()
    private fun find(url:String):Payload? {
        val p=cache.get(url)?:return null
        val elapsed=SystemClock.elapsedRealtime()-p.received
        if(!p.session.valid()||elapsed<0||elapsed>=p.freshness){cache.remove(url);return null}
        return p
    }
    fun interceptor(onHit:()->Unit)=Interceptor { chain ->
        val r=chain.request()
        val p=if(r.method=="GET"&&r.url.isHttps&&r.header("User-Agent")==ConfigKeyUtil.USER_AGENT&&
            UserSessionManager.cookie.isNotBlank()&&r.header("Cookie")==UserSessionManager.cookie&&
            r.header("Accept-Encoding").let{it==null||it.equals("identity",true)}&&
            r.headers.names().all{it.lowercase(java.util.Locale.ROOT) in setOf("user-agent","cookie","accept-encoding")}){
                find(r.url.toString())
            }else null
        if(p==null)chain.proceed(r) else {
            val age=p.age+(SystemClock.elapsedRealtime()-p.received).coerceAtLeast(0)/1000
            runCatching{onHit()}
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type",p.type).header("Content-Length",p.bytes.size.toString())
                .header("Cache-Control",p.cacheControl).header("Age",age.toString())
                .body(p.bytes.toResponseBody(p.type.toMediaTypeOrNull())).build()
        }
    }
    private data class Result(val bytes:ByteArray,val type:String,val cacheControl:String,val age:Long,val received:Long,val ttl:Long)
    private suspend fun get(context:Context,address:String,session:SessionGuard,segment:Boolean):Result? {
        if(!session.valid()||!PlaybackPrefix.unmetered(context))return null
        val url=address.toHttpUrlOrNull()?.takeIf{it.isHttps&&it.username.isEmpty()&&it.password.isEmpty()}?:return null
        val req=Request.Builder().url(url).header("User-Agent",ConfigKeyUtil.USER_AGENT).header("Accept-Encoding","identity")
        if(trusted(url))req.header("Cookie",UserSessionManager.cookie)
        return suspendCancellableCoroutine { cont ->
            val call=client.newCall(req.build())
            cont.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException){if(cont.isActive)cont.resume(null)}
                override fun onResponse(call:Call,response:Response){
                    val value=try{response.use{res->
                        if(res.code!=200||res.header("Content-Range")!=null||!PrefixPolicy.identity(res.header("Content-Encoding")))return@use null
                        val limit=if(segment)HlsWarmPolicy.SEGMENT_LIMIT else HlsWarmPolicy.MANIFEST_LIMIT
                        val len=res.body.contentLength()
                        if(len==0L||len>limit)return@use null
                        val type=res.header("Content-Type").orEmpty()
                        val mediaType=type.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
                        if(segment&&mediaType !in setOf("video/mp2t","application/octet-stream","binary/octet-stream"))return@use null
                        val cc=res.headers.values("Cache-Control").joinToString(",")
                        val received=SystemClock.elapsedRealtime()
                        val date=res.headers["Date"]?.let{runCatching{java.time.ZonedDateTime.parse(it,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()}.getOrNull()}
                        val rawAge=res.header("Age")
                        val age=if(res.headers.values("Age").size>1)-1L else if(rawAge==null)0L else rawAge.toLongOrNull()?:-1L
                        val apparent=if(date!=null)((System.currentTimeMillis()-date).coerceAtLeast(0)+999)/1000 else 0L
                        val currentAge=if(age<0)-1L else maxOf(age,apparent)
                        val responseDelay=(res.receivedResponseAtMillis-res.sentRequestAtMillis).coerceAtLeast(0)
                        val ttl=HlsWarmPolicy.freshness(cc,currentAge,responseDelay)
                        if(segment&&(ttl<=0||date==null||res.header("Vary")!=null||res.header("Set-Cookie")!=null||
                            res.header("Pragma")?.contains("no-cache",true)==true))return@use null
                        val out=ByteArrayOutputStream()
                        res.body.byteStream().use{src->
                            val buffer=ByteArray(16384)
                            while(true){
                                if(!cont.isActive||!session.valid()||!PlaybackPrefix.unmetered(context))throw IOException("Warmup stopped")
                                val n=src.read(buffer,0,minOf(buffer.size,limit-out.size()+1))
                                if(n<0)break
                                if(n==0||out.size()+n>limit)throw IOException("Warmup limit")
                                out.write(buffer,0,n)
                            }
                        }
                        val bytes=out.toByteArray()
                        if(bytes.isEmpty()||(len>=0&&len!=bytes.size.toLong()))return@use null
                        if(segment&&!HlsWarmPolicy.transportStream(bytes))return@use null
                        Result(bytes,type,cc,currentAge,received,ttl)
                    }}catch(_:Exception){null}
                    if(cont.isActive)cont.resume(value)
                }
            })
        }
    }
    suspend fun warm(context:Context,address:String):Boolean=lock.withLock{
        val session=SessionGuard.capture()
        val first=get(context,address,session,false)?:return@withLock false
        val plan=HlsWarmPolicy.plan(address,first.bytes.toString(Charsets.UTF_8))?:return@withLock false
        val segment=when(plan){
            is HlsWarmPolicy.Plan.Segment->plan.uri
            is HlsWarmPolicy.Plan.Variant->{
                val child=get(context,plan.uri,session,false)?:return@withLock false
                (HlsWarmPolicy.plan(plan.uri,child.bytes.toString(Charsets.UTF_8)) as? HlsWarmPolicy.Plan.Segment)?.uri?:return@withLock false
            }
        }
        val url=segment.toHttpUrlOrNull()?.toString()?:return@withLock false
        if(find(url)!=null)return@withLock true
        val data=get(context,url,session,true)?:return@withLock false
        if(!session.valid()||!PlaybackPrefix.unmetered(context)||SystemClock.elapsedRealtime()-data.received>=data.ttl)return@withLock false
        cache.put(url,Payload(data.bytes,data.type,data.cacheControl,data.age,data.received,data.ttl,session))
        true
    }
}
