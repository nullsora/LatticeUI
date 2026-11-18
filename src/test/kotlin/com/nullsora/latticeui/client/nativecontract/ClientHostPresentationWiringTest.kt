package com.nullsora.latticeui.client.nativecontract

import com.nullsora.latticeui.client.support.readCompiledClass
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode

/** Compilation wiring supplement only: does not execute a woven Screen or GPU. */
class ClientHostPresentationWiringTest {
    private val prefix = "com/nullsora/latticeui/"

    @Test fun `real hosts supply their kind and shared overlay uses the live protection setting`() {
        val backpack = attachmentArguments("LatticeInventoryScreen", "init")
        assertTrue(backpack.filterIsInstance<FieldInsnNode>().any {
            it.owner == prefix + "api/LayoutKind" && it.name == "BACKPACK"
        }, "The actual backpack attachment must supply BACKPACK rather than a geometry-only default")
        val arguments = attachmentArguments("SharedOverlayHost", "attachModuleContent")
        assertTrue(callbackCalls(arguments).any {
            it.owner == prefix + "protection/ScreenProtectionSession" && it.name == "getEnabled"
        }, "The actual attachment needs the live protection getter, not a copied flag or unconditional host presence")
        assertTrue(arguments.filterIsInstance<FieldInsnNode>().any {
            it.owner == prefix + "api/LayoutKind" && it.name == "SHARED_OVERLAY"
        })
    }

    private fun callbackCalls(arguments: List<AbstractInsnNode>): List<MethodInsnNode> {
        val lambdas = arguments.filterIsInstance<InvokeDynamicInsnNode>().flatMap { it.bsmArgs.filterIsInstance<Handle>() }
            .flatMap { handle -> readCompiledClass(handle.owner).methods.filter { it.name == handle.name && it.desc == handle.desc } }
        val references = arguments.filterIsInstance<TypeInsnNode>().filter {
            it.opcode == Opcodes.NEW && it.desc.startsWith(prefix) && '$' in it.desc
        }.flatMap { readCompiledClass(it.desc).methods.filter { method -> method.name == "invoke" } }
        return (lambdas + references).flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
    }

    private fun attachmentArguments(host: String, method: String): List<AbstractInsnNode> {
        val instructions = readCompiledClass(prefix + "client/host/$host").methods.single { it.name == method }.instructions.toArray().toList()
        val call = instructions.withIndex().single { (_, node) -> node is MethodInsnNode &&
            node.owner == prefix + "client/extensions/geometry/HostGeometryAccess" && node.name.startsWith("attach") }.index
        val publication = instructions.take(call).indexOfLast {
            it is TypeInsnNode && it.opcode == Opcodes.NEW && it.desc == prefix + "client/host/HostAreaPublication"
        }
        assertTrue(publication >= 0, "Presentation must share the existing publication's attachment, not create another lifetime")
        return instructions.subList(publication + 1, call)
    }
}
