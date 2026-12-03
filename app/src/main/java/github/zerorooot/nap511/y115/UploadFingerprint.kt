package github.zerorooot.nap511.y115

import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class UploadFingerprint(val size:Long,val sha1:String,val preid:String) {
    fun matches(name:String,remoteName:String,remoteSize:Long?,remoteSha:String):Boolean =
        name==remoteName && remoteSize==size && sha1.matches(Regex("[0-9a-fA-F]{40}")) && sha1.equals(remoteSha,true)

    companion object {
        private const val PREFIX=128*1024
        fun read(source:InputStream,expected:Long,checkActive:()->Unit={},progress:(Long,Long)->Unit={_,_->}):UploadFingerprint {
            val all=MessageDigest.getInstance("SHA-1")
            val prefix=MessageDigest.getInstance("SHA-1")
            var count=0L
            source.use { input ->
                val buf=ByteArray(65536)
                while(true) {
                    checkActive()
                    val n=input.read(buf)
                    if(n<0)break
                    if(n==0)throw IOException("文件读取无进展")
                    if(expected>=0 && n.toLong()>expected-count)throw IOException("文件大小已变化")
                    all.update(buf,0,n)
                    if(count<PREFIX)prefix.update(buf,0,minOf(n.toLong(),PREFIX-count).toInt())
                    count+=n
                    progress(count,expected)
                }
            }
            checkActive()
            if(expected>=0 && count!=expected)throw IOException("文件大小已变化")
            return UploadFingerprint(count,hex(all.digest()),hex(prefix.digest()))
        }
        private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
    }
}
