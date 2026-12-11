package github.zerorooot.nap511.y115

import androidx.compose.material3.*
import androidx.compose.runtime.*
import github.zerorooot.nap511.data.network.client.UserSessionManager

/** One explicit confirmation per destructive user action, never persisted or replayed. */
class CleanupConfirmation {
    private data class Request(val title:String,val detail:String,val account:String,val revision:Long,val confirmLabel:String,val action:()->Unit)
    private var pending by mutableStateOf<Request?>(null)
    fun request(title:String,detail:String,confirmLabel:String="确认",action:()->Unit) {
        if(pending!=null)return
        pending=Request(title,detail,UserSessionManager.uid,UserSessionManager.revision.value,confirmLabel,action)
    }
    @Composable fun Dialog(){
        val item=pending?:return
        AlertDialog(onDismissRequest={pending=null},title={Text(item.title)},text={Text(item.detail)},
            confirmButton={TextButton(onClick={
                if(pending!==item)return@TextButton
                pending=null
                if(UserSessionManager.uid==item.account&&UserSessionManager.revision.value==item.revision)item.action()
            }){Text(item.confirmLabel,color=MaterialTheme.colorScheme.error)}},
            dismissButton={TextButton(onClick={pending=null}){Text("取消")}})
    }
}
