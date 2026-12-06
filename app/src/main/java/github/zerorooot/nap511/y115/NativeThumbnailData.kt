package github.zerorooot.nap511.y115

import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.request.ErrorResult
import com.google.gson.JsonObject
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import github.zerorooot.nap511.data.network.api.FileApi
import github.zerorooot.nap511.util.getCoilCacheUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface NativeThumbnailApiEntryPoint {
    fun fileApi():FileApi
}

/** Only server-provided image fields; never a video URL, generated frame, or third-party service. */
object NativeThumbnailFields {
    private fun JsonObject.scalar(key:String):String? =
        get(key)?.takeIf{it.isJsonPrimitive}?.asString
    fun url(raw:String?):String?{
        val value=raw.orEmpty().trim().let{if(it.startsWith("//"))"https:"+it else it}
        val parsed=value.toHttpUrlOrNull()?:return null
        if(!parsed.isHttps||parsed.username.isNotEmpty()||parsed.password.isNotEmpty())return null
        // Fallback fields may contain identifiers rather than URLs. Only accept HTTPS image candidates.
        return value
    }
    data class Row(val fileId:String,val pickCode:String,val urls:List<String>)
    fun rows(response:JsonObject,parent:String):List<Row>{
        if(response.scalar("state") !in listOf("true","1"))return emptyList()
        val cid=response.scalar("cid")
        if(cid!=null&&cid!=parent)return emptyList()
        val data=response.get("data")?.takeIf{it.isJsonArray}?.asJsonArray?:return emptyList()
        return data.mapNotNull{element->
            val row=element.takeIf{it.isJsonObject}?.asJsonObject?:return@mapNotNull null
            val id=row.scalar("fid")?:row.scalar("file_id")?:return@mapNotNull null
            val pick=row.scalar("pc")?:row.scalar("pick_code")?:return@mapNotNull null
            if(id.isBlank()||pick.isBlank())return@mapNotNull null
            val declared=row.scalar("cid")?:row.scalar("parent_id")
            if(declared!=null&&declared!=parent)return@mapNotNull null
            val urls=listOf("u","thumb","v_img","thumb_url","thumbnail")
                .mapNotNull{url(row.scalar(it))}.distinct()
            Row(id,pick,urls)
        }
    }
}

object NativeThumbnailData {
    private val slots=Semaphore(2)
    private val itemLocks=Array(64){Mutex()}
    private val directoryLocks=Array(16){Mutex()}
    private data class Directory(val rows:List<NativeThumbnailFields.Row>,val expires:Long)
    private data class Result(val url:String?,val expires:Long)
    private val directories=LruCache<String,Directory>(32)
    private val results=LruCache<String,Result>(1024)
    private val sourceBackoff=LruCache<String,Long>(24)
    private fun now()=SystemClock.elapsedRealtime()
    private fun lockFor(locks:Array<Mutex>,key:String)=locks[(key.hashCode() and Int.MAX_VALUE)%locks.size]
    private fun networkBlocked(key:String)=(sourceBackoff.get(key)?:0)>now()
    private suspend fun <T> probe(source:String,namespace:String,session:SessionGuard,call:suspend()->T):T?{
        val key=namespace+"|"+source
        if(networkBlocked(key))return null
        return try{
            val result=slots.withPermit{
                session.requireValid()
                if(networkBlocked(key))null else withTimeoutOrNull(8000L){call()}
            }
            session.requireValid()
            if(result==null){sourceBackoff.put(key,now()+60000);UnifiedLog.event("thumb_native",source+"_timeout")}
            result
        }catch(e:CancellationException){throw e}catch(e:Exception){
            sourceBackoff.put(key,now()+60000)
            UnifiedLog.event("thumb_native",source+"_error",error=e)
            null
        }
    }
    private suspend fun directory(api:FileApi,parent:String,namespace:String,session:SessionGuard):List<NativeThumbnailFields.Row>{
        if(!DirectoryScope.validId(parent))return emptyList()
        val key=namespace+"|"+parent
        return lockFor(directoryLocks,key).withLock {
            directories.get(key)?.takeIf{it.expires>now()}?.let{return@withLock it.rows}
            val response=probe("directory",namespace,session){api.nativeThumbnailDirectory(parent)}
            val rows=response?.let{NativeThumbnailFields.rows(it,parent)}.orEmpty()
            session.requireValid()
            directories.put(key,Directory(rows,now()+120000))
            UnifiedLog.event("thumb_native","directory_candidates",code=rows.count{it.urls.isNotEmpty()})
            rows
        }
    }
    /** Only called for visible video rows whose native u is missing. Shared by all four surfaces. */
    suspend fun resolve(context:Context,fileId:String,pickCode:String,parent:String):String?{
        if(fileId.isBlank()||pickCode.isBlank())return null
        val app=context.applicationContext
        val session=runCatching{SessionGuard.capture()}.getOrNull()?:return null
        val namespace=AccountRuntime.namespace
        val key=namespace+"|"+fileId+"|"+pickCode
        return lockFor(itemLocks,key).withLock {
            session.requireValid()
            val loader=app.imageLoader
            withContext(Dispatchers.IO){getCoilCacheUrl(loader,fileId)}?.let{
                session.requireValid()
                UnifiedLog.event("thumb_native","cache_hit")
                return@withLock it
            }
            results.get(key)?.takeIf{it.expires>now()}?.let{return@withLock it.url}
            val api=EntryPointAccessors.fromApplication(app,NativeThumbnailApiEntryPoint::class.java).fileApi()
            val tried=mutableSetOf<String>()
            suspend fun verify(raw:String?,source:String):String?{
                val url=NativeThumbnailFields.url(raw)?:return null
                if(!tried.add(url))return null
                val hostKey=namespace+"|image|"+url.toHttpUrlOrNull()?.host.orEmpty()
                if(networkBlocked(hostKey))return null
                val result=try{
                    slots.withPermit{
                        session.requireValid()
                        withTimeoutOrNull(8000L){
                            loader.execute(ImageRequest.Builder(app).data(url).size(320,320)
                                .memoryCacheKey(fileId).diskCacheKey(fileId)
                                .allowHardware(false).build())
                        }
                    }
                }catch(e:CancellationException){throw e}catch(e:Exception){
                    UnifiedLog.event("thumb_native",source+"_image_error",error=e);null
                }
                session.requireValid()
                return when(result){
                    is SuccessResult->{
                        UnifiedLog.event("thumb_native",source+"_image_ok")
                        results.put(key,Result(url,now()+300000))
                        url
                    }
                    is ErrorResult->{
                        if(generateSequence(result.throwable){it.cause}.take(8).any{it is java.net.UnknownHostException})
                            sourceBackoff.put(hostKey,now()+120000)
                        UnifiedLog.event("thumb_native",source+"_image_error",error=result.throwable)
                        null
                    }
                    else->{UnifiedLog.event("thumb_native",source+"_image_timeout");null}
                }
            }
            val row=directory(api,parent,namespace,session).firstOrNull{it.fileId==fileId&&it.pickCode==pickCode}
            for(url in row?.urls.orEmpty())verify(url,"directory")?.let{return@withLock it}
            // Reuse upstream's existing native video metadata, not the playback resolver.
            val video=probe("video",namespace,session){api.video(pickCode)}
            if(video!=null&&(video.pickCode.orEmpty().isBlank()||video.pickCode==pickCode)&&
                (video.fileId.orEmpty().isBlank()||video.fileId==fileId)){
                UnifiedLog.event("thumb_native",if(video.thumbUrl.isNullOrBlank())"video_empty" else "video_candidate")
                verify(video.thumbUrl,"video")?.let{return@withLock it}
            }
            // Experimental: this upstream image endpoint may reject video files. Only use its preview URL.
            val image=probe("image",namespace,session){api.image(pickCode,System.currentTimeMillis()/1000)}
            val info=image?.takeIf{it.state}?.imageBean
            if(info!=null&&(info.pickCode.orEmpty().isBlank()||info.pickCode==pickCode)){
                UnifiedLog.event("thumb_native",if(info.url.isNullOrBlank())"image_empty" else "image_candidate")
                verify(info.url,"image")?.let{return@withLock it}
            }
            session.requireValid()
            results.put(key,Result(null,now()+300000))
            UnifiedLog.event("thumb_native","no_native_cover")
            null
        }
    }
}
