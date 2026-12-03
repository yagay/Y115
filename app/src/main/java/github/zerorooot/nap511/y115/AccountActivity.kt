package github.zerorooot.nap511.y115

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.jakewharton.processphoenix.ProcessPhoenix
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.repository.AuthRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.theme.Nap511Theme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class AccountActivity:ComponentActivity() {
    @Inject lateinit var settings:SettingsRepository
    @Inject lateinit var auth:AuthRepository
    @Inject lateinit var unzipQueue:github.zerorooot.nap511.worker.UnzipQueueManager
    private val vault by lazy{AccountVault(this)}
    private var active by mutableStateOf("")
    private var profiles by mutableStateOf(emptyList<AccountSummary>())
    private var status by mutableStateOf("正在读取本地账号")
    private var credential by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private var confirm by mutableStateOf<AccountSummary?>(null)
    private var remove by mutableStateOf<AccountSummary?>(null)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent{Y115Theme(settings){Screen()}}
        runTask {
            check(AccountRuntime.awaitReady()){"账号初始化失败"}
            active=settings.settingUiStateFlow.first{it.isLoaded}.uid
            withContext(Dispatchers.IO){vault.saveCurrent(settings);profiles=vault.list()}
            status="本机加密保存，切换时冷重启应用"
        }
    }
    private fun runTask(block:suspend()->Unit) {
        if(busy)return
        busy=true
        lifecycleScope.launch {
            try{block()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){status=e.message?:"操作失败"}
            finally{busy=false}
        }
    }
    private fun add()=runTask{
        val cookie=credential.trim().replace("\r","").replace("\n","")
        check(cookie.isNotBlank()&&cookie.length<=16384){"请输入有效Cookie"}
        val avatar=auth.validateCookie(cookie).getOrThrow()
        if(avatar.userId==active) {
            auth.checkLogin(cookie).getOrThrow()
            withContext(Dispatchers.IO){vault.saveCurrent(settings);profiles=vault.list()}
            status="当前账号凭证已更新"
        } else {
            withContext(Dispatchers.IO){vault.saveVerified(avatar,cookie);profiles=vault.list()}
            status="已验证并保存账号，当前账号未改变"
        }
        credential=""
    }
    private fun switchTo(item:AccountSummary)=runTask{
        UnifiedLog.event("account","switch_start")
        check(AccountRuntime.switching.compareAndSet(false,true)){"正在切换"}
        var staged=false
        try {
            AccountRuntime.ensureIdle(this@AccountActivity)
            check(!unzipQueue.hasMore() && !unzipQueue.isWorkerRunning){"仍有旧解压队列，请先完成或取消解压"}
            val cookie=withContext(Dispatchers.IO){vault.cookie(item.uid)}?:error("账号凭证缺失")
            val avatar=auth.validateCookie(cookie).getOrThrow()
            check(avatar.userId==item.uid){"凭证不属于此账号，请重新添加"}
            AccountRuntime.ensureIdle(this@AccountActivity)
            check(!unzipQueue.hasMore() && !unzipQueue.isWorkerRunning){"仍有解压队列"}
            withContext(Dispatchers.IO) {
                vault.saveCurrent(settings)
                vault.saveVerified(avatar,cookie)
                vault.stage(item.uid)
            }
            staged=true
            credential=""
            status="正在重新启动应用"
            UnifiedLog.event("account","switch_staged")
            ProcessPhoenix.triggerRebirth(this@AccountActivity)
        } finally {if(!staged)AccountRuntime.switching.set(false)}
    }
    @Composable private fun Screen(){
        Y115Page("多账号管理",onBack={if(!busy)finish()}){
            Column(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text(status,style=MaterialTheme.typography.bodyMedium)
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedTextField(value=credential,onValueChange={credential=it},label={Text("新增或更新账号 Cookie")},
                    visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy,singleLine=true)
                Button(onClick=::add,enabled=!busy&&credential.isNotBlank()){Text("验证并保存")}
                OutlinedButton(enabled=!busy&&active.isNotBlank(),onClick={
                    startActivity(android.content.Intent(this@AccountActivity,OpenAuthorizationActivity::class.java))
                }){Text("115开放平台授权")}
                Text("账号切换会关闭当前页面和内存会话。请先结束后台任务；各账号保留独立离线目录。",style=MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    items(profiles,key={it.uid}){item->
                        Card(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(12.dp)){
                                Text(item.name)
                                Text("账号尾号 "+item.uid.takeLast(4))
                                if(item.uid==active)Text("当前账号")
                                else Row{
                                    TextButton(enabled=!busy,onClick={confirm=item}){Text("切换")}
                                    TextButton(enabled=!busy,onClick={remove=item}){Text("移除记录")}
                                }
                            }
                        }
                    }
                }
             }
        }
        confirm?.let{item->AlertDialog(onDismissRequest={confirm=null},title={Text("切换到此账号？")},
            text={Text("将先验证凭证，再冷重启应用。未完成的后台任务会阻止切换。")},
            confirmButton={TextButton(onClick={confirm=null;switchTo(item)}){Text("切换并重启")}},
            dismissButton={TextButton(onClick={confirm=null}){Text("取消")}})}
        remove?.let{item->AlertDialog(onDismissRequest={remove=null},title={Text("移除本地账号记录？")},
            text={Text("不会删除115网盘中的任何文件，也不会注销服务器会话。")},
            confirmButton={TextButton(onClick={remove=null;runTask{withContext(Dispatchers.IO){vault.remove(item.uid);profiles=vault.list()}}}){Text("移除")}},
            dismissButton={TextButton(onClick={remove=null}){Text("取消")}})}
    }
}
