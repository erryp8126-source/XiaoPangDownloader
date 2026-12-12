package com.yunx.app.data.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ElasticAllocatorTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun resumesPartialPartsAndSkipsCompletedPartsOnEitherSideOfAGap() {
        part("seg_100_199.part", 100)
        val partial = part("seg_200_299.part", 37)
        part("seg_400_499.part", 100)

        val savedParts = restoreElasticParts(directory.root, elasticStart = 100, total = 600)
        assertEquals(237L, savedParts.sumOf { it.downloaded })
        assertEquals(37L, partial.length())

        val allocator = ElasticAllocator(600, 100, 4, 256 * 1024L, savedParts)
        assertEquals(200L..299L, allocator.take())
        assertEquals(300L..399L, allocator.take())
        assertEquals(500L..599L, allocator.take())
        assertNull(allocator.take())
    }

    @Test
    fun removesPartsWithInvalidNamesSizesOrOverlappingRanges() {
        part("part_0", 100)
        part("seg_100_199.part", 100)
        val discarded = listOf(
            part("seg_broken.part", 10),
            part("seg_190_210.part", 10),
            part("seg_210_219.part", 11),
            part("seg_220_229.part", 0),
            part("seg_250_300.part", 50),
            part("seg_20_29.part", 10)
        )

        assertEquals(
            listOf(ElasticPart(100L..199L, 100L)),
            restoreElasticParts(directory.root, elasticStart = 100, total = 300)
        )
        discarded.forEach { assertFalse(it.exists()) }
        assertEquals(100L, File(directory.root, "part_0").length())
    }

    @Test
    fun neverAllocatesBeyondTheEndOfTheFile() {
        val allocator = ElasticAllocator(200, 100, 4, 256 * 1024L, emptyList())

        assertEquals(100L..199L, allocator.take())
        assertNull(allocator.take())
    }

    private fun part(name: String, size: Int): File =
        File(directory.root, name).apply { writeBytes(ByteArray(size)) }
}
