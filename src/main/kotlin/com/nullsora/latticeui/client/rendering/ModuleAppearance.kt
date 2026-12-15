package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.client.ClientModules
import com.nullsora.latticeui.api.client.ModuleFrameTint
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.resources.ResourceLocation

/** GUI-space decoration only, never scaled with fit. At most 32px (less than two slots) per side:
 * enough for an 18px title frame, but not an unbounded second interactive panel. */
internal data class SkinDecoration(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    init { require(listOf(left, top, right, bottom).all { it.isFinite() && it in 0.0..32.0 }) }
    companion object { fun uniform(value: Double) = SkinDecoration(value, value, value, value) }
}

internal sealed interface ModuleSkin {
    val slots: Boolean
    val arrows: Boolean
    val tint: Int
    data class Tiled(override val slots: Boolean = true, override val arrows: Boolean = true,
        override val tint: Int = -1) : ModuleSkin
    data class Image(val texture: ResourceLocation, val textureWidth: Int, val textureHeight: Int,
        val source: UiRect, val logicalWidth: Double, val logicalHeight: Double,
        val originX: Double = 0.0, val originY: Double = 0.0, val fit: Fit = Fit.NATIVE,
        val decoration: SkinDecoration = SkinDecoration.uniform(0.0), override val slots: Boolean = false, override val arrows: Boolean = false,
        override val tint: Int = -1) : ModuleSkin
    enum class Fit { NATIVE, STRETCH }
}

/** Reload publishes one immutable snapshot; neither layout instances nor inventory owners change. */
internal class ModuleAppearanceSnapshot(val revision: Long, skins: Map<ResourceLocation, ModuleSkin>,
    private val select: (ModuleView) -> ResourceLocation? = { module ->
        ClientModules.snapshot().entries.firstOrNull { it.type.definition.id == module.type.definition.id }?.skinFor(module.variantId)
    },
    val frameTint: (ModuleView) -> ModuleFrameTint? = { null },
    private val warn: (ResourceLocation, String) -> Unit = { _, _ -> },
) {
    private val skins = skins.toMap()
    private val missing = mutableSetOf<ResourceLocation>()
    fun resolve(module: ModuleView): ModuleSkin {
        val id = select(module) ?: ModuleAppearances.TILED
        return skins[id] ?: ModuleSkin.Tiled().also { if (missing.add(id)) warn(id, "missing skin; using built-in tiled") }
    }
}

internal object ModuleAppearances {
    val TILED: ResourceLocation = ResourceLocation.parse("latticeui:tiled")
    private fun registeredTint(view: ModuleView): ModuleFrameTint? =
        ClientModules.snapshot().find(view.type.definition.id)?.frameTint
    var snapshot = ModuleAppearanceSnapshot(0, emptyMap(), frameTint = ::registeredTint)
        private set
    fun replace(skins: Map<ResourceLocation, ModuleSkin>, warn: (ResourceLocation, String) -> Unit) {
        snapshot = ModuleAppearanceSnapshot(snapshot.revision + 1, skins, frameTint = ::registeredTint, warn = warn)
    }
}
