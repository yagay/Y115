package github.zerorooot.nap511.y115

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.LruCache
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.request.ErrorResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.FileRepository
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
import java.io.File
import java.net.UnknownHostException

/** One model and source-selection pipeline for file browser, archive, magnet and episode rows. */
fun FileBean.toPlaybackItem()=VideoBean(
    pickCode=pickCode,fileId=fileId,name=name,time=playLongString,isStar=isStar,
    thumbUrl=photoThumb.takeIf{it.isNotBlank()},currentDuration=currentPlayTime,
    totalSeconds=playLong.toLong().coerceAtLeast(0))

object ThumbnailPresentation {
    fun progress(position:Long,total:Long):Float =
        if(position>0&&total>0)(position.toDouble()/total).coerceIn(0.0,1.0).toFloat() else 0f
    fun clock(seconds:Long):String {
        val n=seconds.coerceAtLeast(0)
        return if(n>=3600) "%d:%02d:%02d".format(java.util.Locale.ROOT,n/3600,n/60%60,n%60)
        else "%02d:%02d".format(java.util.Locale.ROOT,n/60,n%60)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ThumbnailRepositoryEntryPoint {
    fun fileRepository():FileRepository
}

object SharedThumbnailLoader {
    private val locks=Array(64){Mutex()}
    private val metadataSlots=Semaphore(2)
    private val frameSlots=Semaphore(1)
    private val imageSlots=Semaphore(6)
    private val failedHosts=LruCache<String,Long>(64)
    private val failedItems=LruCache<String,Long>(600)
    private val refreshedUrls=LruCache<String,String>(600)
    private fun remote(raw:String?):String?{
        val normalized=raw.orEmpty().trim().let{if(it.startsWith("//"))"https:"+it else it}
        val url=normalized.toHttpUrlOrNull()?:return null
        return if(url.isHttps)url.toString() else url.newBuilder().scheme("https").build().toString()
    }
    private fun cooling(cache:LruCache<String,Long>,key:String)=
        (cache.get(key)?:0L)>SystemClock.elapsedRealtime()
    private fun cool(cache:LruCache<String,Long>,key:String,ms:Long){cache.put(key,SystemClock.elapsedRealtime()+ms)}
    private fun unknownHost(error:Throwable):Boolean=generateSequence(error){it.cause}.take(8).any{it is UnknownHostException}

    suspend fun load(context:Context,item:VideoBean,isVideo:Boolean,allowFrame:Boolean,
        renderedFrame:(()->Bitmap?)?=null):Drawable?{
        val app=context.applicationContext
        val session=runCatching{SessionGuard.capture()}.getOrNull()?:return null
        val namespace=AccountRuntime.namespace
        val identity=item.fileId.ifBlank{item.pickCode}
        val key=namespace+"|"+identity
        val mutex=locks[(key.hashCode() and Int.MAX_VALUE)%locks.size]
        return mutex.withLock {
            session.requireValid()
            val loader=app.imageLoader
            val memoryKey=if(identity.isBlank())null else "thumb:"+key
            // The application already separates Coil disk caches by account.
            val diskKey=identity.takeIf{it.isNotBlank()}
            suspend fun image(data:Any,local:Boolean=false):Drawable?{
                session.requireValid()
                val host=(data as? String)?.toHttpUrlOrNull()?.host
                val hostKey=namespace+"|"+host.orEmpty()
                if(host!=null&&cooling(failedHosts,hostKey))return null
                val result=imageSlots.withPermit{
                    loader.execute(ImageRequest.Builder(app).data(data).size(320,320)
                        .memoryCacheKey(if(local)null else memoryKey)
                        .diskCacheKey(if(local)null else diskKey)
                        .allowHardware(false).crossfade(false).build())
                }
                session.requireValid()
                return when(result){
                    is SuccessResult->result.drawable
                    is ErrorResult->{
                        if(host!=null&&unknownHost(result.throwable))cool(failedHosts,hostKey,120000)
                        UnifiedLog.event("thumbnail","image_failed",error=result.throwable)
                        null
                    }
                    else->null
                }
            }
            if(isVideo){
                EpisodeFrameCache.find(app,item)?.let{image(it,true)?.let{return@withLock it}}
            }
            val oldCache=withContext(Dispatchers.IO){getCoilCacheUrl(loader,identity)}
            oldCache?.let{image(File(it),true)?.let{return@withLock it}}
            val candidates=listOfNotNull(remote(refreshedUrls.get(key)),remote(item.thumbUrl)).distinct()
            for(url in candidates)image(url)?.let{return@withLock it}
            if(!isVideo||item.pickCode.isBlank())return@withLock null
            val retryKey=key+"|"+item.pickCode+"|"+item.thumbUrl.orEmpty()
            val repo=EntryPointAccessors.fromApplication(app,ThumbnailRepositoryEntryPoint::class.java).fileRepository()
            if(!cooling(failedItems,retryKey)){
                cool(failedItems,retryKey,120000)
                val info=try{
                    metadataSlots.withPermit{
                        session.requireValid()
                        withTimeoutOrNull(10000L){repo.video(item.pickCode)}
                    }
                }catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("thumbnail","metadata_failed",error=e);null}
                session.requireValid()
                if(info!=null&&(info.pickCode.isBlank()||info.pickCode==item.pickCode)){
                    val fresh=remote(info.thumbUrl)
                    if(fresh!=null){
                        refreshedUrls.put(key,fresh)
                        if(fresh !in candidates)image(fresh)?.let{return@withLock it}
                    }
                }
            }
            // A rendered frame needs no extra media traffic. Do not capture overlays or other episodes.
            if(renderedFrame!=null){
                val frame=withContext(Dispatchers.Main.immediate){renderedFrame()}
                if(frame!=null){
                    val saved=try{withContext(Dispatchers.IO){EpisodeFrameCache.save(app,item,frame,session)}}
                    catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("thumbnail","rendered_save_failed",error=e);null}
                    finally{frame.recycle()}
                    if(saved!=null){
                        UnifiedLog.event("thumbnail","rendered_frame")
                        image(saved,true)?.let{return@withLock it}
                    }
                }
            }
            // Ordinary browsing never downloads video ranges; only visible episode rows opt in.
            if(!allowFrame||!PlaybackPrefix.unmetered(app)||cooling(failedItems,"frame|"+retryKey))return@withLock null
            cool(failedItems,"frame|"+retryKey,300000)
            try{
                val file=frameSlots.withPermit{
                    session.requireValid()
                    EpisodeFrameCache.find(app,item)?:run{
                        val info=PlaybackResolver(repo).resolve(item,0,originalOnly=true)
                        EpisodeFrameCache.extract(app,item,info.videoUrl,session)
                    }
                }
                session.requireValid()
                if(file!=null){UnifiedLog.event("thumbnail","range_frame");image(file,true)}else null
            }catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("thumbnail","frame_failed",error=e);null}
        }
    }
}
