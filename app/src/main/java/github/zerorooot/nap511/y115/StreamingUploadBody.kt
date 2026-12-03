package github.zerorooot.nap511.y115

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.InputStream

/** One-shot request, with progress and cancellation at each chunk. */
class StreamingUploadBody(
    private val size:Long, private val type:MediaType?, private val source:()->InputStream,
    private val job:Job?, private val guard:()->Unit, private val progress:(Long,Long)->Unit
):RequestBody() {
    override fun contentType()=type
    override fun contentLength()=size
    override fun isOneShot()=true
    override fun writeTo(sink:BufferedSink) {
        try {
            source().use { input ->
                UploadStreamPolicy.copy(input,size,{job?.ensureActive();guard()},{bytes,n->sink.write(bytes,0,n)},progress)
            }
        } catch (e: java.io.IOException) { throw e }
        catch (e: Exception) { throw java.io.IOException("上传已停止或本地文件不可读",e) }
    }
}
