package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class QualityPolicyTest{
    @Test fun orderAndDeduplicate(){
        val items=listOf(QualityPolicy.Format(1280,720,100),QualityPolicy.Format(1920,1080,200),QualityPolicy.Format(1920,1080,300))
        assertEquals(listOf(items[2],items[0]),QualityPolicy.choices(items){it})
    }
    @Test fun portrait(){assertEquals(1080,QualityPolicy.Format(1080,1920,0).resolution)}
    @Test fun noInventedResolutions(){assertTrue(QualityPolicy.choices(listOf(QualityPolicy.Format(0,0,0))){it}.isEmpty())}
}
