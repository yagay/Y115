package github.zerorooot.nap511.y115

import com.google.gson.JsonParser
import okhttp3.Interceptor
import okhttp3.Response
import retrofit2.Invocation

/** Read-only, bounded diagnostic of original directory response before Gson model mapping.
 * Never export response bodies, URLs, filenames, file IDs, cookies or query parameters.
 */
object NativeThumbnailDiagnostics : Interceptor {
    private const val LIMIT=2L*1024*1024
    private val methods=setOf("getFiles","filterFile","starFile","search")
    override fun intercept(chain:Interceptor.Chain):Response {
        val request=chain.request()
        val response=chain.proceed(request)
        if(!UnifiedLog.enabled||!response.isSuccessful||
            request.url.host!="webapi.115.com"||
            request.tag(Invocation::class.java)?.method()?.name !in methods)return response
        try {
            if(response.body.contentLength()>LIMIT){
                UnifiedLog.event("thumb_raw","skipped_large_response");return response
            }
            val bytes=response.peekBody(LIMIT+1).bytes()
            if(bytes.size>LIMIT){UnifiedLog.event("thumb_raw","skipped_large_response");return response}
            val root=JsonParser.parseString(bytes.toString(Charsets.UTF_8))
            if(!root.isJsonObject){UnifiedLog.event("thumb_raw","unexpected_root");return response}
            val data=root.asJsonObject.get("data")
            if(data==null||!data.isJsonArray){UnifiedLog.event("thumb_raw","data_not_array");return response}
            val counts=linkedMapOf<String,Int>()
            fun count(key:String){counts[key]=(counts[key]?:0)+1}
            for(row in data.asJsonArray){
                if(!row.isJsonObject)continue
                val obj=row.asJsonObject
                if(obj.get("fid")?.let{!it.isJsonNull&&it.isJsonPrimitive&&it.asString.isNotBlank()}!=true)continue
                val video=obj.get("iv")?.let{it.isJsonPrimitive&&it.asString=="1"}==true
                val prefix=if(video)"video_" else "file_"
                count(prefix+"total")
                val u=obj.get("u")
                val kind=when{
                    u==null->"missing"
                    u.isJsonNull->"null"
                    u.isJsonObject->"object"
                    u.isJsonArray->"array"
                    !u.isJsonPrimitive->"other"
                    !u.asJsonPrimitive.isString->"nonstring"
                    u.asString.isBlank()->"empty"
                    u.asString.startsWith("https:",true)->"https"
                    u.asString.startsWith("http:",true)->"http"
                    u.asString.startsWith("//")->"scheme_relative"
                    else->"other_string"
                }
                count(prefix+"u_"+kind)
                for(field in listOf("thumb","thumb_url","thumbnail","v_img")){
                    val value=obj.get(field)
                    if(value!=null&&!value.isJsonNull)count(prefix+"has_"+field)
                }
            }
            counts.forEach{(key,value)->UnifiedLog.event("thumb_raw",key,code=value)}
        }catch(e:Exception){
            UnifiedLog.event("thumb_raw","inspection_failed",error=e)
        }
        return response
    }
}
