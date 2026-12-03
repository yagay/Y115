package github.zerorooot.nap511.y115

import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest

/** Re-hash the bytes read by the upload, rejecting a changed source before the request finishes. */
class VerifiedUploadSource(private val source:InputStream,private val expected:UploadFingerprint):InputStream(){
    private val digest=MessageDigest.getInstance("SHA-1")
    private var verified=false
    private var count=0L
    private fun finish(){
        if(verified)return
        val hex=digest.digest().joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt() and 255)}
        if(count!=expected.size || !hex.equals(expected.sha1,true))throw IOException("上传期间文件内容发生变化")
        verified=true
    }
    override fun read():Int {
        val n=source.read()
        if(n<0)finish() else {digest.update(n.toByte());count++}
        return n
    }
    override fun read(b:ByteArray,off:Int,len:Int):Int {
        val n=source.read(b,off,len)
        if(n<0)finish() else if(n>0){digest.update(b,off,n);count+=n}
        return n
    }
    override fun close(){source.close()}
}
