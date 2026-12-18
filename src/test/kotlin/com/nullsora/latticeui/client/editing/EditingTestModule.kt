package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.api.DisplayVariant
import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleDefinition
import com.nullsora.latticeui.api.ModuleGridSize
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleDefaults
import com.nullsora.latticeui.shared.catalog.ModuleType
import java.nio.file.Path

/** A regular two-size module with a predictable starting position in either host. */
internal object EditingTestModule {
    private val registry = ModuleRegistry.Builder().apply {
        register(ModuleDefinition("test:panel", "test.panel", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
            listOf(
                DisplayVariant("roomy", "test.panel.roomy", FootprintSpec.Fixed(ModuleGridSize(4, 4))),
                DisplayVariant("compact", "test.panel.compact", FootprintSpec.Fixed(ModuleGridSize(2, 2))),
            ), supportsHoverTitle = true, defaultTitleDisplay = ModuleTitleDisplay.ON_HOVER))
    }.freeze()
    val type = requireNotNull(registry.find("test:panel"))
    private val defaults = ModuleDefaults(LayoutKind.entries.associate { kind ->
        (type.definition.id to kind) to ModuleDefaults.author(type, kind).copy(
            anchor = LayoutAnchor.TOP_LEFT, gridOffset = GridOffset(1, 1), present = true, order = -1)
    })

    fun layout(kind: LayoutKind = LayoutKind.BACKPACK, vararg additional: ModuleType) =
        LayoutSession(kind, listOf(type) + additional, defaults = defaults)

    fun store(directory: Path) = LayoutStore(directory, registry = registry, defaults = defaults)
}
