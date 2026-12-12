package github.zerorooot.nap511.y115
import org.junit.Assert.*
import org.junit.Test
class SelectionPolicyTest {
    private val files=listOf(SelectableFile(0,"a.mp4",200L*1048576),SelectableFile(1,"a.txt",200L*1048576),SelectableFile(2,"b.mkv",200L*1048576,eligible=false),SelectableFile(3,"small.mp4",1))
    @Test fun defaultSelection(){assertEquals(setOf(0),SelectionPolicy.defaults(files,100,true))}
    @Test fun overrideAndIneligible(){assertEquals(setOf(1),SelectionPolicy.defaults(files,100,true,mapOf(0 to false,1 to true,2 to true)))}
    @Test fun allAndInverse(){assertEquals(setOf(0,1,3),SelectionPolicy.all(files));assertEquals(setOf(1,3),SelectionPolicy.inverse(files,setOf(0)))}
    @Test fun unknownSize(){assertFalse(SelectionPolicy.selected(SelectableFile("x","a.mp4",-1),0,true))}

    @Test fun selectedFirstPreservesOriginalIndicesAndOrder(){
        val input=listOf(5,2,7,1,9)
        val selected=setOf(2,1)
        org.junit.Assert.assertEquals(listOf(2,1,5,7,9),SelectionPolicy.selectedFirst(input){it in selected})
        org.junit.Assert.assertEquals(listOf(5,2,7,1,9),input)
    }
    @Test fun selectedFirstUpdatesAfterSelectionChanges(){
        val input=listOf("A","B","C")
        org.junit.Assert.assertEquals(listOf("C","A","B"),SelectionPolicy.selectedFirst(input){it=="C"})
        org.junit.Assert.assertEquals(listOf("B","A","C"),SelectionPolicy.selectedFirst(input){it=="B"})
        org.junit.Assert.assertEquals(input,SelectionPolicy.selectedFirst(input){false})
        org.junit.Assert.assertEquals(input,SelectionPolicy.selectedFirst(input){true})
    }
}
