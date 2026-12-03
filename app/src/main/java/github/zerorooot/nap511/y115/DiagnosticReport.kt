package github.zerorooot.nap511.y115
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.gson.GsonBuilder
object DiagnosticReport {
    fun share(context:Context,section:String,stats:Map<String,String>) {
        val version=runCatching { context.packageManager.getPackageInfo(context.packageName,0).versionName }.getOrNull().orEmpty()
        val json=GsonBuilder().setPrettyPrinting().create().toJson(mapOf("application" to "Y115","version" to version,
            "androidSdk" to Build.VERSION.SDK_INT,"abis" to Build.SUPPORTED_ABIS.toList(),"section" to section,"statistics" to stats))
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,json),"分享诊断摘要"))
    }
}
