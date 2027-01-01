package github.zerorooot.nap511.ui.screen.file

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import github.zerorooot.nap511.data.model.QuotaBean
import github.zerorooot.nap511.ui.components.bar.BaseTopAppBar
import github.zerorooot.nap511.ui.components.bar.TopAppBarActionButton
import github.zerorooot.nap511.util.handleText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineDownloadScreen(path:String,quotaBean:QuotaBean,url:String,onClick:()->Unit,
    onOpenMagnetHistory:()->Unit={},onDirectTask:(List<String>)->Unit={},onAddTask:(List<String>)->Unit) {
    var text by rememberSaveable { mutableStateOf(url) }
    LaunchedEffect(url){if(url.isNotBlank())text=url}
    val links=remember(text){text.handleText().toList()}
    val magnets=links.filter{it.startsWith("magnet:",true)}
    val context=androidx.compose.ui.platform.LocalContext.current
    val seedPicker=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)context.startActivity(android.content.Intent(context,github.zerorooot.nap511.ui.activity.TorrentTaskActivity::class.java)
            .setAction(android.content.Intent.ACTION_VIEW).setData(uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    val other=links.filterNot{it.startsWith("magnet:",true)}
    Scaffold(topBar={BaseTopAppBar(title={Text("离线下载")},navigationIcon={
        TopAppBarActionButton(imageVector=Icons.Rounded.Menu,description="菜单"){onClick()}
    })}) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),contentAlignment=Alignment.TopCenter) {
            Column(Modifier.widthIn(max=700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.secondaryContainer)){
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text("115 离线配额",style=MaterialTheme.typography.labelLarge)
                        Text("剩余 ${quotaBean.surplus} / ${quotaBean.count}",style=MaterialTheme.typography.headlineSmall)
                        Text("保存位置：$path",style=MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedTextField(value=text,onValueChange={text=it},label={Text("粘贴链接")},
                    placeholder={Text("磁力、HTTP、HTTPS、FTP、ED2K；支持多行")},
                    supportingText={Text("${magnets.size} 条磁力 · ${other.size} 条其他链接")},
                    modifier=Modifier.fillMaxWidth(),minLines=4,maxLines=8)
                Button(onClick={onAddTask(magnets);text=other.joinToString("\n")},
                    enabled=magnets.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text("解析磁力并选择文件")}
                OutlinedButton(onClick={onAddTask(other);text=magnets.joinToString("\n")},
                    enabled=other.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text("加入离线任务台")}
                OutlinedButton(onClick={onDirectTask(links);text=""},enabled=links.isNotEmpty(),modifier=Modifier.fillMaxWidth()){
                    Text("全部直接离线（不解析种子）")
                }
                TextButton(onClick={seedPicker.launch(arrayOf("application/x-bittorrent","application/octet-stream"))}){Text("选择 BT 种子文件")}
                HorizontalDivider()
                ListItem(headlineContent={Text("离线任务台")},
                    supportingContent={Text("磁力、ED2K、HTTP、HTTPS、FTP 任务进度与历史")},
                    trailingContent={TextButton(onClick=onOpenMagnetHistory){Text("打开")}})
            }
        }
    }
}
