package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.util.copy
import kotlinx.coroutines.*

@Composable
fun Ed2kHistoryPanel(account:String,repo:FileRepository,modifier:Modifier=Modifier,openDirectory:(String)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val index=remember(context){Ed2kHistory.get(context)}
    val version by Ed2kHistory.changes.collectAsState()
    var query by remember(account){mutableStateOf("")}
    var syncing by remember(account){mutableStateOf(false)}
    var message by remember(account){mutableStateOf("")}
    val rows by produceState(emptyList<Ed2kHistory.Entry>(),account,version){
        value=withContext(Dispatchers.IO){
            index.restoreQueue(account,OfflineUrlQueue(context).items(account))
            index.entries(account)
        }
    }
    Column(modifier){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("电驴本地历史 · ${rows.size} 条")
            TextButton(enabled=!syncing&&account.isNotBlank(),onClick={
                syncing=true;message="正在同步云端历史"
                scope.launch{
                    try{
                        check(AccountRuntime.awaitReady()){"账号尚未准备好"}
                        val count=withContext(Dispatchers.IO+MaintenanceBudget(account,false,24)){
                            PreviewRepository(repo,PreviewStore(context)).syncCloudHistory(account,true,
                                allowSync={UserSessionManager.uid==account&&!DirectoryRequestGuard.blocked()&&!TransferGuard.active(context,account)})
                        }
                        message="已读取 $count 页云端任务"
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){message="同步未确认完整，已保留取得的历史";UnifiedLog.event("offline","ed2k_history_sync_incomplete",error=e)}
                    finally{syncing=false}
                }
            }){Text("同步云端历史")}
        }
        if(syncing)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(query,{query=it},label={Text("搜索名称或电驴链接")},singleLine=true,modifier=Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){
            items(rows.filter{it.name.contains(query,true)||it.link.contains(query,true)},key={it.key}){row->
                Card(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp)){
                        Text(row.name,style=MaterialTheme.typography.titleMedium)
                        Text("${row.size} 字节 · 历史已下载")
                        Text(if(row.bindings.isEmpty())"没有可确认的下载资源关联" else "关联云端资源：${row.bindings.size} 个")
                        TextButton(onClick={row.link.copy(context)}){Text("复制原始电驴链接")}
                        for(binding in row.bindings){
                            Text("资源 ID：${binding.resourceId}",style=MaterialTheme.typography.bodySmall)
                            if(binding.parentId.isNotBlank())TextButton(onClick={openDirectory(binding.parentId)}){Text("打开历史所在目录")}
                        }
                    }
                }
            }
            if(rows.isEmpty())item{Text("暂无已确认完成的电驴记录。可同步云端历史。")}
        }
        Text("历史关联不代表文件现在仍然存在；不会按名称猜测关联。",style=MaterialTheme.typography.bodySmall)
    }
}
@Composable
fun Ed2kFileInfoDialog(account:String,bean:FileBean,onDismiss:()->Unit){
    val context=LocalContext.current
    val version by Ed2kHistory.changes.collectAsState()
    val id=if(bean.isFolder)bean.categoryId else bean.fileId
    val rows by produceState<List<Ed2kHistory.Entry>?>(null,account,id,version){
        value=withContext(Dispatchers.IO){
            val index=Ed2kHistory.get(context)
            index.restoreQueue(account,OfflineUrlQueue(context).items(account))
            index.entries(account,id)
        }
    }
    AlertDialog(onDismissRequest=onDismiss,title={Text("电驴信息")},text={
        Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
            Text(bean.name)
            val found=rows
            when{
                found==null->Text("正在查询本地电驴历史…")
                found.isEmpty()->Text("没有该资源 ID 的已确认电驴历史")
                else->found.forEach{row->
                    Text(row.name)
                    Text("历史已下载 · ${row.size} 字节",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={row.link.copy(context)}){Text("复制原始电驴链接")}
                }
            }
            Text("仅显示准确资源 ID 关联，不按名称或父目录推测。",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(onClick=onDismiss){Text("关闭")}})
}
