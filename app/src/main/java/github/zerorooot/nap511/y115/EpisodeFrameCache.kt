package github.zerorooot.nap511.y115

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.util.ConfigKeyUtil
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job

/** Account-scoped JPEGs only. Range extraction never accepts a full-video response. */
object EpisodeFrameCache {
    private const val CHUNK=256*1024
    private const val BUDGET=8*1024*1024
    private const val MAX_FILES=160
    private val client=OkHttpClient.Builder()
        .connectTimeout(4,TimeUnit.SECONDS).readTimeout(4,TimeUnit.SECONDS)
        .callTimeout(6,TimeUnit.SECONDS).retryOnConnectionFailure(false).followSslRedirects(false)
        .addInterceptor(UnifiedLog.network("episode_frame"))
        .addNetworkInterceptor { chain ->
            val r=chain.request()
            if(!r.url.isHttps)throw IOException("Insecure frame address")
            val trusted=r.url.host=="115.com"||r.url.host.endsWith(".115.com")
            chain.proceed(if(trusted)r else r.newBuilder().removeHeader("Cookie").build())
        }.build()
    private fun target(context:Context,item:VideoBean):File {
        val key=MessageDigest.getInstance("SHA-256").digest((AccountRuntime.namespace+"|"+item.fileId+"|"+item.pickCode).toByteArray())
            .joinToString(""){ "%02x".format(it.toInt() and 255) }
        return File(File(context.cacheDir,"episode_frames"),key+".jpg")
    }
    fun find(context:Context,item:VideoBean):File?=target(context,item).takeIf{it.isFile&&it.length()>0}
    @Synchronized fun save(context:Context,item:VideoBean,bitmap:Bitmap,session:SessionGuard):File? {
        if(!session.valid()||bitmap.width<=0||bitmap.height<=0)return null
        find(context,item)?.let{return it}
        val out=target(context,item)
        out.parentFile?.mkdirs()
        val tmp=File(out.parentFile,out.name+".tmp")
        try{
            tmp.outputStream().use{if(!bitmap.compress(Bitmap.CompressFormat.JPEG,82,it))throw IOException("JPEG encode failed")}
            session.requireValid()
            if(!tmp.renameTo(out))throw IOException("JPEG move failed")
            out.parentFile?.listFiles()?.filter{it.isFile&&it.extension=="jpg"}?.sortedByDescending{it.lastModified()}
                ?.drop(MAX_FILES)?.forEach{it.delete()}
            return out
        }finally{tmp.delete()}
    }
    suspend fun extract(context:Context,item:VideoBean,address:String,session:SessionGuard):File?=withContext(Dispatchers.IO){
        find(context,item)?.let{return@withContext it}
        val url=address.toHttpUrlOrNull()?.takeIf{it.isHttps}?:return@withContext null
        val job=currentCoroutineContext()[Job]
        val source=RangeSource(url.toString(),session){job?.isActive!=false}
        val retriever=MediaMetadataRetriever()
        var bitmap:Bitmap?=null
        try{
            retriever.setDataSource(source)
            val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0
            val time=if(duration>0)minOf(5000L,duration/4)*1000 else 1000000L
            bitmap=if(Build.VERSION.SDK_INT>=27)retriever.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,320,180)
                else retriever.getFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            currentCoroutineContext().ensureActive()
            session.requireValid()
            val frame=bitmap?:return@withContext null
            val scaled=if(frame.width>320||frame.height>180){
                val factor=minOf(320f/frame.width,180f/frame.height)
                Bitmap.createScaledBitmap(frame,(frame.width*factor).toInt().coerceAtLeast(1),(frame.height*factor).toInt().coerceAtLeast(1),true)
            }else frame
            try{save(context,item,scaled,session)}finally{if(scaled!==frame)scaled.recycle()}
        }finally{
            bitmap?.recycle()
            runCatching{retriever.release()}
            source.close()
        }
    }
    private class RangeSource(private val address:String,private val session:SessionGuard,private val active:()->Boolean):MediaDataSource(){
        private val chunks=LinkedHashMap<Long,ByteArray>()
        private var total=-1L
        private var used=0
        private var calls=0
        private val deadline=SystemClock.elapsedRealtime()+18000
        @Volatile private var closed=false
        private fun checkLive(){
            if(closed||!active()||!session.valid()||SystemClock.elapsedRealtime()>deadline)
                throw IOException("Frame read stopped")
        }
        private fun chunk(start:Long):ByteArray {
            checkLive()
            chunks[start]?.let{return it}
            if(calls>=32||used>=BUDGET)throw IOException("Frame range budget exhausted")
            calls++
            val end=if(total>0)minOf(start+CHUNK-1,total-1)else start+CHUNK-1
            val req=Request.Builder().url(address).header("Range","bytes=$start-$end")
                .header("Accept-Encoding","identity").header("User-Agent",ConfigKeyUtil.USER_AGENT)
            val host=address.toHttpUrlOrNull()?.host.orEmpty()
            if(host=="115.com"||host.endsWith(".115.com"))req.header("Cookie",UserSessionManager.cookie)
            return client.newCall(req.build()).execute().use{res->
                // No 200 responses, unknown encodings, or unbounded reads.
                val range=Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(res.header("Content-Range").orEmpty())
                    ?:throw IOException("Missing Content-Range")
                val first=range.groupValues[1].toLong()
                val last=range.groupValues[2].toLong()
                val size=range.groupValues[3].toLong()
                if(res.code!=206||first!=start||last<first||last>end||last>=size||
                    total>0&&total!=size||res.header("Content-Encoding")?.let{!it.equals("identity",true)}==true)
                    throw IOException("Invalid frame range")
                total=size
                val count=(last-first+1).toInt()
                if(count>CHUNK||used+count>BUDGET)throw IOException("Frame range budget exhausted")
                val data=ByteArray(count)
                val input=res.body.byteStream()
                var offset=0
                while(offset<count){
                    checkLive()
                    val n=input.read(data,offset,count-offset)
                    if(n<=0)throw IOException("Incomplete frame range")
                    offset+=n
                }
                used+=count
                chunks[start]=data
                data
            }
        }
        @Synchronized override fun getSize():Long{
            checkLive()
            if(total<0)chunk(0)
            return total
        }
        @Synchronized override fun readAt(position:Long,buffer:ByteArray,offset:Int,size:Int):Int{
            checkLive()
            if(size==0)return 0
            if(position<0)throw IOException("Invalid position")
            if(total<0)chunk(0)
            if(position>=total)return -1
            var copied=0
            while(copied<size&&position+copied<total){
                val at=position+copied
                val start=(at/CHUNK)*CHUNK
                val bytes=chunk(start)
                val inside=(at-start).toInt()
                val n=minOf(size-copied,bytes.size-inside)
                if(n<=0)break
                bytes.copyInto(buffer,offset+copied,inside,inside+n)
                copied+=n
            }
            return if(copied==0)-1 else copied
        }
        override fun close(){closed=true}
    }
}
