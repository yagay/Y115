package github.zerorooot.nap511.y115

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dagger.hilt.android.AndroidEntryPoint
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.*
import javax.inject.Inject

@AndroidEntryPoint
class OpenAuthorizationActivity:ComponentActivity(){
    @Inject lateinit var settings:SettingsRepository
    private val platform by lazy{OpenPlatform(this)}
    private val vault by lazy{AccountVault(this)}
    private var uid=""
    private var appId by mutableStateOf("")
    private var status by mutableStateOf("正在检查当前账号")
    private var qr by mutableStateOf<Bitmap?>(null)
    private var linked by mutableStateOf(false)
    private var task:Job?=null
    private var busy by mutableStateOf(false)
    private val cleanupConfirmation=CleanupConfirmation()
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent{Y115Theme(settings){Screen()}}
        runTask{
            check(AccountRuntime.awaitReady()){"账号未准备好"}
            uid=UserSessionManager.uid
            SessionGuard.capture(uid)
            val grant=withContext(Dispatchers.IO){vault.saveCurrent(settings);vault.openGrant(uid)}
            appId=grant?.appId.orEmpty();linked=grant!=null
            status=if(grant==null)"请填写自己的已获批准AppID" else if(grant.refreshPending)"上次刷新未确认，请重新授权" else "本机已保存开放平台授权"
        }
    }
    private fun runTask(block:suspend()->Unit){
        if(busy)return
        busy=true
        task=lifecycleScope.launch{
            try{block()}
            catch(e:TimeoutCancellationException){status="二维码超时，请重新生成"}
            catch(e:CancellationException){status="操作已取消";throw e}
            catch(e:Exception){status=e.message?.take(150)?:"操作失败"}
            finally{busy=false;qr=null}
        }
    }
    private fun authorize()=runTask{
        status="正在申请官方授权二维码"
        platform.authorize(uid,appId.trim(),onQr={value->
            val matrix=QRCodeWriter().encode(value,BarcodeFormat.QR_CODE,480,480)
            qr=Bitmap.createBitmap(480,480,Bitmap.Config.ARGB_8888).apply{
                setPixels(IntArray(480*480){i->if(matrix[i%480,i/480])Color.BLACK else Color.WHITE},0,480,0,0,480,480)
            }
            status="请使用另一台设备的115客户端扫码并确认"
        },onStatus={status=it})
        linked=true;status="授权成功，已核对当前账号并加密保存"
    }
    @Composable private fun Screen(){
        cleanupConfirmation.Dialog()
        Y115Page("115开放平台授权",onBack={task?.cancel();finish()}){
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("使用自己的开放平台应用",style=MaterialTheme.typography.titleLarge)
                Text("需要先登录当前115账号，并在 open.115.com 完成开发者及应用审核。扫码授权不会替换现有Cookie登录，也不会将令牌发送到第三方授权网站。")
                Text(status)
                OutlinedTextField(value=appId,onValueChange={appId=it},label={Text("已批准的 AppID")},
                    singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
                Button(onClick=::authorize,enabled=!busy&&appId.isNotBlank()&&uid.isNotBlank()){Text("生成授权二维码")}
                qr?.let{Image(it.asImageBitmap(),"115授权二维码",Modifier.size(260.dp).align(Alignment.CenterHorizontally))}
                if(busy){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={task?.cancel()}){Text("取消")}}
                if(linked){
                    OutlinedButton(enabled=!busy,onClick={runTask{platform.verifySaved(uid);status="授权有效，当前账号匹配"}}){Text("检查授权（必要时刷新）")}
                    TextButton(enabled=!busy,onClick={cleanupConfirmation.request("移除本机授权？","将清除本机保存的开放平台授权；不会退出115主账号，也不会删除网盘文件。"){runTask{platform.remove(uid);linked=false;status="本机授权已移除；服务器授权可在115设备管理中撤销"}}}){Text("移除本机授权")}
                }
                Text("授权后可在上传页面主动选择“开放平台秒传试验”。普通上传功能仍保留；未命中秒传时不会自动重传。",style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
