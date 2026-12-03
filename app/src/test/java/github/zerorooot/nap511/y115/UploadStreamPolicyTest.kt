package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class UploadStreamPolicyTest {
    @Test fun copiesExactSize() {
        val source=ByteArray(150000){(it%251).toByte()}
        val output=ByteArrayOutputStream()
        var progress=0L
        val count=UploadStreamPolicy.copy(source.inputStream(),source.size.toLong(),{},
            {data,n->output.write(data,0,n)},{n,_->progress=n})
        assertEquals(source.size.toLong(),count);assertEquals(count,progress)
        assertArrayEquals(source,output.toByteArray())
    }
    @Test fun emptyFile(){assertEquals(0L,UploadStreamPolicy.copy(byteArrayOf().inputStream(),0,{},{_,_->},{_,_->}))}
    @Test(expected=IOException::class) fun shortFile(){UploadStreamPolicy.copy(byteArrayOf(1).inputStream(),2,{},{_,_->},{_,_->})}
    @Test(expected=IOException::class) fun longFile(){UploadStreamPolicy.copy(byteArrayOf(1,2).inputStream(),1,{},{_,_->},{_,_->})}
    @Test(expected=IllegalStateException::class) fun cancelled(){UploadStreamPolicy.copy(byteArrayOf(1).inputStream(),1,{error("cancel")},{_,_->},{_,_->})}
}
