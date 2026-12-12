package com.nezumi_ai.data.inference.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LlamaLayerSplitTest {
    @Test
    fun outputLayerIsAddedToLastActiveDevice() {
        val result = LlamaLayerSplit.fromBlockCounts(28, listOf(8, 6, 0))

        assertEquals(15, result.gpuLayers)
        assertEquals(listOf(8f, 7f, 0f), result.tensorSplit)
        assertEquals(
            List(14) { -1 } + List(8) { 0 } + List(6) { 1 } + listOf(1),
            assignedDevices(28, result),
        )
    }

    @Test
    fun noOffloadedBlocksLeavesOutputOnHost() {
        val result = LlamaLayerSplit.fromBlockCounts(28, listOf(0, 0))

        assertEquals(0, result.gpuLayers)
        assertEquals(listOf(0f, 0f), result.tensorSplit)
    }

    @Test
    fun rejectsInvalidAssignments() {
        assertThrows(IllegalArgumentException::class.java) {
            LlamaLayerSplit.fromBlockCounts(28, listOf(20, 9))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LlamaLayerSplit.fromBlockCounts(28, listOf(-1, 2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LlamaLayerSplit.fromBlockCounts(Int.MAX_VALUE, emptyList())
        }
    }

    @Test
    fun splitsMatchLlamaCppForDifferentAssignments() {
        for (first in 0..10) {
            for (second in 0..10) {
                val result = LlamaLayerSplit.fromBlockCounts(28, listOf(first, 0, second))
                val assignments = assignedDevices(28, result)
                assertEquals(28 - first - second, assignments.take(28).count { it == -1 })
                assertEquals(first, assignments.take(28).count { it == 0 })
                assertEquals(second, assignments.take(28).count { it == 2 })
                assertEquals(
                    if (second > 0) 2 else if (first > 0) 0 else -1,
                    assignments.last(),
                )
            }
        }
    }

    private fun assignedDevices(
        totalBlocks: Int,
        params: LlamaLayerSplit.Parameters,
    ): List<Int> {
        if (params.gpuLayers == 0) return List(totalBlocks + 1) { -1 }
        val total = params.tensorSplit.sum()
        var cumulative = 0f
        val splitPoints = params.tensorSplit.map {
            cumulative += it
            cumulative / total
        }
        val firstOffloaded = totalBlocks + 1 - params.gpuLayers
        return (0..totalBlocks).map { layer ->
            if (layer < firstOffloaded) {
                -1
            } else {
                val position = (layer - firstOffloaded).toFloat() / params.gpuLayers
                splitPoints.indexOfFirst { position < it }.also { check(it >= 0) }
            }
        }
    }
}
