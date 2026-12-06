package github.zerorooot.nap511.y115

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.LruCache
import coil.imageLoader
import coil.memory.MemoryCache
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

/** Preserve the native 115 directory entry (u/current_time/play_long), independent of playback source. */
fun FileBean.toPlaybackItem(parent:String=categoryId.ifBlank{parentId})=VideoBean(
    pickCode=pickCode,fileId=fileId,name=name,time=playLongString,isStar=isStar,
    thumbUrl=photoThumb.takeIf{it.isNotBlank()},currentDuration=currentPlayTime,
    totalSeconds=playLong.toLong().coerceAtLeast(0),parentCid=parent)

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

/** Native 115 thumbnails only. Same URL and file-id Coil cache as the upstream file list.
 * Never resolves playback URLs, downloads video ranges, decodes frames or requests transcodes.
 */
object SharedThumbnailLoader {
    private val imageSlots=Semaphore(6)
    private val metadataSlots=Semaphore(2)
    private val locks=Array(64){Mutex()}
    private val directoryLocks=Array(16){Mutex()}
    private data class DirectoryPage(val files:List<FileBean>,val expires:Long)
    private val directoryPages=LruCache<String,DirectoryPage>(24)
    private val failedItems=LruCache<String,Long>(600)

    private fun nativeUrl(raw:String?):String?{
        val value=raw.orEmpty().trim().let{if(it.startsWith("//"))"https:"+it else it}
        val parsed=value.toHttpUrlOrNull()?:return null
        // Preserve the original signed URL, host, path, query and HTTP(S) scheme.
        return value.takeIf{parsed.username.isEmpty()&&parsed.password.isEmpty()}
    }
    private fun matches(file:FileBean,item:VideoBean):Boolean =
        item.fileId.isNotBlank()&&file.fileId==item.fileId&&
            (item.pickCode.isBlank()||file.pickCode==item.pickCode)

    private suspend fun refreshNative(app:Context,item:VideoBean,session:SessionGuard):String?{
        if(item.fileId.isBlank()||!DirectoryScope.validId(item.parentCid))return null
        val namespace=AccountRuntime.namespace
        val key=namespace+"|"+item.parentCid
        val lock=directoryLocks[(key.hashCode() and Int.MAX_VALUE)%directoryLocks.size]
        return lock.withLock {
            session.requireValid()
            val repo=EntryPointAccessors.fromApplication(app,ThumbnailRepositoryEntryPoint::class.java).fileRepository()
            val now=SystemClock.elapsedRealtime()
            val cached=directoryPages.get(key)?.takeIf{it.expires>now}
            val files=if(cached!=null)cached.files else {
                val page=metadataSlots.withPermit{
                    withTimeoutOrNull(10000L){repo.getFiles(cid=item.parentCid,limit=200,offset=0,fcMix=1)}
                }
                session.requireValid()
                val rows=page?.takeIf{it.isSuccess&&DirectoryScope.matches(item.parentCid,it.cid,it.path.lastOrNull()?.cid)}
                    ?.fileBeanList.orEmpty()
                directoryPages.put(key,DirectoryPage(rows,SystemClock.elapsedRealtime()+60000))
                rows
            }
            val found=files.firstOrNull{matches(it,item)&&DirectoryScope.fileBelongs(item.parentCid,it.parentId,it.categoryId)}
            if(found!=null)return@withLock nativeUrl(found.photoThumb)
            // For a large directory, search this filename once and verify the exact file identity.
            if(item.name.isBlank())return@withLock null
            val result=metadataSlots.withPermit{
                withTimeoutOrNull(10000L){repo.search(cid=item.parentCid,searchValue=item.name,limit=40)}
            }
            session.requireValid()
            result?.takeIf{it.isSuccess}?.fileBeanList?.firstOrNull{
                matches(it,item)&&DirectoryScope.fileBelongs(item.parentCid,it.parentId,it.categoryId)
            }?.photoThumb?.let(::nativeUrl)
        }
    }

    suspend fun load(context:Context,item:VideoBean,isVideo:Boolean):Drawable?{
        val app=context.applicationContext
        val session=runCatching{SessionGuard.capture()}.getOrNull()?:return null
        val identity=item.fileId.ifBlank{item.pickCode}
        val key=AccountRuntime.namespace+"|"+identity
        val mutex=locks[(key.hashCode() and Int.MAX_VALUE)%locks.size]
        return mutex.withLock {
            session.requireValid()
            val loader=app.imageLoader
            val cacheKey=identity.takeIf{it.isNotBlank()}
            suspend fun image(data:Any,source:String):Drawable?{
                val result=imageSlots.withPermit{
                    loader.execute(ImageRequest.Builder(app).data(data).size(320,320)
                        .memoryCacheKey(cacheKey).diskCacheKey(cacheKey)
                        .allowHardware(false).crossfade(false).build())
                }
                session.requireValid()
                return when(result){
                    is SuccessResult->{UnifiedLog.event("thumbnail",source+"_loaded");result.drawable}
                    is ErrorResult->{UnifiedLog.event("thumbnail",source+"_failed",error=result.throwable);null}
                    else->null
                }
            }
            if(cacheKey!=null){
                loader.memoryCache?.get(MemoryCache.Key(cacheKey))?.bitmap?.let{
                    UnifiedLog.event("thumbnail","native_memory_hit")
                    return@withLock BitmapDrawable(app.resources,it)
                }
                val cached=withContext(Dispatchers.IO){getCoilCacheUrl(loader,cacheKey)}
                cached?.let{image(File(it),"native_disk")?.let{return@withLock it}}
            }
            val url=nativeUrl(item.thumbUrl)
            if(url!=null){
                val host=url.toHttpUrlOrNull()?.host.orEmpty()
                UnifiedLog.event("thumbnail","native_u_"+LogSafety.site(host)+"_"+(if(url.startsWith("https:",true))"https" else "http"))
                image(url,"native_u")?.let{return@withLock it}
            }else UnifiedLog.event("thumbnail","native_u_missing")
            if(!isVideo||item.parentCid.isBlank())return@withLock null
            val retryKey=key+"|"+item.thumbUrl.orEmpty()
            if((failedItems.get(retryKey)?:0L)>SystemClock.elapsedRealtime())return@withLock null
            failedItems.put(retryKey,SystemClock.elapsedRealtime()+60000)
            val fresh=try{refreshNative(app,item,session)}
                catch(e:CancellationException){throw e}catch(e:Exception){UnifiedLog.event("thumbnail","native_refresh_failed",error=e);null}
            session.requireValid()
            if(fresh==null){UnifiedLog.event("thumbnail","native_refresh_missing");return@withLock null}
            if(fresh==url){UnifiedLog.event("thumbnail","native_refresh_unchanged");return@withLock null}
            image(fresh,"native_refresh")
        }
    }
}
