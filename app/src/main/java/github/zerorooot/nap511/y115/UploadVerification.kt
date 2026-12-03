package github.zerorooot.nap511.y115

import android.content.Context
import com.google.gson.Gson
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class UploadReceipt(val account:String,val cid:String,val name:String,val fingerprint:UploadFingerprint)

class UploadVerification(context:Context,private val repo:FileRepository) {
    private val prefs=context.applicationContext.getSharedPreferences("y115_upload_verification",0)
    fun save(id:String,receipt:UploadReceipt) {
        check(prefs.edit().putString(id,Gson().toJson(receipt)).commit()){"上传校验记录保存失败"}
    }
    fun read(id:String,account:String):UploadReceipt? = runCatching {
        Gson().fromJson(prefs.getString(id,null),UploadReceipt::class.java)
    }.getOrNull()?.takeIf{it.account==account}
    fun remove(id:String,account:String){if(read(id,account)!=null)prefs.edit().remove(id).apply()}
    suspend fun exists(receipt:UploadReceipt):Boolean {
        val uid=receipt.account
        check(uid.isNotBlank() && UserSessionManager.uid==uid && !AccountRuntime.switching.get()){"账号已切换"}
        var offset=0
        val seen=HashSet<String>()
        repeat(10) {
            currentCoroutineContext().ensureActive()
            check(UserSessionManager.uid==uid)
            val page=repo.getFiles(cid=receipt.cid,showDir=1,limit=200,offset=offset,fcMix=1)
            check(UserSessionManager.uid==uid && !AccountRuntime.switching.get())
            if(!page.isSuccess || (page.cid!=receipt.cid && page.path.lastOrNull()?.cid!=receipt.cid))return false
            val entries=page.fileBeanList
            if(entries.any{it.fileId.isNotBlank() && receipt.fingerprint.matches(receipt.name,it.name,it.size.toLongOrNull(),it.sha1)})return true
            if(entries.isEmpty() || !seen.add(entries.joinToString("|"){it.fileId.ifBlank{it.categoryId}}))return false
            offset+=entries.size
            if(page.count>0 && offset>=page.count)return false
        }
        return false
    }
    suspend fun tryExists(receipt:UploadReceipt):Boolean = try { exists(receipt) }
        catch(e:CancellationException){throw e} catch(_:Exception){false}
}
