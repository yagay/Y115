package github.zerorooot.nap511.y115

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/** Read a bounded prefix only after the continuation response proves it is the same entity.
 * On any mismatch, discard the prefix and open the original request unchanged.
 */
@OptIn(UnstableApi::class)
class PrefixDataSource(private val normal:DataSource.Factory,private val quiet:DataSource.Factory,
    private val onReuse:()->Unit={}):DataSource {
    private var source:DataSource?=null
    private var entry:PlaybackPrefix.Entry?=null
    private var pos=0
    private var end=0
    private var reported=false
    private val listeners=mutableListOf<TransferListener>()
    override fun addTransferListener(transferListener:TransferListener){
        listeners.add(transferListener);source?.addTransferListener(transferListener)
    }
    private fun create(factory:DataSource.Factory)=factory.createDataSource().also{ds->listeners.forEach(ds::addTransferListener)}
    private fun header(ds:DataSource,key:String)=ds.responseHeaders.entries.firstOrNull{it.key.equals(key,true)}?.value?.firstOrNull()
    override fun open(dataSpec:DataSpec):Long {
        val address=dataSpec.uri.toString()
        reported=false
        val cached=if(dataSpec.httpMethod==DataSpec.HTTP_METHOD_GET&&dataSpec.uriPositionOffset==0L&&
            !dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)&&dataSpec.httpRequestHeaders.keys.none{it.equals("Range",true)||it.equals("If-Range",true)})
            PlaybackPrefix.lookup(address) else null
        if(cached!=null){
            val take=PrefixPolicy.cachedBytes(dataSpec.position,dataSpec.length,cached.bytes.size,cached.total)
            if(take>0){
                val ds=create(quiet)
                source=ds
                try{
                    val rest=dataSpec.subrange(take.toLong()).withAdditionalHeaders(mapOf("If-Range" to cached.tag,"Accept-Encoding" to "identity"))
                    ds.open(rest)
                    if(cached.session.valid()&&ds.uri?.toString()==cached.finalUrl&&PrefixPolicy.join(header(ds,"Content-Range"),header(ds,"ETag"),header(ds,"Content-Encoding"),
                        cached.tag,cached.total,rest.position,rest.length)){
                        entry=cached;pos=dataSpec.position.toInt();end=pos+take
                        return if(dataSpec.length>=0)dataSpec.length else cached.total-dataSpec.position
                    }
                }catch(_:IOException){/* original data source remains the fallback */}
                catch(_:RuntimeException){/* malformed response */}
                try{ds.close()}catch(_:IOException){}
                source=null;PlaybackPrefix.discard(address)
            }
        }
        return create(normal).also{source=it}.open(dataSpec)
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
        if(length==0)return 0
        val cached=entry
        if(cached!=null&&!cached.session.valid())throw IOException("Playback session changed")
        if(cached!=null&&pos<end){
            val n=minOf(length,end-pos)
            cached.bytes.copyInto(buffer,offset,pos,pos+n);pos+=n
            if(!reported){reported=true;runCatching{onReuse()}}
            return n
        }
        return source?.read(buffer,offset,length)?:-1
    }
    override fun getUri():Uri?=source?.uri
    override fun getResponseHeaders():Map<String,List<String>> {
        val headers=source?.responseHeaders.orEmpty()
        // Underlying headers describe only the continuation request, not the combined stream.
        return if(entry==null)headers else headers.filterKeys{!it.equals("Content-Range",true)&&!it.equals("Content-Length",true)}
    }
    override fun close(){
        try{source?.close()}finally{source=null;entry=null;pos=0;end=0;reported=false}
    }
}
