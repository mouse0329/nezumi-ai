package com.nezumi_ai.data.inference.cluster

/**
 * Translates transformer-block assignments into llama.cpp's layer split parameters.
 * The output layer is an additional offloadable layer, not a transformer block.
 * [fromBlockCounts] takes llama.cpp's n_layer_all rather than an assumed model layer count.
 */
internal object LlamaLayerSplit {
    data class Parameters(
        val gpuLayers: Int,
        val tensorSplit: List<Float>,
    )

    fun fromBlockCounts(totalBlocks: Int, offloadedBlocks: List<Int>): Parameters {
        require(totalBlocks in 0 until Int.MAX_VALUE) { "Invalid transformer block count" }
        require(offloadedBlocks.all { it >= 0 }) { "Block counts must not be negative" }
        val blockSum = offloadedBlocks.sumOf { it.toLong() }
        require(blockSum <= totalBlocks) { "Assigned blocks exceed the model's block count" }

        if (blockSum == 0L) {
            return Parameters(gpuLayers = 0, tensorSplit = List(offloadedBlocks.size) { 0f })
        }

        val lastActiveDevice = offloadedBlocks.indexOfLast { it > 0 }
        val weights = offloadedBlocks.mapIndexed { index, count ->
            count.toFloat() + if (index == lastActiveDevice) 1f else 0f
        }
        val gpuLayers = blockSum.toInt() + 1

        // llama.cpp normalizes float weights and uses upper_bound on each layer index.
        // Reject assignments which float rounding would change rather than reporting
        // an allocation different from the one actually loaded.
        var cumulative = 0f
        val splitPoints = weights.map { weight ->
            cumulative += weight
            cumulative
        }.map { it / cumulative }
        var previousEnd = 0
        splitPoints.forEachIndexed { index, splitPoint ->
            var low = previousEnd
            var high = gpuLayers
            while (low < high) {
                val mid = low + (high - low) / 2
                if (mid.toFloat() / gpuLayers.toFloat() < splitPoint) {
                    low = mid + 1
                } else {
                    high = mid
                }
            }
            val expected = offloadedBlocks[index] + if (index == lastActiveDevice) 1 else 0
            require(low - previousEnd == expected) {
                "Block assignment cannot be represented by llama.cpp's float split"
            }
            previousEnd = low
        }
        require(previousEnd == gpuLayers) { "Not all offloaded layers were assigned" }
        return Parameters(gpuLayers, weights)
    }
}
