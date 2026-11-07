package com.nullsora.latticeui.client.diagnostics

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMetrics
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutMeasurementPolicy

/** Opt-in client-side CPU submission sampling. It deliberately makes no GPU or FPS claim. */
internal class UiPerformanceMeasurement(
    private val host: LayoutKind = LayoutKind.BACKPACK,
    private val writeLine: (String) -> Unit = { LOGGER.info(it) },
    private val enabled: () -> Boolean = UiPerformanceRecording::enabled,
    private val clock: () -> Long = System::nanoTime,
) : ClientUiDiagnostics.Recorder {
    private var sample: Sample? = null
    private var toggleHeld = false

    fun toggle(dimensions: UiMeasurementDimensions, metrics: LayoutMetrics, visible: Int, mode: LayoutMode): UiMeasurementToggle {
        if (!enabled()) return UiMeasurementToggle.DISABLED
        if (toggleHeld) return UiMeasurementToggle.HELD
        toggleHeld = true
        if (isRecording) {
            stop("F8", dimensions, metrics, visible, mode)
            return UiMeasurementToggle.STOPPED
        }
        start(dimensions, metrics, visible, mode, UiRecordingOrigin.IN_SCREEN_F8)
        return UiMeasurementToggle.STARTED
    }
    fun releaseToggle() { toggleHeld = false }

    override val isRecording: Boolean
        get() = sample != null

    val layoutMeasurement = LayoutMeasurementPolicy { if (isRecording) clock else null }

    fun begin(stage: UiMeasurementStage, coalesce: Boolean = true): UiMeasurementSpan? {
        val current = sample ?: return null
        if (coalesce && current.openStages[stage.ordinal] > 0) return null
        current.openStages[stage.ordinal]++
        val now = clock()
        if (stage == UiMeasurementStage.RESTORE_REPLY) {
            current.restoreSentAt?.let { current.recordStage(UiMeasurementStage.RESTORE_WAIT, (now - it).coerceAtLeast(0), current.phase) }
            current.restoreSentAt = null
        }
        val parent = current.activeEvent
        val event = if (stage.timeline) current.event(stage.label, now, stage != UiMeasurementStage.JEI_EXTRA_AREAS, timed = true) else 0L
        if (event != 0L) current.activeEvent = event
        return UiMeasurementSpan(current, stage, current.phase, now, event, parent)
    }
    fun end(span: UiMeasurementSpan?) {
        if (span == null || span.finished) return
        span.finished = true
        val current = sample ?: return
        if (span.recording !== current) return
        if (current.openStages[span.stage.ordinal] > 0) current.openStages[span.stage.ordinal]--
        if (span.eventId != 0L && current.activeEvent == span.eventId) current.activeEvent = span.parentEvent
        val now = clock()
        val elapsed = (now - span.startedAt).coerceAtLeast(0)
        span.elapsedNanos = elapsed
        current.recordStage(span.stage, elapsed, span.phase)
        if (span.eventId != 0L) current.retainedEvent(span.eventId)?.let {
            it.duration = (now - span.startedAt).coerceAtLeast(0)
            it.endGeometry = current.geometryRevision
        }
    }
    fun discard(span: UiMeasurementSpan) {
        if (span.finished) return
        span.finished = true
        sample?.takeIf { it === span.recording }?.let {
            if (it.openStages[span.stage.ordinal] > 0) it.openStages[span.stage.ordinal]--
            if (span.eventId != 0L && it.activeEvent == span.eventId) it.activeEvent = span.parentEvent
        }
    }
    inline fun <T> measure(stage: UiMeasurementStage, action: () -> T): T {
        val span = begin(stage)
        try { return action() } finally { end(span) }
    }

    fun start(dimensions: UiMeasurementDimensions, layoutMetrics: LayoutMetrics, visibleCount: Int, mode: LayoutMode,
        origin: UiRecordingOrigin = UiRecordingOrigin.DIRECT) {
        if (!enabled() || sample != null) return
        sample = Sample(dimensions, layoutMetrics, visibleCount, mode, clock(), origin)
    }

    fun setPhase(phase: UiMeasurementPhase) { sample?.phase = phase }
    fun watchSession(session: com.nullsora.latticeui.layout.LayoutSession) {
        val current = sample ?: return
        if (current.watchedSession === session) return
        current.watchedSession = session
        val observer: (Boolean) -> Unit = { dropped ->
            if (sample === current) {
                val previous = current.phase
                current.phase = UiMeasurementPhase.MODULE_DRAG
                event(if (dropped) UiDiagnosticEvent.MODULE_DROP else UiDiagnosticEvent.MODULE_CANCEL)
                current.phase = previous
            }
        }
        current.editObserver = observer
        session.editDiagnostic = observer
    }
    override fun stage(stage: ClientUiDiagnostics.Stage): ((Boolean) -> Unit)? {
        val span = begin(UiMeasurementStage.valueOf(stage.name), coalesce = false) ?: return null
        return { valid -> if (valid) end(span) else discard(span) }
    }

    override fun event(event: UiDiagnosticEvent) { sample?.let {
        val now = clock()
        if (event == UiDiagnosticEvent.RESTORE_SENT) it.restoreSentAt = now
        it.event(event.name.lowercase(), now)
    } }
    fun geometryChanged() { sample?.let { it.geometryRevision++; it.event("geometry_changed", clock(), milestone = false) } }
    fun beginFrame(dimensions: UiMeasurementDimensions, visibleCount: Int, mode: LayoutMode, phase: UiMeasurementPhase) {
        val current = sample ?: return
        val now = clock()
        current.frameIntervalPhase = current.previousFramePhase
        current.frameIntervalNanos = current.previousFrameStart?.let { previous ->
            (now - previous).coerceAtLeast(0).also {
                current.recordStage(UiMeasurementStage.FRAME_INTERVAL, it, current.previousFramePhase)
            }
        }
        current.frameSpan?.finished = true // A missing Post must not turn into an unbounded next-frame sample.
        current.previousFrameStart = now
        current.previousFramePhase = phase
        current.phase = phase
        current.frameStarts++
        current.frameAfterEvent = current.lastEvent
        current.frameAfterMilestone = current.lastMilestone
        current.frameGeometry = current.geometryRevision
        current.frameSpan = UiMeasurementSpan(current, UiMeasurementStage.FRAME_ENVELOPE, phase, now)
        current.recordEnd(dimensions, visibleCount, mode)
    }
    fun endFrame() {
        val current = sample ?: return
        val frame = current.frameSpan ?: return
        current.frameSpan = null
        end(frame)
        current.completedFrames++
        val duration = requireNotNull(frame.elapsedNanos)
        if (duration >= 16_700_000 || (current.frameIntervalNanos ?: 0) >= 16_700_000 || current.frameStarts - current.lastEventFrame <= 8) {
            val retained = Frame(current.frameStarts, "frame=${current.frameStarts} at=${frame.startedAt - current.startedAt}ns " +
                "duration=${duration}ns interval=${current.frameIntervalNanos?.let { "${it}ns" } ?: "not_available"} intervalPhase=${current.frameIntervalPhase} " +
                "phase=${frame.phase} afterEvent=${current.frameAfterEvent} afterMilestone=${current.frameAfterMilestone} geometry=${current.frameGeometry}..${current.geometryRevision}")
            if (current.frames.size < 128) current.frames.add(retained)
            else { current.frames[16 + (current.frameOverflow % 112).toInt()] = retained; current.frameOverflow++ }
        }
    }

    fun recordInventory(visibleSlots: Int, nonEmptyStacks: Int, cursorStacks: Int, containers: Int) {
        sample?.let {
            it.visibleSlots.observe(visibleSlots)
            it.nonEmptyStacks.observe(nonEmptyStacks)
            it.cursorStacks.observe(cursorStacks)
            it.containers.observe(containers)
        }
    }

    fun recordGeometry(rectangles: Int, quads: Int) {
        sample?.let { it.rectangles.observe(rectangles); it.quads.observe(quads) }
    }

    /** An unqualified provisional shared candidate must not emit an unrelated GUI recording. */
    fun discard() {
        val discarded = sample ?: return
        sample = null
        discarded.watchedSession?.let { if (it.editDiagnostic === discarded.editObserver) it.editDiagnostic = null }
        com.nullsora.latticeui.api.client.ClientUiDiagnostics.detach(this)
    }

    fun stop(
        reason: String,
        endDimensions: UiMeasurementDimensions,
        endLayoutMetrics: LayoutMetrics?,
        visibleCount: Int,
        mode: LayoutMode,
    ): Boolean {
        val finished = sample ?: return false
        sample = null
        finished.watchedSession?.let { if (it.editDiagnostic === finished.editObserver) it.editDiagnostic = null }
        com.nullsora.latticeui.api.client.ClientUiDiagnostics.detach(this)
        val elapsed = (clock() - finished.startedAt).coerceAtLeast(0)
        finished.recordEnd(endDimensions, visibleCount, mode)
        val averageDrawNanos = if (finished.drawCount == 0L) 0L else finished.totalDrawNanos / finished.drawCount
        val layoutCalculationDelta = endLayoutMetrics?.calculationCount?.minus(finished.startLayoutMetrics.calculationCount)
        val layoutTotalNanosDelta = endLayoutMetrics?.totalNanos?.minus(finished.startLayoutMetrics.totalNanos ?: 0L)
        val placementEvaluationDelta =
            endLayoutMetrics?.placementEvaluationCount?.minus(finished.startLayoutMetrics.placementEvaluationCount)
        val placementEvaluationNanosDelta =
            endLayoutMetrics?.placementEvaluationNanos?.minus(finished.startLayoutMetrics.placementEvaluationNanos ?: 0L)
        val totalLayoutCpuNanos = if (layoutTotalNanosDelta != null && placementEvaluationNanosDelta != null) layoutTotalNanosDelta + placementEvaluationNanosDelta else null
        writeLine(
            "LatticeUI UI measurement [$reason]: schema=3 host=$host recording=${finished.id} frames=${finished.frameCount}, elapsed=${elapsed}ns; " +
                "frame starts=${finished.frameStarts} completed=${finished.completedFrames} unfinished=${finished.frameStarts - finished.completedFrames}; " +
                "host draw CPU submission avg=${averageDrawNanos}ns max=${finished.maxDrawNanos}ns calls=${finished.drawCount}; " +
                "committed layout resolutions delta=${layoutCalculationDelta ?: "unavailable"} nanos delta=${layoutTotalNanosDelta ?: "unavailable"}; " +
                "placement evaluations delta=${placementEvaluationDelta ?: "unavailable"} nanos delta=${placementEvaluationNanosDelta ?: "unavailable"}; " +
                "total layout CPU nanos delta=${totalLayoutCpuNanos ?: "unavailable"} (non-overlapping phases); " +
                "start=${finished.startDimensions.describe()}, end=${endDimensions.describe()}, " +
                "GUI range=${finished.guiRangeDescription()}, window range=${finished.windowRangeDescription()}, " +
                "visible range=${finished.minVisibleCount}..${finished.maxVisibleCount}, " +
                "visible real slots=${finished.visibleSlots}, non-empty item stacks=${finished.nonEmptyStacks}, " +
                "cursor stacks (separate)=${finished.cursorStacks}, carried containers=${finished.containers}; " +
                "published rectangles=${finished.rectangles}, drawing quads=${finished.quads}; " +
                "modes=${finished.modesDescription()} (render-thread elapsed; frame_start_interval includes waits; " +
                "stage timings are inclusive and overlap; do not sum; not GPU time or FPS)",
        )
        finished.stageTimings.forEach { (phase, stages) ->
            stages.forEach { (stage, timing) ->
                val kind = when(stage) {
                    UiMeasurementStage.FRAME_INTERVAL -> "wall_interval"
                    UiMeasurementStage.RESTORE_WAIT -> "network_and_dispatch_wait"
                    else -> "render_thread_elapsed"
                }
                writeLine("LatticeUI UI measurement [$reason]: host=$host recording=${finished.id} phase=$phase stage=${stage.label} ${timing.describe()} kind=$kind")
            }
        }
        com.nullsora.latticeui.api.client.ClientUiDiagnostics.Stage.entries.forEach { probe ->
            val declared = com.nullsora.latticeui.api.client.ClientUiDiagnostics.isSupported(probe)
            val calls = finished.stageCalls[UiMeasurementStage.valueOf(probe.name).ordinal]
            writeLine("LatticeUI UI measurement [$reason]: host=$host recording=${finished.id} probe=$probe " +
                "support=${if (declared) "declared" else "not_declared"} observed_calls=${if (calls == 0L) "not_observed" else calls}")
        }
        writeLine("LatticeUI UI measurement [$reason]: host=$host recording=${finished.id} timeline_limits events=576 generalEvents=512 anchorEvents=64 frames=128 eventOverflow=${finished.eventOverflow} frameOverflow=${finished.frameOverflow} anchorOverflow=${finished.anchorOverflow}; " +
            "association=ordered_context_not_proven_causality frame_id=latest_core_Pre; origin=${finished.origin} coverage=${finished.origin.coverage}; " +
            "probe_support=${com.nullsora.latticeui.api.client.ClientUiDiagnostics.supportDescription()}; unobserved_stages=undeclared_or_not_invoked_not_zero")
        finished.retainedEvents().forEach {
            writeLine("LatticeUI UI measurement [$reason]: host=$host recording=${finished.id} timeline=event event=${it.label} id=${it.id} parent=${it.parent} at=${it.at}ns duration=${it.duration?.let { n -> "${n}ns" } ?: if (it.timed) "unfinished" else "instant"} phase=${it.phase} frame=${it.frame} frameState=${if (it.frameOpen) "open_envelope" else "between_envelopes"} afterMilestone=${it.milestone} geometry=${it.geometry}..${it.endGeometry}")
        }
        finished.frames.sortedBy { it.id }.forEach { writeLine("LatticeUI UI measurement [$reason]: host=$host recording=${finished.id} timeline=frame ${it.description}") }
        return true
    }

    private class Sample(
        val startDimensions: UiMeasurementDimensions,
        val startLayoutMetrics: LayoutMetrics,
        visibleCount: Int,
        mode: LayoutMode,
        val startedAt: Long,
        val origin: UiRecordingOrigin,
    ) {
        var watchedSession: com.nullsora.latticeui.layout.LayoutSession? = null
        var editObserver: ((Boolean) -> Unit)? = null
        var restoreSentAt: Long? = null
        val id = nextRecording++
        var lastEvent = 0L
        var lastMilestone = 0L
        var activeEvent = 0L
        var eventSequence = 0L
        var lastEventFrame = -100L
        var geometryRevision = 0L
        var frameAfterEvent = 0L
        var frameAfterMilestone = 0L
        var frameIntervalNanos: Long? = null
        var frameIntervalPhase = UiMeasurementPhase.from(mode)
        var frameGeometry = 0L
        val events = ArrayList<Event>(512)
        // Keep trigger/geometry context independently of frequent extra-area reads, so polling
        // cannot erase the drop/restore that retained frames refer to.
        private val anchors = linkedMapOf<Long, Event>()
        val frames = ArrayList<Frame>(128)
        var eventOverflow = 0L
        var frameOverflow = 0L
        var anchorOverflow = 0L
        fun eventSlot(id: Long): Int = if (id <= 512) (id - 1).toInt() else 64 + ((id - 513) % 448).toInt()
        fun retainedEvent(id: Long): Event? = events.getOrNull(eventSlot(id))?.takeIf { it.id == id } ?: anchors[id]
        fun retainedEvents(): List<Event> = (events + anchors.values).distinctBy { it.id }.sortedBy { it.id }
        fun event(label: String, now: Long, anchor: Boolean = true, milestone: Boolean = anchor, timed: Boolean = false): Long {
            val id = ++eventSequence
            if (anchor) { lastEvent = id; lastEventFrame = frameStarts }
            if (milestone) lastMilestone = id
            val event = Event(id, label, now - startedAt, phase, frameStarts, geometryRevision, activeEvent, lastMilestone, frameSpan != null, timed)
            if (events.size < 512) events.add(event)
            else { events[64 + (eventOverflow % 448).toInt()] = event; eventOverflow++ }
            if (anchor) {
                if (anchors.size == 64) { anchors.remove(anchors.keys.first()); anchorOverflow++ }
                anchors[id] = event
            }
            return id
        }
        val visibleSlots = CountRange()
        val nonEmptyStacks = CountRange()
        val cursorStacks = CountRange()
        val containers = CountRange()
        val rectangles = CountRange()
        val quads = CountRange()
        var frameCount = 0L
            private set
        var frameStarts = 0L
        var completedFrames = 0L
        var frameSpan: UiMeasurementSpan? = null
        var previousFrameStart: Long? = null
        var previousFramePhase = UiMeasurementPhase.from(mode)
        var totalDrawNanos = 0L
            private set
        var drawCount = 0L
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
        var phase = UiMeasurementPhase.from(mode)
        val openStages = IntArray(UiMeasurementStage.entries.size)
        val stageCalls = LongArray(UiMeasurementStage.entries.size)
        val stageTimings = linkedMapOf<UiMeasurementPhase, MutableMap<UiMeasurementStage, DrawTiming>>()

        fun recordStage(stage: UiMeasurementStage, nanos: Long, phase: UiMeasurementPhase) {
            stageCalls[stage.ordinal]++
            stageTimings.getOrPut(phase) { linkedMapOf() }.getOrPut(stage, ::DrawTiming).record(nanos)
            if (stage == UiMeasurementStage.HOST_RENDER) {
                frameCount++
                drawCount++
                totalDrawNanos += nanos
                maxDrawNanos = maxOf(maxDrawNanos, nanos)
            }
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

    private class Event(val id: Long, val label: String, val at: Long, val phase: UiMeasurementPhase,
        val frame: Long, val geometry: Long, val parent: Long, val milestone: Long, val frameOpen: Boolean, val timed: Boolean,
        var endGeometry: Long = geometry, var duration: Long? = null)
    private class Frame(val id: Long, val description: String)

    private class DrawTiming {
        private var count = 0L
        private var total = 0L
        private var max = 0L
        // Fixed-size 0.1ms buckets; the last bucket includes every duration above 25.5ms.
        // Retain neither every frame nor event payloads during a long recording.
        private val histogram = LongArray(256)
        private var overFrameBudget = 0L
        private var over50ms = 0L
        fun record(nanos: Long) {
            count++; total += nanos; max = maxOf(max, nanos)
            histogram[((nanos.coerceAtLeast(1) - 1) / 100_000).coerceAtMost(255).toInt()]++
            if (nanos > 16_700_000) overFrameBudget++
            if (nanos > 50_000_000) over50ms++
        }
        fun describe(): String {
            val rank = count - count / 20 // ceil(95%); no multiplication overflow.
            var accumulated = 0L
            val bucket = histogram.indexOfFirst { accumulated += it; accumulated >= rank }
            val upper = if (bucket == histogram.lastIndex) max else minOf(max, (bucket + 1L) * 100_000)
            return "calls=$count total=${total}ns avg=${total / count}ns max=${max}ns " +
                "p95Upper<=${upper}ns over16.7ms=$overFrameBudget over50ms=$over50ms"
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
        var nextRecording = 1L
    }
}

internal enum class UiMeasurementStage(val label: String, val timeline: Boolean = false) {
    HOST_RENDER("host_render"), SCREEN_PRE("screen_pre"), SCREEN_TAIL("screen_tail"),
    GEOMETRY_PUBLISH("geometry_publish"), GEOMETRY_PROJECT("geometry_project"),
    DRAWING_PLAN_BUILD("drawing_plan_build"), WIDGET_REBUILD("widget_rebuild"),
    INPUT_PRESS("input_press"), INPUT_DRAG("input_drag"), INPUT_RELEASE("input_release", true),
    OVERLAY_RENDER("overlay_render"),
    FRAME_ENVELOPE("screen_pre_to_post"), FRAME_INTERVAL("frame_start_interval"),
    HOST_INIT("host_init", true), RESTORE_REPLY("restore_reply", true), RESTORE_GRANT("restore_grant", true),
    HOST_ATTACH_WORK("host_attach_work", true),
    RESTORE_WAIT("restore_wait"),
    JEI_EXTRA_AREAS("jei_extra_areas", true),
}

internal enum class UiMeasurementToggle { DISABLED, STARTED, STOPPED, HELD }

internal enum class UiRecordingOrigin(val coverage: String) {
    OPENING_HOOK("lowest_opening_hook_onward_pre_hook_listeners_and_construction_excluded"),
    IN_SCREEN_F8("in_screen_F8_onward_initialization_excluded"),
    DIRECT("direct_recorder_start_only"),
}


internal class UiMeasurementSpan internal constructor(
    internal val recording: Any,
    internal val stage: UiMeasurementStage,
    internal val phase: UiMeasurementPhase,
    internal val startedAt: Long,
    internal val eventId: Long = 0,
    internal val parentEvent: Long = 0,
) {
    internal var finished = false
    internal var elapsedNanos: Long? = null
}

internal enum class UiMeasurementPhase {
    USE, EDIT_IDLE, MODULE_DRAG, PROTECTION_DRAG;

    companion object {
        fun from(mode: LayoutMode, moduleDragging: Boolean = false, protectionDragging: Boolean = false): UiMeasurementPhase = when {
            mode == LayoutMode.USE -> USE
            moduleDragging -> MODULE_DRAG
            protectionDragging -> PROTECTION_DRAG
            else -> EDIT_IDLE
        }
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
