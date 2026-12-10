package github.zerorooot.nap511.y115

import android.content.Context
import android.content.Intent
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

/** Large in-app imports travel via a private disk payload, not a huge Binder extra. */
internal object MagnetImportPayload{
    private const val EXTRA="magnetImportToken"
    private val tokenPattern=Regex("[0-9a-f-]{36}")
    private fun directory(context:Context)=File(context.filesDir,"magnet_imports")
    private fun file(context:Context,intent:Intent):File?=
        intent.getStringExtra(EXTRA)?.takeIf{tokenPattern.matches(it)}?.let{File(directory(context),it+".json")}
    fun put(context:Context,intent:Intent,links:List<String>){
        // This threshold only chooses transport, never truncates the import.
        if(links.sumOf{it.length.toLong()+16L}<=24000L){
            intent.putStringArrayListExtra("magnets",ArrayList(links));return
        }
        val dir=directory(context)
        check(dir.isDirectory||dir.mkdirs()){"无法创建磁力导入目录"}
        dir.listFiles()?.filter{System.currentTimeMillis()-it.lastModified()>7L*24*60*60*1000}?.forEach{it.delete()}
        val token=UUID.randomUUID().toString()
        val target=File(dir,token+".json")
        val temp=File(dir,token+".tmp")
        try{
            temp.writeText(Gson().toJson(links),Charsets.UTF_8)
            check(temp.renameTo(target)){"无法保存磁力导入"}
            intent.putExtra(EXTRA,token)
        }finally{temp.delete()}
    }
    fun hasStaged(context:Context,intent:Intent)=file(context,intent)?.isFile==true
    fun read(context:Context,intent:Intent):List<String>{
        val staged=file(context,intent)
        if(staged==null)return intent.getStringArrayListExtra("magnets").orEmpty()
        if(!staged.exists())return emptyList()
        return Gson().fromJson<List<String>>(staged.readText(Charsets.UTF_8),object:TypeToken<List<String>>(){}.type)
            ?:error("无法读取磁力导入")
    }
    fun consume(context:Context,intent:Intent){file(context,intent)?.delete()}
}
