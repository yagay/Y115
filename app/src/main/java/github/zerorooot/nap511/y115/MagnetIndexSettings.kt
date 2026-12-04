package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import github.zerorooot.nap511.data.network.client.UserSessionManager

@Composable
fun MagnetIndexSettings(){
    val context=LocalContext.current
    val index=remember(context){MagnetIndex.get(context)}
    var enabled by remember{mutableStateOf(index.enabled())}
    var count by remember{mutableIntStateOf(0)}
    var note by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    val account=UserSessionManager.uid
    LaunchedEffect(account,enabled){
        count=withContext(Dispatchers.IO){if(account.isBlank())0 else index.snapshot(account).map{it.hash}.distinct().size}
    }
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("115 磁力索引联动",style=MaterialTheme.typography.titleMedium)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("允许 YProjectJAV 读取已有资源 Hash",Modifier.weight(1f))
            Switch(checked=enabled,onCheckedChange={value->
                enabled=value;index.setEnabled(value)
                scope.launch(Dispatchers.IO){if(value)MagnetIndexWorker.schedule(context,true) else MagnetIndexWorker.cancel(context)}
            })
        }
        Text("只共享经核实的磁力 Hash 与状态，不共享账号凭证。已验证 $count 条；后台每6小时复核，记录24小时过期。",style=MaterialTheme.typography.bodySmall)
        TextButton(enabled=enabled&&account.isNotBlank(),onClick={
            scope.launch{withContext(Dispatchers.IO){MagnetIndexWorker.schedule(context,true)};note="已安排后台重建索引"}
        }){Text("重建磁力索引")}
        if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall)
    }
}
