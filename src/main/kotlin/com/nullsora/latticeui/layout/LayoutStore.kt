package com.nullsora.latticeui.layout

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.nullsora.latticeui.api.*
import com.mojang.logging.LogUtils
import net.minecraft.client.multiplayer.resolver.ServerAddress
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

enum class LayoutKind(val fileId: String) {
    BACKPACK("backpack"),
    SHARED_OVERLAY("shared_overlay"),
}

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

/** An environment identity, never a player-controlled path component. Dimensions are intentionally absent. */
class LayoutScope private constructor(val type: String, val identity: String) {
    override fun equals(other: Any?): Boolean =
        other is LayoutScope && type == other.type && identity == other.identity

    override fun hashCode(): Int = 31 * type.hashCode() + identity.hashCode()

    companion object {
        fun singleplayer(worldRoot: Path): LayoutScope {
            val canonical = try {
                worldRoot.toRealPath().toString()
            } catch (_: IOException) {
                worldRoot.toAbsolutePath().normalize().toString()
            }
            return LayoutScope("singleplayer", canonical.replace('\\', '/').let {
                if (System.getProperty("os.name").startsWith("Windows")) it.lowercase(Locale.ROOT) else it
            })
        }

        fun multiplayer(address: String): LayoutScope {
            require(ServerAddress.isValidAddress(address)) { "Invalid multiplayer address" }
            val parsed = ServerAddress.parseString(address)
            val host = parsed.host.lowercase(Locale.ROOT).trimEnd('.')
            require(host.isNotEmpty()) { "Missing multiplayer host" }
            // ServerData only provides an endpoint (including for Realms); a Realm ID is not
            // available here. Different resolved Realm endpoints stay separate, but an endpoint
            // reused by two Realms cannot be distinguished without a future Realm-ID integration.
            return LayoutScope("multiplayer", "$host:${parsed.port}")
        }
    }
}

/** Only this record crosses the disk boundary. Raw JSON is kept solely for unavailable definitions. */
internal data class SavedModule(
    val typeId: String,
    val instanceId: String,
    val offset: GridOffset,
    val anchor: LayoutAnchor,
    val size: ModuleSize,
    val hidden: Boolean,
    val variantId: String? = null,
    val original: JsonObject? = null,
    val settings: ModuleSettings? = null,
)

/** One client-side store, with one loaded session per opened layout. No reads or writes on render/resize. */
class LayoutStore(
    private val directory: Path,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val registry: ModuleRegistry = ModuleRegistries.snapshot(),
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
        loaded.availableTypes = effective
        return changed
    }

    fun carriedContainerPresentations(session: LayoutSession): List<CarriedContainerSourcePresentation> =
        presentations[session]?.baseline?.toList() ?: emptyList()

    /** Only committed display preferences; this API cannot create a module or grant access. */
    fun saveCarriedContainerPresentations(session: LayoutSession, records: List<CarriedContainerSourcePresentation>): Boolean =
        savePresentations(session, records, acceptUnchanged = false)

    private fun savePresentations(
        session: LayoutSession,
        records: List<CarriedContainerSourcePresentation>,
        acceptUnchanged: Boolean,
        commitLayout: (() -> Boolean)? = null,
    ): Boolean {
        val loaded = presentations[session] ?: return false
        if (!loaded.writable || (!acceptUnchanged && records == loaded.baseline)) return false
        var temporary: Path? = null
        var committed = false
        try {
            val bytes = gson.toJson(encodePresentations(records, loaded.kind)).toByteArray(Charsets.UTF_8)
            val validated = decodePresentations(bytes, loaded.kind) // The writer must produce reader-valid data.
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
                    if (acceptUnchanged && validated == loaded.baseline && current != null) {
                        if (commitLayout?.invoke() == false) return false
                        loaded.warning = null
                        loaded.resetRevision = session.restoreResetRevision
                        committed = true
                        return true
                    }
                    temporary = Files.createTempFile(directory, ".latticeui-presentation-", ".tmp")
                    Files.write(temporary, bytes)
                    // Keep the original under this same lock until the accompanying import
                    // succeeds. A rejected base save must not erase restoration preferences.
                    val rollback = if (commitLayout != null && current != null)
                        Files.createTempFile(directory, ".latticeui-presentation-rollback-", ".tmp") else null
                    var presentationWritten = false
                    var layoutSaved = false
                    try {
                        if (rollback != null) Files.write(rollback, current!!)
                        replace(temporary!!, loaded.file)
                        presentationWritten = true
                        layoutSaved = commitLayout?.invoke() != false
                        if (!layoutSaved) return false
                        loaded.source = bytes
                        loaded.baseline = validated
                        loaded.warning = null
                        // A post-reset save replaces the old intent too; close must not clear it later.
                        loaded.resetRevision = session.restoreResetRevision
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

    fun clearCarriedContainerPresentations(session: LayoutSession): Boolean = saveCarriedContainerPresentations(session, emptyList())

    /** Explicit edit result, including a verified already-saved presentation. */
    fun saveCarriedContainerPresentationsEdit(session: LayoutSession, records: List<CarriedContainerSourcePresentation>): Boolean =
        savePresentations(session, records, acceptUnchanged = true)

    /** Base layouts remain shared. Only restoration display preferences are player-isolated. */
    fun presentationPath(scope: LayoutScope, playerId: UUID, kind: LayoutKind = LayoutKind.BACKPACK): Path {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("${scope.type}:${scope.identity}:$playerId".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return directory.resolve("restore-$hash-${kind.fileId}.json")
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
            val clean = modules.map { it.copy(original = null) }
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

    /** Explicit reset commits base and source-display clearing as one edit boundary. */
    fun resetLayout(session: LayoutSession): Boolean {
        val layout = opened[session] ?: return false
        if (!layout.writable) return false
        val checkpoint = session.checkpoint()
        try {
            session.resetToDefaultLayout()
            val saved = if (presentations[session] != null) savePresentations(session, emptyList(), acceptUnchanged = true) {
                save(session, force = true)
            } else save(session, force = true)
            if (!saved) session.restore(checkpoint)
            return saved
        } catch (exception: Exception) {
            session.restore(checkpoint)
            logger.warn("Could not reset LatticeUI layout {}; original preserved", layout.file, exception)
            return false
        }
    }

    fun importLayout(session: LayoutSession, fileName: String): LayoutTransferResult {
        val layout = opened[session] ?: return LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION)
        if (!layout.writable) return LayoutTransferResult.Failed(LayoutTransferFailure.READ_ONLY)
        if (!validTransferName(fileName)) return LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA)
        val file = exportDirectory.resolve(fileName)
        if (!safeTransferPath(file)) return LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA)
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return LayoutTransferResult.Failed(LayoutTransferFailure.FILE_MISSING)
        val imported = try {
            decodeTransfer(readBounded(file), layout.kind, layout.availableTypes)
        } catch (exception: UnsupportedLayoutException) {
            return LayoutTransferResult.Failed(LayoutTransferFailure.UNSUPPORTED_FORMAT)
        } catch (exception: CharacterCodingException) {
            logger.warn("Invalid UTF-8 in LatticeUI transfer {}", file, exception)
            return LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA)
        } catch (exception: IOException) {
            logger.warn("Could not read LatticeUI transfer {}", file, exception)
            return LayoutTransferResult.Failed(LayoutTransferFailure.IO_ERROR)
        } catch (exception: Exception) {
            logger.warn("Invalid LatticeUI transfer {}", file, exception)
            return LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA)
        }
        val selected = imported.modules.filter { record -> ModuleType.entries.none { it.isCarried && it.stableId == record.typeId } &&
            layout.availableTypes.any { it.stableId == record.typeId } }
        val ignored = imported.modules.filterNot { it in selected }.map { it.typeId }.distinct()
        val checkpoint = session.checkpoint()
        try {
            session.loadSaved(selected, imported.nextInstanceNumber)
            session.clearCarriedContainerPositionHistory()
            session.markTransferred(checkpoint.revision)
            // An explicit import must verify the destination under the store's lock even if the
            // imported layout equals our baseline: another client could have changed the file.
            val saved = if (presentations[session] != null) savePresentations(session, emptyList(), acceptUnchanged = true) {
                save(session, force = true)
            } else save(session, force = true)
            if (!saved) {
                session.restore(checkpoint)
                return LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED)
            }
            return LayoutTransferResult.Imported(selected.size, imported.modules.size - selected.size, ignored)
        } catch (exception: Exception) {
            session.restore(checkpoint)
            logger.warn("Could not apply LatticeUI transfer {}", file, exception)
            return LayoutTransferResult.Failed(LayoutTransferFailure.SAVE_FAILED)
        }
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
        val session = LayoutSession(kind, effectiveTypes)
        var writable = true
        var warning: LayoutWarning? = null
        var archivePrimary = false
        var source: ByteArray? = null
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                source = readBounded(file)
                val layout = decode(source, kind, effectiveTypes)
                session.loadSaved(layout.modules, layout.nextInstanceNumber)
                session.loadShulkerPositions(layout.shulkerPositionHistory)
                session.loadEnderPosition(layout.enderPosition)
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
                        session.loadShulkerPositions(recovered.shulkerPositionHistory)
                        session.loadEnderPosition(recovered.enderPosition)
                        warning = if (writable) LayoutWarning.RECOVERED_BACKUP else LayoutWarning.READ_ONLY_BACKUP
                    } catch (backupException: Exception) {
                        logger.warn("LatticeUI backup {} is unavailable; editing defaults instead", backup, backupException)
                    }
                }
                logger.warn("LatticeUI layout {} cannot be loaded; original preserved", file, exception)
            }
        }
        opened[session] = OpenedLayout(file, kind, effectiveTypes, session.savedModules(), session.nextSavedInstanceNumber, source,
            writable, archivePrimary, warning, session.shulkerPositions, session.enderPosition)
        if (playerId != null) {
            val presentationFile = presentationPath(scope, playerId, kind)
            val loaded = OpenedPresentations(presentationFile, kind)
            presentations[session] = loaded
            try {
                require(safeTransferPath(presentationFile)) { "Unsafe presentation path" }
                if (Files.exists(presentationFile, LinkOption.NOFOLLOW_LINKS)) {
                    loaded.source = readPresentations(presentationFile)
                    loaded.baseline = decodePresentations(loaded.source!!, kind)
                    require(Files.isWritable(presentationFile)) { "Read-only presentation file" }
                }
            } catch (exception: Exception) {
                // Unlike ordinary layout recovery, a bad restore cache is never archived/replaced.
                loaded.baseline = emptyList()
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

    private fun encodePresentations(records: List<CarriedContainerSourcePresentation>, kind: LayoutKind): JsonObject = JsonObject().apply {
        addProperty("version", VERSION)
        addProperty("kind", kind.fileId)
        add("presentations", JsonArray().also { array -> records.forEach { record ->
            array.add(JsonObject().apply {
                addProperty("sourceInventoryIndex", record.sourceInventoryIndex)
                addProperty("type", record.presentation.type.stableId)
                addProperty("anchor", record.presentation.position.anchor.name)
                addProperty("gridX", record.presentation.position.gridOffset.x)
                addProperty("gridY", record.presentation.position.gridOffset.y)
                addProperty("variant", record.presentation.variantId)
            })
        } })
    }

    private fun decodePresentations(bytes: ByteArray, kind: LayoutKind): List<CarriedContainerSourcePresentation> {
        require(bytes.size <= MAX_PRESENTATION_BYTES)
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        require(nestingWithinLimit(text))
        val root = JsonParser.parseString(text).asJsonObject
        require(root.keySet() == setOf("version", "kind", "presentations"))
        require(root.int("version") == VERSION && root.string("kind") == kind.fileId)
        val entries = root.getAsJsonArray("presentations")
        require(entries.size() <= 36)
        val slots = mutableSetOf<Int>()
        var ender = false
        return entries.map { element ->
            val record = element.asJsonObject
            require(record.keySet() == setOf("sourceInventoryIndex", "type", "anchor", "gridX", "gridY", "variant"))
            val slot = record.int("sourceInventoryIndex")
            require(slot in 0..35 && slots.add(slot))
            val type = ModuleType.entries.single { it.stableId == record.string("type") && it.isCarried }
            if (type == ModuleType.CARRIED_ENDER) { require(!ender); ender = true }
            val variant = record.string("variant")
            require(type.variants.any { it.stableId == variant })
            val x = record.int("gridX")
            val y = record.int("gridY")
            require(x in -MAX_OFFSET..MAX_OFFSET && y in -MAX_OFFSET..MAX_OFFSET)
            CarriedContainerSourcePresentation(slot, CarriedContainerPresentation(type,
                CarriedContainerPosition(LayoutAnchor.valueOf(record.string("anchor")), GridOffset(x, y)), variant))
        }
    }

    /** Call after session.close() on screen removal; returns false for unchanged or protected layouts. */
    fun saveIfChanged(session: LayoutSession): Boolean {
        val loaded = presentations[session]
        val cleared = loaded != null && loaded.resetRevision != session.restoreResetRevision && saveResetPresentations(session)
        return save(session, force = false) || cleared
    }

    /** Explicit reset boundary only; ordinary module edits never touch the presentation file.
     * No IO without a pending reset, and a failed clear remains pending for a later retry. */
    fun saveResetPresentations(session: LayoutSession): Boolean {
        val loaded = presentations[session] ?: return true
        if (loaded.resetRevision == session.restoreResetRevision) return true
        return saveCarriedContainerPresentationsEdit(session, emptyList())
    }

    /**
     * For [LayoutSession.commitEdit]: true means saved or already saved, verified under the file
     * lock. Unlike close-save, this never clears or writes carried-container presentations.
     */
    fun saveEdit(session: LayoutSession): Boolean = save(session, force = true, acceptUnchanged = true)

    /** Core-owned commit port, bound to the exact live instance, not its reusable textual ID. */
    fun settingsPort(session: LayoutSession, instanceId: String): ModuleSettingsPort? {
        if (session !in opened || session.isClosed) return null
        val instance = session.instanceById(instanceId) ?: return null
        val ownerThread = Thread.currentThread()
        return object : ModuleSettingsPort {
            override fun snapshot(): ModuleSettingsSnapshot? =
                if (Thread.currentThread() === ownerThread && !session.isClosed && session.instanceById(instanceId) === instance)
                    ModuleSettingsSnapshot(instance.settings, instance.settingsRevision) else null

            override fun submit(expectedRevision: Long, schemaVersion: Int, values: Map<String, *>): SettingsCommitResult {
                fun rejected(reason: SettingsFailure) = SettingsCommitResult.Rejected(SettingsError(reason))
                if (Thread.currentThread() !== ownerThread) return rejected(SettingsFailure.WRONG_THREAD)
                if (session.isClosed || session.instanceById(instanceId) !== instance || instance.settingsRevision != expectedRevision ||
                    instance.settingsRevision == Long.MAX_VALUE) return rejected(SettingsFailure.STALE_INSTANCE)
                if (opened[session]?.writable != true) return rejected(SettingsFailure.READ_ONLY)
                val validation = instance.type.definition.settings.validate(schemaVersion, values)
                if (validation is SettingsValidation.Invalid) return SettingsCommitResult.Rejected(validation.error)
                val candidate = (validation as SettingsValidation.Valid).settings
                // Stage the candidate in the writer, never in live rendering/input state.
                if (!save(session, force = true, acceptUnchanged = true, settingsOverride = instanceId to candidate)) {
                    return rejected(SettingsFailure.SAVE_FAILED)
                }
                if (candidate == instance.settings) return SettingsCommitResult.Unchanged(requireNotNull(snapshot()))
                instance.settings = candidate
                instance.settingsRevision++
                return SettingsCommitResult.Applied(requireNotNull(snapshot()))
            }
        }
    }

    private fun save(session: LayoutSession, force: Boolean, acceptUnchanged: Boolean = false,
        settingsOverride: Pair<String, ModuleSettings>? = null): Boolean {
        val openedLayout = opened[session] ?: return false
        val modules = session.savedModules().map { record ->
            if (record.instanceId == settingsOverride?.first) record.copy(settings = settingsOverride.second) else record
        }
        val shulkerPositionHistory = session.shulkerPositions
        val enderPosition = session.enderPosition
        val unchanged = modules == openedLayout.baseline && session.nextSavedInstanceNumber == openedLayout.baselineNextNumber &&
            shulkerPositionHistory == openedLayout.baselineShulkerPositionHistory && enderPosition == openedLayout.baselineEnderPosition
        if (!openedLayout.writable || (!force && unchanged)) return false
        val file = openedLayout.file
        var temporary: Path? = null
        var committed = false
        try {
            Files.createDirectories(directory)
            val bytes = gson.toJson(encode(modules, openedLayout.kind, session.nextSavedInstanceNumber, shulkerPositionHistory, enderPosition)).toByteArray(Charsets.UTF_8)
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
                    if (acceptUnchanged && unchanged && current != null && !openedLayout.archivePrimary) {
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
                    openedLayout.baselineShulkerPositionHistory = shulkerPositionHistory
                    openedLayout.baselineEnderPosition = enderPosition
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
        shulkerPositionHistory: List<CarriedContainerPosition>? = null,
        enderPosition: CarriedContainerPosition? = null,
        sharing: Boolean = false,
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
                addProperty("hidden", module.hidden)
                module.variantId?.let { addProperty("variant", it) }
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
        // Only the local file includes location history; transfer files never carry it.
        if (shulkerPositionHistory != null) add("shulkerPositions", JsonArray().also { entries ->
            shulkerPositionHistory.forEach { position ->
                entries.add(JsonObject().apply {
                    addProperty("anchor", position.anchor.name)
                    addProperty("gridX", position.gridOffset.x)
                    addProperty("gridY", position.gridOffset.y)
                })
            }
        })
        if (shulkerPositionHistory != null && enderPosition != null) add("enderPosition", JsonObject().apply {
            addProperty("anchor", enderPosition.anchor.name)
            addProperty("gridX", enderPosition.gridOffset.x)
            addProperty("gridY", enderPosition.gridOffset.y)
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
            val hidden = raw.boolean("hidden")
            val type = availableTypes.firstOrNull { it.stableId == typeId && id !in dormantInstanceIds }
            // Unavailable definitions are opaque. Preserve their local JSON or skip them on
            // transfer; only modules we can instantiate may constrain a variant's representation.
            var variantId: String? = null
            if (type != null && type in availableTypes) {
                variantId = if (raw.has("variant")) raw.string("variant").also { id ->
                    require(id.matches(TYPE_ID)) { "Invalid module variant ID" }
                } else null
                require(type.supports(variantId, size)) { "Unsupported module variant or size" }
                require(!type.singleton || singletonTypes.add(typeId)) { "Duplicate singleton module" }
            }
            SavedModule(typeId, id, offset, anchor, size, hidden, variantId,
                original = if (type == null) raw.deepCopy() else null,
                settings = type?.let { decodeSettings(raw, it.definition.settings) })
        }
        val minimum = modules.mapNotNull { it.instanceId.substringAfterLast('-').toIntOrNull()?.takeIf { number -> number > 0 } }
            .maxOrNull()?.let { if (it == Int.MAX_VALUE) Int.MAX_VALUE else it + 1 } ?: 1
        val nextNumber = root.get("nextInstanceNumber")?.let {
            root.int("nextInstanceNumber").also { number -> require(number >= minimum) { "Invalid instance allocator" } }
        }
        val shulkerPositionHistory = root.get("shulkerPositions")?.asJsonArray?.let { entries ->
            require(entries.size() <= SHULKER_POSITION_HISTORY_CAPACITY) { "Too many position preferences" }
            entries.map { element ->
                val position = element.asJsonObject
                require(position.keySet() == POSITION_FIELDS) { "Unexpected position field" }
                val x = position.int("gridX")
                val y = position.int("gridY")
                require(x in -MAX_OFFSET..MAX_OFFSET && y in -MAX_OFFSET..MAX_OFFSET) { "Invalid position" }
                CarriedContainerPosition(LayoutAnchor.valueOf(position.string("anchor")), GridOffset(x, y))
            }.also { require(it.distinct().size == it.size) { "Duplicate position preference" } }
        } ?: emptyList()
        val enderPosition = root.get("enderPosition")?.asJsonObject?.let { position ->
            require(position.keySet() == POSITION_FIELDS) { "Unexpected ender position field" }
            val x = position.int("gridX")
            val y = position.int("gridY")
            require(x in -MAX_OFFSET..MAX_OFFSET && y in -MAX_OFFSET..MAX_OFFSET) { "Invalid ender position" }
            CarriedContainerPosition(LayoutAnchor.valueOf(position.string("anchor")), GridOffset(x, y))
        }
        return LoadedLayout(modules, nextNumber, shulkerPositionHistory, enderPosition)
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
        require(value.isNumber && value.asString.matches(INTEGER)) { "Invalid $field" }
        return value.asString.toIntOrNull() ?: error("Out of range $field")
    }

    private fun JsonObject.boolean(field: String): Boolean {
        val value = get(field) as? JsonPrimitive ?: error("Missing $field")
        require(value.isBoolean) { "Invalid $field" }
        return value.asBoolean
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
        var baselineShulkerPositionHistory: List<CarriedContainerPosition>,
        var baselineEnderPosition: CarriedContainerPosition?,
    )

    private data class OpenedPresentations(
        val file: Path,
        val kind: LayoutKind,
        var baseline: List<CarriedContainerSourcePresentation> = emptyList(),
        var source: ByteArray? = null,
        var writable: Boolean = true,
        var warning: LayoutWarning? = null,
        var resetRevision: Long = 0L,
    )

    private data class LoadedLayout(
        val modules: List<SavedModule>, val nextInstanceNumber: Int?, val shulkerPositionHistory: List<CarriedContainerPosition>,
        val enderPosition: CarriedContainerPosition?,
    )

    private class UnsupportedLayoutException : IllegalArgumentException("Unsupported version or layout kind")

    private companion object {
        const val VERSION = 1
        const val MAX_MODULES = MAX_LAYOUT_MODULES
        const val MAX_FILE_BYTES = 4L * 1024 * 1024
        const val MAX_PRESENTATION_BYTES = 64 * 1024
        const val MAX_DEPTH = 64
        const val MAX_FILENAME_LENGTH = 255
        const val MAX_EXPORT_COLLISIONS = 10_000
        const val MAX_SIZE = 4096
        const val MAX_OFFSET = 1_000_000
        val INTEGER = Regex("-?(0|[1-9][0-9]*)")
        val TYPE_ID = Regex("(?=.{1,128}$)([a-z0-9_.:-]+|[a-z0-9_.-]+:[a-z0-9_./-]+)")
        val INSTANCE_ID = Regex("[A-Za-z0-9_.:-]{1,128}")
        val TRANSFER_ROOT_FIELDS = setOf("version", "kind", "nextInstanceNumber", "modules")
        val POSITION_FIELDS = setOf("anchor", "gridX", "gridY")
        val TRANSFER_MODULE_FIELDS = setOf("type", "instanceId", "gridX", "gridY", "anchor", "width", "height", "hidden", "variant", "schemaVersion", "settings")
        val EXPORT_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss-SSS")
    }
}
