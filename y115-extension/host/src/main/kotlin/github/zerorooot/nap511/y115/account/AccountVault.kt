package github.zerorooot.nap511.y115

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.google.gson.Gson
import github.zerorooot.nap511.data.model.AvatarBean
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.util.ConfigKeyUtil
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AccountSummary(val uid:String,val name:String)

/** Android Keystore encrypted profiles in noBackupFilesDir. Never export the vault. */
class AccountVault(context:Context) {
    private val file=AtomicFile(File(context.applicationContext.noBackupFilesDir,"y115_accounts_v1.bin"))
    private val marker=File(context.applicationContext.noBackupFilesDir,"y115_account_switch.pending")
    private fun key():SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    private fun read():JSONObject {
        if(!file.baseFile.exists())return JSONObject().put("profiles",JSONObject())
        val raw=file.readFully()
        check(raw.size in 30..(1024*1024)){"账号保险库格式错误"}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,raw.copyOfRange(0,12)))
        return JSONObject(String(cipher.doFinal(raw.copyOfRange(12,raw.size)),Charsets.UTF_8))
    }
    private fun write(root:JSONObject) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        check(cipher.iv.size==12)
        val bytes=cipher.iv+cipher.doFinal(root.toString().toByteArray(Charsets.UTF_8))
        check(bytes.size<=1024*1024){"账号保险库容量不足"}
        val out=file.startWrite()
        try {out.write(bytes);file.finishWrite(out)}
        catch(e:Exception){file.failWrite(out);throw e}
    }
    private fun profile(root:JSONObject,uid:String):JSONObject?=root.getJSONObject("profiles").optJSONObject(uid)
    fun list():List<AccountSummary> = synchronized(lock) {
        val profiles=read().getJSONObject("profiles")
        profiles.keys().asSequence().map { uid->AccountSummary(uid,profiles.getJSONObject(uid).optString("name","115账号")) }.toList()
    }
    fun cookie(uid:String):String?=synchronized(lock){profile(read(),uid)?.optString("cookie")?.takeIf{it.isNotBlank()}}
    fun saveVerified(avatar:AvatarBean,cookie:String) = synchronized(lock) {
        require(avatar.userId.isNotBlank() && cookie.isNotBlank())
        val root=read();val profiles=root.getJSONObject("profiles")
        check(profiles.has(avatar.userId)||profiles.length()<20){"最多保存20个账号"}
        val p=profile(root,avatar.userId)?:JSONObject()
        p.put("name",avatar.userName).put("cookie",cookie).put("avatar",Gson().toJson(avatar))
        profiles.put(avatar.userId,p);write(root)
    }
    suspend fun saveCurrent(settings:SettingsRepository) {
        val uid=settings.getDataSuspend(ConfigKeyUtil.UID,"")
        val cookie=settings.getDataSuspend(ConfigKeyUtil.COOKIE,"")
        if(uid.isBlank()||cookie.isBlank())return
        val avatar=settings.getDataSuspend(ConfigKeyUtil.AVATAR_BEAN,"")
        val offlineCid=settings.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_CID,"")
        val offlinePath=settings.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_PATH,"")
        val password=settings.getDataSuspend(ConfigKeyUtil.PASSWORD,"")
        val pending=settings.getDataSuspend(ConfigKeyUtil.CURRENT_OFFLINE_TASK,"")
        synchronized(lock) {
            val root=read();val profiles=root.getJSONObject("profiles")
            check(profiles.has(uid)||profiles.length()<20){"最多保存20个账号"}
            val p=profile(root,uid)?:JSONObject()
            val name=runCatching{Gson().fromJson(avatar,AvatarBean::class.java)?.userName}.getOrNull().orEmpty()
            p.put("name",name.ifBlank{"115账号"}).put("cookie",cookie).put("avatar",avatar)
                .put("cid",offlineCid).put("path",offlinePath).put("password",password).put("pending",pending)
            profiles.put(uid,p);write(root)
        }
    }
    fun openGrant(uid:String):OpenGrant?=synchronized(lock){
        val p=profile(read(),uid)?.optJSONObject("openGrant")?:return@synchronized null
        OpenGrant(uid,p.getString("appId"),p.getString("access"),p.getString("refresh"),p.getLong("expiresAt"),p.optBoolean("refreshPending"))
    }
    fun saveOpenGrant(grant:OpenGrant)=synchronized(lock){
        require(grant.uid.isNotBlank()&&grant.appId.isNotBlank()&&grant.access.isNotBlank()&&grant.refresh.isNotBlank())
        val root=read()
        val p=profile(root,grant.uid)?:error("请先保存当前账号")
        p.put("openGrant",JSONObject().put("appId",grant.appId).put("access",grant.access)
            .put("refresh",grant.refresh).put("expiresAt",grant.expiresAt).put("refreshPending",grant.refreshPending))
        write(root)
    }
    fun removeOpenGrant(uid:String)=synchronized(lock){
        val root=read()
        profile(root,uid)?.remove("openGrant")
        write(root)
    }
    fun remove(uid:String) = synchronized(lock){
        val root=read()
        check(root.optString("switchTo")!=uid){"账号正在切换"}
        root.getJSONObject("profiles").remove(uid);write(root)
    }
    fun stage(uid:String)=synchronized(lock) {
        val root=read();check(profile(root,uid)!=null){"账号不存在"}
        root.put("switchTo",uid);write(root)
        marker.writeText("pending")
    }
    suspend fun applyPending(settings:SettingsRepository) {
        if(!marker.exists())return
        val target=synchronized(lock){
            val root=read();val uid=root.optString("switchTo")
            if(uid.isBlank()) null else uid to (profile(root,uid)?:error("待切换账号不存在"))
        }?:run {marker.delete();return}
        val (uid,p)=target
        settings.activateAccount(uid,p.getString("cookie"),p.optString("avatar"),
            p.optString("cid"),p.optString("path"),p.optString("password"),p.optString("pending"))
        synchronized(lock){val root=read();root.remove("switchTo");write(root);marker.delete()}
    }
    companion object { private const val ALIAS="Y115.AccountVault.AES.v1";private val lock=Any() }
}
