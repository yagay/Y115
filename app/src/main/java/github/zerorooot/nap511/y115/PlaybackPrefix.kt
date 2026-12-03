package github.zerorooot.nap511.y115

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Process-only media prefix cache: no disk, no extra player and no cloud mutations. */
object PlaybackPrefix {
    class Entry(val bytes:ByteArray,val total:Long,val tag:String,val finalUrl:String,val session:SessionGuard)
    private val cache=ExpiringCache<String,Entry>(2,30000L,SystemClock::elapsedRealtime)
    private val lock=Mutex()
    private val client=OkHttpClient.Builder().addInterceptor(github.zerorooot.nap511.y115.UnifiedLog.network("prefix")).connectTimeout(8,TimeUnit.SECONDS)
        .readTimeout(8,TimeUnit.SECONDS).callTimeout(10,TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            val r=chain.request()
            val trusted=r.url.isHttps&&(r.url.host=="115.com"||r.url.host.endsWith(".115.com"))
            if(!r.url.isHttps)throw IOException("Unsafe media redirect")
            chain.proceed(if(trusted)r else r.newBuilder().removeHeader("Cookie").build())
        }.build()
    fun lookup(url:String):Entry? {
        val e=cache.get(url)?:return null
        if(!e.session.valid()){cache.remove(url);return null}
        return e
    }
    fun discard(url:String){cache.remove(url)}
    fun clear(){cache.clear()}
    fun unmetered(context:Context):Boolean=runCatching {
        val manager=context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps=manager.getNetworkCapabilities(manager.activeNetwork)
        caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)&&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)&&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }.getOrDefault(false)
    suspend fun warm(context:Context,url:String):Boolean=lock.withLock {
        if(!unmetered(context))return@withLock false
        val address=url.toHttpUrlOrNull()?.takeIf{it.isHttps}?:return@withLock false
        val session=SessionGuard.capture()
        if(lookup(url)!=null)return@withLock true
        val req=Request.Builder().url(address).header("User-Agent",ConfigKeyUtil.USER_AGENT)
            .header("Accept-Encoding","identity").header("Range","bytes=0-${PrefixPolicy.LIMIT-1}")
        if(address.host=="115.com"||address.host.endsWith(".115.com"))req.header("Cookie",UserSessionManager.cookie)
        val entry=suspendCancellableCoroutine<Entry?> { cont ->
            val call=client.newCall(req.build())
            cont.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException){if(cont.isActive)cont.resume(null)}
                override fun onResponse(call:Call,response:Response) {
                    val value=try {
                        response.use { res ->
                            val range=PrefixPolicy.initial(res.code,res.header("Content-Range"),res.header("ETag"),
                                res.header("Content-Encoding"),res.header("Content-Type"))?:return@use null
                            val size=(range.end+1).toInt()
                            if(res.body.contentLength()>=0&&res.body.contentLength()!=size.toLong())return@use null
                            val bytes=ByteArray(size)
                            var pos=0
                            res.body.byteStream().use stream@{ src ->
                                while(pos<size){
                                    if(!cont.isActive||!session.valid()||!unmetered(context))throw IOException("Prefetch stopped")
                                    val n=src.read(bytes,pos,size-pos)
                                    if(n<=0)throw IOException("Incomplete prefix")
                                    pos+=n
                                }
                            }
                            if(pos==size&&session.valid())Entry(bytes,range.total,res.header("ETag")!!,res.request.url.toString(),session) else null
                        }
                    }catch(_:Exception){null}
                    if(cont.isActive)cont.resume(value)
                }
            })
        }
        if(entry==null||!entry.session.valid()||!unmetered(context))return@withLock false
        cache.put(url,entry)
        true
    }
}
