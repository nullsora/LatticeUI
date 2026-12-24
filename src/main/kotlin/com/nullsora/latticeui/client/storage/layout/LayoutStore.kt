package com.nullsora.latticeui.client.storage.layout
import com.nullsora.latticeui.layout.CarriedContainerPosition
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.MAX_LAYOUT_MODULES
import com.nullsora.latticeui.layout.ModulePresentation
import com.nullsora.latticeui.layout.ModuleInstance
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.DisplayPreference
import com.nullsora.latticeui.layout.PositionPools
import com.nullsora.latticeui.layout.positionCapacity
import com.nullsora.latticeui.layout.SavedModule
import com.nullsora.latticeui.layout.WindowOrder
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.carried.validShape
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.supports
import com.nullsora.latticeui.shared.layout.LayoutScope

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.nullsora.latticeui.api.*
import com.mojang.logging.LogUtils
import net.minecraft.resources.ResourceLocation
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Clock
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

enum class LayoutWarning(val translationKey: String) {
    CORRUPT_DEFAULTS("screen.latticeui.layout.corrupt_defaults"),
    RECOVERED_BACKUP("screen.latticeui.layout.recovered_backup"),
    READ_ONLY("screen.latticeui.layout.read_only"),
    READ_ONLY_BACKUP("screen.latticeui.layout.read_only_backup"),
    SAVE_FAILED("screen.latticeui.layout.save_failed"),
    EXTERNAL_CHANGE("screen.latticeui.layout.external_change"),
}

sealed interface LayoutTransferResult {
    data class Exported(val path: Path, val moduleCount: Int, val omittedTypeIds: List<String> = emptyList()) : LayoutTransferResult
    data class Imported(val importedCount: Int, val ignoredCount: Int, val ignoredTypeIds: List<String>) : LayoutTransferResult
    data class Failed(val reason: LayoutTransferFailure) : LayoutTransferResult
}

enum class LayoutTransferFailure {
    NO_SESSION, BUSY, CURSOR_NOT_EMPTY, GESTURE_ACTIVE, READ_ONLY, SOURCE_UNAVAILABLE, FILE_MISSING, INVALID_DATA, UNSUPPORTED_FORMAT, IO_ERROR, SAVE_FAILED,
}

/** One client-side store, with one loaded session per opened layout. No reads or writes on render/resize. */
class LayoutStore(
    private val directory: Path,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val registry: ModuleRegistry = ModuleRegistries.snapshot(),
    private val measurement: com.nullsora.latticeui.layout.LayoutMeasurementPolicy = com.nullsora.latticeui.layout.LayoutMeasurementPolicy.NONE,
    private val defaults: com.nullsora.latticeui.layout.ModuleDefaults = com.nullsora.latticeui.layout.ModuleDefaults.AUTHOR,
) {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val logger = LogUtils.getLogger()
    private val opened = mutableMapOf<LayoutSession, OpenedLayout>()
    private val presentations = mutableMapOf<LayoutSession, OpenedPresentations>()

    fun warning(session: LayoutSession): LayoutWarning? = presentations[session]?.warning ?: opened[session]?.warning

    /** Memory-only directory refresh. Dormant raw records use the same strict decoder on recovery. */
    internal fun refreshAvailableTypes(session: LayoutSession, types: List<ModuleType>): Boolean {
        val loaded = opened[session] ?: return false
        val effective = types.mapNotNull { registry.find(it.definition.id) }.distinct().filter { loaded.kind in it.allowedKinds }
        val changed = session.refreshAvailableTypes(effective) { record ->
            try {
                val bytes = gson.toJson(encode(listOf(record), loaded.kind, session.nextSavedInstanceNumber)).toByteArray(Charsets.UTF_8)
                decode(bytes, loaded.kind, effective).modules.single()
            } catch (_: Exception) { null } // Invalid recovery stays dormant; never substitute defaults.
        }
        // Rehydrating a dormant definition creates a new runtime object, not a new saved instance.
        if (changed) loaded.instances = loaded.instances.mapValues { (id, previous) ->
            val current = session.instanceById(id)
            if (previous == null || current == null) current else previous
        }
        loaded.availableTypes = effective
        return changed
    }

    internal fun carriedContainerPresentations(session: LayoutSession): List<CarriedGroupPresentation> =
        presentations[session]?.baseline?.toList() ?: emptyList()

    internal fun recentlyClosed(session: LayoutSession, type: ModuleType): ModulePresentation? =
        presentations[session]?.recentlyClosed?.get(type.stableId)?.forType(type)

    /** Keep the restoration catalog and a one-shot close independent, even when sharing a file. */
    internal fun saveRecentlyClosed(
        session: LayoutSession,
        type: ModuleType,
        preference: ModulePresentation?,
        records: List<CarriedGroupPresentation> = carriedContainerPresentations(session),
        commitLayout: Boolean = false,
    ): Boolean {
        val loaded = presentations[session] ?: return false
        require(preference == null || preference.type == type)
        val closed = loaded.recentlyClosed.toMutableMap()
        if (preference == null) closed.remove(type.stableId)
        else closed[type.stableId] = preference.preference()
        return savePresentations(session, records, acceptUnchanged = true, recentlyClosed = closed,
            clearUnavailableGroups = false, base = if (commitLayout) baseCandidate(session) else null)
    }

    /** Only committed display preferences; this API cannot create a module or grant access. */
    internal fun saveCarriedContainerPresentations(session: LayoutSession, records: List<CarriedGroupPresentation>): Boolean =
        savePresentations(session, records, acceptUnchanged = false)

    private fun savePresentations(
        session: LayoutSession,
        records: List<CarriedGroupPresentation>,
        acceptUnchanged: Boolean,
        recentlyClosed: Map<String, DisplayPreference> = presentations[session]?.recentlyClosed.orEmpty(),
        clearUnavailableGroups: Boolean = records.isEmpty(),
        base: BaseCandidate? = null,
        clearDormantGroups: Boolean = false,
    ): Boolean {
        val loaded = presentations[session] ?: return false
        val minimized = base?.minimized ?: loaded.minimized
        val windows = base?.windows ?: loaded.windows
        val clearingUnavailable = clearUnavailableGroups && loaded.hasUnavailableAddresses
        val dormant = if (clearDormantGroups) emptyList() else loaded.dormantGroups
        val unchanged = records == loaded.baseline && recentlyClosed == loaded.recentlyClosed && !clearingUnavailable &&
            dormant == loaded.dormantGroups && minimized == loaded.minimized && windows == loaded.windows && !loaded.stale
        if (!loaded.writable || !acceptUnchanged && unchanged) return false
        var temporary: Path? = null
        var committed = false
        try {
            val document = encodePresentations(records, recentlyClosed, minimized, windows, loaded.kind)
            // A change to closed preferences alone must not drop temporarily unknown restore addresses.
            if (records == loaded.baseline && dormant == loaded.dormantGroups && loaded.hasUnavailableAddresses && !clearingUnavailable) {
                document.add("groups", JsonParser.parseString(loaded.source!!.toString(Charsets.UTF_8)).asJsonObject.getAsJsonArray("groups"))
            } else {
                appendDormantGroups(document.getAsJsonArray("groups"), records, dormant)
            }
            val bytes = gson.toJson(document).toByteArray(Charsets.UTF_8)
            val validated = decodePresentations(bytes, loaded.kind)
            require(validated.groups == records && validated.recentlyClosed == recentlyClosed &&
                validated.minimized == minimized && validated.windows == windows) { "Invalid presentation records" }
            require(safeTransferPath(loaded.file)) { "Unsafe presentation path" }
            Files.createDirectories(directory)
            require(safeTransferPath(loaded.file)) { "Unsafe presentation path" }
            val lock = loaded.file.resolveSibling("${loaded.file.fileName}.lock")
            require(safeTransferPath(lock)) { "Unsafe presentation lock" }
            require(!Files.exists(lock, LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS)) { "Unsafe presentation lock" }
            FileChannel.open(lock, setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use { channel ->
                channel.lock().use {
                    val current = if (Files.exists(loaded.file, LinkOption.NOFOLLOW_LINKS)) readPresentations(loaded.file) else null
                    if (!byteArraysEqual(current, loaded.source)) {
                        loaded.writable = false
                        loaded.warning = LayoutWarning.EXTERNAL_CHANGE
                        return false
                    }
                    require(current == null || Files.isWritable(loaded.file)) { "Read-only presentation file" }
                    // Reset/import is also a disk clear, not just an empty in-memory projection.
                    if (acceptUnchanged && unchanged && current != null) {
                        if (base != null && !save(session, base)) return false
                        loaded.warning = null
                        committed = true
                        return true
                    }
                    temporary = Files.createTempFile(directory, ".latticeui-presentation-", ".tmp")
                    Files.write(temporary, bytes)
                    // A rejected base save must not erase or replace local preferences.
                    val rollback = if (base != null && current != null)
                        Files.createTempFile(directory, ".latticeui-presentation-rollback-", ".tmp") else null
                    var presentationWritten = false
                    var layoutSaved = false
                    try {
                        if (rollback != null) Files.write(rollback, current!!)
                        replace(temporary!!, loaded.file)
                        presentationWritten = true
                        layoutSaved = base == null || save(session, base)
                        if (!layoutSaved) return false
                        loaded.source = bytes
                        loaded.baseline = validated.groups
                        loaded.minimized = validated.minimized
                        loaded.windows = validated.windows
                        loaded.stale = false
                        loaded.recentlyClosed = validated.recentlyClosed
                        loaded.hasUnavailableAddresses = validated.hasUnavailableAddresses
                        loaded.dormantGroups = validated.dormantGroups
                        session.reserveMinimizedOrder(validated.lastGroupOrder)
                        loaded.warning = null
                        committed = true
                    } finally {
                        if (presentationWritten && !layoutSaved) {
                            if (rollback == null) Files.deleteIfExists(loaded.file)
                            else replace(rollback, loaded.file)
                        }
                        rollback?.let { Files.deleteIfExists(it) }
                    }
                }
            }
            return true
        } catch (exception: Exception) {
            if (committed) {
                logger.warn("LatticeUI presentations saved, but closing file resources failed", exception)
                return true
            }
            loaded.warning = LayoutWarning.SAVE_FAILED
            logger.warn("Could not save LatticeUI presentations {}; original preserved", loaded.file, exception)
            return false
        } finally {
            temporary?.let { try { Files.deleteIfExists(it) } catch (_: IOException) { } }
        }
    }

    fun clearCarriedContainerPresentations(session: LayoutSession): Boolean =
        savePresentations(session, emptyList(), acceptUnchanged = false, clearDormantGroups = true)

    /** Explicit edit result, including a verified already-saved presentation. */
    internal fun saveCarriedContainerPresentationsEdit(session: LayoutSession, records: List<CarriedGroupPresentation>): Boolean =
        savePresentations(session, records, acceptUnchanged = true)

    /** Base layouts remain shared. Local restoration and closed presentation preferences are player-isolated. */
    fun presentationPath(scope: LayoutScope, playerId: UUID, kind: LayoutKind = LayoutKind.BACKPACK): Path {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("${scope.type}:${scope.identity}:$playerId".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        // Development formats are not migrated and must not lock out current preferences.
        return directory.resolve("restore-groups-v$PRESENTATION_VERSION-$hash-${kind.fileId}.json")
    }

    /** Sharing is restricted to direct children of this fixed directory. */
    val exportDirectory: Path get() = directory.resolveSibling("exports")

    /** A filename preview; the actual export path is returned by exportLayout (and may gain a collision suffix). */
    fun exportPath(session: LayoutSession): Path? = opened[session]?.let { exportDirectory.resolve(exportFileName()) }

    /** List every selectable file; a silent scan cap would make some exports impossible to import. */
    fun listTransferFiles(): List<String> = try {
        if (!safeTransferPath(exportDirectory) || !Files.isDirectory(exportDirectory, LinkOption.NOFOLLOW_LINKS)) {
            emptyList()
        } else {
            val names = mutableListOf<String>()
            Files.newDirectoryStream(exportDirectory).use { entries ->
                for (file in entries) {
                    val name = file.fileName.toString()
                    if (validTransferName(name) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) names.add(name)
                }
            }
            names.sorted()
        }
    } catch (exception: DirectoryIteratorException) {
        logger.warn("Could not iterate LatticeUI exports", exception)
        emptyList()
    } catch (exception: IOException) {
        logger.warn("Could not list LatticeUI exports", exception)
        emptyList()
    } catch (exception: SecurityException) {
        logger.warn("Could not access LatticeUI exports", exception)
        emptyList()
    }

    fun exportLayout(session: LayoutSession): LayoutTransferResult {
        val layout = opened[session] ?: return LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION)
        if (layout.warning == LayoutWarning.CORRUPT_DEFAULTS || layout.warning == LayoutWarning.READ_ONLY) {
            // The in-memory defaults are not the player's saved layout. Never silently replace
            // a good share with them; an actually loaded backup may still be exported.
            return LayoutTransferResult.Failed(LayoutTransferFailure.SOURCE_UNAVAILABLE)
        }
        val baseName = exportFileName().removeSuffix(".json")
        try {
            val records = session.savedModules()
            val modules = records.filter { record ->
                record.instanceId !in session.dormantModuleTypeIds && layout.availableTypes.any { it.stableId == record.typeId }
            }
            // Re-encode from the whitelisted fields, not any raw record from local loading.
            // Dense ranks omit even the gaps left by carried, dormant or closed windows.
            val stack = modules.sortedBy { session.windowOrder(it.instanceId).stack }
                .mapIndexed { index, module -> module.instanceId to index + 1 }.toMap()
            val clean = modules.map { module ->
                module.copy(original = null, initialStack = stack.getValue(module.instanceId),
                    alwaysOnTop = session.windowOrder(module.instanceId).alwaysOnTop)
            }
            val bytes = gson.toJson(encode(clean, layout.kind, session.nextSavedInstanceNumber, sharing = true)).toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_FILE_BYTES) { "Transfer output exceeds file limit" }
            decodeTransfer(bytes, layout.kind, layout.availableTypes)
            require(safeTransferPath(exportDirectory)) { "Unsafe transfer path" }
            Files.createDirectories(exportDirectory)
            require(safeTransferPath(exportDirectory)) { "Unsafe transfer path" }
            for (suffix in 0..MAX_EXPORT_COLLISIONS) {
                val name = if (suffix == 0) "$baseName.json" else "$baseName-$suffix.json"
                val file = exportDirectory.resolve(name)
                var created = false
                try {
                    // CREATE_NEW claims the name across clients before writing; move() without
                    // REPLACE_EXISTING can still replace another client's file on Unix.
                    FileChannel.open(file, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use { channel ->
                        created = true
                        val content = ByteBuffer.wrap(bytes)
                        while (content.hasRemaining()) channel.write(content)
                    }
                    return LayoutTransferResult.Exported(file, clean.size,
                        records.filterNot { it in modules }.map { it.typeId }.distinct())
                } catch (_: FileAlreadyExistsException) {
                    // Includes a pre-existing symlink: never follow or replace it.
                } catch (exception: Exception) {
                    if (created) try { Files.deleteIfExists(file) } catch (cleanup: IOException) { exception.addSuppressed(cleanup) }
                    throw exception
                }
            }
            throw IOException("No unused LatticeUI export filename available")
        } catch (exception: Exception) {
            logger.warn("Could not export LatticeUI layout in {}", exportDirectory, exception)
            return LayoutTransferResult.Failed(LayoutTransferFailure.IO_ERROR)
        }
    }

    private fun exportFileName(): String = "export-${EXPORT_TIMESTAMP.format(clock.instant().atZone(clock.zone))}.json"

    /** Validated records only; the session coordinator applies or restores live instances. */
    internal fun readImport(session: LayoutSession, fileName: String): PreparedLayoutImport {
        val layout = opened[session] ?: return PreparedLayoutImport.Failed(LayoutTransferFailure.NO_SESSION)
        if (!layout.writable) return PreparedLayoutImport.Failed(LayoutTransferFailure.READ_ONLY)
        if (!validTransferName(fileName)) return PreparedLayoutImport.Failed(LayoutTransferFailure.INVALID_DATA)
        val file = exportDirectory.resolve(fileName)
        if (!safeTransferPath(file)) return PreparedLayoutImport.Failed(LayoutTransferFailure.INVALID_DATA)
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return PreparedLayoutImport.Failed(LayoutTransferFailure.FILE_MISSING)
        val imported = try {
            decodeTransfer(readBounded(file), layout.kind, layout.availableTypes)
        } catch (exception: UnsupportedLayoutException) {
            return PreparedLayoutImport.Failed(LayoutTransferFailure.UNSUPPORTED_FORMAT)
        } catch (exception: CharacterCodingException) {
            logger.warn("Invalid UTF-8 in LatticeUI transfer {}", file, exception)
            return PreparedLayoutImport.Failed(LayoutTransferFailure.INVALID_DATA)
        } catch (exception: IOException) {
            logger.warn("Could not read LatticeUI transfer {}", file, exception)
            return PreparedLayoutImport.Failed(LayoutTransferFailure.IO_ERROR)
        } catch (exception: Exception) {
            logger.warn("Invalid LatticeUI transfer {}", file, exception)
            return PreparedLayoutImport.Failed(LayoutTransferFailure.INVALID_DATA)
        }
        val selected = imported.modules.filter { record ->
            layout.availableTypes.any { it.stableId == record.typeId && !it.isCarried } }
        val ignored = imported.modules.filterNot { it in selected }.map { it.typeId }.distinct()
        return PreparedLayoutImport.Ready(selected, imported.nextInstanceNumber, imported.modules.size - selected.size, ignored)
    }

    /** Joint file transaction: locks, backups, conflict checks, atomic replace and recovery
     * remain together, independently of who owns the active editing session. */
    internal fun commitReplacement(session: LayoutSession, records: List<CarriedGroupPresentation> = emptyList()): Boolean {
        if (session !in opened) return false
        val base = baseCandidate(session, replacing = true)
        val loaded = presentations[session] ?: return save(session, base)
        if (!savePresentations(session, records, acceptUnchanged = true, recentlyClosed = emptyMap(),
                clearUnavailableGroups = true, base = base, clearDormantGroups = true))
            return false
        loaded.resetRevision = session.restoreResetRevision
        return true
    }

    fun path(scope: LayoutScope, kind: LayoutKind): Path {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("${scope.type}:${scope.identity}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return directory.resolve("${scope.type}-$hash-${kind.fileId}.json")
    }

    fun open(
        scope: LayoutScope,
        kind: LayoutKind,
        availableTypes: List<ModuleType> = registry.types,
        playerId: UUID? = null,
    ): LayoutSession {
        val effectiveTypes = availableTypes.filter { kind in it.allowedKinds }
        val file = path(scope, kind)
        val session = LayoutSession(kind, effectiveTypes, measurement, defaults)
        var writable = true
        var warning: LayoutWarning? = null
        var archivePrimary = false
        var source: ByteArray? = null
        var keys = emptyMap<String, UUID>()
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                source = readBounded(file)
                val layout = decode(source, kind, effectiveTypes)
                session.loadSaved(layout.modules, layout.nextInstanceNumber)
                session.loadPositionPools(layout.pools)
                keys = layout.keys
            } catch (exception: UnsupportedLayoutException) {
                writable = false
                warning = LayoutWarning.READ_ONLY
                logger.warn("LatticeUI layout {} is unsupported; original preserved read-only", file, exception)
            } catch (exception: Exception) {
                if (source == null) {
                    // Unreadable, oversized, non-regular or symlink: don't attempt to archive or replace it.
                    writable = false
                    warning = LayoutWarning.READ_ONLY
                } else {
                    archivePrimary = true
                    warning = LayoutWarning.CORRUPT_DEFAULTS
                }
                val backup = file.resolveSibling("${file.fileName}.bak")
                if (Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        val recovered = decode(readBounded(backup), kind, effectiveTypes)
                        session.loadSaved(recovered.modules, recovered.nextInstanceNumber)
                        session.loadPositionPools(recovered.pools)
                        keys = recovered.keys
                        warning = if (writable) LayoutWarning.RECOVERED_BACKUP else LayoutWarning.READ_ONLY_BACKUP
                    } catch (backupException: Exception) {
                        logger.warn("LatticeUI backup {} is unavailable; editing defaults instead", backup, backupException)
                    }
                }
                logger.warn("LatticeUI layout {} cannot be loaded; original preserved", file, exception)
            }
        }
        val modules = session.savedModules()
        val types = modules.associate { it.instanceId to it.typeId }
        opened[session] = OpenedLayout(file, kind, effectiveTypes, modules, session.nextSavedInstanceNumber, source,
            writable, archivePrimary, warning, session.positionPools, keys, keys.keys.associateWith(session::instanceById))
        if (playerId != null) {
            val presentationFile = presentationPath(scope, playerId, kind)
            val loaded = OpenedPresentations(presentationFile, kind)
            presentations[session] = loaded
            try {
                require(safeTransferPath(presentationFile)) { "Unsafe presentation path" }
                if (Files.exists(presentationFile, LinkOption.NOFOLLOW_LINKS)) {
                    loaded.source = readPresentations(presentationFile)
                    val decoded = decodePresentations(loaded.source!!, kind)
                    loaded.dormantGroups = decoded.dormantGroups
                    loaded.baseline = decoded.groups
                    loaded.recentlyClosed = decoded.recentlyClosed
                    loaded.hasUnavailableAddresses = decoded.hasUnavailableAddresses
                    // A source catalog can be restored much later than the ordinary modules.
                    session.reserveMinimizedOrder(decoded.lastGroupOrder)
                    loaded.windows = decoded.windows.filter { (id, record) ->
                        record.key == keys[id] && record.type == types[id]
                    }
                    session.loadWindowOrders(loaded.windows.mapValues { it.value.order }, decoded.carriedWindows)
                    loaded.minimized = decoded.minimized.filter { (id, record) ->
                        record.key == keys[id] && record.type == types[id] && session.applyMinimized(id, record.order)
                    }
                    loaded.stale = loaded.minimized.size != decoded.minimized.size || loaded.windows.size != decoded.windows.size
                    // Read-only is a write restriction, not proof that a close preference is absent.
                    loaded.writable = try { Files.isWritable(presentationFile) } catch (_: SecurityException) { false }
                    if (!loaded.writable) loaded.warning = LayoutWarning.READ_ONLY
                }
            } catch (exception: Exception) {
                // Unlike ordinary layout recovery, a bad restore cache is never archived/replaced.
                loaded.baseline = emptyList()
                loaded.recentlyClosed = emptyMap()
                loaded.writable = false
                loaded.warning = LayoutWarning.READ_ONLY
                logger.warn("LatticeUI presentations {} unavailable; original preserved", presentationFile, exception)
            }
        }
        return session
    }

    private fun readPresentations(file: Path): ByteArray {
        require(safeTransferPath(file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { "Unsafe presentation file" }
        require(Files.size(file) <= MAX_PRESENTATION_BYTES) { "Presentation file too large" }
        return readBounded(file, MAX_PRESENTATION_BYTES.toLong())
    }

    private fun encodePresentations(
        records: List<CarriedGroupPresentation>,
        recentlyClosed: Map<String, DisplayPreference>,
        minimized: Map<String, MinimizedModule>,
        windows: Map<String, LocalWindow>,
        kind: LayoutKind,
    ): JsonObject = JsonObject().apply {
        addProperty("version", PRESENTATION_VERSION)
        addProperty("kind", kind.fileId)
        add("windows", JsonObject().apply {
            windows.forEach { (id, record) ->
                add(id, encodeWindow(record.order).apply {
                    addProperty("type", record.type)
                    addProperty("key", record.key.toString())
                })
            }
        })
        add("minimized", JsonObject().apply {
            minimized.forEach { (id, record) ->
                add(id, JsonObject().apply {
                    addProperty("type", record.type)
                    addProperty("key", record.key.toString())
                    addProperty("order", record.order)
                })
            }
        })
        add("groups", JsonArray().also { array -> records.forEach { record ->
            array.add(JsonObject().apply {
                add("sources", JsonArray().apply { record.sources.forEach { add(encodeSourceAddress(it)) } })
                add("selectedSource", encodeSourceAddress(record.selectedSource))
                addProperty("type", record.presentation.type.stableId)
                addProperty("anchor", record.presentation.position.anchor.name)
                addProperty("gridX", record.presentation.position.gridOffset.x)
                addProperty("gridY", record.presentation.position.gridOffset.y)
                addProperty("variant", record.presentation.variantId)
                addProperty("titleDisplay", record.presentation.titleDisplay.id)
                addProperty("width", record.presentation.size.width)
                addProperty("height", record.presentation.size.height)
                addProperty("minimizedOrder", record.minimizedOrder)
                record.presentation.window?.let { add("window", encodeWindow(it)) }
            })
        } })
        add("recentlyClosed", JsonArray().also { array -> recentlyClosed.forEach { (typeId, record) ->
            array.add(encodePreference(record).apply { addProperty("type", typeId) })
        } })
    }

    private fun encodeWindow(order: WindowOrder) = JsonObject().apply {
        addProperty("stack", order.stack)
        addProperty("taskbar", order.taskbar)
        addProperty("alwaysOnTop", order.alwaysOnTop)
    }

    private fun JsonObject.windowOrder(): WindowOrder {
        fun rank(field: String): Long {
            val number = getAsJsonPrimitive(field)
            require(number.isNumber && number.asString.matches(INTEGER))
            return number.asString.toLong().also { require(it in 1L..Long.MAX_VALUE / 2) }
        }
        return WindowOrder(rank("stack"), rank("taskbar"), boolean("alwaysOnTop"))
    }

    private fun encodePreference(record: DisplayPreference) = JsonObject().apply {
        addProperty("anchor", record.position.anchor.name)
        addProperty("gridX", record.position.gridOffset.x)
        addProperty("gridY", record.position.gridOffset.y)
        addProperty("width", record.size.width)
        addProperty("height", record.size.height)
        addProperty("variant", record.variantId)
        addProperty("titleDisplay", record.titleDisplay.id)
    }

    // Preserve unavailable extension preferences. The planner checks current display support.
    private fun JsonObject.displayPreference(): DisplayPreference {
        val variant = string("variant")
        require(variant.matches(TYPE_ID))
        val size = ModuleSize(int("width"), int("height"))
        require(size.width in 1..MAX_SIZE && size.height in 1..MAX_SIZE)
        return DisplayPreference(presentationPosition(), size, variant, titleDisplay())
    }

    private fun decodePresentations(bytes: ByteArray, kind: LayoutKind): DecodedPresentations {
        require(bytes.size <= MAX_PRESENTATION_BYTES)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require(nestingWithinLimit(text))
        val root = JsonParser.parseString(text).asJsonObject
        require(root.keySet() == setOf("version", "kind", "groups", "recentlyClosed", "minimized", "windows"))
        require(root.int("version") == PRESENTATION_VERSION && root.string("kind") == kind.fileId)
        val orders = hashSetOf<Long>()
        fun JsonObject.order(field: String, minimum: Long): Long {
            val number = getAsJsonPrimitive(field)
            require(number.isNumber && number.asString.matches(INTEGER))
            val order = number.asString.toLong()
            require(order in minimum until Long.MAX_VALUE && (order == 0L || orders.add(order)))
            return order
        }
        val windowEntries = root.getAsJsonObject("windows")
        require(windowEntries.size() <= MAX_MODULES)
        val windows = windowEntries.entrySet().associate { (id, element) ->
            val record = element.asJsonObject
            require(id.matches(INSTANCE_ID) && record.keySet() == WINDOW_FIELDS + setOf("type", "key"))
            val typeId = record.string("type")
            require(typeId.matches(TYPE_ID) && registry.types.none { it.stableId == typeId && it.isCarried })
            id to LocalWindow(typeId, UUID.fromString(record.string("key")), record.windowOrder())
        }
        val carriedWindows = mutableListOf<WindowOrder>()
        val minimizedEntries = root.getAsJsonObject("minimized")
        require(minimizedEntries.size() <= MAX_MODULES)
        val minimized = minimizedEntries.entrySet().associate { (id, element) ->
            val record = element.asJsonObject
            require(id.matches(INSTANCE_ID) && record.keySet() == setOf("type", "key", "order"))
            val typeId = record.string("type")
            require(typeId.matches(TYPE_ID) && registry.types.none { it.stableId == typeId && it.isCarried })
            id to MinimizedModule(typeId, UUID.fromString(record.string("key")), record.order("order", 1L))
        }
        val entries = root.getAsJsonArray("groups")
        require(entries.size() <= MAX_PRESENTATION_GROUPS)
        val seenSources = mutableSetOf<SourceAddress>()
        val singletonTypes = mutableSetOf<ModuleType>()
        val dormantGroups = mutableListOf<DormantPresentationGroup>()
        var hasUnavailableAddresses = false
        var lastGroupOrder = 0L
        val groups = entries.mapNotNull { element ->
            val record = element.asJsonObject
            require(record.keySet() == GROUP_FIELDS || record.keySet() == GROUP_FIELDS + "window")
            val window = record.getAsJsonObject("window")?.let {
                require(it.keySet() == WINDOW_FIELDS)
                it.windowOrder().also(carriedWindows::add)
            }
            val order = record.order("minimizedOrder", 0L)
            lastGroupOrder = maxOf(lastGroupOrder, order)
            val members = record.getAsJsonArray("sources")
            require(members.size() in 1..MAX_CARRIED_TAB_PAGES)
            val sources = members.map { decodeSourceAddress(it.asJsonObject) }
            val typeId = record.string("type")
            require(typeId.matches(TYPE_ID))
            val variant = record.string("variant")
            require(variant.matches(TYPE_ID))
            val titleDisplay = record.titleDisplay()
            val size = ModuleSize(record.int("width"), record.int("height"))
            require(size.width in 1..MAX_SIZE && size.height in 1..MAX_SIZE)
            val position = record.presentationPosition()
            val selected = decodeSourceAddress(record.getAsJsonObject("selectedSource"))
            require(sources.distinct().size == sources.size && selected in sources &&
                (sources.size == 1 || titleDisplay == ModuleTitleDisplay.ALWAYS))
            val type = registry.types.firstOrNull { it.stableId == typeId }
            if (type == null) {
                require(':' in typeId)
                dormantGroups += DormantPresentationGroup(record.deepCopy(), sources, selected)
                return@mapNotNull null
            }
            require(type.isCarried && type.supports(kind, variant, size))
            require(type.supports(titleDisplay))
            val group = CarriedGroupPresentation(sources, selected,
                CarriedContainerPresentation(type, position, variant, titleDisplay, size, window), order)
            require(group.validShape())
            // A well-formed address can still be unavailable. Keep the other pages and
            // their order without inferring a new binding for the missing address.
            val retained = group.retaining(CarriedLocations::isKnown)
            if (retained != group) hasUnavailableAddresses = true
            if (retained != group && ':' in typeId)
                dormantGroups += DormantPresentationGroup(record.deepCopy(), sources, selected, retained)
            if (retained == null) return@mapNotNull null
            require(retained.sources.all(seenSources::add))
            if (type.singleton) require(singletonTypes.add(type))
            retained
        }
        val closed = root.getAsJsonArray("recentlyClosed")
        val recentlyClosed = buildMap {
            for (element in closed) {
                val record = element.asJsonObject
                require(record.keySet() == CLOSED_FIELDS)
                val typeId = record.string("type")
                require(typeId.matches(TYPE_ID))
                require(put(typeId, record.displayPreference()) == null)
            }
        }
        return DecodedPresentations(groups, recentlyClosed, hasUnavailableAddresses, dormantGroups, minimized, lastGroupOrder,
            windows, carriedWindows)
    }

    /** An uninstalled module or location provider cannot place pages, but unrelated edits must
     * not erase its records. Retain the organization of an unchanged projected subset in-place. */
    private fun appendDormantGroups(
        output: JsonArray, active: List<CarriedGroupPresentation>, dormant: List<DormantPresentationGroup>,
    ) {
        val claimed = active.flatMapTo(hashSetOf()) { it.sources }
        for (entry in dormant) {
            val subset = entry.projected
            val unavailable = entry.sources.filterNot { (subset != null && it in subset.sources) || it in claimed }
            if (unavailable.isEmpty()) continue
            val activeIndex = if (subset == null) -1 else active.indexOf(subset)
            val members = if (activeIndex >= 0) entry.sources.filter { it in unavailable || it in subset!!.sources } else unavailable
            val selected = entry.sources.drop(entry.sources.indexOf(entry.selected)).firstOrNull { it in members } ?: members.last()
            val encoded = entry.record.deepCopy().apply {
                add("sources", JsonArray().apply { members.forEach { add(encodeSourceAddress(it)) } })
                add("selectedSource", encodeSourceAddress(selected))
                // Splitting off dormant pages must not duplicate the live group's taskbar order.
                if (activeIndex < 0 && subset != null) {
                    addProperty("minimizedOrder", 0L)
                    remove("window")
                }
            }
            if (activeIndex < 0) output.add(encoded) else output.set(activeIndex, encoded)
            claimed.addAll(unavailable)
        }
    }

    private fun JsonObject.presentationPosition(): CarriedContainerPosition {
        val x = int("gridX")
        val y = int("gridY")
        require(x in -MAX_OFFSET..MAX_OFFSET && y in -MAX_OFFSET..MAX_OFFSET)
        return CarriedContainerPosition(LayoutAnchor.valueOf(string("anchor")), GridOffset(x, y))
    }

    private fun JsonObject.titleDisplay(): ModuleTitleDisplay {
        val id = string("titleDisplay")
        return ModuleTitleDisplay.entries.single { it.id == id }
    }

    private fun encodeSourceAddress(source: SourceAddress): JsonObject = JsonObject().apply {
        addProperty("domain", source.domain.toString())
        addProperty("position", source.position)
        addProperty("qualifier", source.qualifier)
    }

    private fun decodeSourceAddress(raw: JsonObject): SourceAddress {
        require(raw.keySet() == setOf("domain", "position", "qualifier"))
        val domain = raw.string("domain")
        val id = requireNotNull(ResourceLocation.tryParse(domain))
        require(id.toString() == domain)
        return SourceAddress(id, raw.int("position"), raw.string("qualifier")).also { require(it.validShape()) }
    }

    /** Call after session.close() on screen removal; returns false for unchanged or protected layouts. */
    fun saveIfChanged(session: LayoutSession): Boolean {
        val loaded = presentations[session]
        return if (loaded != null && loaded.resetRevision != session.restoreResetRevision) commitReplacement(session)
        else saveLayout(session, acceptUnchanged = false)
    }

    /** Verify even unchanged explicit edits. Ordinary geometry edits need no player-file IO,
     * but a taskbar change must commit its instance keys and any new position together. */
    fun saveEdit(session: LayoutSession): Boolean = saveLayout(session)

    internal fun saveLayout(session: LayoutSession, records: List<CarriedGroupPresentation>? = null,
        acceptUnchanged: Boolean = true): Boolean {
        if (session !in opened) return false
        val base = baseCandidate(session)
        val loaded = presentations[session]
        if (loaded == null) return records == null && (acceptUnchanged || !base.unchanged) && save(session, base)
        if (records != null || loaded.minimized != base.minimized || loaded.windows != base.windows || loaded.stale) {
            return savePresentations(session, records ?: loaded.baseline, acceptUnchanged = true,
                clearUnavailableGroups = records?.isEmpty() == true, base = base)
        }
        return (acceptUnchanged || !base.unchanged) && save(session, base)
    }

    internal fun tracks(session: LayoutSession) = session in opened
    internal fun hasPlayerRecords(session: LayoutSession) = session in presentations
    internal fun writable(session: LayoutSession) = opened[session]?.writable == true

    /** Candidate bytes only. This never mutates or publishes the live instance's settings. */
    internal fun saveSettings(session: LayoutSession, id: String, candidate: ModuleSettings): Boolean =
        session in opened && save(session, baseCandidate(session, settingsOverride = id to candidate))

    /** A textual ID can be reused by an import or an exhausted instance allocator. Local keys
     * identify the lifetime, not the label, and only advance after the base file is replaced. */
    private fun baseCandidate(session: LayoutSession, replacing: Boolean = false,
        settingsOverride: Pair<String, ModuleSettings>? = null): BaseCandidate {
        val openedLayout = opened.getValue(session)
        val modules = session.savedModules().map { record ->
            if (record.instanceId == settingsOverride?.first) record.copy(settings = settingsOverride.second) else record
        }
        val instances = modules.associate { it.instanceId to session.instanceById(it.instanceId) }
        val keys = instances.mapValues { (id, instance) ->
            openedLayout.keys[id]?.takeIf { !replacing && instance === openedLayout.instances[id] } ?: UUID.randomUUID()
        }
        val dormant = if (instances.containsValue(null)) session.checkpoint().dormantMinimizedOrders else emptyMap()
        val minimized = buildMap {
            for (module in modules) {
                val id = module.instanceId
                val order = instances[id]?.minimizedOrder ?: dormant[id] ?: continue
                if (order > 0) put(id, MinimizedModule(module.typeId, keys.getValue(id), order))
            }
        }
        // Do not manufacture a player file for an untouched shared layout.
        val customized = modules.withIndex().any { (index, module) ->
            val rank = index + 1L
            session.windowOrder(module.instanceId) != WindowOrder(module.initialStack?.toLong() ?: rank, rank, module.alwaysOnTop)
        }
        val windows = if (!customized) emptyMap() else modules.associate { module ->
            val id = module.instanceId
            id to LocalWindow(module.typeId, keys.getValue(id), session.windowOrder(id))
        }
        val pools = session.positionPools
        val unchanged = !replacing && (openedLayout.keys.isEmpty() || keys == openedLayout.keys) &&
            modules == openedLayout.baseline && session.nextSavedInstanceNumber == openedLayout.baselineNextNumber &&
            pools == openedLayout.baselinePools
        return BaseCandidate(modules, pools, instances, keys, minimized, windows, unchanged)
    }

    private fun save(session: LayoutSession, base: BaseCandidate): Boolean {
        val openedLayout = opened[session] ?: return false
        if (!openedLayout.writable) return false
        val modules = base.modules
        val pools = base.pools
        val file = openedLayout.file
        var temporary: Path? = null
        var committed = false
        try {
            Files.createDirectories(directory)
            val bytes = gson.toJson(encode(modules, openedLayout.kind, session.nextSavedInstanceNumber, pools,
                keys = base.keys)).toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_FILE_BYTES) { "Layout output exceeds file limit" }
            decode(bytes, openedLayout.kind, openedLayout.availableTypes, session.dormantModuleTypeIds.keys)

            // A per-layout OS file lock serializes compare, backup and replacement across clients.
            // Byte comparison alone has a race; it is only the conflict check *under* this lock.
            val lockPath = file.resolveSibling("${file.fileName}.lock")
            require(!Files.isSymbolicLink(lockPath)) { "Unsafe layout lock" }
            FileChannel.open(lockPath, setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use { channel ->
                channel.lock().use {
                    val current = if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) readBounded(file) else null
                    if (!byteArraysEqual(current, openedLayout.source)) {
                        logger.warn("LatticeUI layout {} changed outside this session; saving disabled", file)
                        openedLayout.writable = false
                        openedLayout.warning = LayoutWarning.EXTERNAL_CHANGE
                        return false
                    }
                    require(current == null || Files.isWritable(file)) { "Read-only layout file" }
                    if (base.unchanged && base.keys == openedLayout.keys && current != null && !openedLayout.archivePrimary) {
                        openedLayout.warning = null
                        return true
                    }
                    temporary = Files.createTempFile(directory, ".latticeui-", ".tmp")
                    Files.write(temporary, bytes)
                    if (current != null) {
                        if (openedLayout.archivePrimary) {
                            archiveCorrupt(file, current)
                        } else {
                            // Never replace a good .bak with the broken primary during recovery.
                            val backup = file.resolveSibling("${file.fileName}.bak")
                            require(!Files.isSymbolicLink(backup)) { "Unsafe layout backup" }
                            var backupTemp: Path? = null
                            try {
                                backupTemp = Files.createTempFile(directory, ".latticeui-backup-", ".tmp")
                                Files.write(backupTemp, current)
                                replace(backupTemp, backup)
                            } finally {
                                backupTemp?.let { Files.deleteIfExists(it) }
                            }
                        }
                    }
                    replace(temporary!!, file)
                    committed = true
                    openedLayout.source = bytes
                    openedLayout.baseline = modules
                    openedLayout.baselineNextNumber = session.nextSavedInstanceNumber
                    openedLayout.baselinePools = pools
                    openedLayout.keys = base.keys
                    openedLayout.instances = base.instances
                    openedLayout.archivePrimary = false
                    openedLayout.warning = null
                    return true
                }
            }
        } catch (exception: Exception) {
            if (committed) {
                // A lock/channel close can fail after the atomic replacement. The new layout is
                // already on disk and the baseline has advanced; do not roll back the live import.
                logger.warn("LatticeUI layout {} was saved, but closing its file resources failed", file, exception)
                return true
            }
            openedLayout.warning = LayoutWarning.SAVE_FAILED
            logger.warn("Could not save LatticeUI layout {}; previous layout preserved", file, exception)
            return false
        } finally {
            temporary?.let { try { Files.deleteIfExists(it) } catch (_: IOException) { } }
        }
    }

    private fun archiveCorrupt(file: Path, bytes: ByteArray) {
        val first = file.resolveSibling("${file.fileName}.corrupt")
        val destination = if (!Files.exists(first, LinkOption.NOFOLLOW_LINKS)) first else
            file.resolveSibling("${file.fileName}.corrupt-${UUID.randomUUID()}")
        var temp: Path? = null
        try {
            temp = Files.createTempFile(directory, ".latticeui-corrupt-", ".tmp")
            Files.write(temp, bytes)
            try {
                Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, destination)
            }
        } finally {
            temp?.let { Files.deleteIfExists(it) }
        }
    }

    private fun readBounded(file: Path, maxBytes: Long = MAX_FILE_BYTES): ByteArray {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { "Unsafe layout file" }
        Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
            require(channel.size() <= maxBytes) { "Layout file is too large" }
            val output = ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(8192)
            while (channel.read(buffer) != -1) {
                buffer.flip()
                require(output.size().toLong() + buffer.remaining() <= maxBytes) { "Layout file grew too large" }
                output.write(buffer.array(), 0, buffer.remaining())
                buffer.clear()
            }
            return output.toByteArray()
        }
    }

    private fun encode(
        modules: List<SavedModule>, kind: LayoutKind, nextInstanceNumber: Int,
        pools: PositionPools? = null,
        sharing: Boolean = false,
        keys: Map<String, UUID> = emptyMap(),
    ): JsonObject = JsonObject().apply {
        addProperty("version", VERSION)
        addProperty("kind", kind.fileId)
        addProperty("nextInstanceNumber", nextInstanceNumber)
        val array = JsonArray()
        for (module in modules) {
            array.add(module.original?.deepCopy() ?: JsonObject().apply {
                addProperty("type", module.typeId)
                addProperty("instanceId", module.instanceId)
                addProperty("gridX", module.offset.x)
                addProperty("gridY", module.offset.y)
                addProperty("anchor", module.anchor.name)
                addProperty("width", module.size.width)
                addProperty("height", module.size.height)
                module.variantId?.let { addProperty("variant", it) }
                module.titleDisplay?.let { addProperty("titleDisplay", it.id) }
                module.initialStack?.let { addProperty("initialStack", it) }
                if (sharing || module.alwaysOnTop) addProperty("alwaysOnTop", module.alwaysOnTop)
                module.settings?.takeIf { it.schema.keys.isNotEmpty() || it.schema.version != 1 }?.let { settings ->
                    addProperty("schemaVersion", settings.schema.version)
                    add("settings", JsonObject().apply {
                        settings.values.forEach { (id, value) ->
                            if (sharing && settings.schema.keys.single { it.id == id }.sharing != SettingSharing.SHARED_DISPLAY) return@forEach
                            when (value) {
                                is String -> addProperty(id, value)
                                is Boolean -> addProperty(id, value)
                                is Number -> addProperty(id, value)
                            }
                        }
                    })
                }
            })
        }
        add("modules", array)
        if (!sharing && keys.isNotEmpty()) add("instanceKeys", JsonObject().apply {
            keys.forEach { (id, key) -> addProperty(id, key.toString()) }
        })
        // Only the local file includes location history; transfer files never carry it.
        if (pools != null) add("carriedPositions", JsonObject().apply {
            pools.forEach { (typeId, entries) ->
                add(typeId, JsonArray().apply { entries.forEach { add(encodePreference(it)) } })
            }
        })
    }

    private fun decode(
        bytes: ByteArray,
        kind: LayoutKind,
        availableTypes: List<ModuleType>,
        dormantInstanceIds: Set<String> = emptySet(),
    ): LoadedLayout {
        // Strict UTF-8 rather than silently replacing invalid bytes in a recoverable file.
        require(bytes.size <= MAX_FILE_BYTES) { "Layout file is too large" }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require(nestingWithinLimit(text)) { "Layout nesting is too deep" }
        val root = JsonParser.parseString(text).asJsonObject
        if (root.int("version") != VERSION || root.string("kind") != kind.fileId) {
            throw UnsupportedLayoutException()
        }
        val array = root.get("modules")?.asJsonArray ?: error("Missing modules")
        require(array.size() <= MAX_MODULES) { "Too many modules" }
        val ids = mutableSetOf<String>()
        val singletonTypes = mutableSetOf<String>()
        val modules = array.map { element ->
            val raw = element.asJsonObject
            val typeId = raw.string("type")
            val id = raw.string("instanceId")
            require(typeId.matches(TYPE_ID) && id.matches(INSTANCE_ID) && ids.add(id)) { "Invalid or duplicate module ID" }
            val size = ModuleSize(raw.int("width"), raw.int("height"))
            require(size.width in 1..MAX_SIZE && size.height in 1..MAX_SIZE) { "Invalid module size" }
            val offset = GridOffset(raw.int("gridX"), raw.int("gridY"))
            require(offset.x in -MAX_OFFSET..MAX_OFFSET && offset.y in -MAX_OFFSET..MAX_OFFSET) { "Invalid grid offset" }
            val anchor = LayoutAnchor.valueOf(raw.string("anchor"))
            val type = availableTypes.firstOrNull { it.stableId == typeId && id !in dormantInstanceIds }
            // Unavailable definitions are opaque. Preserve their local JSON or skip them on
            // transfer; only modules we can instantiate may constrain a variant's representation.
            var variantId: String? = null
            var titleDisplay: ModuleTitleDisplay? = null
            if (type != null) {
                variantId = if (raw.has("variant")) raw.string("variant").also { id ->
                    require(id.matches(TYPE_ID)) { "Invalid module variant ID" }
                } else null
                require(type.supports(kind, variantId, size)) { "Unsupported module variant or size" }
                if (raw.has("titleDisplay")) {
                    titleDisplay = raw.titleDisplay()
                    require(type.supports(titleDisplay)) { "Unsupported module title display" }
                }
                require(!type.singleton || singletonTypes.add(typeId)) { "Duplicate singleton module" }
            }
            SavedModule(typeId, id, offset, anchor, size, variantId = variantId,
                original = if (type == null) raw.deepCopy() else null,
                settings = type?.let { decodeSettings(raw, it.definition.settings) }, titleDisplay = titleDisplay,
                initialStack = if (type != null && raw.has("initialStack"))
                    raw.int("initialStack").also { require(it in 1..MAX_MODULES) } else null,
                alwaysOnTop = type != null && raw.has("alwaysOnTop") && raw.boolean("alwaysOnTop"))
        }
        val minimum = modules.mapNotNull { it.instanceId.substringAfterLast('-').toIntOrNull()?.takeIf { number -> number > 0 } }
            .maxOrNull()?.let { if (it == Int.MAX_VALUE) Int.MAX_VALUE else it + 1 } ?: 1
        val nextNumber = root.get("nextInstanceNumber")?.let {
            root.int("nextInstanceNumber").also { number -> require(number >= minimum) { "Invalid instance allocator" } }
        }
        val pools = root.get("carriedPositions")?.asJsonObject?.entrySet()?.associate { (typeId, raw) ->
            require(typeId.matches(TYPE_ID))
            val entries = raw.asJsonArray
            require(entries.size() in 1..positionCapacity(typeId)) { "Invalid position preference count" }
            val seen = mutableSetOf<CarriedContainerPosition>()
            typeId to entries.map { element ->
                val record = element.asJsonObject
                require(record.keySet() == PREFERENCE_FIELDS)
                record.displayPreference().also { require(seen.add(it.position)) { "Duplicate position preference" } }
            }
        }.orEmpty()
        val keys = root.getAsJsonObject("instanceKeys")?.let { raw ->
            require(raw.size() <= MAX_MODULES)
            raw.keySet().filter { it in ids }.associateWith { UUID.fromString(raw.string(it)) }
                .also { require(it.values.distinct().size == it.size) }
        }.orEmpty()
        return LoadedLayout(modules, nextNumber, pools, keys)
    }

    /** Transfer files have no extension fields; local save files retain their older dormant raw records. */
    private fun decodeTransfer(bytes: ByteArray, kind: LayoutKind, availableTypes: List<ModuleType>): LoadedLayout {
        val decoded = decode(bytes, kind, availableTypes)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        val root = JsonParser.parseString(text).asJsonObject
        require(root.keySet().all { it in TRANSFER_ROOT_FIELDS }) { "Unexpected transfer field" }
        root.getAsJsonArray("modules").forEach { element ->
            val module = element.asJsonObject
            // A missing definition may have its own settings in a shared file. It is skipped,
            // never instantiated or retained; only installed definitions need settings validation.
            if (availableTypes.any { it.stableId == module.string("type") }) {
                require(module.keySet().all { it in TRANSFER_MODULE_FIELDS }) { "Unexpected module field" }
                val schema = availableTypes.single { it.stableId == module.string("type") }.definition.settings
                module.getAsJsonObject("settings")?.keySet()?.forEach { id ->
                    require(schema.keys.any { it.id == id && it.sharing == SettingSharing.SHARED_DISPLAY }) {
                        "Non-shared setting $id in transfer"
                    }
                }
            }
        }
        return decoded
    }

    private fun decodeSettings(raw: JsonObject, schema: SettingsSchema): ModuleSettings {
        if (!raw.has("settings") && !raw.has("schemaVersion")) {
            require(schema.keys.isEmpty() && schema.version == 1) { "Missing settings schema" }
            return schema.defaults
        }
        val version = raw.int("schemaVersion")
        if (version != schema.version) throw UnsupportedLayoutException()
        val values = raw.getAsJsonObject("settings") ?: error("Missing settings")
        val decoded = values.entrySet().associate { (id, element) ->
            val key = schema.keys.firstOrNull { it.id == id } ?: error("Unknown setting $id")
            val value = element as? JsonPrimitive ?: error("Invalid setting $id")
            val scalar: Any = when (key) {
                is StringSetting, is EnumSetting -> { require(value.isString); value.asString }
                is BooleanSetting -> { require(value.isBoolean); value.asBoolean }
                is IntSetting -> { require(value.isNumber && value.asString.matches(INTEGER)); value.asString.toInt() }
                is DecimalSetting -> { require(value.isNumber); value.asDouble }
            }
            id to scalar
        }
        val result = schema.validate(version, decoded)
        require(result is SettingsValidation.Valid) { "Invalid module settings: $result" }
        return result.settings
    }

    private fun safeTransferPath(file: Path): Boolean {
        var current: Path? = file.toAbsolutePath()
        while (current != null) {
            if (Files.isSymbolicLink(current)) return false
            current = current.parent
        }
        return true
    }

    private fun validTransferName(name: String): Boolean = name.isNotEmpty() && name.length <= MAX_FILENAME_LENGTH &&
        name != "." && name != ".." && !name.any { it == '/' || it == '\\' || it.isISOControl() } &&
        runCatching { exportDirectory.resolve(name).normalize().parent == exportDirectory.normalize() }.getOrDefault(false)

    /** Scan before Gson's recursive DOM parser or JsonObject.deepCopy sees untrusted nesting. */
    private fun nestingWithinLimit(text: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in text) {
            if (quoted) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> quoted = false
                }
            } else when (char) {
                '"' -> quoted = true
                '{', '[' -> if (++depth > MAX_DEPTH) return false
                '}', ']' -> if (--depth < 0) return false
            }
        }
        return depth == 0 && !quoted
    }

    private fun JsonObject.string(field: String): String {
        val value = get(field) as? JsonPrimitive ?: error("Missing $field")
        require(value.isString) { "Invalid $field" }
        return value.asString
    }

    private fun JsonObject.int(field: String): Int {
        val value = get(field) as? JsonPrimitive ?: error("Missing $field")
        return value.strictInt(field)
    }

    private fun JsonObject.boolean(field: String): Boolean {
        val value = get(field) as? JsonPrimitive ?: error("Missing $field")
        require(value.isBoolean) { "Invalid $field" }
        return value.asBoolean
    }

    private fun JsonPrimitive.strictInt(field: String): Int {
        require(isNumber && asString.matches(INTEGER)) { "Invalid $field" }
        return asString.toIntOrNull() ?: error("Out of range $field")
    }

    private fun replace(source: Path, destination: Path) {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun byteArraysEqual(a: ByteArray?, b: ByteArray?): Boolean =
        if (a == null || b == null) a == null && b == null else a.contentEquals(b)

    private data class OpenedLayout(
        val file: Path,
        val kind: LayoutKind,
        var availableTypes: List<ModuleType>,
        var baseline: List<SavedModule>,
        var baselineNextNumber: Int,
        var source: ByteArray?,
        var writable: Boolean,
        var archivePrimary: Boolean,
        var warning: LayoutWarning?,
        var baselinePools: PositionPools,
        var keys: Map<String, UUID>,
        var instances: Map<String, ModuleInstance?>,
    )

    private data class MinimizedModule(val type: String, val key: UUID, val order: Long)
    private data class LocalWindow(val type: String, val key: UUID, val order: WindowOrder)

    private data class BaseCandidate(
        val modules: List<SavedModule>, val pools: PositionPools, val instances: Map<String, ModuleInstance?>,
        val keys: Map<String, UUID>, val minimized: Map<String, MinimizedModule>,
        val windows: Map<String, LocalWindow>, val unchanged: Boolean,
    )

    private data class OpenedPresentations(
        val file: Path,
        val kind: LayoutKind,
        var baseline: List<CarriedGroupPresentation> = emptyList(),
        var recentlyClosed: Map<String, DisplayPreference> = emptyMap(),
        var source: ByteArray? = null,
        var hasUnavailableAddresses: Boolean = false,
        var dormantGroups: List<DormantPresentationGroup> = emptyList(),
        var writable: Boolean = true,
        var warning: LayoutWarning? = null,
        var resetRevision: Long = 0L,
        var minimized: Map<String, MinimizedModule> = emptyMap(),
        var windows: Map<String, LocalWindow> = emptyMap(),
        var stale: Boolean = false,
    )

    private data class DecodedPresentations(val groups: List<CarriedGroupPresentation>,
        val recentlyClosed: Map<String, DisplayPreference>, val hasUnavailableAddresses: Boolean,
        val dormantGroups: List<DormantPresentationGroup>,
        val minimized: Map<String, MinimizedModule>, val lastGroupOrder: Long,
        val windows: Map<String, LocalWindow>, val carriedWindows: List<WindowOrder>)

    private data class DormantPresentationGroup(val record: JsonObject, val sources: List<SourceAddress>,
        val selected: SourceAddress, val projected: CarriedGroupPresentation? = null)

    private data class LoadedLayout(
        val modules: List<SavedModule>, val nextInstanceNumber: Int?, val pools: PositionPools, val keys: Map<String, UUID>,
    )

    private class UnsupportedLayoutException : IllegalArgumentException("Unsupported version or layout kind")

    private companion object {
        const val VERSION = 1
        const val PRESENTATION_VERSION = 7
        const val MAX_PRESENTATION_GROUPS = 128
        const val MAX_MODULES = MAX_LAYOUT_MODULES
        const val MAX_FILE_BYTES = 4L * 1024 * 1024
        const val MAX_PRESENTATION_BYTES = 512 * 1024
        const val MAX_DEPTH = 64
        const val MAX_FILENAME_LENGTH = 255
        const val MAX_EXPORT_COLLISIONS = 10_000
        const val MAX_SIZE = 4096
        const val MAX_OFFSET = 1_000_000
        val INTEGER = Regex("-?(0|[1-9][0-9]*)")
        val TYPE_ID = Regex("(?=.{1,128}$)([a-z0-9_.:-]+|[a-z0-9_.-]+:[a-z0-9_./-]+)")
        val INSTANCE_ID = Regex("[A-Za-z0-9_.:-]{1,128}")
        val TRANSFER_ROOT_FIELDS = setOf("version", "kind", "nextInstanceNumber", "modules")
        val PREFERENCE_FIELDS = setOf("anchor", "gridX", "gridY", "width", "height", "variant", "titleDisplay")
        val TRANSFER_MODULE_FIELDS = setOf("type", "instanceId", "gridX", "gridY", "anchor", "width", "height", "variant", "titleDisplay", "schemaVersion", "settings", "initialStack", "alwaysOnTop")
        val WINDOW_FIELDS = setOf("stack", "taskbar", "alwaysOnTop")
        val CLOSED_FIELDS = PREFERENCE_FIELDS + "type"
        val GROUP_FIELDS = CLOSED_FIELDS + setOf("sources", "selectedSource", "minimizedOrder")
        val EXPORT_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss-SSS")
    }
}
