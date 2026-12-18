package com.nullsora.latticeui.client.config

import com.google.gson.JsonParser
import com.nullsora.latticeui.client.support.readCompiledClass
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode

/** Compiled production wiring contracts, not a claim of woven input or GPU execution. */
class ConfigScreenWiringTest {
    private val client = "com/nullsora/latticeui/client/"
    private val nativeConfig = "net/neoforged/neoforge/client/gui/ConfigurationScreen"
    private val defaults = client + "config/ModuleDefaultsScreen"
    private val fields = client + "config/ModuleDefaultsEntryScreen"
    private val editor = client + "storage/layout/ModuleDefaultsStore\$Editor"

    private fun reachable(node: ClassNode, start: String): List<MethodNode> {
        val pending = ArrayDeque<String>().apply { add(start) }
        val seen = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            if (!seen.add(name)) continue
            for (method in node.methods.filter { it.name == name }) {
                method.instructions.filterIsInstance<MethodInsnNode>().filter { it.owner == node.name }.forEach { pending.add(it.name) }
                method.instructions.filterIsInstance<InvokeDynamicInsnNode>().flatMap { it.bsmArgs.filterIsInstance<Handle>() }
                    .filter { it.owner == node.name }.forEach { pending.add(it.name) }
            }
        }
        return node.methods.filter { it.name in seen }
    }

    @Test fun `registered native config factory supplies an extensible section factory rather than the defaults only constructor`() {
        val registration = readCompiledClass(client + "LatticeUIConfigScreen")
        val route = reachable(registration, "clientSetup")
        val calls = route.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(route.flatMap { it.instructions.filterIsInstance<LdcInsnNode>() }.any {
            (it.cst as? Type)?.internalName == "net/neoforged/neoforge/client/gui/IConfigScreenFactory"
        })
        assertTrue(calls.any { it.name == "registerExtensionPoint" }, "Actual IConfigScreenFactory registration remains in client setup")
        assertTrue(calls.any { it.owner == nativeConfig && it.name == "<init>" && it.desc.contains("QuadFunction") },
            "The real registered ConfigurationScreen must supply the section factory that exposes module defaults")
    }

    @Test fun `only the CLIENT branch replaces the native section and its synthetic button opens the defaults editor`() {
        val registration = readCompiledClass(client + "LatticeUIConfigScreen")
        val section = registration.methods.single { it.name == "createSection" }
        val instructions = section.instructions.toList()
        val clientGuard = instructions.indexOfFirst { it is FieldInsnNode && it.owner == "net/neoforged/fml/config/ModConfig\$Type" && it.name == "CLIENT" }
        assertTrue(clientGuard >= 0)
        val branch = instructions.drop(clientGuard + 1).filterIsInstance<JumpInsnNode>().first()
        val nativeNew = instructions.indexOfFirst { it is TypeInsnNode && it.opcode == Opcodes.NEW && it.desc == "$nativeConfig\$ConfigurationSectionScreen" }
        val customNew = instructions.indexOfFirst { it is TypeInsnNode && it.opcode == Opcodes.NEW && it.desc == client + "LatticeUIConfigScreen\$ClientSection" }
        assertTrue(customNew > clientGuard && nativeNew > customNew && instructions.indexOf(branch.label) in (customNew + 1)..nativeNew,
            "Non-CLIENT types must keep the default section; top-level native loaded/MP/LAN restrictions are not replaced")
        val custom = readCompiledClass(client + "LatticeUIConfigScreen\$ClientSection")
        assertEquals("$nativeConfig\$ConfigurationSectionScreen", custom.superName)
        val buttonRoute = reachable(custom, "createSyntheticValues")
        val calls = buttonRoute.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(calls.any { it.owner == "net/minecraft/client/gui/components/Button" && it.name == "builder" })
        assertTrue(calls.any { it.owner == defaults && it.name == "<init>" })
        val body = custom.methods.single { it.name == "createSyntheticValues" }.instructions.filter { it.opcode >= 0 }
        val element = body.indexOfFirst { it is MethodInsnNode && it.owner.endsWith("\$Element") && it.name == "<init>" }
        assertTrue(element > 0 && body[element - 1].opcode == Opcodes.ICONST_0, "Synthetic navigation is not an undoable TOML value")
    }

    @Test fun `list and fields use the installed registry and only explicit Save reaches Editor save`() {
        val list = readCompiledClass(defaults)
        val entry = readCompiledClass(fields)
        assertEquals("net/minecraft/client/gui/screens/options/OptionsSubScreen", list.superName)
        assertEquals(list.superName, entry.superName)
        val listCalls = list.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(listCalls.any { it.owner == "com/nullsora/latticeui/api/ModuleRegistries" && it.name == "snapshot" })
        assertTrue(listCalls.any { it.owner == "com/nullsora/latticeui/api/ModuleRegistry" && it.name == "getTypes" })
        assertTrue(listCalls.any { it.owner == "com/nullsora/latticeui/shared/catalog/ModuleType" && it.name == "getAllowedKinds" })
        assertTrue(list.methods.single { it.name == "<init>" }.tryCatchBlocks.any { it.type == "java/lang/Exception" },
            "Unreadable or unsafe files leave a localized error screen, not a crash or overwrite")
        assertTrue(list.methods.single { it.name == "<init>" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.name.startsWith("openEditor") })
        assertTrue(list.methods.single { it.name == "openEntry" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.owner == editor && it.name.startsWith("entry") })
        val save = entry.methods.single { it.name == "saveDraft" }
        assertTrue(save.instructions.filterIsInstance<MethodInsnNode>().any { it.owner == editor && it.name.startsWith("save") })
        assertTrue(save.instructions.filterIsInstance<FieldInsnNode>().any { it.owner == fields && it.name == "draft" })
        assertTrue(reachable(entry, "addFooter").any { it.name == "saveDraft" }, "The real Save button must reach the file editor")
        assertTrue(reachable(entry, "addFooter").any { it.name == "onClose" }, "The real Cancel button must take the discard route")
        val cancelCalls = reachable(entry, "onClose").flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(cancelCalls.any { it.owner == "net/minecraft/client/Minecraft" && it.name == "setScreen" })
        assertFalse(cancelCalls.any { it.owner == editor && it.name.startsWith("save") })
        for (node in listOf(list, entry)) {
            assertFalse(node.methods.filter { it.name in setOf("render", "renderBackground", "init", "resize") }
                .flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
                .any { it.owner == editor || it.name.startsWith("openEditor") }, "No disk IO in render/init/resize")
            assertFalse(node.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
                .any { it.owner == client + "ClientModuleDefaults" }, "Editing cannot mutate or reload the startup snapshot")
        }
        val notices = save.instructions.filterIsInstance<LdcInsnNode>().mapNotNull { it.cst as? String }
        assertTrue(notices.containsAll(listOf("invalid", "conflict", "save_failed")), "Failures stay distinct and preserve the field page")
    }

    @Test fun `all scalar widgets preserve declared strings and exact numeric literals and use real variant sizing`() {
        val entry = readCompiledClass(fields)
        val options = entry.methods.single { it.name == "addOptions" }
        val kinds = options.instructions.filterIsInstance<TypeInsnNode>().map { it.desc }
        assertTrue(client + "rendering/ModuleTitleSwitch" in kinds)
        for (kind in listOf("BooleanSetting", "IntSetting", "DecimalSetting", "StringSetting", "EnumSetting")) {
            assertTrue("com/nullsora/latticeui/api/$kind" in kinds, "Missing schema widget: $kind")
        }
        val calls = entry.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(calls.any { it.owner == "com/nullsora/latticeui/api/StringSetting" && it.name == "getMaxLength" },
            "String widgets must use the declared maximum up to 4096, not native config's 192-character limit")
        assertTrue(calls.any { it.owner == "com/google/gson/internal/LazilyParsedNumber" && it.name == "<init>" })
        assertTrue(calls.any { it.owner == "com/google/gson/JsonPrimitive" && it.name == "<init>" && it.desc == "(Ljava/lang/String;)V" },
            "Malformed numeric text remains a rejected draft, never a silent canonical fallback")
        assertFalse(calls.any { it.name in setOf("getAsDouble", "parseDouble", "toDouble") }, "No pre-validation numeric rounding")
        assertTrue(calls.any { it.name.startsWith("sizeForSwitch") }, "Variant switch uses actual footprint rules")
    }

    @Test fun `both languages contain every defaults editor label and outcome without relying on provider translations`() {
        val suffixes = listOf("title", "edit", "restart", "saved", "read_failed", "invalid", "conflict", "save_failed",
            "module_kind", "module_id", "kind.backpack", "kind.shared_overlay", "variant", "variant_hint", "title_display", "width", "height",
            "size_fixed", "size_range", "anchor", "offset_x", "offset_y", "order", "integer_range", "decimal_range", "string_limit",
            "present", "flags_hint", "carried_flags", "true", "false", "save", "cancel", "back", "reload")
        for (language in listOf("en_us", "zh_cn")) {
            val lang = javaClass.getResourceAsStream("/assets/latticeui/lang/$language.json")!!.reader().use { JsonParser.parseReader(it).asJsonObject }
            for (key in listOf("autoHideTaskbar", "autoHideTaskbar.tooltip"))
                assertTrue(lang["latticeui.configuration.$key"]?.asString?.isNotBlank() == true, "$language missing $key")
            for (suffix in suffixes) assertTrue(lang["latticeui.configuration.defaults.$suffix"]?.asString?.isNotBlank() == true, "$language missing $suffix")
        }
    }
}
