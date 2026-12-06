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
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.ui.model.SettingUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CategorySettingsAccess{
    fun categoryFileRepository():FileRepository
    fun categorySettingsRepository():SettingsRepository
}

@Composable
fun TempCategorySettings(uiState:SettingUiState){
    val context=LocalContext.current.applicationContext
    val account=uiState.uid
    val store=remember(context){PreviewStore(context)}
    val scope=rememberCoroutineScope()
    var automatic by remember(account){mutableStateOf(store.autoCategoryRepair(account))}
    var busy by remember(account){mutableStateOf(false)}
    var message by remember(account){mutableStateOf("")}
    var plan by remember(account,uiState.cloudLayout()){mutableStateOf<List<PreviewRepository.CategoryRepair>?>(null)}
    var job by remember(account){mutableStateOf<Job?>(null)}
    val layout=uiState.cloudLayout()
    val enabled=uiState.magnetClassifyTemp&&account.isNotBlank()
    fun start(deep:Boolean,apply:List<PreviewRepository.CategoryRepair>?=null){
        if(busy||!enabled)return
        busy=true;message=if(deep)"正在读取历史并核实未知文件名" else "正在读取完成任务"
        job=scope.launch{
            try{
                check(AccountRuntime.awaitReady()){"账号尚未准备好"}
                val access=EntryPointAccessors.fromApplication(context,CategorySettingsAccess::class.java)
                val service=PreviewRepository(access.categoryFileRepository(),store).apply{this.layout=layout}
                suspend fun safe():Boolean {
                    val latest=access.categorySettingsRepository().settingUiStateFlow.value
                    return latest.uid==account&&UserSessionManager.uid==account&&latest.cloudLayout()==layout&&
                        !PreviewUse.busy()&&!TransferGuard.active(context,account)&&!DirectoryRequestGuard.blocked()
                }
                check(safe()){"请关闭播放器或磁力窗口，等待传输及目录接口恢复"}
                if(apply==null){
                    plan=service.previewCategoryRepair(account,allowMove={safe()},onProgress={message=it},
                        knownOnly=!deep,historyPages=uiState.magnetHistoryPages,maxRecords=30,includeVerified=true)
                }else{
                    val moved=service.applyCategoryRepair(account,apply,allowMove={safe()})
                    message="已移动 $moved / ${apply.size} 个任务；未核实项保留原位"
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=if(DirectoryRequestGuard.stop(e))"目录接口暂停或请求预算已用完；已有记录保留，稍后继续" else "分类未完成：${LogSafety.errorType(e)}"}
            finally{busy=false;job=null}
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("自动修复历史分类",style=MaterialTheme.typography.bodyLarge)
                Text("使用已完成任务和本地证据，不递归扫描；每次最多5个",style=MaterialTheme.typography.bodySmall)
            }
            Switch(automatic,{value->
                store.setAutoCategoryRepair(account,value);automatic=value
                if(value)TempCategoryWorker.schedule(context,true)
            },enabled=enabled&&!busy)
        }
        Text("历史重新分类",style=MaterialTheme.typography.titleSmall)
        Text("先按任务 Hash 和目录 ID 定位；深度模式才读取未知文件名。每次最多30个任务、100次目录请求。",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(onClick={start(false)},enabled=enabled&&!busy){Text("历史分类 / 预览")}
            TextButton(onClick={start(true)},enabled=enabled&&!busy){Text("深度分类 / 继续")}
        }
        if(busy){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={job?.cancel()}){Text("停止")}}
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
    }
    plan?.let{entries->
        AlertDialog(onDismissRequest={plan=null},title={Text("确认分类移动")},
            text={Column{
                Text("待移动 ${entries.size} 个已确认任务；保持原目录，不覆盖同名资源。")
                LazyColumn(Modifier.heightIn(max=320.dp)){items(entries){entry->
                    Text("${entry.evidence} → ${entry.target}",Modifier.padding(vertical=4.dp))
                }}
            }},
            confirmButton={TextButton(enabled=entries.isNotEmpty()&&!busy,onClick={plan=null;start(false,entries)}){Text("确认批量移动")}},
            dismissButton={TextButton(onClick={plan=null}){Text("取消")}})
    }
}
