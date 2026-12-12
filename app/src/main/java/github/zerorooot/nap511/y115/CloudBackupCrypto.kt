package github.zerorooot.nap511.y115

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Portable compressed envelopes; encrypted mode authenticates account and app. Plain mode checks scope and integrity, not authenticity. */
internal object CloudBackupCrypto {
    const val MAX_PLAIN=48*1024*1024
    const val MAX_ENCRYPTED=MAX_PLAIN+1024*1024
    private val magic="YSB1".toByteArray(Charsets.US_ASCII)
    private val plainMagic="YSB0".toByteArray(Charsets.US_ASCII)
    const val PLAIN_EXTENSION="ysbp"
    const val ENCRYPTED_EXTENSION="ysb"
    fun isEncryptedFile(name:String)=name.endsWith("."+ENCRYPTED_EXTENSION)
    fun isBackupFile(name:String)=name.matches(Regex("backup_[0-9]{10,16}_[0-9a-f]{16}\\.(ysb|ysbp)"))
    private fun checksum(bytes:ByteArray,account:String,app:String):ByteArray{
        val md=MessageDigest.getInstance("SHA-256")
        md.update("YSB0|$account|$app|".toByteArray(Charsets.UTF_8))
        return md.digest(bytes)
    }
    fun packPlain(plain:ByteArray,account:String,app:String):ByteArray{
        require(plain.size in 1..MAX_PLAIN)
        val zipped=ByteArrayOutputStream().also{out->GZIPOutputStream(out).use{it.write(plain)}}.toByteArray()
        return (plainMagic+checksum(plain,account,app)+zipped).also{require(it.size<=MAX_ENCRYPTED)}
    }
    fun unpackPlain(blob:ByteArray,account:String,app:String):ByteArray{
        require(blob.size in 37..MAX_ENCRYPTED&&blob.copyOfRange(0,4).contentEquals(plainMagic))
        val plain=readBounded(GZIPInputStream(ByteArrayInputStream(blob,36,blob.size-36)),MAX_PLAIN)
        require(plain.isNotEmpty()&&MessageDigest.isEqual(blob.copyOfRange(4,36),checksum(plain,account,app))){"备份校验失败或账号不匹配"}
        return plain
    }
    private val rng=SecureRandom()
    fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun readBounded(input:InputStream,max:Int):ByteArray=input.use{source->
        val out=ByteArrayOutputStream();val buffer=ByteArray(65536)
        while(true){val n=source.read(buffer);if(n<0)break;require(n>0&&n<=max-out.size()){"备份超过大小限制"};out.write(buffer,0,n)}
        out.toByteArray()
    }
    private fun key(password:CharArray,salt:ByteArray):SecretKeySpec {
        val spec=PBEKeySpec(password,salt,210000,256)
        return try{SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded,"AES")}
        finally{spec.clearPassword()}
    }
    private fun aad(account:String,app:String)="YSB1|$account|$app".toByteArray(Charsets.UTF_8)
    fun encrypt(plain:ByteArray,password:CharArray,account:String,app:String):ByteArray {
        require(plain.size in 1..MAX_PLAIN&&password.size>=12)
        val salt=ByteArray(16).also{rng.nextBytes(it)};val iv=ByteArray(12).also{rng.nextBytes(it)}
        val zipped=ByteArrayOutputStream().also{out->GZIPOutputStream(out).use{it.write(plain)}}.toByteArray()
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(password,salt),GCMParameterSpec(128,iv))
        cipher.updateAAD(aad(account,app))
        return (magic+salt+iv+cipher.doFinal(zipped)).also{require(it.size<=MAX_ENCRYPTED)}
    }
    fun decrypt(blob:ByteArray,password:CharArray,account:String,app:String):ByteArray {
        require(blob.size in 49..MAX_ENCRYPTED&&blob.copyOfRange(0,4).contentEquals(magic))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(password,blob.copyOfRange(4,20)),GCMParameterSpec(128,blob.copyOfRange(20,32)))
        cipher.updateAAD(aad(account,app))
        val zipped=cipher.doFinal(blob,32,blob.size-32)
        return readBounded(GZIPInputStream(ByteArrayInputStream(zipped)),MAX_PLAIN)
    }
}

/** Remember the passphrase only on this installation, encrypted by Android Keystore. */
internal class CloudBackupSecret(context:Context,private val account:String){
    private val contextPrefs=context.applicationContext.getSharedPreferences("ysuite_cloud_backup",0)
    private val dir=File(context.noBackupFilesDir,"ysuite_backup").apply{mkdirs()}
    private val file=File(dir,CloudBackupCrypto.digest(account.toByteArray())+".key")
    private val atomic=android.util.AtomicFile(file)
    fun generation():String=if(file.isFile)CloudBackupCrypto.digest(atomic.readFully()) else "missing"
    fun encryptionEnabled():Boolean{
        val prefs=contextPrefs
        // Preserve existing encrypted schedules, even if the old key is unavailable.
        // Only a new account starts in ordinary mode.
        return prefs.getBoolean("$account:encrypted",file.isFile||prefs.getBoolean("$account:auto",false))
    }
    private fun key():SecretKey {
        val alias="ysuite_cloud_backup_v1"
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(alias,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    fun save(password:CharArray){
        require(password.size>=12)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key())
        cipher.updateAAD(account.toByteArray())
        val plain=String(password).toByteArray(Charsets.UTF_8)
        try{
            val encrypted=cipher.iv+cipher.doFinal(plain)
            val out=atomic.startWrite()
            try{out.write(encrypted);atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}
        }finally{plain.fill(0)}
    }
    fun load():CharArray?=runCatching{
        if(!file.isFile)return null
        val bytes=atomic.readFully();require(bytes.size in 29..8192)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        cipher.updateAAD(account.toByteArray())
        val plain=cipher.doFinal(bytes,12,bytes.size-12)
        try{plain.toString(Charsets.UTF_8).toCharArray()}finally{plain.fill(0)}
    }.getOrNull()
    fun exists():Boolean=load()?.let{it.fill('\u0000');true}?:false
}
