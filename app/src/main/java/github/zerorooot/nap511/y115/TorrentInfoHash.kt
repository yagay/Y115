package github.zerorooot.nap511.y115

import java.security.MessageDigest
import java.util.Locale

object TorrentInfoHash {
    fun read(data: ByteArray): String {
        require(data.size in 2..32*1024*1024)
        val parser = Parser(data)
        require(parser.take() == 'd'.code) { "无效种子" }
        var result: String? = null
        while (parser.peek() != 'e'.code) {
            val key = parser.string()
            val start = parser.pos
            if (key.contentEquals("info".toByteArray())) {
                require(result == null && parser.peek() == 'd'.code) { "无效 info 字典" }
                parser.skip(1)
                val digest = MessageDigest.getInstance("SHA-1")
                digest.update(data,start,parser.pos-start)
                result = digest.digest().joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
            } else parser.skip(1)
        }
        parser.take()
        require(parser.pos == data.size && result != null) { "种子缺少有效 info 字典" }
        return result
    }
    private class Parser(val data: ByteArray) {
        var pos = 0
        fun peek():Int { require(pos<data.size) { "种子数据不完整" };return data[pos].toInt() and 255 }
        fun take():Int=peek().also { pos++ }
        private fun length():Int {
            var n=0;var digits=0
            while(peek()!=':'.code) {
                val v=take()-'0'.code
                require(v in 0..9 && digits++<9)
                require(n <= (data.size-v)/10); n=n*10+v
            }
            take();require(digits>0 && n<=data.size-pos)
            return n
        }
        fun string():ByteArray {
            val n=length()
            return data.copyOfRange(pos,pos+n).also{pos+=n}
        }
        fun skip(depth:Int) {
            require(depth<=64) { "种子嵌套过深" }
            when(peek()) {
                'd'.code -> { take();while(peek()!='e'.code){val n=length();pos+=n;skip(depth+1)};take() }
                'l'.code -> { take();while(peek()!='e'.code)skip(depth+1);take() }
                'i'.code -> { take();if(peek()=='-'.code)take();var digits=0;while(peek()!='e'.code){require(take() in '0'.code..'9'.code && digits++<24)};require(digits>0);take() }
                in '0'.code..'9'.code -> { val n=length();pos+=n }
                else -> error("无效 bencode 数据")
            }
        }
    }
}
