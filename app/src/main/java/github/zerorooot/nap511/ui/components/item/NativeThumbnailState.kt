package github.zerorooot.nap511.ui.components.item

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import github.zerorooot.nap511.y115.AccountRuntime
import github.zerorooot.nap511.y115.NativeThumbnailData
import github.zerorooot.nap511.y115.UnifiedLog
import kotlinx.coroutines.CancellationException

/** Keeps the upstream AsyncImage/UI unchanged; only fills missing native video image data. */
@Composable
fun rememberNativeThumbnail(original:String,fileId:String,pickCode:String,parentCid:String,isVideo:Boolean):String{
    val app=LocalContext.current.applicationContext
    val namespace=AccountRuntime.namespace
    var resolved by remember(namespace,original,fileId,pickCode,parentCid,isVideo){mutableStateOf(original)}
    LaunchedEffect(namespace,original,fileId,pickCode,parentCid,isVideo){
        if(original.isNotBlank()||!isVideo||fileId.isBlank()||pickCode.isBlank())return@LaunchedEffect
        try{
            val url=NativeThumbnailData.resolve(app,fileId,pickCode,parentCid)
            if(AccountRuntime.namespace==namespace&&!url.isNullOrBlank())resolved=url
        }catch(e:CancellationException){throw e}catch(e:Exception){
            UnifiedLog.event("thumb_native","resolve_failed",error=e)
        }
    }
    return resolved
}
