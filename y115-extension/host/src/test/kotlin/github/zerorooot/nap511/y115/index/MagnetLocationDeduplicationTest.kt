package github.zerorooot.nap511.y115

import org.junit.Assert.*
import org.junit.Test

class MagnetLocationDeduplicationTest {
    private fun location(cid:String,verified:Boolean=true)=MagnetDownloadLocation(cid,"/same-name","",emptyList(),verified)
    private fun evidence(path:List<String>,files:Set<String> = emptySet(),children:Set<String> = emptySet(),
        complete:Boolean=true,verified:Boolean=files.isNotEmpty())=MagnetDirectoryEvidence(path,files,children,complete,verified)
    @Test fun removesContainerOnlyParent(){
        val parent=location("10");val child=location("20")
        val e=mapOf("10" to evidence(listOf("0","10"),children=setOf("20")),
            "20" to evidence(listOf("0","10","20"),files=setOf("100")))
        assertEquals(listOf(child),MagnetLocationDeduplication.resolve(listOf(parent,child),e))
    }
    @Test fun preservesParentWithDirectFiles(){
        val entries=listOf(location("10"),location("20"))
        val e=mapOf("10" to evidence(listOf("0","10"),files=setOf("99"),children=setOf("20")),
            "20" to evidence(listOf("0","10","20"),files=setOf("100")))
        assertEquals(entries,MagnetLocationDeduplication.resolve(entries,e))
    }
    @Test fun keepsUncoveredBranchesAndIncompleteParents(){
        val entries=listOf(location("10"),location("20"))
        val child=evidence(listOf("0","10","20"),files=setOf("100"))
        val parents=listOf(evidence(listOf("0","10"),children=setOf("20","30")),
            evidence(listOf("0","10"),children=setOf("20"),complete=false))
        parents.forEach{p->assertEquals(entries,MagnetLocationDeduplication.resolve(entries,mapOf("10" to p,"20" to child)))}
    }
    @Test fun removesOnlyContainerChainAndKeepsIndependentCopies(){
        val entries=listOf(location("10"),location("20"),location("30"),location("40"))
        val e=mapOf("10" to evidence(listOf("0","10"),children=setOf("20")),
            "20" to evidence(listOf("0","10","20"),children=setOf("30")),
            "30" to evidence(listOf("0","10","20","30"),files=setOf("100")),
            "40" to evidence(listOf("0","40"),files=setOf("101")))
        assertEquals(entries.drop(2),MagnetLocationDeduplication.resolve(entries,e))
    }
    @Test fun nameCollisionOrUnverifiedChildNeverSuppressesParent(){
        val entries=listOf(location("10"),location("20",false))
        val p=evidence(listOf("0","10"),children=setOf("20"))
        val c=evidence(listOf("0","10","20"),files=setOf("100"))
        assertEquals(entries,MagnetLocationDeduplication.resolve(entries,mapOf("10" to p,"20" to c)))
        val unrelated=listOf(location("10"),location("20"))
        assertEquals(unrelated,MagnetLocationDeduplication.resolve(unrelated,mapOf("10" to p,"20" to c.copy(pathIds=listOf("0","20")))))
    }
}
