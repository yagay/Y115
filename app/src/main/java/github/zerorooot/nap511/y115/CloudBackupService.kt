package github.zerorooot.nap511.y115

import android.content.Context
import android.net.Uri
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

internal class CloudBackupService(private val context:Context,private val repo:FileRepository,private val account:String){
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("ysuite_cloud_backup",0)
    private fun k(name:String)="$account:$name"
    private val session=SessionGuard.capture(account)
    private val root get()=prefs.getString(k("parent"),"0").orEmpty()
    private fun guard(){session.requireValid();DirectoryRequestGuard.checkReady()}
    private fun bridge(path:String)=Uri.parse("content://com.yagay.yjavdb.backup/$path")
    private val folderName="YSuite-Backup"
    data class Version(val app:String,val file:FileBean)
    private suspend fun list(cid:String):List<FileBean>{
        require(DirectoryScope.validId(cid))
        val result=mutableListOf<FileBean>();val seen=mutableSetOf<String>();var offset=0
        repeat(20){
            currentCoroutineContext().ensureActive();guard()
            val page=repo.getFiles(cid=cid,limit=200,offset=offset,fcMix=1)
            guard()
            check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"目录核实失败"}
            val rows=page.fileBeanList
            if(rows.isEmpty()){check(offset>=page.count){"目录分页不完整"};return result}
            rows.forEach{f->
                val id=f.fileId.ifBlank{f.categoryId}
                check(seen.add(id)){"目录分页重复"}
                if(f.fileId.isBlank())check(DirectoryScope.childFolder(cid,f.categoryId,f.parentId))
                else check(DirectoryScope.fileBelongs(cid,f.parentId,f.categoryId))
                result.add(f)
            }
            offset+=rows.size
            if(offset>=page.count)return result
        }
        error("目录超出本次读取预算，请整理备份目录")
    }
    private suspend fun folder(parent:String,name:String,create:Boolean):String?{
        fun find(rows:List<FileBean>):String?{
            val found=rows.filter{it.fileId.isBlank()&&it.name==name}
            check(found.size<=1){"有多个同名备份文件夹，请先整理"}
            return found.singleOrNull()?.categoryId
        }
        find(list(parent))?.let{return it}
        if(!create)return null
        guard()
        repo.createFolder(parent,name)
        guard()
        return checkNotNull(find(list(parent))){"未核实新建备份文件夹"}
    }
    private suspend fun destination(name:String,create:Boolean):String?{
        require(name in APPS);val parent=root
        require(DirectoryScope.validId(parent))
        val base=folder(parent,folderName,create)?:return null
        return folder(base,name,create)
    }
    private suspend fun export(name:String):ByteArray=when(name){
        "Y115"->Y115BackupData.export(app,account,session)
        "YJavDB"->CloudBackupCrypto.readBounded(checkNotNull(app.contentResolver.openInputStream(bridge("export"))){"请先授权YJavDB云备份"},CloudBackupCrypto.MAX_PLAIN)
        else->error("未知应用")
    }
    suspend fun backup(name:String,force:Boolean=false,progress:suspend(String)->Unit):String=withContext(Dispatchers.IO){
        lock.withLock{
            guard();check(!TransferGuard.active(app,account)){"已有文件传输任务，请稍后重试"}
            val secret=CloudBackupSecret(app,account)
            val password=checkNotNull(secret.load()){"请先设置备份密码"}
            val generation=secret.generation()
            try{
                progress("正在生成 $name 备份")
                val plain=export(name);guard()
                val digest=CloudBackupCrypto.digest(plain)
                val cid=checkNotNull(destination(name,true))
                val existing=list(cid)
                val verifiedDigest=prefs.getString(k("digest:$name:$cid"),"")
                val lastName=prefs.getString(k("name:$name:$cid"),"")
                if(!force&&verifiedDigest==digest&&prefs.getString(k("key:$name:$cid"),"")==generation&&existing.any{it.name==lastName&&it.fileId.isNotBlank()&&
                        it.sha1.equals(prefs.getString(k("sha:$name:$cid"),""),true)})
                    return@withLock "内容未变化"
                // Retain an encrypted pending payload for safe retries after ambiguous upload outcomes.
                val pending=File(app.noBackupFilesDir,"ysuite_backup_pending").apply{mkdirs()}
                val prefix=CloudBackupCrypto.digest("$account:$cid:$name:$digest:$generation".toByteArray())
                val prior=pending.listFiles()?.firstOrNull{it.name.startsWith("$prefix-")&&it.name.endsWith(".ysb")}
                val file=prior?:File(pending,"$prefix-${System.currentTimeMillis()}.ysb").also{
                    val tmp=File(pending,"$prefix.tmp")
                    tmp.writeBytes(CloudBackupCrypto.encrypt(plain,password,account,name))
                    check(tmp.renameTo(it))
                }
                val stamp=file.nameWithoutExtension.substringAfterLast('-')
                val filename="backup_${stamp}_${digest.take(16)}.ysb"
                val fingerprint=UploadFingerprint.read(file.inputStream(),file.length())
                val receipt=UploadReceipt(account,cid,filename,fingerprint)
                val verification=UploadVerification(app,repo)
                progress("正在上传 $name")
                if(!verification.exists(receipt)){
                    guard()
                    try{
                        val result=repo.uploadStream(file.length(),cid,filename,"application/octet-stream",{VerifiedUploadSource(file.inputStream(),fingerprint)}){_,_->}
                        if(!result.state&&!verification.tryExists(receipt))error("网盘未确认上传")
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){if(!verification.tryExists(receipt))throw e}
                }
                guard();progress("正在校验云端文件")
                check(verification.exists(receipt)){"云端校验未完成，下次可继续"}
                check(prefs.edit().putString(k("digest:$name:$cid"),digest).putString(k("name:$name:$cid"),filename)
                    .putString(k("key:$name:$cid"),generation)
                    .putString(k("sha:$name:$cid"),fingerprint.sha1).putLong(k("last:$name"),System.currentTimeMillis()).commit())
                file.delete()
                "备份成功"
            }finally{password.fill('\u0000')}
        }
    }
    suspend fun versions(name:String):List<Version> = withContext(Dispatchers.IO){
        lock.withLock{
            val cid=destination(name,false)?:return@withLock emptyList()
            list(cid).filter{it.fileId.isNotBlank()&&it.pickCode.isNotBlank()&&it.name.matches(Regex("backup_[0-9]{10,16}_[0-9a-f]{16}\\.ysb"))}
                .sortedByDescending{it.name.substringAfter("backup_").substringBefore('_').toLongOrNull()?:0L}
                .map{Version(name,it)}
        }
    }
    suspend fun restore(version:Version,progress:suspend(String)->Unit):Int=withContext(Dispatchers.IO){
        lock.withLock{
            val password=checkNotNull(CloudBackupSecret(app,account).load()){"请先设置备份密码"}
            try{
                val cid=checkNotNull(destination(version.app,false))
                val file=checkNotNull(list(cid).firstOrNull{it.fileId==version.file.fileId&&it.pickCode==version.file.pickCode&&it.name==version.file.name})
                guard();progress("正在下载加密备份")
                val expected=file.size.toLongOrNull()?:error("备份大小未知")
                require(expected in 1..CloudBackupCrypto.MAX_ENCRYPTED.toLong())
                val blob=CloudBackupCrypto.readBounded(checkNotNull(repo.getDownloadInputStream(file.pickCode,file.fileId)),CloudBackupCrypto.MAX_ENCRYPTED)
                guard()
                check(blob.size.toLong()==expected&&UploadFingerprint.read(ByteArrayInputStream(blob),expected).sha1.equals(file.sha1,true)){"下载校验失败"}
                progress("正在解密并合并数据")
                val plain=CloudBackupCrypto.decrypt(blob,password,account,version.app)
                guard()
                when(version.app){
                    "Y115"->Y115BackupData.restore(app,account,session,plain)
                    "YJavDB"->{
                        val resolver=app.contentResolver
                        val token=checkNotNull(resolver.call(bridge("restore"),"begin_restore",null,null)?.getString("token"))
                        check(token.matches(Regex("[0-9a-f-]{36}")))
                        checkNotNull(resolver.openOutputStream(bridge("restore/$token"),"w")).use{it.write(plain)}
                        guard()
                        val count=resolver.call(bridge("restore"),"commit_restore",token,null)?.getInt("restored",-1)?:-1
                        check(count>=0);count
                    }
                    else->error("未知应用")
                }
            }finally{password.fill('\u0000')}
        }
    }
    companion object{
        val APPS=listOf("Y115","YJavDB")
        private val lock=Mutex()
    }
}
