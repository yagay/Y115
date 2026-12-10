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
    UNKNOWN("已跳过 · 无法确认 LTX 元数据，未提交云下载")
}

/** Only verified metadata or account-local positive evidence can authorize a new submission.
 * An untrusted magnet display name, manual folder category, or failed resolution never does. */
object MagnetLtxGate {
    fun matches(names:Iterable<String>):Boolean=names.any{
        Normalizer.normalize(it,Normalizer.Form.NFKC).contains("LTX",ignoreCase=true)
    }

    fun fromSeed(hash:String,seed:TorrentFileBean?):LtxDecision?{
        if(seed==null||!seed.state||!seed.infoHash.equals(hash,true))return null
        if(matches(listOf(seed.torrentName)+seed.torrentFileListWeb.map{it.path}))return LtxDecision.ALLOW
        if(seed.fileCount>0&&seed.torrentFileListWeb.size==seed.fileCount)return LtxDecision.NON_LTX
        return null
    }

    suspend fun evaluate(context:Context,repo:FileRepository,account:String,link:String,seed:TorrentFileBean?=null):LtxDecision=withContext(Dispatchers.IO){
        val session=SessionGuard.capture(account)
        val hash=MagnetIdentity.hash(link)
        require(hash.isNotBlank()){"无效磁力"}
        val index=MagnetIndex.get(context)
        suspend fun resolve():LtxDecision{
            index.resolvedLtx(account,hash)?.let{cached->
                UnifiedLog.event("magnet_ltx",if(cached)"local_cache_ltx" else "local_cache_non_ltx")
                return if(cached)LtxDecision.ALLOW else LtxDecision.NON_LTX
            }
            val resolved=seed?.takeIf{it.infoHash.equals(hash,true)}?:try{
                SeedIndex(context).resolve(repo,account,hash)
            }catch(e:CancellationException){throw e}catch(e:Exception){
                UnifiedLog.event("magnet_ltx","seed_lookup_unavailable",error=e)
                null
            }
            fromSeed(hash,resolved)?.let{decision->
                session.requireValid()
                index.recordResolvedMetadata(account,hash,decision==LtxDecision.ALLOW)
                return decision
            }
            // The user explicitly enables metadata-only DHT through the setting description.
            val metadata=MagnetMetadataResolver(context,repo).fetch(link)
            session.requireValid()
            index.recordResolvedMetadata(account,hash,metadata.hasLtx)
            return if(metadata.hasLtx)LtxDecision.ALLOW else LtxDecision.NON_LTX
        }
        val decision=try{resolve()}catch(e:CancellationException){throw e}catch(e:Exception){
            UnifiedLog.event("magnet_ltx","metadata_unavailable",error=e)
            LtxDecision.UNKNOWN
        }
        session.requireValid()
        UnifiedLog.event("magnet_ltx",when(decision){
            LtxDecision.ALLOW->"allowed"
            LtxDecision.NON_LTX->"skipped_non_ltx"
            LtxDecision.UNKNOWN->"skipped_unverified"
        })
        decision
    }
}
