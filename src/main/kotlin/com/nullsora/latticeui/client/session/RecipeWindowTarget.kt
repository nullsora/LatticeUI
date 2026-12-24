package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.commands.recipe.RecipeFillStatus
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleInstance

/** Bind to one expanded lifetime. A replacement with the same type or even the same
 * textual ID cannot receive the old window's completion. Occlusion does not retire it. */
internal class RecipeWindowTarget private constructor(
    private val layout: LayoutSession,
    private val instance: ModuleInstance,
) {
    private val lifetime = instance.visibilityToken

    fun current(session: LayoutSession?): Boolean =
        session === layout && !layout.isClosed && layout.mode == LayoutMode.USE &&
            layout.instanceById(instance.instanceId) === instance && instance.visibilityToken === lifetime &&
            layout.isModuleExpanded(instance.instanceId)

    fun settle(session: LayoutSession?, currentReceipt: Boolean, result: CommandFinal<RecipeFillReport>) {
        if (!currentReceipt || !current(session) || result !is CommandFinal.Completed) return
        when (result.reply.status) {
            RecipeFillStatus.COMPLETE, RecipeFillStatus.PARTIAL -> layout.activateWindow(instance.instanceId)
            else -> Unit
        }
    }

    companion object {
        fun capture(layout: LayoutSession?, moduleType: String): RecipeWindowTarget? {
            if (layout == null || layout.isClosed || layout.mode != LayoutMode.USE) return null
            val view = layout.visibleModuleViews.lastOrNull { it.type.definition.id == moduleType } ?: return null
            return RecipeWindowTarget(layout, layout.instanceById(view.instanceId) ?: return null)
        }
    }
}
