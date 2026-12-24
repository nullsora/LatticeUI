package com.nullsora.latticeui.client.rendering.extensions
import com.nullsora.latticeui.client.extensions.ModuleRenderRestoreFailure
import com.nullsora.latticeui.client.extensions.ModuleRenderTarget

import com.mojang.blaze3d.systems.RenderSystem
import com.nullsora.latticeui.api.client.inventory.ModuleSlotControl
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.LatticeModuleRenderer
import com.nullsora.latticeui.client.rendering.ModuleHoverFrame
import com.nullsora.latticeui.client.rendering.ModuleTitlePresentation
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.mixin.ModuleRenderSystemAccess
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.navigation.ScreenRectangle
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL14
import kotlin.math.ceil
import kotlin.math.floor

/** Independent native pose/scissor stacks; all shared native GPU state is restored in finally. */
internal class GuiModuleRenderTarget(private val host: GuiGraphics, private val titles: ModuleTitlePresentation? = null) : ModuleRenderTarget {
    override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) = scoped(bounds, bounds, UiSurface.MODULE, draw)
    override fun inventoryHover(bounds: UiRect, anchor: UiRect, surface: UiSurface, draw: (() -> GuiGraphics) -> Unit) =
        scoped(bounds, anchor, surface, draw)
    override fun inventoryFrame(frame: ModuleHoverFrame, viewport: UiRect, slotBackgrounds: List<UiRect>) =
        LatticeModuleRenderer.renderHoverFrame(host, viewport.width.toInt(), viewport.height.toInt(), frame, slotBackgrounds, titles)
    override fun inventorySlotBackgrounds(graphics: () -> GuiGraphics, cells: List<UiRect>) {
        if (cells.isNotEmpty()) LatticeModuleRenderer.renderInventorySlotBackgrounds(graphics(), cells)
    }
    override fun inventorySlotControl(graphics: () -> GuiGraphics, x: Int, y: Int, control: ModuleSlotControl) {
        val gui = graphics()
        val texture = control.texture
        if (texture != null) {
            // The scoped target restores blend state; the clear padding must not cover the item.
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            gui.blit(texture.id, x, y, texture.u.toFloat(), texture.v.toFloat(), 8, 8,
                texture.textureWidth, texture.textureHeight)
        } else {
            val color = control.fallbackColor
            gui.fill(x + 2, y + 1, x + 6, y + 7, color)
            gui.fill(x + 1, y + 2, x + 2, y + 6, color)
            gui.fill(x + 6, y + 2, x + 7, y + 6, color)
        }
    }
    override fun tooltip(draw: (() -> GuiGraphics) -> Unit) = scoped(null, null, UiSurface.TOOLTIP, draw)

    private fun scoped(bounds: UiRect?, anchor: UiRect?, surface: UiSurface, draw: (() -> GuiGraphics) -> Unit) {
        try { host.flush() } catch (failure: Throwable) { throw ModuleRenderRestoreFailure(failure) }
        val color = RenderSystem.getShaderColor().copyOf()
        val shader = RenderSystem.getShader()
        val textures = IntArray(12) { RenderSystem.getShaderTexture(it) }
        val projection = Matrix4f(RenderSystem.getProjectionMatrix())
        val sorting = RenderSystem.getVertexSorting()
        val lights = ModuleRenderSystemAccess.`latticeui$lights`().map { it?.let(::Vector3f) }
        val depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
        val blend = GL11.glIsEnabled(GL11.GL_BLEND)
        val cull = GL11.glIsEnabled(GL11.GL_CULL_FACE)
        val depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)
        val depthFunction = GL11.glGetInteger(GL11.GL_DEPTH_FUNC)
        val srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB)
        val dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB)
        val srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA)
        val dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA)
        val client = Minecraft.getInstance()
        val local = GuiGraphics(client, host.bufferSource())
        val clip = moduleContentClip(bounds, client.window.guiScaledWidth, client.window.guiScaledHeight,
            (host as ModuleGraphicsAccess).`latticeui$currentScissor`())
        try {
            (local as ModuleGraphicsAccess).`latticeui$moduleClip`(clip)
            UiLayers.place(local.pose(), surface, if (surface == UiSurface.TOOLTIP) NativeUiPath.TOOLTIP else NativeUiPath.NONE)
            if (anchor != null) local.pose().translate(anchor.left.toFloat(), anchor.top.toFloat(), 0f)
            draw { local }
        } finally {
            try { local.flush() } finally {
                try {
                RenderSystem.setShader { shader }
                textures.forEachIndexed { index, texture -> RenderSystem.setShaderTexture(index, texture) }
                RenderSystem.setShaderColor(color[0], color[1], color[2], color[3])
                RenderSystem.setProjectionMatrix(projection, sorting)
                if (lights.size == 2) lights[0]?.let { first -> lights[1]?.let { second -> RenderSystem.setShaderLights(first, second) } }
                RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha)
                if (depth) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
                if (blend) RenderSystem.enableBlend() else RenderSystem.disableBlend()
                if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
                RenderSystem.depthMask(depthMask)
                RenderSystem.depthFunc(depthFunction)
                } catch (failure: Throwable) {
                    throw ModuleRenderRestoreFailure(failure)
                } finally {
                    try { (host as ModuleGraphicsAccess).`latticeui$restoreScissor`() }
                    catch (failure: Throwable) { throw ModuleRenderRestoreFailure(failure) }
                }
            }
        }
    }
}

internal fun moduleContentClip(bounds: UiRect?, width: Int, height: Int, outer: ScreenRectangle? = null): ScreenRectangle {
    val viewport = ScreenRectangle(0, 0, width, height)
    val content = if (bounds == null) viewport else ScreenRectangle(ceil(bounds.left).toInt(), ceil(bounds.top).toInt(),
        (floor(bounds.right) - ceil(bounds.left)).toInt().coerceAtLeast(0),
        (floor(bounds.bottom) - ceil(bounds.top)).toInt().coerceAtLeast(0))
    val clipped = viewport.intersection(content) ?: return ScreenRectangle.empty()
    return if (outer == null) clipped else clipped.intersection(outer) ?: ScreenRectangle.empty()
}
