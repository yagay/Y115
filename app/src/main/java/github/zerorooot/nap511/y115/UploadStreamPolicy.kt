package github.zerorooot.nap511.y115

import java.io.InputStream
import java.io.IOException

/** Send exactly the declared number of bytes; never silently upload a changed source. */
object UploadStreamPolicy {
    fun copy(source: InputStream, expected: Long, checkActive: () -> Unit,
        write: (ByteArray, Int) -> Unit, progress: (Long, Long) -> Unit): Long {
        require(expected >= 0)
        val buffer = ByteArray(64 * 1024)
        var sent = 0L
        while (true) {
            checkActive()
            val n = source.read(buffer)
            if (n < 0) break
            if (n == 0) throw IOException("文件读取未取得进展")
            if (n.toLong() > expected - sent) throw IOException("源文件大小已变化，停止上传")
            write(buffer,n)
            sent += n
            progress(sent,expected)
        }
        checkActive()
        if (sent != expected) throw IOException("源文件长度不符，停止上传")
        return sent
    }
}
