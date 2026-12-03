package github.zerorooot.nap511.y115
import android.content.Context
import androidx.concurrent.futures.await
import androidx.work.WorkManager
object TransferGuard {
    suspend fun active(context:Context,account:String):Boolean = WorkManager.getInstance(context).getWorkInfosByTag(TransferWorker.TAG).await()
        .any{!it.state.isFinished && "account:$account" in it.tags}
}
