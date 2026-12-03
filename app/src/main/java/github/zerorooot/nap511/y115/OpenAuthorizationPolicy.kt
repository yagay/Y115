package github.zerorooot.nap511.y115
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.Base64
import java.io.InputStream
import java.io.IOException
import java.util.Locale

object OpenAuthorizationPolicy {
    fun verifier():String=Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also{SecureRandom().nextBytes(it)})
    fun challenge(verifier:String):String {
        require(verifier.matches(Regex("[A-Za-z0-9._~-]{43,128}")))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }
    fun terminal(code:Int)=code in setOf(40140116,40140119,40140120,40140137)
    fun proofRange(value:String,total:Long):LongRange? {
        val match=Regex("([0-9]+)-([0-9]+)").matchEntire(value)?:return null
        val start=match.groupValues[1].toLongOrNull()?:return null
        val end=match.groupValues[2].toLongOrNull()?:return null
        return if(total>0&&start<=end&&end<total&&end-start<16L*1024*1024)start..end else null
    }
    fun proof(source:InputStream,range:LongRange,guard:()->Unit):String = source.use{input->
        var skip=range.first
        while(skip>0){
            guard()
            val n=input.skip(skip)
            if(n>0)skip-=n else if(input.read()<0)throw IOException("本地文件已变化") else skip--
        }
        var left=range.last-range.first+1
        val digest=MessageDigest.getInstance("SHA-1")
        val buffer=ByteArray(65536)
        while(left>0){
            guard()
            val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
            if(n<=0)throw IOException("无法读取认证范围")
            digest.update(buffer,0,n);left-=n
        }
        guard()
        digest.digest().joinToString(""){"%02X".format(Locale.ROOT,it.toInt() and 255)}
    }
}
