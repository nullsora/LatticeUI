package com.nullsora.latticeui.client.modules

import com.mojang.blaze3d.systems.RenderSystem
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.client.rendering.UiSurface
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
internal class GuiModuleRenderTarget(private val host: GuiGraphics) : ModuleRenderTarget {
    override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) = scoped(bounds, false, draw)
    override fun tooltip(draw: (() -> GuiGraphics) -> Unit) = scoped(null, true, draw)

    private fun scoped(bounds: UiRect?, tooltip: Boolean, draw: (() -> GuiGraphics) -> Unit) {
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
            UiLayers.place(local.pose(), if (tooltip) UiSurface.TOOLTIP else UiSurface.MODULE,
                if (tooltip) NativeUiPath.TOOLTIP else NativeUiPath.NONE)
            if (bounds != null) local.pose().translate(bounds.left.toFloat(), bounds.top.toFloat(), 0f)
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

/** A failed state restoration is not an ordinary provider failure; never continue a corrupted frame. */
internal class ModuleRenderRestoreFailure(cause: Throwable) : RuntimeException(cause)
