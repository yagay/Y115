package github.zerorooot.nap511.y115
import android.os.Bundle
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import android.content.ContentValues
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.*
import javax.inject.Inject

@AndroidEntryPoint
class DiagnosticsActivity:ComponentActivity(){
    @Inject lateinit var settings:SettingsRepository
    private var report by mutableStateOf("")
    private var status by mutableStateOf("")
    private var enabled by mutableStateOf(UnifiedLog.enabled)
    private var busy by mutableStateOf(false)
    private var filter by mutableStateOf("")
    private var confirm by mutableStateOf(false)
    private val picker=registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->
        if(uri!=null)runTask{
            withContext(Dispatchers.IO){contentResolver.openOutputStream(uri)?.use{it.write(UnifiedLog.snapshot().toByteArray())}?:error("无法写入")}
            status="日志已导出"
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{Y115Theme(settings){Screen()}}
        refresh()
    }
    private fun runTask(block:suspend()->Unit){
        if(busy)return
        busy=true
        lifecycleScope.launch{
            try{block()}catch(e:CancellationException){throw e}catch(_:Exception){status="操作失败，请重试"}finally{busy=false}
        }
    }
    private fun refresh()=runTask{report=withContext(Dispatchers.IO){UnifiedLog.snapshot()}}
    private fun name()="Y115-diagnostic-"+java.text.SimpleDateFormat("yyyyMMdd-HHmmss",java.util.Locale.ROOT).format(java.util.Date())+".txt"
    private fun export() {
        if(android.os.Build.VERSION.SDK_INT<29){picker.launch(name());return}
        runTask{
            val fileName=name()
            withContext(Dispatchers.IO){
                val values=ContentValues().apply{
                    put(MediaStore.MediaColumns.DISPLAY_NAME,fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE,"text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/Y115")
                    put(MediaStore.MediaColumns.IS_PENDING,1)
                }
                val uri=contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:error("无法创建文件")
                try{
                    contentResolver.openOutputStream(uri)?.use{it.write(UnifiedLog.snapshot().toByteArray())}?:error("无法写入")
                    contentResolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
                }catch(e:Exception){contentResolver.delete(uri,null,null);throw e}
            }
            status="已保存至 Download/Y115/$fileName"
        }
    }
    @Composable private fun Screen(){
        Y115Page("诊断日志中心",onBack={finish()}){
            Column(Modifier.fillMaxSize().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text("记录运行诊断");Switch(checked=enabled,onCheckedChange={enabled=it;UnifiedLog.setEnabled(it)})
                }
                Text("默认开启，最多约1 MiB；不记录凭证、文件名或完整网址。")
                if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.primary)
                Row{
                    TextButton(enabled=!busy,onClick={refresh()}){Text("刷新")}
                    TextButton(enabled=!busy,onClick={export()}){Text("导出日志")}
                    TextButton(enabled=!busy,onClick={confirm=true}){Text("清空")}
                }
                OutlinedTextField(value=filter,onValueChange={filter=it},label={Text("搜索模块、操作、错误类型")},singleLine=true,modifier=Modifier.fillMaxWidth())
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                val lines=remember(report,filter){report.lineSequence().filter{it.contains(filter,true)}.toList().asReversed().take(1000)}
                LazyColumn(Modifier.weight(1f)){items(lines){Text(it,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=3.dp))}}
            }
        }
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("清空诊断日志？")},
            text={Text("只清除本机诊断记录，不会删除网盘文件。")},
            confirmButton={TextButton(onClick={confirm=false;UnifiedLog.clear();report="";status="已安排清空"}){Text("清空")}},
            dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
    }
}
