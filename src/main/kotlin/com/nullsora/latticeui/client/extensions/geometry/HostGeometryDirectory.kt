package com.nullsora.latticeui.client.extensions.geometry

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.ClientHostGeometry
import com.nullsora.latticeui.api.client.ClientHostPresentation
import com.nullsora.latticeui.api.client.HostGeometryPublisher
import com.nullsora.latticeui.api.client.HostGuiRect
import net.minecraft.client.gui.screens.Screen
import java.util.Collections

/** Identity/thread/lifetime implementation behind the passive extension contract. */
internal class HostGeometryDirectory<S : Any>(private val current: () -> S?) {
    private class Record<S>(val screen: S, val thread: Thread, val live: () -> Boolean,
        val kind: LayoutKind?, val enabled: () -> Boolean, var areas: List<HostGuiRect> = emptyList())
    private var active: Record<S>? = null
    fun attach(screen: S, kind: LayoutKind? = null, enabled: () -> Boolean = { true }, live: () -> Boolean): HostGeometryPublisher {
        val record = Record(screen, Thread.currentThread(), live, kind, enabled)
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
    fun presentation(screen: S): LayoutKind? {
        val record = active ?: return null
        if (Thread.currentThread() !== record.thread || record.screen !== screen || current() !== screen || !record.live()) return null
        if (!record.enabled()) return null
        // A predicate can synchronously retire or replace this attachment, even on the same Screen.
        if (current() !== screen || active !== record) return null
        return record.kind
    }
}

internal object HostGeometryAccess {
    private var current: () -> Screen? = { null }
    private val directory = HostGeometryDirectory { current() }
    fun attach(screen: Screen, currentScreen: () -> Screen?, kind: LayoutKind,
        enabled: () -> Boolean = { true }, live: () -> Boolean): HostGeometryPublisher {
        current = currentScreen
        ClientHostGeometry.install(directory::snapshot)
        ClientHostPresentation.install(directory::presentation)
        return directory.attach(screen, kind, enabled, live)
    }
}
