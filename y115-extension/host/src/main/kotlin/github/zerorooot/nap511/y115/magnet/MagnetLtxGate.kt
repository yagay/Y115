package github.zerorooot.nap511.y115

import android.content.Context
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer

enum class LtxDecision(val message:String){
    ALLOW("已确认 LTX"),
    NON_LTX("已跳过 · 种子不含 LTX，未提交云下载"),
    UNKNOWN("待验证 LTX · 无法获取完整元数据，点击重试，未提交云下载");
    fun blockedState():MagnetQueueState=when(this){
        NON_LTX->MagnetQueueState.SKIPPED
        UNKNOWN->MagnetQueueState.LTX_UNVERIFIED
        ALLOW->error("已验证通过，不应阻止下载")
    }
}

/** Only hash-verified metadata or a matching 115 seed can authorize a new submission.
 * An untrusted magnet display name, manual folder category, or failed resolution never does. */
object MagnetLtxGate {
    fun matches(names:Iterable<String>):Boolean=names.any{
        Normalizer.normalize(it,Normalizer.Form.NFKC).contains("LTX",ignoreCase=true)
    }

    fun seedTitle(hash:String,seed:TorrentFileBean?):String?{
        if(seed==null||!seed.state||!seed.infoHash.equals(hash,true))return null
        return MagnetTitlePolicy.metadataName(hash,seed.torrentName){
            seed.torrentFileListWeb.map{MagnetTitleFile(it.path,it.size,false)}
        }
    }

    fun fromSeed(hash:String,seed:TorrentFileBean?,keywords:String="LTX"):LtxDecision?{
        if(seed==null||!seed.state||!seed.infoHash.equals(hash,true))return null
        if((listOf(seed.torrentName)+seed.torrentFileListWeb.map{it.path}).any{matchesKeywords(it,keywords)})return LtxDecision.ALLOW
        if(seed.fileCount>0&&seed.torrentFileListWeb.size==seed.fileCount)return LtxDecision.NON_LTX
        return null
    }

    suspend fun evaluate(context:Context,repo:FileRepository,account:String,link:String,seed:TorrentFileBean?=null,
        policy:DhtMetadataPolicy=DhtMetadataPolicy(),onUnavailable:(String)->Unit={},
        onDhtFailure:(DhtFailureReason?)->Unit={},onName:(String)->Unit={},keywords:String="LTX"):LtxDecision=withContext(Dispatchers.IO){
        val session=SessionGuard.capture(account)
        val hash=MagnetIdentity.hash(link)
        require(hash.isNotBlank()){"无效磁力"}
        val index=MagnetIndex.get(context)
        val defaultKeywords=keywords.trim().equals("LTX",true)
        fun metadataDecision(metadata:LocalMagnetMetadata):LtxDecision{
            if(if(defaultKeywords)metadata.hasLtx else metadata.names.any{matchesKeywords(it,keywords)})return LtxDecision.ALLOW
            metadata.name?.let(onName)
            return LtxDecision.NON_LTX
        }
        suspend fun resolve():LtxDecision{
            if(defaultKeywords)index.resolvedLtx(account,hash)?.let{cached->
                UnifiedLog.event("magnet_ltx",if(cached)"local_cache_ltx" else "local_cache_non_ltx")
                if(!cached)(seedTitle(hash,seed)?:MagnetMetadataService.cached(hash)?.name)?.let(onName)
                return if(cached)LtxDecision.ALLOW else LtxDecision.NON_LTX
            }
            MagnetMetadataService.cached(hash)?.let{metadata->
                session.requireValid()
                if(defaultKeywords)index.recordResolvedMetadata(account,hash,metadata.hasLtx)
                return metadataDecision(metadata)
            }
            val resolved=seed?.takeIf{it.infoHash.equals(hash,true)}?:try{
                SeedIndex(context).resolve(repo,account,hash)
            }catch(e:CancellationException){throw e}catch(e:Exception){
                if(AccountLoginGate.isRejection(e))throw LoginRequiredException()
                session.requireValid()
                UnifiedLog.event("magnet_ltx","seed_lookup_unavailable",error=e)
                null
            }
            fromSeed(hash,resolved,keywords)?.let{decision->
                session.requireValid()
                if(defaultKeywords)index.recordResolvedMetadata(account,hash,decision==LtxDecision.ALLOW)
                if(decision==LtxDecision.NON_LTX)seedTitle(hash,resolved)?.let(onName)
                return decision
            }
            // The user explicitly enables metadata-only DHT through the setting description.
            val metadata=MagnetMetadataService.fetch(context,link,policy)
            session.requireValid()
            if(defaultKeywords)index.recordResolvedMetadata(account,hash,metadata.hasLtx)
            return metadataDecision(metadata)
        }
        val decision=try{resolve()}catch(e:CancellationException){throw e}catch(e:Exception){
            if(AccountLoginGate.isRejection(e))throw LoginRequiredException()
            session.requireValid()
            UnifiedLog.event("magnet_ltx","metadata_unavailable",error=e)
            onUnavailable(if(e is DhtMetadataException)e.reason.description else "暂时无法验证种子元数据")
            onDhtFailure((e as? DhtMetadataException)?.reason)
            LtxDecision.UNKNOWN
        }
        session.requireValid()
        UnifiedLog.event("magnet_ltx",when(decision){
            LtxDecision.ALLOW->"allowed"
            LtxDecision.NON_LTX->"skipped_non_ltx"
            LtxDecision.UNKNOWN->"awaiting_verification"
        })
        decision
    }
}
