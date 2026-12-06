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
    val imageFields=listOf("v_img","video_img_url","u","thumb_url","thumb","thumbnail")
    data class Row(val fileId:String,val pickCode:String,val urls:List<String>)
    data class Page(val rows:List<Row>,val rawCount:Int,val accepted:Boolean)
    private fun JsonObject.first(vararg keys:String):String? =
        keys.firstNotNullOfOrNull { scalar(it)?.takeIf(String::isNotBlank) }
    private fun candidate(row:JsonObject,field:String):String? {
        val raw=row.scalar(field)?.trim()?:return null
        if(field=="thumb"&&raw.startsWith("?")){
            val sha=row.first("sha1","sha","file_sha1")?.takeIf{it.matches(Regex("[a-fA-F0-9]{40}"))}?:return null
            // p115client's native imgjump URL expansion. Do not apply to undocumented video fields.
            return url("https://imgjump.115.com"+raw+"&size=0&sha1="+sha)
        }
        return url(raw)
    }
    fun page(response:JsonObject,parent:String):Page{
        val rejected=Page(emptyList(),0,false)
        if(response.scalar("state") !in listOf("true","1"))return rejected
        val payload=response.get("data")
        val body=payload?.takeIf{it.isJsonObject}?.asJsonObject
        val declared=listOfNotNull(response.first("cid","category_id"),body?.first("cid","category_id"))
        if(declared.any{it!=parent})return rejected
        val data=payload?.takeIf{it.isJsonArray}?.asJsonArray
            ?:body?.let{obj->listOf("data","list","files").firstNotNullOfOrNull{k->obj.get(k)?.takeIf{it.isJsonArray}?.asJsonArray}}
            ?:return rejected
        val rows=data.mapNotNull{element->
            val row=element.takeIf{it.isJsonObject}?.asJsonObject?:return@mapNotNull null
            if(row.scalar("fc")=="0"||row.scalar("file_category")=="0")return@mapNotNull null
            val id=row.first("fid","file_id")?:return@mapNotNull null
            val pick=row.first("pc","pick_code","pickcode")?:return@mapNotNull null
            val parents=listOfNotNull(row.first("pid"),row.first("parent_id"),row.first("cid"))
            if(parents.any{it!=parent})return@mapNotNull null
            Row(id,pick,imageFields.mapNotNull{candidate(row,it)}.distinct())
        }
        return Page(rows,data.size(),true)
    }
    fun rows(response:JsonObject,parent:String)=page(response,parent).rows

}

object NativeThumbnailData {
    private val slots=Semaphore(2)
    private val itemLocks=Array(64){Mutex()}
    private val directoryLocks=Array(16){Mutex()}
    private data class Directory(val page:NativeThumbnailFields.Page,val expires:Long)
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
    private enum class Source(val label:String){
        ANDROID("android2"), LEGACY("android_legacy"), WEB("directory")
    }
    private suspend fun directory(api:FileApi,parent:String,source:Source,offset:Int,namespace:String,session:SessionGuard):NativeThumbnailFields.Page{
        val empty=NativeThumbnailFields.Page(emptyList(),0,false)
        if(!DirectoryScope.validId(parent))return empty
        val key=namespace+"|"+parent+"|"+source.label+"|"+offset
        return lockFor(directoryLocks,key).withLock {
            directories.get(key)?.takeIf{it.expires>now()}?.let{return@withLock it.page}
            val response=probe(source.label,namespace,session){
                when(source){
                    Source.ANDROID->api.nativeThumbnailAndroid(parent,offset)
                    Source.LEGACY->api.nativeThumbnailAndroidLegacy(parent,offset)
                    Source.WEB->api.nativeThumbnailDirectory(parent,offset=offset)
                }
            }
            val page=response?.let{NativeThumbnailFields.page(it,parent)}?:empty
            session.requireValid()
            directories.put(key,Directory(page,now()+120000))
            UnifiedLog.event("thumb_native",source.label+"_rows",code=page.rawCount)
            UnifiedLog.event("thumb_native",source.label+"_candidates",code=page.rows.count{it.urls.isNotEmpty()})
            if(!page.accepted){
                UnifiedLog.event("thumb_native",source.label+"_rejected")
                sourceBackoff.put(namespace+"|"+source.label,now()+120000)
            }
            page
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
            // Prefer the App's native video-image fields. Query at most three shared pages per source.
            // Never call files/video or files/image for background preview: those are playback/image APIs.
            for(source in Source.entries){
                var offset=0
                for(pageIndex in 0 until 3){
                    val page=directory(api,parent,source,offset,namespace,session)
                    val row=page.rows.firstOrNull{it.fileId==fileId&&it.pickCode==pickCode}
                    if(row!=null){
                        for(url in row.urls)verify(url,source.label)?.let{return@withLock it}
                    }
                    if(row!=null||!page.accepted||page.rawCount<200)break
                    offset+=page.rawCount
                }
            }
            session.requireValid()
            results.put(key,Result(null,now()+300000))
            UnifiedLog.event("thumb_native","no_native_cover")
            null
        }
    }
}
