package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfficialVideoDefinition
import org.junit.Assert.assertEquals
import org.junit.Test

class OfficialVideoDefinitionTest {
    @Test fun officialVdiCategories(){
        assertEquals("标清",OfficialVideoDefinition.label("1"))
        assertEquals("高清",OfficialVideoDefinition.label("2"))
        assertEquals("超清",OfficialVideoDefinition.label("3"))
        assertEquals("1080P",OfficialVideoDefinition.label("4"))
        assertEquals("4K",OfficialVideoDefinition.label("5"))
        assertEquals("原画",OfficialVideoDefinition.label("100"))
    }
    @Test fun fallbackAndUnknownValues(){
        assertEquals("1080P",OfficialVideoDefinition.label(null,"4"))
        assertEquals("4K",OfficialVideoDefinition.label("5","4"))
        assertEquals("720P",OfficialVideoDefinition.label("720p"))
        assertEquals("",OfficialVideoDefinition.label(null,"0","unknown"))
    }
}
