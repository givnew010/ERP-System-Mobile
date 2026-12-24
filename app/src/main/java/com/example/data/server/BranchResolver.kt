package com.example.data.server

import com.example.data.local.AccountingDao
import com.example.data.local.JournalEntryEntity
import com.example.data.local.JournalLineEntity
import com.example.data.local.WarehouseEntity

object BranchIssueCode {
    const val UNRESOLVABLE_BRANCH = "UNRESOLVABLE_BRANCH"
    const val BRANCH_CONFLICT = "BRANCH_CONFLICT"
    const val DEPTH_EXCEEDED = "DEPTH_EXCEEDED"
    const val DIRECT_CYCLE = "DIRECT_CYCLE"
    const val INDIRECT_CYCLE = "INDIRECT_CYCLE"
    const val DANGLING_TARGET = "DANGLING_TARGET"
    const val DRAFT_IN_CHAIN = "DRAFT_IN_CHAIN"
}

/**
 * Strict, unified branch resolution for Local Mode (Room).
 * - Never falls back silently to branch 1 when branch metadata is absent.
 * - Nulls out effectiveBranchId on any header/doc/line/reversal conflict (conflict-nulling).
 * - Resolves source documents (including returns, transfers, vouchers, expenses, adjustments)
 *   and recursive REVERSAL chains up to depth 5 with cycle, dangling, and draft detection.
 */
data class JeBranchResolution(
    val journalEntryId: Int,
    val headerBranchId: Int?,
    val docBranchId: Int?,
    val effectiveBranchId: Int?,
    val hasBranchConflict: Boolean,
    val isUnresolvable: Boolean,
    val issueCode: String? = null
)

data class LineBranchResolution(
    val effectiveBranchId: Int?,
    val hasHeaderVsLineConflict: Boolean,
    val hasLineVsDocConflict: Boolean,
    val hasAnyConflict: Boolean,
    val isUnresolvable: Boolean,
    val issueCode: String? = null
)

class BranchResolver(
    val warehouses: Map<Int, WarehouseEntity>,
    private val salesBranches: Map<Int, Int?>,
    private val purchaseBranches: Map<Int, Int?>,
    private val salesReturnBranches: Map<Int, Int?>,
    private val purchaseReturnBranches: Map<Int, Int?>,
    private val receiptBranches: Map<Int, Int?>,
    private val paymentBranches: Map<Int, Int?>,
    private val expenseBranches: Map<Int, Int?>,
    private val adjustmentBranches: Map<Int, Int?>,
    private val transferBranches: Map<Int, Int?>,
    journalEntries: List<JournalEntryEntity> = emptyList(),
    journalLines: List<JournalLineEntity> = emptyList()
) {
    private val entriesById = HashMap<Int, JournalEntryEntity>().apply {
        for (je in journalEntries) put(je.id, je)
    }
    private val jeCache = HashMap<Int, JeBranchResolution>()
    private val multiBranchJeIds: Set<Int> = HashSet<Int>().apply {
        val lineBranchesByJe = HashMap<Int, HashSet<Int>>()
        for (line in journalLines) {
            val br = line.branchId ?: continue
            lineBranchesByJe.getOrPut(line.journalEntryId) { HashSet() }.add(br)
        }
        for ((jeId, branches) in lineBranchesByJe) {
            if (branches.size > 1) add(jeId)
        }
    }

    fun resolveDocumentBranch(docBranchId: Int?, docWarehouseId: Int? = null): Int? =
        resolveConsistentOptionalBranchId(docBranchId, docWarehouseId?.let { warehouses[it]?.branchId })

    fun getSalesBranch(invoiceId: Int?): Int? =
        invoiceId?.let { salesBranches[it] }

    fun getPurchaseBranch(invoiceId: Int?): Int? =
        invoiceId?.let { purchaseBranches[it] }

    fun getSalesReturnBranch(returnId: Int?): Int? =
        returnId?.let { salesReturnBranches[it] }

    fun getPurchaseReturnBranch(returnId: Int?): Int? =
        returnId?.let { purchaseReturnBranches[it] }

    fun matchesBranchFilter(
        filterBranchId: Int?,
        filterWarehouseId: Int?,
        docBranchId: Int?,
        docWarehouseId: Int? = null
    ): Boolean {
        if (filterWarehouseId != null && docWarehouseId != null && docWarehouseId != filterWarehouseId) {
            return false
        }
        if (filterBranchId == null) return true
        return resolveDocumentBranch(docBranchId, docWarehouseId) == filterBranchId
    }

    private fun resolveNonReversalDocBranch(je: JournalEntryEntity): Int? {
        return when (je.sourceType) {
            "SALES_INVOICE", "INVOICE_SALES" -> salesBranches[je.sourceId]
            "PURCHASE_INVOICE", "INVOICE_PURCHASE" -> purchaseBranches[je.sourceId]
            "SALES_RETURN" -> salesReturnBranches[je.sourceId]
            "PURCHASE_RETURN" -> purchaseReturnBranches[je.sourceId]
            "RECEIPT_VOUCHER" -> receiptBranches[je.sourceId]
            "PAYMENT_VOUCHER" -> paymentBranches[je.sourceId]
            "EXPENSE" -> expenseBranches[je.sourceId]
            "ADJUSTMENT", "ADJUSTMENT_REVERSAL", "INVENTORY_ADJUSTMENT", "INVENTORY_ADJUSTMENT_REVERSE" ->
                adjustmentBranches[je.sourceId]
            "WAREHOUSE_TRANSFER" -> transferBranches[je.sourceId]
            "OPENING_BALANCE", "YEAR_CLOSING" -> null
            else -> null
        }
    }

    private fun resolveEntryInternal(
        je: JournalEntryEntity,
        depth: Int,
        visited: MutableSet<Int>,
        entriesMap: MutableMap<Int, JournalEntryEntity>,
        cache: MutableMap<Int, JeBranchResolution>
    ): JeBranchResolution {
        if (depth == 0) {
            cache[je.id]?.let { return it }
        }
        if (!entriesMap.containsKey(je.id)) {
            entriesMap[je.id] = je
        }

        val res: JeBranchResolution = if (je.sourceType == "REVERSAL") {
            val targetId = je.reversalOfId
            if (targetId == null) {
                JeBranchResolution(
                    journalEntryId = je.id,
                    headerBranchId = je.branchId,
                    docBranchId = null,
                    effectiveBranchId = null,
                    hasBranchConflict = false,
                    isUnresolvable = true,
                    issueCode = BranchIssueCode.DANGLING_TARGET
                )
            } else if (targetId == je.id) {
                JeBranchResolution(
                    journalEntryId = je.id,
                    headerBranchId = je.branchId,
                    docBranchId = null,
                    effectiveBranchId = null,
                    hasBranchConflict = false,
                    isUnresolvable = true,
                    issueCode = BranchIssueCode.DIRECT_CYCLE
                )
            } else if (targetId in visited) {
                JeBranchResolution(
                    journalEntryId = je.id,
                    headerBranchId = je.branchId,
                    docBranchId = null,
                    effectiveBranchId = null,
                    hasBranchConflict = false,
                    isUnresolvable = true,
                    issueCode = BranchIssueCode.INDIRECT_CYCLE
                )
            } else {
                val orig = entriesMap[targetId]
                if (orig == null) {
                    JeBranchResolution(
                        journalEntryId = je.id,
                        headerBranchId = je.branchId,
                        docBranchId = null,
                        effectiveBranchId = null,
                        hasBranchConflict = false,
                        isUnresolvable = true,
                        issueCode = BranchIssueCode.DANGLING_TARGET
                    )
                } else {
                    val origStatus = orig.status.trim().lowercase()
                    if (origStatus != "posted" && origStatus != "reversed") {
                        JeBranchResolution(
                            journalEntryId = je.id,
                            headerBranchId = je.branchId,
                            docBranchId = null,
                            effectiveBranchId = null,
                            hasBranchConflict = false,
                            isUnresolvable = true,
                            issueCode = BranchIssueCode.DRAFT_IN_CHAIN
                        )
                    } else if (depth >= 5) {
                        JeBranchResolution(
                            journalEntryId = je.id,
                            headerBranchId = je.branchId,
                            docBranchId = null,
                            effectiveBranchId = null,
                            hasBranchConflict = false,
                            isUnresolvable = true,
                            issueCode = BranchIssueCode.DEPTH_EXCEEDED
                        )
                    } else {
                        visited.add(orig.id)
                        val origRes = resolveEntryInternal(orig, depth + 1, visited, entriesMap, cache)
                        if (origRes.issueCode != null && origRes.issueCode != BranchIssueCode.UNRESOLVABLE_BRANCH) {
                            JeBranchResolution(
                                journalEntryId = je.id,
                                headerBranchId = je.branchId,
                                docBranchId = origRes.effectiveBranchId,
                                effectiveBranchId = null,
                                hasBranchConflict = origRes.hasBranchConflict,
                                isUnresolvable = true,
                                issueCode = origRes.issueCode
                            )
                        } else {
                            val isOrigMultiBranchSplit = orig.id in multiBranchJeIds &&
                                origRes.docBranchId == null &&
                                !origRes.hasBranchConflict
                            val isMultiBranchPair = isOrigMultiBranchSplit && je.id in multiBranchJeIds
                            val docBranch = if (isMultiBranchPair) null else origRes.effectiveBranchId
                            val headerBranch = je.branchId
                            val headerMismatch = isMultiBranchPair &&
                                headerBranch != null &&
                                origRes.headerBranchId != null &&
                                headerBranch != origRes.headerBranchId
                            val conflict = headerMismatch ||
                                (headerBranch != null && docBranch != null && headerBranch != docBranch)
                            val effective = if (conflict) null else (headerBranch ?: docBranch)
                            val issue = when {
                                conflict -> BranchIssueCode.BRANCH_CONFLICT
                                effective == null -> BranchIssueCode.UNRESOLVABLE_BRANCH
                                else -> null
                            }
                            JeBranchResolution(
                                journalEntryId = je.id,
                                headerBranchId = headerBranch,
                                docBranchId = docBranch,
                                effectiveBranchId = effective,
                                hasBranchConflict = conflict,
                                isUnresolvable = effective == null,
                                issueCode = issue
                            )
                        }
                    }
                }
            }
        } else {
            val docBranch = resolveNonReversalDocBranch(je)
            val headerBranch = je.branchId
            val conflict = headerBranch != null && docBranch != null && headerBranch != docBranch
            val effective = if (conflict) null else (headerBranch ?: docBranch)
            val issue = when {
                conflict -> BranchIssueCode.BRANCH_CONFLICT
                effective == null -> BranchIssueCode.UNRESOLVABLE_BRANCH
                else -> null
            }
            JeBranchResolution(
                journalEntryId = je.id,
                headerBranchId = headerBranch,
                docBranchId = docBranch,
                effectiveBranchId = effective,
                hasBranchConflict = conflict,
                isUnresolvable = effective == null,
                issueCode = issue
            )
        }

        if (depth == 0) {
            cache[je.id] = res
        }
        return res
    }

    fun resolveJournalEntry(je: JournalEntryEntity): JeBranchResolution =
        resolveEntryInternal(je, 0, hashSetOf(je.id), entriesById, jeCache)

    fun resolveJournalEntries(entries: List<JournalEntryEntity>): Map<Int, JeBranchResolution> {
        for (je in entries) {
            entriesById[je.id] = je
        }
        val result = HashMap<Int, JeBranchResolution>(entries.size)
        for (je in entries) {
            result[je.id] = resolveJournalEntry(je)
        }
        return result
    }

    fun resolveJournalLine(line: JournalLineEntity, je: JournalEntryEntity): LineBranchResolution {
        val jeRes = resolveJournalEntry(je)
        val headerBranch = jeRes.headerBranchId
        val lineBranch = line.branchId
        val docBranch = jeRes.docBranchId

        val chainOrHeaderIssue = jeRes.issueCode != null && jeRes.issueCode != BranchIssueCode.UNRESOLVABLE_BRANCH
        val isMultiBranchSplit = je.id in multiBranchJeIds &&
            docBranch == null &&
            !jeRes.hasBranchConflict &&
            !chainOrHeaderIssue
        val hasHeaderVsLineConflict = !isMultiBranchSplit &&
            headerBranch != null &&
            lineBranch != null &&
            headerBranch != lineBranch
        val hasLineVsDocConflict = lineBranch != null && docBranch != null && lineBranch != docBranch
        val hasAnyConflict = hasHeaderVsLineConflict || hasLineVsDocConflict || jeRes.hasBranchConflict

        val effectiveBranchId = if (hasAnyConflict || chainOrHeaderIssue) {
            null
        } else {
            lineBranch ?: headerBranch ?: docBranch
        }
        val issueCode = when {
            hasAnyConflict -> BranchIssueCode.BRANCH_CONFLICT
            chainOrHeaderIssue -> jeRes.issueCode
            effectiveBranchId == null -> BranchIssueCode.UNRESOLVABLE_BRANCH
            else -> null
        }

        return LineBranchResolution(
            effectiveBranchId = effectiveBranchId,
            hasHeaderVsLineConflict = hasHeaderVsLineConflict,
            hasLineVsDocConflict = hasLineVsDocConflict,
            hasAnyConflict = hasAnyConflict,
            isUnresolvable = effectiveBranchId == null && !hasAnyConflict && !chainOrHeaderIssue,
            issueCode = issueCode
        )
    }

    companion object {
        /**
         * Extracts a single valid positive branch ID from trusted candidates.
         * - Throws when no valid positive branch ID exists.
         * - Throws when multiple distinct valid branch IDs disagree (even if others are null).
         */
        fun resolveRequiredBranchId(vararg candidates: Int?): Int {
            val unique = candidates.filterNotNull().filter { it > 0 }.distinct()
            return when (unique.size) {
                0 -> throw IllegalStateException("تعذر تحديد الفرع المرتبط بالمستند")
                1 -> unique.first()
                else -> throw IllegalStateException("يوجد تعارض بين الفروع المرتبطة بالمستند")
            }
        }

        /**
         * Read-side conflict-nulling helper: returns the single valid positive branch ID
         * shared by all non-null candidates, or null if unknown or conflicting.
         */
        fun resolveConsistentOptionalBranchId(vararg candidates: Int?): Int? {
            val unique = candidates.filterNotNull().filter { it > 0 }.distinct()
            return unique.singleOrNull()
        }

        suspend fun load(dao: AccountingDao): BranchResolver {
            val warehouses = dao.getWarehouses().associateBy { it.id }
            val sales = dao.getSalesInvoices()
            val salesById = sales.associateBy { it.id }
            val purchases = dao.getPurchaseInvoices()
            val purchasesById = purchases.associateBy { it.id }

            val salesBranches = sales.associate { inv ->
                inv.id to resolveConsistentOptionalBranchId(inv.branchId, warehouses[inv.warehouseId]?.branchId)
            }
            val purchaseBranches = purchases.associate { inv ->
                inv.id to resolveConsistentOptionalBranchId(inv.branchId, warehouses[inv.warehouseId]?.branchId)
            }
            val salesReturnBranches = dao.getSalesReturns().associate { ret ->
                ret.id to resolveConsistentOptionalBranchId(
                    ret.branchId,
                    warehouses[ret.warehouseId]?.branchId,
                    salesById[ret.saleId]?.let { s -> resolveConsistentOptionalBranchId(s.branchId, warehouses[s.warehouseId]?.branchId) }
                )
            }
            val purchaseReturnBranches = dao.getPurchaseReturns().associate { ret ->
                ret.id to resolveConsistentOptionalBranchId(
                    ret.branchId,
                    warehouses[ret.warehouseId]?.branchId,
                    purchasesById[ret.purchaseId]?.let { p -> resolveConsistentOptionalBranchId(p.branchId, warehouses[p.warehouseId]?.branchId) }
                )
            }
            val receiptBranches = dao.getReceiptVouchers().associate { it.id to it.branchId }
            val paymentBranches = dao.getPaymentVouchers().associate { it.id to it.branchId }
            val expenseBranches = dao.getExpenses().associate { it.id to it.branchId }
            val adjustmentBranches = dao.getInventoryAdjustments().associate {
                it.id to warehouses[it.warehouseId]?.branchId
            }
            val transferBranches = dao.getWarehouseTransfers().associate {
                it.id to resolveConsistentOptionalBranchId(
                    it.branchId,
                    warehouses[it.fromWarehouseId]?.branchId
                )
            }
            val journalEntries = dao.getJournalEntries()
            val journalLines = dao.getAllJournalLines()

            return BranchResolver(
                warehouses = warehouses,
                salesBranches = salesBranches,
                purchaseBranches = purchaseBranches,
                salesReturnBranches = salesReturnBranches,
                purchaseReturnBranches = purchaseReturnBranches,
                receiptBranches = receiptBranches,
                paymentBranches = paymentBranches,
                expenseBranches = expenseBranches,
                adjustmentBranches = adjustmentBranches,
                transferBranches = transferBranches,
                journalEntries = journalEntries,
                journalLines = journalLines
            )
        }
    }
}
