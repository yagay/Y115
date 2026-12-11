package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException

sealed interface MagnetLookupResult {
    data class Managed(val record:PreviewRecord):MagnetLookupResult
    data class Cloud(val tasks:List<PreviewTaskState>):MagnetLookupResult
    data class Seed(val bean:TorrentFileBean):MagnetLookupResult
    data class Local(val metadata:LocalMagnetMetadata):MagnetLookupResult
    data class Unresolved(val cloudChecked:Boolean,val localConflict:Boolean):MagnetLookupResult
}

/** Read-only discovery. It never uploads, submits, deletes or starts DHT. */
class MagnetLookup(private val context:Context,private val repo:FileRepository,
    private val store:PreviewStore,private val previews:PreviewRepository) {
    suspend fun find(account:String,link:String,dest:String,cloudFirst:Boolean=false,
        historyPages:Int=MagnetRoutePolicy.DEFAULT_HISTORY_PAGES):MagnetLookupResult {
        val session=SessionGuard.capture(account)
        val hash=MagnetIdentity.hash(link)
        require(hash.isNotBlank()){"暂仅支持有效BTIH磁力"}
        val records=store.activeRecords(account).filter{it.hash==hash}
        var conflict=false
        for(cid in MagnetRoutePolicy.candidates(dest,records.map{it.cid to it.parent})) {
            val item=records.first{it.cid==cid}
            val owned=try{previews.owned(item)}catch(e:CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e))throw e;false}
            session.requireValid()
            if(owned)return MagnetLookupResult.Managed(item)
            conflict=true
        }
        if(previews.hasLocalCloudHistory(account,hash))return MagnetLookupResult.Unresolved(false,true)
        val cloud=try{previews.existingTasks(account,hash,maxPages=historyPages)}
            catch(e:CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e))throw e;null}
        session.requireValid()
        if(!cloud.isNullOrEmpty())return MagnetLookupResult.Cloud(cloud)
        if(MagnetRoutePolicy.preferCloud(cloudFirst,cloud!=null,conflict))return MagnetLookupResult.Unresolved(true,false)
        val seed=try{SeedIndex(context).resolve(repo,account,hash)}
            catch(e:CancellationException){throw e}catch(e:Exception){if(AccountLoginGate.isRejection(e))throw e;null}
        session.requireValid()
        if(seed!=null)return MagnetLookupResult.Seed(seed)
        MagnetMetadataResolver(context,repo).cached(account,hash)?.let{return MagnetLookupResult.Local(it)}
        return MagnetLookupResult.Unresolved(cloud!=null,conflict)
    }
}
