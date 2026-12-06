package github.zerorooot.nap511.ui.components.item

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.y115.AccountRuntime
import github.zerorooot.nap511.y115.SharedThumbnailLoader
import github.zerorooot.nap511.y115.UnifiedLog
import kotlinx.coroutines.CancellationException

/** Same image surface for Compose lists and ComposeView episode holders. Progress changes do not restart loading. */
@Composable
fun SharedThumbnailImage(item:VideoBean,iconRes:Int,isVideo:Boolean,allowFrame:Boolean,
    contentDescription:String,renderedFrame:(()->Bitmap?)?=null,
    onLoadSuccess:(()->Unit)?=null,onLoadError:(()->Unit)?=null){
    val context=LocalContext.current
    val success by rememberUpdatedState(onLoadSuccess)
    val error by rememberUpdatedState(onLoadError)
    val capture by rememberUpdatedState(renderedFrame)
    val namespace=AccountRuntime.namespace
    key(namespace,item.fileId,item.pickCode,item.thumbUrl,isVideo,allowFrame){
    val image by produceState<Drawable?>(null){
        value=null
        if(item.thumbUrl.isNullOrBlank()&&!isVideo)return@produceState
        val result=try{
            SharedThumbnailLoader.load(context,item,isVideo,allowFrame,
                if(capture!=null)({capture?.invoke()})else null)
        }catch(e:CancellationException){throw e}catch(e:Exception){
            UnifiedLog.event("thumbnail","load_failed",error=e);null
        }
        value=result
        if(result!=null)success?.invoke()
        else if(!item.thumbUrl.isNullOrBlank())error?.invoke()
    }
    if(image==null){
        Image(painter=painterResource(iconRes),contentDescription=contentDescription,
            modifier=Modifier.size(32.dp),contentScale=ContentScale.Fit)
    }else{
        AndroidView(factory={ctx->ImageView(ctx).apply{scaleType=ImageView.ScaleType.CENTER_CROP}},
            modifier=Modifier.fillMaxSize(),update={view->
                view.contentDescription=contentDescription
                view.setImageDrawable(image?.constantState?.newDrawable()?.mutate()?:image)
            })
    }
    }
}
