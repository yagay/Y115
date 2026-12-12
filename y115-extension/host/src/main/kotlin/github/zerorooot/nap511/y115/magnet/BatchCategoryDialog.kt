package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A snapshot of the explicit multi-selection, never a new cloud-download batch. */
internal data class BatchCategoryRequest(
    val account:String,val parentCid:String,val layout:CloudDirectoryLayout,
    val folders:List<FileBean>,val excluded:Int
)
private enum class BatchCategoryTarget(val label:String,val category:String?){
    LTX("移动到 LTX",TempCategoryPolicy.LTX),
    OTHER("移动到其他",TempCategoryPolicy.OTHER),
    AUTO("自动分类（仅 LTX）",null)
}
private enum class CategoryStatus{SUCCESS,SKIPPED,FAILED}
private data class CategoryResult(val cid:String,val name:String,val status:CategoryStatus,val message:String)

@Composable
internal fun BatchCategoryDialog(
    request:BatchCategoryRequest,repository:FileRepository,stillCurrent:()->Boolean,
    onDismiss:()->Unit,onFinished:()->Unit
){
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val currentCheck by rememberUpdatedState(stillCurrent)
    val finishedCallback by rememberUpdatedState(onFinished)
    var target by remember(request){mutableStateOf(BatchCategoryTarget.AUTO)}
    var running by remember(request){mutableStateOf(false)}
    var finished by remember(request){mutableStateOf(false)}
    var stop by remember(request){mutableStateOf(false)}
    var current by remember(request){mutableStateOf("")}
    var notice by remember(request){mutableStateOf("")}
    val results=remember(request){mutableStateListOf<CategoryResult>()}
    val folders=request.folders.distinctBy{it.categoryId}
    fun start(){
        if(running||finished)return
        if(!currentCheck()){notice="账号或当前目录已变化，请返回重新选择";return}
        try{
            CategoryBackgroundStore(context).submit(request,target.category)
            finishedCallback()
            onDismiss()
        }catch(e:Exception){notice=e.message?.take(180)?:"无法登记后台任务"}
    }
    AlertDialog(
        onDismissRequest={if(!running)onDismiss()},
        title={Text(if(finished)"批量分类结果" else "批量重新分类")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("已选择 ${folders.size} 个任务文件夹")
                if(request.excluded>0)Text("另有 ${request.excluded} 项不是可分类任务文件夹，将跳过。",style=MaterialTheme.typography.bodySmall)
                if(!running&&!finished){
                    BatchCategoryTarget.entries.forEach{choice->
                        Row(verticalAlignment=Alignment.CenterVertically){
                            RadioButton(selected=target==choice,onClick={target=choice})
                            Text(choice.label)
                        }
                    }
                    Text(if(target==BatchCategoryTarget.AUTO)"仅移动确认有 LTX 证据的文件夹；非 LTX、待确认及手动分类的文件夹均保留原位。"
                        else "确认后移动整个任务文件夹，并记录手动分类决定；不会重新下载或删除文件。",
                        style=MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.heightIn(max=150.dp)){
                        items(folders,key={it.categoryId}){bean->Text(bean.name,Modifier.padding(vertical=3.dp),style=MaterialTheme.typography.bodySmall)}
                    }
                }else{
                    LinearProgressIndicator(progress={results.size.toFloat()/folders.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
                    val success=results.count{it.status==CategoryStatus.SUCCESS}
                    val skipped=results.count{it.status==CategoryStatus.SKIPPED}
                    val failed=results.count{it.status==CategoryStatus.FAILED}
                    Text("已处理 ${results.size}/${folders.size} · 成功 $success · 跳过 $skipped · 失败 $failed · 未处理 ${folders.size-results.size}")
                    if(current.isNotBlank())Text("正在处理：$current",style=MaterialTheme.typography.bodySmall)
                    if(stop&&running)Text("正在等待当前目录核实完成…",style=MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.heightIn(max=210.dp)){
                        items(results,key={it.cid}){result->
                            Text(result.name,style=MaterialTheme.typography.bodyMedium)
                            Text(result.message,style=MaterialTheme.typography.bodySmall,color=if(result.status==CategoryStatus.FAILED)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            HorizontalDivider()
                        }
                    }
                }
                if(notice.isNotBlank())Text(notice,style=MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton={
            when{
                running->TextButton(enabled=!stop,onClick={stop=true}){Text("停止剩余任务")}
                finished->TextButton(onClick=onDismiss){Text("关闭")}
                else->TextButton(onClick={start()}){Text("后台执行")}
            }
        },
        dismissButton={if(!running&&!finished)TextButton(onClick=onDismiss){Text("取消")}}
    )
}

@Composable
internal fun CategoryBackgroundPanel(account:String){
    val context=LocalContext.current.applicationContext
    val tasks=remember(context){CategoryBackgroundStore(context)}
    var task by remember(account){mutableStateOf(tasks.read(account))}
    var expanded by remember(account){mutableStateOf(false)}
    LaunchedEffect(account){
        while(true){task=tasks.read(account);delay(1000)}
    }
    val value=task?:return
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("后台分类任务 · "+value.state,style=MaterialTheme.typography.titleSmall)
        LinearProgressIndicator(progress={value.results.size.toFloat()/value.folders.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
        Text("已处理 ${value.results.size}/${value.folders.size} · 成功 ${value.results.count{it.state=="成功"}} · 跳过 ${value.results.count{it.state=="跳过"}} · 失败 ${value.results.count{it.state=="失败"}}")
        if(value.current.isNotBlank())Text("当前："+value.current)
        if(value.notice.isNotBlank())Text(value.notice)
        Row{
            if(value.state in listOf("运行","等待"))TextButton(onClick={tasks.pause(account);task=tasks.read(account)}){Text("暂停")}
            if(value.state=="暂停")TextButton(onClick={tasks.resume(account);task=tasks.read(account)}){Text("继续")}
            if(value.state !in listOf("完成","取消"))TextButton(onClick={tasks.cancel(account);task=tasks.read(account)}){Text("取消剩余")}
            TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起"else "详情")}
        }
        if(expanded)LazyColumn(Modifier.heightIn(max=220.dp)){
            items(value.results,key={it.cid}){row->Text(row.name+" · "+row.state+" · "+row.message,style=MaterialTheme.typography.bodySmall);HorizontalDivider()}
        }
    }
}
