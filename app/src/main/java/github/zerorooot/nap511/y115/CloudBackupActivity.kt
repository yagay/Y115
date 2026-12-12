package github.zerorooot.nap511.y115

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.*
import javax.inject.Inject

@Composable
fun CloudBackupEntry(){
    val context=LocalContext.current
    Column(Modifier.fillMaxWidth().padding(16.dp)){
        Button(onClick={context.startActivity(Intent(context,CloudBackupActivity::class.java))},modifier=Modifier.fillMaxWidth()){
            Text("YSuite 云端备份中心")
        }
    }
}

/** Exported UI only: ignores all incoming command extras. Every write requires explicit interaction
 * or a previously enabled, account-scoped periodic schedule. */
@AndroidEntryPoint
class CloudBackupActivity:ComponentActivity(){
    @Inject lateinit var repo:FileRepository
    @Inject lateinit var settings:SettingsRepository
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{Y115Theme(settings){Y115Page("YSuite 云端备份中心",onBack={finish()}){Center()}}}
    }
    @Composable private fun Center(){
        var account by remember{mutableStateOf("")}
        var note by remember{mutableStateOf("正在确认当前115账号…")}
        LaunchedEffect(Unit){
            if(withTimeoutOrNull(15000L){AccountRuntime.awaitReady()}==true&&UserSessionManager.uid.isNotBlank()){
                account=UserSessionManager.uid;note=""
            }else note="请先登录115，再打开备份中心"
        }
        if(account.isBlank()){Text(note,Modifier.padding(16.dp));return}
        key(account){BackupSettings(account)}
    }
    @Composable private fun BackupSettings(account:String){
        val prefs=remember(account){getSharedPreferences("ysuite_cloud_backup",0)}
        val secret=remember(account){CloudBackupSecret(applicationContext,account)}
        val scope=rememberCoroutineScope()
        var ready by remember{mutableStateOf(secret.exists())}
        var encrypted by remember{mutableStateOf(secret.encryptionEnabled())}
        var disableConfirm by remember{mutableStateOf(false)}
        var password by remember{mutableStateOf("")}
        var confirmPassword by remember{mutableStateOf("")}
        var editingPassword by remember{mutableStateOf(encrypted&&!ready)}
        var auto by remember{mutableStateOf(prefs.getBoolean("$account:auto",false))}
        var wifi by remember{mutableStateOf(prefs.getBoolean("$account:wifi",false))}
        var interval by remember{mutableStateOf(prefs.getInt("$account:interval",30).toString())}
        var parent by remember{mutableStateOf(prefs.getString("$account:parent","0").orEmpty())}
        var picker by remember{mutableStateOf(false)}
        val enabled=remember{mutableStateMapOf<String,Boolean>().apply{CloudBackupService.APPS.forEach{put(it,prefs.getBoolean("$account:enabled:$it",it=="Y115"))}}}
        var busy by remember{mutableStateOf(false)}
        var job by remember{mutableStateOf<Job?>(null)}
        var note by remember{mutableStateOf("")}
        var versions by remember{mutableStateOf<List<CloudBackupService.Version>?>(null)}
        var restore by remember{mutableStateOf<CloudBackupService.Version?>(null)}
        var restorePassword by remember{mutableStateOf("")}
        val canBackup=!busy&&(!encrypted||ready&&!editingPassword)
        var archive by remember{mutableStateOf(false)}
        val archiveRows=remember(archive){if(archive)Y115BackupData.archive(applicationContext,account) else org.json.JSONArray()}
        fun schedule(){
            check(UserSessionManager.uid==account)
            prefs.edit().putBoolean("$account:encrypted",encrypted).putBoolean("$account:auto",auto).putBoolean("$account:wifi",wifi)
                .putInt("$account:interval",interval.toIntOrNull()?.coerceIn(15,1440)?:30)
                .putString("$account:parent",parent).apply()
            CloudBackupWorker.schedule(applicationContext,account)
        }
        fun runTask(block:suspend(CloudBackupService)->Unit){
            if(busy)return
            busy=true
            job=scope.launch{
                try{check(UserSessionManager.uid==account);block(CloudBackupService(applicationContext,repo,account))}
                catch(e:CancellationException){note="已停止当前操作";throw e}
                catch(e:Exception){note="操作失败：请检查授权、备份密码、账号或网络（"+LogSafety.errorType(e)+"）";UnifiedLog.event("cloud_backup","manual_failed",error=e)}
                finally{busy=false}
            }
        }
        val progress:suspend(String)->Unit={stage->withContext(Dispatchers.Main){note=stage}}
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("当前115账号 · "+if(encrypted)"加密备份" else "普通备份",style=MaterialTheme.typography.titleMedium)
            Text("备份目录："+(if(parent=="0")"网盘根目录" else "CID $parent")+"/YSuite-Backup/{Y115,YJavDB}")
            Row{
                TextButton(enabled=!busy&&!auto,onClick={picker=true}){Text("选择上级文件夹")}
                TextButton(enabled=!busy&&!auto,onClick={parent="0";schedule()}){Text("使用网盘根目录")}
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("备份加密")
                    Text(if(encrypted)"新备份使用AES-256-GCM" else "普通压缩备份，无需密码",style=MaterialTheme.typography.bodySmall)
                }
                Switch(encrypted,{value->
                    if(value){encrypted=true;editingPassword=!ready;schedule()}
                    else disableConfirm=true
                },enabled=!busy&&!auto)
            }
            if(!encrypted)Text("普通备份未加密，有权访问网盘文件的人可以读取其中的历史与索引。",style=MaterialTheme.typography.bodySmall)
            if(encrypted)Text("密码至少12位；换手机恢复时需要原密码。忘记密码无法解密。请独立保存密码。")
            if(encrypted&&editingPassword){
                OutlinedTextField(password,{password=it},label={Text("备份密码")},visualTransformation=PasswordVisualTransformation(),singleLine=true)
                OutlinedTextField(confirmPassword,{confirmPassword=it},label={Text("确认密码")},visualTransformation=PasswordVisualTransformation(),singleLine=true)
                Button(enabled=!busy&&!auto&&password.length in 12..256&&password==confirmPassword,onClick={
                    val chars=password.toCharArray()
                    try{secret.save(chars);ready=true;editingPassword=false;note="密码已安全保存"}
                    catch(e:Exception){note="无法保存备份密码"}
                    finally{chars.fill('\u0000');password="";confirmPassword=""}
                }){Text("保存密码")}
            }else if(encrypted)TextButton(enabled=!busy&&!auto,onClick={editingPassword=true}){Text("输入或更换备份密码")}
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("自动备份（有变化才上传）",Modifier.weight(1f))
                Switch(auto,{auto=it;schedule()},enabled=!busy&&(auto||canBackup))
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("仅在非计费网络备份",Modifier.weight(1f))
                Switch(wifi,{wifi=it;schedule()},enabled=!busy)
            }
            OutlinedTextField(interval,{if(it.length<=4&&it.all{c->c.isDigit()})interval=it},label={Text("间隔（15–1440分钟）")},singleLine=true,enabled=!busy)
            TextButton(enabled=!busy&&(interval.toIntOrNull()?:0) in 15..1440,onClick={schedule();note="已保存备份计划"}){Text("保存间隔")}
            CloudBackupService.APPS.forEach{name->
                Card(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Text(name,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                            Checkbox(enabled[name]==true,{enabled[name]=it;prefs.edit().putBoolean("$account:enabled:$name",it).apply()},enabled=!busy)
                        }
                        val last=prefs.getLong("$account:last:$name",0L)
                        if(last>0)Text("上次备份："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(last)),style=MaterialTheme.typography.bodySmall)
                        Text(prefs.getString("$account:status:$name","尚无自动备份结果").orEmpty(),style=MaterialTheme.typography.bodySmall)
                        if(name=="YJavDB")Text("请先在 YJavDB 设置中允许 Y115 备份与恢复。",style=MaterialTheme.typography.bodySmall)
                        Row{
                            TextButton(enabled=canBackup,onClick={runTask{service->note=service.backup(name,false,progress)}}){Text("立即备份")}
                            TextButton(enabled=!busy,onClick={runTask{service->versions=service.versions(name);note=if(versions.isNullOrEmpty())"没有可恢复版本" else "请选择版本"}}){Text("恢复版本")}
                        }
                    }
                }
            }
            Button(enabled=canBackup,onClick={runTask{service->
                val results=mutableListOf<String>()
                for(name in CloudBackupService.APPS.filter{enabled[it]==true}){
                    try{results.add("$name："+service.backup(name,false,progress))}
                    catch(e:CancellationException){throw e}catch(_:Exception){results.add("$name：失败，请检查授权或网络")}
                }
                note=results.joinToString("；").ifBlank{"请至少选择一个应用"}
            }},modifier=Modifier.fillMaxWidth()){Text("备份所选应用")}
            if(busy){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={job?.cancel()}){Text("停止当前操作")}}
            if(note.isNotBlank())Text(note)
            TextButton(onClick={archive=true},enabled=!busy){Text("查看已恢复的任务历史归档")}
            Text("历史版本全部保留，不自动删除网盘文件。恢复只合并数据，不会重新提交磁力任务；恢复的CID需要重新核实。",style=MaterialTheme.typography.bodySmall)
        }
        if(disableConfirm)AlertDialog(onDismissRequest={disableConfirm=false},title={Text("关闭新备份加密？")},
            text={Text("之后的备份无需密码，但可被有权访问网盘文件的人读取。已有加密备份不会被修改，仍需要原密码恢复。")},
            confirmButton={TextButton(onClick={encrypted=false;editingPassword=false;password="";confirmPassword="";disableConfirm=false;schedule()}){Text("关闭加密")}},
            dismissButton={TextButton(onClick={disableConfirm=false}){Text("取消")}})
        if(picker)ScopedRootPicker(account,emptyMap(),onDismiss={picker=false},onSave={chosen->chosen.keys.singleOrNull()?.let{parent=it;schedule()};picker=false},single=true)
        versions?.let{items->
            AlertDialog(onDismissRequest={versions=null},title={Text("选择备份版本")},text={
                Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
                    if(items.isEmpty())Text("尚无备份")
                    items.forEach{v->TextButton(onClick={versions=null;restorePassword="";restore=v}){
                        Column{Text(if(v.encrypted)"加密备份 · 需要密码" else "普通备份 · 无需密码")
                            Text(v.file.name,style=MaterialTheme.typography.bodySmall)}
                    }}
                }
            },confirmButton={TextButton(onClick={versions=null}){Text("关闭")}})
        }
        restore?.let{v->AlertDialog(onDismissRequest={restore=null;restorePassword=""},title={Text("确认合并恢复 "+v.app+"？")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("保留本地已有记录并合并备份。不会覆盖整个数据库，也不会重新提交旧任务。")
                if(v.encrypted){
                    OutlinedTextField(restorePassword,{restorePassword=it.take(256)},label={Text(if(ready)"原密码（留空使用已保存密码）" else "请输入原备份密码")},
                        visualTransformation=PasswordVisualTransformation(),singleLine=true)
                    Text("仅用于此次恢复，不改变当前备份加密设置。",style=MaterialTheme.typography.bodySmall)
                }else Text("普通备份，无需密码。")
            }},
            confirmButton={TextButton(enabled=!busy&&(!v.encrypted||restorePassword.length in 12..256||ready&&restorePassword.isEmpty()),onClick={
                val chars=if(v.encrypted&&restorePassword.isNotEmpty())restorePassword.toCharArray() else null
                restore=null;restorePassword=""
                runTask{service->try{note="恢复完成 · 合并处理 "+service.restore(v,progress,chars)+" 条记录"}
                    finally{chars?.fill('\u0000')}}
            }){Text("确认恢复")}},
            dismissButton={TextButton(onClick={restore=null;restorePassword=""}){Text("取消")}})}
        if(archive)AlertDialog(onDismissRequest={archive=false},title={Text("任务历史归档")},text={
            Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
                if(archiveRows.length()==0)Text("暂无已恢复归档")
                for(i in 0 until minOf(archiveRows.length(),200)){val row=archiveRows.getJSONObject(i);Text(row.optString("title")+" · "+row.optString("state"));HorizontalDivider()}
            }
        },confirmButton={TextButton(onClick={archive=false}){Text("关闭")}})
    }
}
