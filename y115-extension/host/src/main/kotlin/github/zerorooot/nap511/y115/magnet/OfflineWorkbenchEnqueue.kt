package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.ui.model.SettingUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun enqueueOfflineWorkbenchLinks(
    context: Context,
    repo: FileRepository,
    cfg: SettingUiState,
    uid: String,
    links: List<String>,
    targetCid: String?,
    delayMinutes: Long,
    direct: Boolean
): Pair<Int, Int> {
    val parseQueue = MagnetParseQueue(context)
    val explicit=targetCid?.takeIf(DirectoryScope::validId)
    val existingUrls=withContext(Dispatchers.IO){OfflineUrlQueue(context).items(uid).map{it.key}.toSet()}
    val uniqueLinks=withContext(Dispatchers.IO){links.filter{link->
        val parsed=OfflineLink.parse(link)?:return@filter false
        parsed.key !in existingUrls&&(parsed.protocol!=OfflineProtocol.MAGNET||parseQueue.findHash(uid,MagnetIdentity.hash(link))==null)
    }}
    val other=uniqueLinks.filter{OfflineLink.parse(it)?.protocol?.let{p->p!=OfflineProtocol.MAGNET||(direct&&!cfg.effectiveLtxOnly)}==true}
    // Resolve each protocol independently before saving any task. Persist the selected CID
    // so subsequent preference changes do not redirect existing queued downloads.
    val grouped=other.groupBy{OfflineLink.parse(it)!!.protocol.name}
    val targets=grouped.keys.associateWith{resolveOfflineDestination(context,repo,uid,cfg,it,explicit)}
    val magnets=uniqueLinks.filterNot{it in other}
    val magnetTarget=if(magnets.isNotEmpty())resolveOfflineDestination(context,repo,uid,cfg,"MAGNET",explicit).ifBlank{"0"} else "0"
    val added=if(other.isNotEmpty()){
        val saved=withContext(Dispatchers.IO){
            check(UserSessionManager.uid==uid&&!AccountRuntime.switching.get()){"账号已切换"}
            grouped.entries.sumOf{(protocol,items)->OfflineUrlQueue(context).enqueue(uid,items,targets.getValue(protocol),delayMinutes,explicit!=null)}
        }
        OfflineUrlQueue.schedule(context,uid)
        saved
    }else 0
    val count=withContext(Dispatchers.IO){
        check(UserSessionManager.uid==uid&&!AccountRuntime.switching.get()){"账号已切换"}
        parseQueue.enqueue(uid,magnets,magnetTarget,cfg.magnetAutoParse,explicit!=null,selectionOnly=true)
    }
    return added to count
}
