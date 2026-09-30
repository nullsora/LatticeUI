package com.nullsora.latticeui.client

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.layout.LayoutMetrics
import com.nullsora.latticeui.layout.LayoutMode

/** Opt-in client-side CPU submission sampling. It deliberately makes no GPU or FPS claim. */
internal class UiPerformanceMeasurement {
    private var sample: Sample? = null

    val isRecording: Boolean
        get() = sample != null

    fun start(dimensions: UiMeasurementDimensions, layoutMetrics: LayoutMetrics, visibleCount: Int, mode: LayoutMode) {
        sample = Sample(dimensions, layoutMetrics, visibleCount, mode)
    }

    fun recordFrame(drawNanos: Long, dimensions: UiMeasurementDimensions, visibleCount: Int, mode: LayoutMode) {
        sample?.recordFrame(drawNanos, dimensions, visibleCount, mode)
    }

    fun recordInventory(visibleSlots: Int, nonEmptyStacks: Int, cursorStacks: Int, containers: Int, candidateLimit: Int) {
        sample?.let {
            it.visibleSlots.observe(visibleSlots)
            it.nonEmptyStacks.observe(nonEmptyStacks)
            it.cursorStacks.observe(cursorStacks)
            it.containers.observe(containers)
            it.candidateLimit = candidateLimit
        }
    }

    fun stop(
        reason: String,
        endDimensions: UiMeasurementDimensions,
        endLayoutMetrics: LayoutMetrics,
        visibleCount: Int,
        mode: LayoutMode,
    ): Boolean {
        val finished = sample ?: return false
        sample = null
        finished.recordEnd(endDimensions, visibleCount, mode)
        val averageDrawNanos = if (finished.frameCount == 0L) 0L else finished.totalDrawNanos / finished.frameCount
        val layoutCalculationDelta = endLayoutMetrics.calculationCount - finished.startLayoutMetrics.calculationCount
        val layoutTotalNanosDelta = endLayoutMetrics.totalNanos - finished.startLayoutMetrics.totalNanos
        val placementEvaluationDelta =
            endLayoutMetrics.placementEvaluationCount - finished.startLayoutMetrics.placementEvaluationCount
        val placementEvaluationNanosDelta =
            endLayoutMetrics.placementEvaluationNanos - finished.startLayoutMetrics.placementEvaluationNanos
        val totalLayoutCpuNanos = layoutTotalNanosDelta + placementEvaluationNanosDelta
        LOGGER.info(
            "LatticeUI UI measurement [$reason]: frames=${finished.frameCount}, " +
                "host draw CPU submission avg=${averageDrawNanos}ns max=${finished.maxDrawNanos}ns; " +
                "committed layout resolutions delta=$layoutCalculationDelta nanos delta=$layoutTotalNanosDelta; " +
                "placement evaluations delta=$placementEvaluationDelta nanos delta=$placementEvaluationNanosDelta; " +
                "total layout CPU nanos delta=$totalLayoutCpuNanos (non-overlapping phases); " +
                "start=${finished.startDimensions.describe()}, end=${endDimensions.describe()}, " +
                "GUI range=${finished.guiRangeDescription()}, window range=${finished.windowRangeDescription()}, " +
                "visible range=${finished.minVisibleCount}..${finished.maxVisibleCount}, " +
                "visible real slots=${finished.visibleSlots}, non-empty item stacks=${finished.nonEmptyStacks}, " +
                "cursor stacks (separate)=${finished.cursorStacks}, carried containers=${finished.containers}, " +
                "parallel candidate limit=${finished.candidateLimit}; " +
                "modes=${finished.modesDescription()} (CPU submission only; not GPU time or FPS)",
        )
        return true
    }

    private class Sample(
        val startDimensions: UiMeasurementDimensions,
        val startLayoutMetrics: LayoutMetrics,
        visibleCount: Int,
        mode: LayoutMode,
    ) {
        val visibleSlots = CountRange()
        val nonEmptyStacks = CountRange()
        val cursorStacks = CountRange()
        val containers = CountRange()
        var candidateLimit = 0
        var frameCount = 0L
            private set
        var totalDrawNanos = 0L
            private set
        var maxDrawNanos = 0L
            private set
        var minVisibleCount = visibleCount
            private set
        var maxVisibleCount = visibleCount
            private set
        private var minGuiWidth = startDimensions.guiWidth
        private var minGuiHeight = startDimensions.guiHeight
        private var maxGuiWidth = startDimensions.guiWidth
        private var maxGuiHeight = startDimensions.guiHeight
        private var minWindowWidth = startDimensions.windowWidth
        private var minWindowHeight = startDimensions.windowHeight
        private var maxWindowWidth = startDimensions.windowWidth
        private var maxWindowHeight = startDimensions.windowHeight
        private val modes = linkedSetOf(mode)

        fun recordFrame(drawNanos: Long, dimensions: UiMeasurementDimensions, visibleCount: Int, mode: LayoutMode) {
            frameCount += 1
            totalDrawNanos += drawNanos
            maxDrawNanos = maxOf(maxDrawNanos, drawNanos)
            observe(dimensions, visibleCount, mode)
        }

        fun recordEnd(dimensions: UiMeasurementDimensions, visibleCount: Int, mode: LayoutMode) {
            observe(dimensions, visibleCount, mode)
        }

        fun guiRangeDescription(): String = "${minGuiWidth}x$minGuiHeight..${maxGuiWidth}x$maxGuiHeight"

        fun windowRangeDescription(): String = "${minWindowWidth}x$minWindowHeight..${maxWindowWidth}x$maxWindowHeight"

        fun modesDescription(): String = modes.joinToString(",") { it.name }

        private fun observe(dimensions: UiMeasurementDimensions, visibleCount: Int, mode: LayoutMode) {
            minGuiWidth = minOf(minGuiWidth, dimensions.guiWidth)
            minGuiHeight = minOf(minGuiHeight, dimensions.guiHeight)
            maxGuiWidth = maxOf(maxGuiWidth, dimensions.guiWidth)
            maxGuiHeight = maxOf(maxGuiHeight, dimensions.guiHeight)
            minWindowWidth = minOf(minWindowWidth, dimensions.windowWidth)
            minWindowHeight = minOf(minWindowHeight, dimensions.windowHeight)
            maxWindowWidth = maxOf(maxWindowWidth, dimensions.windowWidth)
            maxWindowHeight = maxOf(maxWindowHeight, dimensions.windowHeight)
            minVisibleCount = minOf(minVisibleCount, visibleCount)
            maxVisibleCount = maxOf(maxVisibleCount, visibleCount)
            modes += mode
        }
    }

    private class CountRange {
        private var min: Int? = null
        private var max = 0
        fun observe(count: Int) {
            min = minOf(min ?: count, count)
            max = maxOf(max, count)
        }
        override fun toString(): String = min?.let { "$it..$max" } ?: "not sampled"
    }

    private companion object {
        val LOGGER = LogUtils.getLogger()
    }
}

internal data class UiMeasurementDimensions(
    val guiWidth: Int,
    val guiHeight: Int,
    val windowWidth: Int,
    val windowHeight: Int,
    val guiScale: Double,
) {
    fun describe(): String = "gui=${guiWidth}x$guiHeight window=${windowWidth}x$windowHeight guiScale=$guiScale"
}
