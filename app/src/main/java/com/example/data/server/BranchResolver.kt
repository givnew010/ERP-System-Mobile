package com.example.data.server

import com.example.data.local.AccountingDao
import com.example.data.local.JournalEntryEntity
import com.example.data.local.WarehouseEntity

/**
 * Strict, unified branch resolution for Local Mode (Room).
 * - Never falls back silently to branch 1 when branch metadata is absent.
 * - Resolves source documents (including returns, transfers, vouchers, expenses, adjustments)
 *   and recursive REVERSAL chains up to depth 5 with cycle detection.
 * - Tracks branch conflicts (JE header branch != source document branch) and unresolvable entries.
 */
data class JeBranchResolution(
    val journalEntryId: Int,
    val headerBranchId: Int?,
    val docBranchId: Int?,
    val effectiveBranchId: Int?,
    val hasBranchConflict: Boolean,
    val isUnresolvable: Boolean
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
    private val transferBranches: Map<Int, Int?>
) {
    fun resolveDocumentBranch(docBranchId: Int?, docWarehouseId: Int? = null): Int? =
        docBranchId ?: docWarehouseId?.let { warehouses[it]?.branchId }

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

    private fun resolveDocBranchFor(
        je: JournalEntryEntity,
        depth: Int,
        visited: MutableSet<Int>,
        entriesById: Map<Int, JournalEntryEntity>,
        cache: MutableMap<Int, JeBranchResolution>
    ): Int? {
        return when (je.sourceType) {
            "SALES_INVOICE", "INVOICE_SALES" -> salesBranches[je.sourceId]
            "PURCHASE_INVOICE", "INVOICE_PURCHASE" -> purchaseBranches[je.sourceId]
            "SALES_RETURN" -> salesReturnBranches[je.sourceId]
            "PURCHASE_RETURN" -> purchaseReturnBranches[je.sourceId]
            "RECEIPT_VOUCHER" -> receiptBranches[je.sourceId]
            "PAYMENT_VOUCHER" -> paymentBranches[je.sourceId]
            "EXPENSE" -> expenseBranches[je.sourceId]
            "ADJUSTMENT", "ADJUSTMENT_REVERSAL" -> adjustmentBranches[je.sourceId]
            "WAREHOUSE_TRANSFER" -> transferBranches[je.sourceId]
            "OPENING_BALANCE", "YEAR_CLOSING" -> null
            "REVERSAL" -> {
                if (depth >= 5 || je.reversalOfId == null) null
                else entriesById[je.reversalOfId]?.let { orig ->
                    if (!visited.add(orig.id)) null
                    else resolveEntryInternal(orig, depth + 1, visited, entriesById, cache).effectiveBranchId
                }
            }
            else -> null
        }
    }

    private fun resolveEntryInternal(
        je: JournalEntryEntity,
        depth: Int,
        visited: MutableSet<Int>,
        entriesById: Map<Int, JournalEntryEntity>,
        cache: MutableMap<Int, JeBranchResolution>
    ): JeBranchResolution {
        cache[je.id]?.let { return it }
        val docBranch = resolveDocBranchFor(je, depth, visited, entriesById, cache)
        val headerBranch = je.branchId
        val conflict = headerBranch != null && docBranch != null && headerBranch != docBranch
        val effective = headerBranch ?: docBranch
        val res = JeBranchResolution(
            journalEntryId = je.id,
            headerBranchId = headerBranch,
            docBranchId = docBranch,
            effectiveBranchId = effective,
            hasBranchConflict = conflict,
            isUnresolvable = effective == null
        )
        if (depth == 0) {
            cache[je.id] = res
        }
        return res
    }

    fun resolveJournalEntries(entries: List<JournalEntryEntity>): Map<Int, JeBranchResolution> {
        val entriesById = entries.associateBy { it.id }
        val cache = HashMap<Int, JeBranchResolution>(entries.size)
        for (je in entries) {
            resolveEntryInternal(je, 0, hashSetOf(je.id), entriesById, cache)
        }
        return cache
    }

    companion object {
        suspend fun load(dao: AccountingDao): BranchResolver {
            val warehouses = dao.getWarehouses().associateBy { it.id }
            val sales = dao.getSalesInvoices()
            val salesById = sales.associateBy { it.id }
            val purchases = dao.getPurchaseInvoices()
            val purchasesById = purchases.associateBy { it.id }

            val salesBranches = sales.associate { inv ->
                inv.id to (inv.branchId ?: warehouses[inv.warehouseId]?.branchId)
            }
            val purchaseBranches = purchases.associate { inv ->
                inv.id to (inv.branchId ?: warehouses[inv.warehouseId]?.branchId)
            }
            val salesReturnBranches = dao.getSalesReturns().associate { ret ->
                ret.id to (
                    warehouses[ret.warehouseId]?.branchId
                        ?: salesById[ret.saleId]?.let { s -> s.branchId ?: warehouses[s.warehouseId]?.branchId }
                    )
            }
            val purchaseReturnBranches = dao.getPurchaseReturns().associate { ret ->
                ret.id to (
                    warehouses[ret.warehouseId]?.branchId
                        ?: purchasesById[ret.purchaseId]?.let { p -> p.branchId ?: warehouses[p.warehouseId]?.branchId }
                    )
            }
            val receiptBranches = dao.getReceiptVouchers().associate { it.id to it.branchId }
            val paymentBranches = dao.getPaymentVouchers().associate { it.id to it.branchId }
            val expenseBranches = dao.getExpenses().associate { it.id to it.branchId }
            val adjustmentBranches = dao.getInventoryAdjustments().associate {
                it.id to warehouses[it.warehouseId]?.branchId
            }
            val transferBranches = dao.getWarehouseTransfers().associate {
                it.id to (
                    it.branchId
                        ?: warehouses[it.fromWarehouseId]?.branchId
                        ?: warehouses[it.toWarehouseId]?.branchId
                    )
            }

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
                transferBranches = transferBranches
            )
        }
    }
}
