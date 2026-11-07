package com.nullsora.latticeui.client.extensions.geometry

import com.nullsora.latticeui.api.client.ClientHostGeometry
import com.nullsora.latticeui.api.client.HostGeometryPublisher
import com.nullsora.latticeui.api.client.HostGuiRect
import net.minecraft.client.gui.screens.Screen
import java.util.Collections

/** Identity/thread/lifetime implementation behind the passive extension contract. */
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

internal object HostGeometryAccess {
    private var current: () -> Screen? = { null }
    private val directory = HostGeometryDirectory { current() }
    fun attach(screen: Screen, currentScreen: () -> Screen?, live: () -> Boolean): HostGeometryPublisher {
        current = currentScreen
        ClientHostGeometry.install(directory::snapshot)
        return directory.attach(screen, live)
    }
}
