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
    private val methods=setOf("getFiles","filterFile","starFile","search","nativeThumbnailAndroid","nativeThumbnailAndroidLegacy","nativeThumbnailDirectory")
    override fun intercept(chain:Interceptor.Chain):Response {
        val request=chain.request()
        val response=chain.proceed(request)
        if(!UnifiedLog.enabled||!response.isSuccessful||
            request.url.host !in setOf("webapi.115.com","proapi.115.com","aps.115.com")||
            request.tag(Invocation::class.java)?.method()?.name !in methods)return response
        try {
            if(response.body.contentLength()>LIMIT){
                UnifiedLog.event("thumb_raw","skipped_large_response");return response
            }
            val bytes=response.peekBody(LIMIT+1).bytes()
            if(bytes.size>LIMIT){UnifiedLog.event("thumb_raw","skipped_large_response");return response}
            val root=JsonParser.parseString(bytes.toString(Charsets.UTF_8))
            if(!root.isJsonObject){UnifiedLog.event("thumb_raw","unexpected_root");return response}
            val payload=root.asJsonObject.get("data")
            val data=payload?.takeIf{it.isJsonArray}?.asJsonArray ?: payload?.takeIf{it.isJsonObject}?.asJsonObject?.let{body->listOf("data","list","files").firstNotNullOfOrNull{key->body.get(key)?.takeIf{it.isJsonArray}?.asJsonArray}}
            val source=when(request.tag(Invocation::class.java)?.method()?.name){"nativeThumbnailAndroid"->"android2";"nativeThumbnailAndroidLegacy"->"android_legacy";"nativeThumbnailDirectory"->"natsort";else->"web"}
            if(data==null){UnifiedLog.event("thumb_raw",source+"_data_not_array");return response}
            val counts=linkedMapOf<String,Int>()
            fun count(key:String){counts[key]=(counts[key]?:0)+1}
            for(row in data){
                if(!row.isJsonObject)continue
                val obj=row.asJsonObject
                if(listOf("fid","file_id").none{key->obj.get(key)?.let{it.isJsonPrimitive&&it.asString.isNotBlank()}==true})continue
                val video=listOf("iv","isv","is_video").any{key->obj.get(key)?.let{it.isJsonPrimitive&&it.asString in listOf("1","true")}==true}||obj.has("v_img")||obj.has("video_img_url")
                val prefix=if(video)"video_" else "file_"
                count(prefix+"total")
                if(video){
                    val quality=github.zerorooot.nap511.data.model.OfficialVideoDefinition.label(*listOf("vdi","def","definition","def2","definition2").map{key->obj.get(key)?.takeIf{it.isJsonPrimitive}?.asString}.toTypedArray())
                    val category=when(quality){"标清"->"sd";"高清"->"hd";"超清"->"fhd";"1080P"->"1080p";"4K"->"4k";"原画"->"original";"360P"->"360p";"480P"->"480p";"720P"->"720p";else->"unknown"}
                    count("video_quality_"+category)
                }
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
                for(field in NativeThumbnailFields.imageFields.filter{it!="u"}){
                    val value=obj.get(field)
                    if(value!=null&&!value.isJsonNull){
                        count(prefix+"has_"+field)
                        val format=if(!value.isJsonPrimitive)"structured" else if(value.asString.isBlank())"empty" else if(value.asString.startsWith("?"))"query" else if(value.asString.startsWith("https:",true))"https" else if(value.asString.startsWith("http:",true))"http" else "other"
                        count(prefix+field+"_"+format)
                    }
                }
            }
            counts.forEach{(key,value)->UnifiedLog.event("thumb_raw",source+"_"+key,code=value)}
        }catch(e:Exception){
            UnifiedLog.event("thumb_raw","inspection_failed",error=e)
        }
        return response
    }
}
