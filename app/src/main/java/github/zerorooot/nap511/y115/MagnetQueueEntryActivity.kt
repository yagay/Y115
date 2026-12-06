package github.zerorooot.nap511.y115

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Notification taps use the same overlay panel as the floating shortcut whenever available. */
class MagnetQueueEntryActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        lifecycleScope.launch{
            try{
                val ready=withTimeoutOrNull(5000L){AccountRuntime.awaitReady()}==true
                if(!ready||!MagnetFloatService.openPanel(this@MagnetQueueEntryActivity)){
                    startActivity(MagnetActivity.resumeIntent(this@MagnetQueueEntryActivity))
                }
            }finally{finishAndRemoveTask()}
        }
    }
}
