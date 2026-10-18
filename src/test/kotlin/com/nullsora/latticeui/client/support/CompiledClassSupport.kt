package com.nullsora.latticeui.client.nativecontract

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode

private object CompiledClasses

internal fun readCompiledClass(name: String): ClassNode = ClassNode().also { node ->
    requireNotNull(CompiledClasses::class.java.classLoader.getResourceAsStream("$name.class")) { name }.use {
        ClassReader(it).accept(node, 0)
    }
}
