package github.zerorooot.nap511.y115

import android.content.Context
import androidx.work.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.model.OfflineTaskType
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.AuthRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import androidx.hilt.work.HiltWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.concurrent.futures.await
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class MagnetQueueState { MANUAL, QUEUED, RUNNING, MANAGED, INDEXED, CLOUD, SEED, LOCAL, ACTION, FAILED, SKIPPED, LOCAL_EXISTING, WAITING_LOGIN, LTX_UNVERIFIED }
data class MagnetQueueItem(
    val id:String,val link:String,val hash:String,val title:String,
    val dest:String,val state:MagnetQueueState,val detail:String="",
    val recordCid:String?=null,val cloudTasks:List<PreviewTaskState>?=null,
    val seed:TorrentFileBean?=null,val cloudChecked:Boolean=false,val localConflict:Boolean=false,
    val titleRank:Int=0,val lastRefresh:Long=0,val refreshChecks:Int=0,val progressPercent:Int?=null,
    val actionReason:MagnetActionReason?=null,val completionKnown:Boolean=false,
    val resumeAfterLogin:Boolean=false,val stage:MagnetTaskStage?=null,
    val retryReason:MagnetRetryReason?=null,val retryCount:Int=0,val nextRetryAt:Long=0,val lastAttemptAt:Long=0,val metadataAttemptAt:Long=0,val explicitDestination:Boolean=false,
    val selectionOnly:Boolean=false,val createdAt:Long=0
){
    val pending get()=state==MagnetQueueState.QUEUED||state==MagnetQueueState.RUNNING
    val waitingCloud get()=!completionKnown&&(state==MagnetQueueState.MANAGED||state==MagnetQueueState.CLOUD)&&
        (stage==MagnetTaskStage.CLOUD_PENDING||stage==null&&legacyCloudPending())
    // Legacy JSON compatibility only. New transitions store a typed stage.
    private fun legacyCloudPending()=detail=="等待云端文件"||detail.contains("尚无可读取文件")||detail.contains("等待完成")||
            detail.contains("等待文件同步")||detail.contains("下载中")||state==MagnetQueueState.CLOUD&&cloudTasks.orEmpty().any{it.type==OfflineTaskType.DownloadingList}
    val active get()=pending||waitingCloud
    val downloadPercent:Int? get()=if(waitingCloud)progressPercent?.coerceIn(0,100)?:cloudTasks.orEmpty().firstOrNull{it.type==OfflineTaskType.DownloadingList}?.task?.percentDone?.takeIf{it.isFinite()&&it>=0}?.coerceIn(0.0,100.0)?.toInt() else null
    val titleEvidence get()=MagnetTitle(title,if(titleRank>0)titleRank else if(MagnetTitlePolicy.valid(hash,title)!=null)MagnetTitlePolicy.LINK else 0)
    val needsRefresh get()=!completionKnown&&(waitingCloud||state in listOf(MagnetQueueState.MANAGED,MagnetQueueState.INDEXED,MagnetQueueState.CLOUD)&&
        titleEvidence.rank<MagnetTitlePolicy.CLOUD&&refreshChecks<4)
    fun named(cloud:String?=null,seedName:String?=null,storedName:String?=null,files:List<PreviewEntry> = emptyList()):MagnetQueueItem{
        val candidate=MagnetTitlePolicy.choose(hash,titleEvidence,cloud,seedName,
            MagnetIdentity.displayName(link)?:storedName,files.map{MagnetTitleFile(it.file.name,it.file.size.toLongOrNull()?:0L,MagnetFilter.isVideo(it.file.name,it.file.isVideo==1))})
        return copy(title=candidate.name,titleRank=candidate.rank)
    }
    fun asLocalExisting(cloudName:String?=null)=copy(state=MagnetQueueState.LOCAL_EXISTING,
        detail="本地已有 · 已下载历史",recordCid=null,cloudTasks=null,seed=null,cloudChecked=false,
        localConflict=false,actionReason=null,completionKnown=true,progressPercent=null).named(cloud=cloudName)
    fun checked()=copy(lastRefresh=System.currentTimeMillis(),refreshChecks=(refreshChecks+1).coerceAtMost(1000))
}

