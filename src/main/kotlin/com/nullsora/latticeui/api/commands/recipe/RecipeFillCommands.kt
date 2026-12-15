package com.nullsora.latticeui.api.commands.recipe

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.commands.CommandCodec
import com.nullsora.latticeui.api.commands.CommandCodecs
import com.nullsora.latticeui.api.commands.CommandDefinition
import net.minecraft.resources.ResourceLocation
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import java.util.UUID

enum class RecipeFillAmount { SINGLE, MAXIMUM }

/** Complete authorization context and this operation's separate, explicitly selected donor subset. */
data class RecipeFillScope(val ready: List<Long>, val participating: List<Long>)

data class RecipeFillQuery(val recipe: ResourceLocation, val amount: RecipeFillAmount, val scope: RecipeFillScope)
data class RecipeFillRequest(val query: RecipeFillQuery, val preview: UUID)

enum class RecipeFillStatus { COMPLETE, PARTIAL, MISSING_MATERIALS, NO_RETURN_SPACE, UNCHANGED }
data class RecipeFillReport(val status: RecipeFillStatus, val copies: Int, val filledInputs: Int, val requiredInputs: Int)

/** A non-reserving observation. A ticket is valid only for the next action on the same live host. */
data class RecipeFillPreview(val report: RecipeFillReport, val ticket: UUID?)

/** One explicit target, backed by its own module's existing host-command authorization. */
class RecipeFillCommands(
    val target: ResourceLocation,
    val moduleType: String,
    hosts: Set<LayoutKind>,
) {
    val preview = CommandDefinition("${target.namespace}:${target.path}/preview", moduleType, 1, queryCodec, previewCodec, hosts)
    val fill = CommandDefinition("${target.namespace}:${target.path}/fill", moduleType, 1, requestCodec, reportCodec, hosts)

    companion object {
        internal const val MAX_COPIES = 99
        private val tokenList = CommandCodecs.list(CommandCodecs.long(1, Long.MAX_VALUE), MAX_CARRIED_BANKS)
        private val recipeId = CommandCodecs.text(256).map({ requireNotNull(ResourceLocation.tryParse(it)) }, ResourceLocation::toString)
        private val amount = CommandCodecs.int(0, RecipeFillAmount.entries.lastIndex).map({ RecipeFillAmount.entries[it] }, { it.ordinal })
        private val queryCodec = CommandCodecs.pair(recipeId, CommandCodecs.pair(amount, CommandCodecs.pair(tokenList, tokenList)))
            .map({ (id, body) -> RecipeFillQuery(id, body.first, RecipeFillScope(body.second.first, body.second.second)) },
                { it.recipe to (it.amount to (it.scope.ready to it.scope.participating)) })
        private val ticketCodec = CommandCodec(16, { UUID(it.readLong(), it.readLong()) },
            { out, ticket: UUID -> out.writeLong(ticket.mostSignificantBits); out.writeLong(ticket.leastSignificantBits) })
        private val requestCodec = CommandCodecs.pair(queryCodec, ticketCodec).map(
            { RecipeFillRequest(it.first, it.second) }, { it.query to it.preview })
        private val reportCodec = CommandCodec(4, {
            RecipeFillReport(
                RecipeFillStatus.entries[it.readUnsignedByte()], it.readUnsignedByte().also { n -> require(n <= MAX_COPIES) },
                it.readUnsignedByte(), it.readUnsignedByte(),
            ).also { report -> require(report.requiredInputs in 1..9 && report.filledInputs in 0..report.requiredInputs) }
        }, { out, report: RecipeFillReport ->
            require(report.copies in 0..MAX_COPIES && report.requiredInputs in 1..9 && report.filledInputs in 0..report.requiredInputs)
            out.writeByte(report.status.ordinal); out.writeByte(report.copies)
            out.writeByte(report.filledInputs); out.writeByte(report.requiredInputs)
        })
        private val previewCodec = CommandCodec(1 + reportCodec.maximumBytes + ticketCodec.maximumBytes, { input ->
            val report = reportCodec.readFrom(input)
            RecipeFillPreview(report, if (CommandCodecs.boolean.readFrom(input)) ticketCodec.readFrom(input) else null)
        }, { out, preview: RecipeFillPreview ->
            reportCodec.writeTo(out, preview.report)
            out.writeBoolean(preview.ticket != null)
            preview.ticket?.let { ticketCodec.writeTo(out, it) }
        })

        @JvmField val INVENTORY = RecipeFillCommands(
            ResourceLocation.fromNamespaceAndPath("latticeui", "inventory_crafting"), "latticeui:inventory_crafting",
            setOf(LayoutKind.BACKPACK),
        )
    }
}
