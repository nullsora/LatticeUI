package com.nullsora.latticeui.api.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import java.util.Collections

/** Immutable screen-absolute GUI coordinates. Presentation only, never an inventory capability. */
data class HostGuiRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    init { require(x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && width > 0 && height > 0 &&
        (x + width).isFinite() && (y + height).isFinite()) }
}

/** Client-only, passive view of an already-existing host. No registration, layout solve or probe. */
object ClientHostGeometry {
    private val directory = HostGeometryDirectory<Screen> { Minecraft.getInstance()?.screen }
    @JvmStatic fun occupiedAreas(screen: Screen): List<HostGuiRect> = directory.snapshot(screen)
    internal fun attach(screen: Screen, live: () -> Boolean): HostGeometryPublisher = directory.attach(screen, live)
}

internal interface HostGeometryPublisher : AutoCloseable {
    fun publish(areas: List<HostGuiRect>)
}

/** The same identity/thread/lifetime adapter used by production and headless host projection tests. */
internal class HostGeometryDirectory<S : Any>(private val current: () -> S?) {
    private class Record<S>(val screen: S, val thread: Thread, val live: () -> Boolean, var areas: List<HostGuiRect> = emptyList())
    private var active: Record<S>? = null
    fun attach(screen: S, live: () -> Boolean): HostGeometryPublisher {
        val record = Record(screen, Thread.currentThread(), live)
        active = record
        return object : HostGeometryPublisher {
            override fun publish(areas: List<HostGuiRect>) {
                if (Thread.currentThread() === record.thread && active === record)
                    record.areas = Collections.unmodifiableList(ArrayList(areas))
            }
            override fun close() { if (active === record) active = null }
        }
    }
    fun snapshot(screen: S): List<HostGuiRect> {
        val record = active ?: return emptyList()
        if (Thread.currentThread() !== record.thread || record.screen !== screen || current() !== screen || !record.live()) return emptyList()
        return record.areas
    }
}
