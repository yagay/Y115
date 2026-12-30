package github.zerorooot.nap511.y115

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MagnetMetadataBlocksTest {
    @Test fun tracksMissingAndDuplicateIndicesAcrossRetryWindows() {
        val blocks = MagnetMetadataBlocks()
        blocks.advertise("{ 'metadata_size': 49153 }")
        blocks.receive(0)
        blocks.receive(2)
        blocks.receive(2)
        blocks.reject(3)
        assertEquals(4, blocks.totalBlocks)
        assertEquals(listOf(0..0, 2..2), blocks.receivedRanges)
        assertEquals(listOf(1..1, 3..3), blocks.missingRanges)
        assertEquals(listOf(2..2), blocks.duplicateRanges)
        assertEquals(listOf(3..3), blocks.rejectedRanges)
        assertEquals(1, blocks.duplicateCount)
        blocks.receive(1)
        assertEquals(listOf(0..2), blocks.receivedRanges)
        assertEquals(listOf(3..3), blocks.missingRanges)
    }

    @Test fun missingRangesAreUnknownWithoutAnUnambiguousSize() {
        val blocks = MagnetMetadataBlocks()
        blocks.receive(0)
        assertNull(blocks.missingRanges)
        blocks.advertise("{ 'metadata_size': 16384 }")
        blocks.advertise("{ 'metadata_size': 16385 }")
        assertNull(blocks.missingRanges)
        assertEquals(7, MagnetMetadataBlocks.pieceNumber("type: 0 (request) piece: 7"))
        assertEquals(3, MagnetMetadataBlocks.pieceNumber("type: 1 piece: 3"))
    }
}
