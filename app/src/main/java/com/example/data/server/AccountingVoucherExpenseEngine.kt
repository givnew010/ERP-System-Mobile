package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.network.*
import com.example.util.MoneyMath
import com.example.util.TaxMath
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.abs

class AccountingVoucherExpenseEngine(private val engine: AccountingEngine) {
    private val db: AppDatabase get() = engine.db
    private val dao: AccountingDao get() = engine.dao

    private suspend fun requireCashOrBankAccount(accountId: Int): AccountEntity {
        val acc = dao.getAccountById(accountId)
            ?: throw IllegalStateException("حساب الصندوق أو البنك غير موجود")
        if (!acc.isLeaf || !acc.isActive || acc.type != "ASSET") {
            throw IllegalStateException("الحساب (${acc.code} - ${acc.name}) غير صالح كحساب نقدي أو بنكي نشط")
        }
        return acc
    }

    // ==================== CUSTOMER RECEIPT VOUCHERS ====================

    suspend fun getReceiptVouchers(): List<ReceiptVoucherDto> =
        dao.getReceiptVouchers().map { mapReceiptDto(it) }

    suspend fun getReceiptVoucherDto(id: Int): ReceiptVoucherDto {
        val v = dao.getReceiptVoucherById(id) ?: throw IllegalStateException("سند القبض غير موجود")
        return mapReceiptDto(v)
    }

    private suspend fun mapReceiptDto(v: ReceiptVoucherEntity): ReceiptVoucherDto {
        val cust = dao.getCustomerById(v.customerId)
        val cashAcc = dao.getAccountById(v.cashAccountId)
        val curr = dao.getCurrencies().firstOrNull { it.id == v.currencyId }
        val allocs = dao.getReceiptVoucherAllocations(v.id).map { a ->
            val inv = dao.getSalesInvoiceById(a.salesInvoiceId)
            val remaining = if (inv != null) MoneyMath.subtract(inv.netAmount, inv.paidAmount).coerceAtLeast(0.0) else 0.0
            VoucherAllocationDto(
                invoiceId = a.salesInvoiceId,
                invoiceNo = inv?.no ?: 0,
                invoiceDate = inv?.date ?: "",
                invoiceNetAmount = inv?.netAmount ?: 0.0,
                invoicePaidAmount = inv?.paidAmount ?: 0.0,
                invoiceRemainingAmount = remaining,
                allocatedAmount = a.allocatedAmount,
                allocatedBaseAmount = a.allocatedBaseAmount
            )
        }
        return ReceiptVoucherDto(
            id = v.id,
            no = v.no,
            date = v.date,
            customerId = v.customerId,
            customerName = cust?.name ?: "",
            cashAccountId = v.cashAccountId,
            cashAccountName = cashAcc?.name ?: "",
            paymentMethod = v.paymentMethod,
            currencyId = v.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = v.exchangeRate,
            amount = v.amount,
            baseAmount = v.baseAmount,
            isAdvance = v.isAdvance,
            referenceNo = v.referenceNo,
            note = v.note,
            status = v.status,
            branchId = v.branchId,
            financialPeriodId = v.financialPeriodId,
            journalEntryId = v.journalEntryId,
            reversalJournalEntryId = v.reversalJournalEntryId,
            createdBy = v.createdBy,
            postedAt = v.postedAt,
            allocations = allocs
        )
    }

    suspend fun saveReceiptVoucher(dto: ReceiptVoucherDto, actor: String): ReceiptVoucherDto {
        if (dto.id > 0) {
            val existing = dao.getReceiptVoucherById(dto.id) ?: throw IllegalStateException("سند القبض غير موجود")
            if (existing.status != "draft") throw IllegalStateException("لا يمكن تعديل سند قبض مرحل أو معكوس")
        }
        val dateStr = dto.date.trim().ifBlank { engine.today() }
        val cust = dao.getCustomerById(dto.customerId) ?: throw IllegalStateException("العميل المحدد غير موجود")
        requireCashOrBankAccount(dto.cashAccountId)
        val method = dto.paymentMethod.trim().lowercase(Locale.US)
        if (method !in setOf("cash", "transfer", "cheque")) {
            throw IllegalStateException("طريقة التحصيل غير صالحة")
        }
        if (!MoneyMath.isPositive(dto.amount)) {
            throw IllegalStateException("مبلغ سند القبض يجب أن يكون أكبر من صفر")
        }
        val (curr, fxRate) = engine.resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val amount = MoneyMath.round(dto.amount, curr.decimalPlaces.coerceIn(0, 4))
        val baseAmount = MoneyMath.toBase(amount, fxRate)

        val allocTotal = MoneyMath.sum(dto.allocations.map { it.allocatedAmount })
        if (MoneyMath.subtract(allocTotal, amount) > 0.01) {
            throw IllegalStateException("مجموع التخصيص على الفواتير ($allocTotal) يتجاوز قيمة السند ($amount)")
        }
        for (a in dto.allocations) {
            if (!MoneyMath.isPositive(a.allocatedAmount)) {
                throw IllegalStateException("قيمة التخصيص للفاتورة يجب أن تكون أكبر من صفر")
            }
            val inv = dao.getSalesInvoiceById(a.invoiceId) ?: throw IllegalStateException("الفاتورة المخصصة غير موجودة")
            if (inv.customerId != cust.id || inv.status != "posted" || inv.paymentType != "credit") {
                throw IllegalStateException("الفاتورة #${inv.no} غير مؤهلة للتحصيل لهذا العميل")
            }
            val rem = MoneyMath.subtract(inv.netAmount, inv.paidAmount)
            if (MoneyMath.subtract(a.allocatedAmount, rem) > 0.01) {
                throw IllegalStateException("المبلغ المخصص للفاتورة #${inv.no} يتجاوز المتبقي ($rem)")
            }
        }

        val dupNo = if (dto.no > 0) dao.getReceiptVouchers().firstOrNull { it.no == dto.no && it.id != dto.id } else null
        if (dupNo != null) throw IllegalStateException("رقم سند القبض (${dto.no}) مستخدم مسبقاً")

        val savedId = db.withTransaction {
            val no = if (dto.id > 0) {
                dao.getReceiptVoucherById(dto.id)?.no ?: engine.nextSeq("receipt_voucher")
            } else {
                if (dto.no > 0) dto.no else engine.nextSeq("receipt_voucher")
            }
            val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
            val entity = ReceiptVoucherEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                customerId = cust.id,
                cashAccountId = dto.cashAccountId,
                paymentMethod = method,
                currencyId = curr.id,
                exchangeRate = fxRate,
                amount = amount,
                baseAmount = baseAmount,
                isAdvance = dto.isAdvance || dto.allocations.isEmpty(),
                referenceNo = dto.referenceNo?.trim(),
                note = dto.note?.trim(),
                status = "draft",
                branchId = dto.branchId ?: 1,
                financialPeriodId = periodId,
                createdBy = actor
            )
            val vid = if (dto.id > 0) {
                dao.updateReceiptVoucher(entity)
                dao.deleteReceiptVoucherAllocations(dto.id)
                dto.id
            } else {
                dao.insertReceiptVoucher(entity).toInt()
            }
            for (a in dto.allocations) {
                val allocAmt = MoneyMath.round(a.allocatedAmount)
                dao.insertReceiptVoucherAllocation(
                    ReceiptVoucherAllocationEntity(
                        voucherId = vid,
                        salesInvoiceId = a.invoiceId,
                        allocatedAmount = allocAmt,
                        allocatedBaseAmount = MoneyMath.toBase(allocAmt, fxRate)
                    )
                )
            }
            engine.audit("ReceiptVoucher", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ سند قبض #$no للعميل ${cust.name}", actor)
            vid
        }
        return getReceiptVoucherDto(savedId)
    }

    suspend fun deleteReceiptVoucher(id: Int, actor: String) {
        db.withTransaction {
            val v = dao.getReceiptVoucherById(id) ?: throw IllegalStateException("سند القبض غير موجود")
            if (v.status != "draft") throw IllegalStateException("لا يمكن حذف سند قبض مرحل أو معكوس")
            dao.deleteReceiptVoucherAllocations(id)
            dao.deleteReceiptVoucher(id)
            engine.audit("ReceiptVoucher", "DELETE", "حذف مسودة سند قبض #${v.no}", actor)
        }
    }

    suspend fun postReceiptVoucher(id: Int, actor: String): ReceiptVoucherDto {
        db.withTransaction {
            val v = dao.getReceiptVoucherById(id) ?: throw IllegalStateException("سند القبض غير موجود")
            if (v.status != "draft") throw IllegalStateException("سند القبض مرحل أو معكوس مسبقاً")
            val period = engine.requireOpenPeriod(v.date)
            val cust = dao.getCustomerById(v.customerId) ?: throw IllegalStateException("العميل غير موجود")
            val cashAcc = requireCashOrBankAccount(v.cashAccountId)
            val arAcc = dao.getAccountBySystemKey("AR") ?: throw IllegalStateException("حساب الذمم المدينة غير موجود")
            val (curr, fxRate) = engine.resolveCurrencyAndRate(v.currencyId, v.exchangeRate)
            val isForeign = !curr.isDefault

            val allocs = dao.getReceiptVoucherAllocations(v.id)
            var allocatedForeignBd = BigDecimal.ZERO
            var arCreditBaseBd = BigDecimal.ZERO

            for (a in allocs) {
                val inv = dao.getSalesInvoiceById(a.salesInvoiceId)
                    ?: throw IllegalStateException("الفاتورة #${a.salesInvoiceId} غير موجودة")
                if (inv.status != "posted" || inv.paymentType != "credit" || inv.customerId != cust.id) {
                    throw IllegalStateException("الفاتورة #${inv.no} غير صالحة للسداد")
                }
                val rem = MoneyMath.subtract(inv.netAmount, inv.paidAmount)
                if (MoneyMath.subtract(a.allocatedAmount, rem) > 0.01) {
                    throw IllegalStateException("المبلغ المخصص للفاتورة #${inv.no} يتجاوز الرصيد المتبقي ($rem)")
                }
                val newPaid = MoneyMath.add(inv.paidAmount, a.allocatedAmount).coerceAtMost(inv.netAmount)
                dao.updateSalesInvoice(inv.copy(paidAmount = newPaid))
                val allocBd = MoneyMath.bdExact(a.allocatedAmount)
                allocatedForeignBd = allocatedForeignBd.add(allocBd)
                val invRate = if (inv.exchangeRate > 0.0) inv.exchangeRate else 1.0
                arCreditBaseBd = arCreditBaseBd.add(allocBd.multiply(MoneyMath.bdExact(invRate)))
            }

            val allocatedForeign = MoneyMath.round2Double(allocatedForeignBd)
            if (MoneyMath.subtract(allocatedForeign, v.amount) > 0.01) {
                throw IllegalStateException("مجموع التخصيصات يتجاوز قيمة السند")
            }
            val unallocatedForeignBd = MoneyMath.bdExact(v.amount).subtract(allocatedForeignBd)
            if (unallocatedForeignBd > BigDecimal.ZERO) {
                arCreditBaseBd = arCreditBaseBd.add(unallocatedForeignBd.multiply(MoneyMath.bdExact(fxRate)))
            }
            val arCreditBase = MoneyMath.round2Double(arCreditBaseBd)

            val baseCash = MoneyMath.toBase(v.amount, fxRate)
            val fxDiff = MoneyMath.subtract(baseCash, arCreditBase)

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = v.date,
                    description = "قيد سند قبض #${v.no} - ${cust.name}",
                    referenceNo = v.referenceNo,
                    sourceType = "RECEIPT_VOUCHER",
                    sourceId = v.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRate,
                    createdBy = actor,
                    branchId = v.branchId,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()

            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name,
                    debit = baseCash, credit = 0.0,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = if (isForeign) v.amount else 0.0, foreignCredit = 0.0,
                    customerId = cust.id, branchId = v.branchId, note = "تحصيل سند قبض #${v.no}"
                )
            )
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = arAcc.id, accountCode = arAcc.code, accountName = arAcc.name,
                    debit = 0.0, credit = arCreditBase,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = 0.0, foreignCredit = if (isForeign) v.amount else 0.0,
                    customerId = cust.id, branchId = v.branchId, note = "تسوية ذمم العميل - سند #${v.no}"
                )
            )
            if (fxDiff > 0.005) {
                val fxGainAcc = dao.getAccountBySystemKey("FX_GAIN")!!
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = fxGainAcc.id, accountCode = fxGainAcc.code, accountName = fxGainAcc.name,
                        debit = 0.0, credit = fxDiff, customerId = cust.id, branchId = v.branchId, note = "ربح فرق عملة - سند قبض #${v.no}"
                    )
                )
            } else if (fxDiff < -0.005) {
                val fxLossAcc = dao.getAccountBySystemKey("FX_LOSS")!!
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = fxLossAcc.id, accountCode = fxLossAcc.code, accountName = fxLossAcc.name,
                        debit = abs(fxDiff), credit = 0.0, customerId = cust.id, branchId = v.branchId, note = "خسارة فرق عملة - سند قبض #${v.no}"
                    )
                )
            }

            dao.updateCustomer(cust.copy(currentBalance = MoneyMath.subtract(cust.currentBalance, arCreditBase)))
            dao.updateReceiptVoucher(
                v.copy(
                    status = "posted",
                    baseAmount = baseCash,
                    financialPeriodId = period.id,
                    journalEntryId = jeId,
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("ReceiptVoucher", "POST", "ترحيل سند قبض #${v.no} بمبلغ $baseCash للعميل ${cust.name}", actor)
        }
        return getReceiptVoucherDto(id)
    }

    suspend fun reverseReceiptVoucher(id: Int, req: ReversalRequest?, actor: String): ReceiptVoucherDto {
        db.withTransaction {
            val v = dao.getReceiptVoucherById(id) ?: throw IllegalStateException("سند القبض غير موجود")
            if (v.status != "posted") throw IllegalStateException("يمكن عكس سندات القبض المرحلة فقط")
            val revDate = req?.date?.trim()?.takeIf { it.isNotBlank() } ?: engine.today()
            val period = engine.requireOpenPeriod(revDate)
            val origJe = v.journalEntryId?.let { dao.getJournalEntryById(it) }
                ?: throw IllegalStateException("القيد المحاسبي المرتبط غير موجود")
            val origLines = dao.getJournalLinesByEntry(origJe.id)

            val revJeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = revDate,
                    description = "عكس سند قبض #${v.no}${req?.reason?.let { " ($it)" } ?: ""}",
                    referenceNo = v.referenceNo,
                    sourceType = "REVERSAL",
                    sourceId = origJe.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = v.currencyId,
                    exchangeRate = v.exchangeRate,
                    createdBy = actor,
                    branchId = v.branchId,
                    reversalOfId = origJe.id,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()
            for (l in origLines) {
                dao.insertJournalLine(
                    l.copy(
                        id = 0,
                        journalEntryId = revJeId,
                        debit = l.credit,
                        credit = l.debit,
                        foreignDebit = l.foreignCredit,
                        foreignCredit = l.foreignDebit,
                        branchId = l.branchId ?: v.branchId,
                        note = "عكس: ${l.note ?: ""}".trim()
                    )
                )
            }
            dao.updateJournalEntry(origJe.copy(status = "reversed", reversedById = revJeId))

            val allocs = dao.getReceiptVoucherAllocations(v.id)
            for (a in allocs) {
                dao.getSalesInvoiceById(a.salesInvoiceId)?.let { inv ->
                    val revertedPaid = MoneyMath.subtract(inv.paidAmount, a.allocatedAmount).coerceAtLeast(0.0)
                    dao.updateSalesInvoice(inv.copy(paidAmount = revertedPaid))
                }
            }
            val arLineCredit = MoneyMath.sum(origLines.filter { it.accountCode == "1103" }.map { it.credit })
            val revertBal = if (MoneyMath.isPositive(arLineCredit)) arLineCredit else v.baseAmount
            dao.getCustomerById(v.customerId)?.let { cust ->
                dao.updateCustomer(cust.copy(currentBalance = MoneyMath.add(cust.currentBalance, revertBal)))
            }
            dao.updateReceiptVoucher(v.copy(status = "reversed", reversalJournalEntryId = revJeId))
            engine.audit("ReceiptVoucher", "REVERSE", "عكس سند قبض #${v.no}", actor)
        }
        return getReceiptVoucherDto(id)
    }

    // ==================== SUPPLIER & GENERAL PAYMENT VOUCHERS ====================

    suspend fun getPaymentVouchers(): List<PaymentVoucherDto> =
        dao.getPaymentVouchers().map { mapPaymentDto(it) }

    suspend fun getPaymentVoucherDto(id: Int): PaymentVoucherDto {
        val v = dao.getPaymentVoucherById(id) ?: throw IllegalStateException("سند الصرف غير موجود")
        return mapPaymentDto(v)
    }

    private suspend fun mapPaymentDto(v: PaymentVoucherEntity): PaymentVoucherDto {
        val sup = v.supplierId?.let { dao.getSupplierById(it) }
        val cashAcc = dao.getAccountById(v.cashAccountId)
        val targetAcc = v.targetAccountId?.let { dao.getAccountById(it) }
        val curr = dao.getCurrencies().firstOrNull { it.id == v.currencyId }
        val allocs = dao.getPaymentVoucherAllocations(v.id).map { a ->
            val inv = dao.getPurchaseInvoiceById(a.purchaseInvoiceId)
            val remaining = if (inv != null) MoneyMath.subtract(inv.netAmount, inv.paidAmount).coerceAtLeast(0.0) else 0.0
            VoucherAllocationDto(
                invoiceId = a.purchaseInvoiceId,
                invoiceNo = inv?.invoiceNo ?: 0,
                invoiceDate = inv?.date ?: "",
                invoiceNetAmount = inv?.netAmount ?: 0.0,
                invoicePaidAmount = inv?.paidAmount ?: 0.0,
                invoiceRemainingAmount = remaining,
                allocatedAmount = a.allocatedAmount,
                allocatedBaseAmount = a.allocatedBaseAmount
            )
        }
        return PaymentVoucherDto(
            id = v.id,
            no = v.no,
            date = v.date,
            voucherType = v.voucherType,
            supplierId = v.supplierId,
            supplierName = sup?.name ?: "",
            payeeName = v.payeeName,
            cashAccountId = v.cashAccountId,
            cashAccountName = cashAcc?.name ?: "",
            targetAccountId = v.targetAccountId,
            targetAccountName = targetAcc?.name ?: "",
            expenseId = v.expenseId,
            paymentMethod = v.paymentMethod,
            currencyId = v.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = v.exchangeRate,
            amount = v.amount,
            baseAmount = v.baseAmount,
            isAdvance = v.isAdvance,
            referenceNo = v.referenceNo,
            note = v.note,
            status = v.status,
            branchId = v.branchId,
            financialPeriodId = v.financialPeriodId,
            journalEntryId = v.journalEntryId,
            reversalJournalEntryId = v.reversalJournalEntryId,
            createdBy = v.createdBy,
            postedAt = v.postedAt,
            allocations = allocs
        )
    }

    suspend fun savePaymentVoucher(dto: PaymentVoucherDto, actor: String): PaymentVoucherDto {
        if (dto.id > 0) {
            val existing = dao.getPaymentVoucherById(dto.id) ?: throw IllegalStateException("سند الصرف غير موجود")
            if (existing.status != "draft") throw IllegalStateException("لا يمكن تعديل سند صرف مرحل أو معكوس")
        }
        val dateStr = dto.date.trim().ifBlank { engine.today() }
        val vType = dto.voucherType.trim().uppercase(Locale.US)
        if (vType !in setOf("SUPPLIER", "EXPENSE", "OTHER")) {
            throw IllegalStateException("نوع سند الصرف غير صالح")
        }
        requireCashOrBankAccount(dto.cashAccountId)
        val method = dto.paymentMethod.trim().lowercase(Locale.US)
        if (method !in setOf("cash", "transfer", "cheque")) {
            throw IllegalStateException("طريقة الدفع غير صالحة")
        }
        if (!MoneyMath.isPositive(dto.amount)) {
            throw IllegalStateException("مبلغ سند الصرف يجب أن يكون أكبر من صفر")
        }
        val (curr, fxRate) = engine.resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val amount = MoneyMath.round(dto.amount, curr.decimalPlaces.coerceIn(0, 4))
        val baseAmount = MoneyMath.toBase(amount, fxRate)

        val resolvedTargetAccountId: Int?
        if (vType == "SUPPLIER") {
            val supId = dto.supplierId ?: throw IllegalStateException("يجب اختيار المورد")
            dao.getSupplierById(supId) ?: throw IllegalStateException("المورد غير موجود")
            val apAcc = dao.getAccountBySystemKey("AP") ?: throw IllegalStateException("حساب الموردين غير موجود")
            resolvedTargetAccountId = apAcc.id
            val allocTotal = MoneyMath.sum(dto.allocations.map { it.allocatedAmount })
            if (MoneyMath.subtract(allocTotal, amount) > 0.01) {
                throw IllegalStateException("مجموع التخصيص يتجاوز قيمة سند الصرف")
            }
            for (a in dto.allocations) {
                if (!MoneyMath.isPositive(a.allocatedAmount)) {
                    throw IllegalStateException("مبلغ التخصيص يجب أن يكون أكبر من صفر")
                }
                val inv = dao.getPurchaseInvoiceById(a.invoiceId) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
                if (inv.supplierId != supId || inv.status != "posted" || inv.paymentType != "credit") {
                    throw IllegalStateException("فاتورة المشتريات #${inv.invoiceNo} غير مؤهلة للسداد لهذا المورد")
                }
                val rem = MoneyMath.subtract(inv.netAmount, inv.paidAmount)
                if (MoneyMath.subtract(a.allocatedAmount, rem) > 0.01) {
                    throw IllegalStateException("المبلغ المخصص للفاتورة #${inv.invoiceNo} يتجاوز المتبقي ($rem)")
                }
            }
        } else {
            if (dto.expenseId != null) {
                val exp = dao.getExpenseById(dto.expenseId)
                    ?: throw IllegalStateException("المصروف المرتبط غير موجود")
                if (exp.status != "posted" || exp.paymentMode != "UNPAID") {
                    throw IllegalStateException("يمكن ربط السند فقط بمصروف آجل مرحل غير مسدد")
                }
                val alreadyPaid = dao.getPaymentVouchers().any {
                    it.id != dto.id && it.expenseId == exp.id && it.status == "posted"
                }
                if (alreadyPaid) {
                    throw IllegalStateException("تم سداد هذا المصروف مسبقاً ولا يمكن تكرار صرفه")
                }
                val accrued = dao.getAccountBySystemKey("ACCRUED_EXPENSES")
                    ?: throw IllegalStateException("حساب المصاريف المستحقة غير موجود")
                resolvedTargetAccountId = accrued.id
            } else {
                val tId = dto.targetAccountId ?: throw IllegalStateException("يجب اختيار الحساب المقابل (حساب المصروف أو الحساب المدين)")
                val tAcc = dao.getAccountById(tId) ?: throw IllegalStateException("الحساب المقابل غير موجود")
                if (!tAcc.isLeaf || !tAcc.isActive) {
                    throw IllegalStateException("الحساب المقابل (${tAcc.code} - ${tAcc.name}) غير نشط أو غير قابل للترحيل")
                }
                if (vType == "EXPENSE" && tAcc.type != "EXPENSE") {
                    throw IllegalStateException("يجب اختيار حساب من فئة المصاريف")
                }
                resolvedTargetAccountId = tAcc.id
            }
        }

        val dupNo = if (dto.no > 0) dao.getPaymentVouchers().firstOrNull { it.no == dto.no && it.id != dto.id } else null
        if (dupNo != null) throw IllegalStateException("رقم سند الصرف (${dto.no}) مستخدم مسبقاً")

        val savedId = db.withTransaction {
            val no = if (dto.id > 0) {
                dao.getPaymentVoucherById(dto.id)?.no ?: engine.nextSeq("payment_voucher")
            } else {
                if (dto.no > 0) dto.no else engine.nextSeq("payment_voucher")
            }
            val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
            val entity = PaymentVoucherEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                voucherType = vType,
                supplierId = if (vType == "SUPPLIER") dto.supplierId else null,
                payeeName = dto.payeeName?.trim(),
                cashAccountId = dto.cashAccountId,
                targetAccountId = resolvedTargetAccountId,
                expenseId = if (vType != "SUPPLIER") dto.expenseId else null,
                paymentMethod = method,
                currencyId = curr.id,
                exchangeRate = fxRate,
                amount = amount,
                baseAmount = baseAmount,
                isAdvance = dto.isAdvance || (vType == "SUPPLIER" && dto.allocations.isEmpty()),
                referenceNo = dto.referenceNo?.trim(),
                note = dto.note?.trim(),
                status = "draft",
                branchId = dto.branchId ?: 1,
                financialPeriodId = periodId,
                createdBy = actor
            )
            val vid = if (dto.id > 0) {
                dao.updatePaymentVoucher(entity)
                dao.deletePaymentVoucherAllocations(dto.id)
                dto.id
            } else {
                dao.insertPaymentVoucher(entity).toInt()
            }
            if (vType == "SUPPLIER") {
                for (a in dto.allocations) {
                    val allocAmt = MoneyMath.round(a.allocatedAmount)
                    dao.insertPaymentVoucherAllocation(
                        PaymentVoucherAllocationEntity(
                            voucherId = vid,
                            purchaseInvoiceId = a.invoiceId,
                            allocatedAmount = allocAmt,
                            allocatedBaseAmount = MoneyMath.toBase(allocAmt, fxRate)
                        )
                    )
                }
            }
            engine.audit("PaymentVoucher", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ سند صرف #$no", actor)
            vid
        }
        return getPaymentVoucherDto(savedId)
    }

    suspend fun deletePaymentVoucher(id: Int, actor: String) {
        db.withTransaction {
            val v = dao.getPaymentVoucherById(id) ?: throw IllegalStateException("سند الصرف غير موجود")
            if (v.status != "draft") throw IllegalStateException("لا يمكن حذف سند صرف مرحل أو معكوس")
            dao.deletePaymentVoucherAllocations(id)
            dao.deletePaymentVoucher(id)
            engine.audit("PaymentVoucher", "DELETE", "حذف مسودة سند صرف #${v.no}", actor)
        }
    }

    suspend fun postPaymentVoucher(id: Int, actor: String): PaymentVoucherDto {
        db.withTransaction {
            val v = dao.getPaymentVoucherById(id) ?: throw IllegalStateException("سند الصرف غير موجود")
            if (v.status != "draft") throw IllegalStateException("سند الصرف مرحل أو معكوس مسبقاً")
            val period = engine.requireOpenPeriod(v.date)
            val cashAcc = requireCashOrBankAccount(v.cashAccountId)
            val (curr, fxRate) = engine.resolveCurrencyAndRate(v.currencyId, v.exchangeRate)
            val isForeign = !curr.isDefault
            val baseCash = MoneyMath.toBase(v.amount, fxRate)

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = v.date,
                    description = "قيد سند صرف #${v.no} (${v.voucherType})",
                    referenceNo = v.referenceNo,
                    sourceType = "PAYMENT_VOUCHER",
                    sourceId = v.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRate,
                    createdBy = actor,
                    branchId = v.branchId,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()

            if (v.voucherType == "SUPPLIER") {
                val sup = v.supplierId?.let { dao.getSupplierById(it) }
                    ?: throw IllegalStateException("المورد غير موجود")
                val apAcc = dao.getAccountBySystemKey("AP")!!
                val allocs = dao.getPaymentVoucherAllocations(v.id)
                var allocForeignBd = BigDecimal.ZERO
                var apDebitBaseBd = BigDecimal.ZERO
                for (a in allocs) {
                    val inv = dao.getPurchaseInvoiceById(a.purchaseInvoiceId)
                        ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
                    if (inv.status != "posted" || inv.paymentType != "credit" || inv.supplierId != sup.id) {
                        throw IllegalStateException("فاتورة المشتريات #${inv.invoiceNo} غير مؤهلة للسداد")
                    }
                    val rem = MoneyMath.subtract(inv.netAmount, inv.paidAmount)
                    if (MoneyMath.subtract(a.allocatedAmount, rem) > 0.01) {
                        throw IllegalStateException("المبلغ المخصص يتجاوز المتبقي على الفاتورة #${inv.invoiceNo}")
                    }
                    dao.updatePurchaseInvoice(
                        inv.copy(paidAmount = MoneyMath.add(inv.paidAmount, a.allocatedAmount).coerceAtMost(inv.netAmount))
                    )
                    val allocBd = MoneyMath.bdExact(a.allocatedAmount)
                    allocForeignBd = allocForeignBd.add(allocBd)
                    val invRate = if (inv.exchangeRate > 0.0) inv.exchangeRate else 1.0
                    apDebitBaseBd = apDebitBaseBd.add(allocBd.multiply(MoneyMath.bdExact(invRate)))
                }
                val allocForeign = MoneyMath.round2Double(allocForeignBd)
                if (MoneyMath.subtract(allocForeign, v.amount) > 0.01) {
                    throw IllegalStateException("مجموع التخصيصات يتجاوز قيمة السند")
                }
                val unallocatedBd = MoneyMath.bdExact(v.amount).subtract(allocForeignBd)
                if (unallocatedBd > BigDecimal.ZERO) {
                    apDebitBaseBd = apDebitBaseBd.add(unallocatedBd.multiply(MoneyMath.bdExact(fxRate)))
                }
                val apDebitBase = MoneyMath.round2Double(apDebitBaseBd)

                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = apAcc.id, accountCode = apAcc.code, accountName = apAcc.name,
                        debit = apDebitBase, credit = 0.0,
                        currencyId = curr.id, exchangeRate = fxRate,
                        foreignDebit = if (isForeign) v.amount else 0.0, foreignCredit = 0.0,
                        supplierId = sup.id, branchId = v.branchId, note = "سداد ذمم المورد - سند #${v.no}"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name,
                        debit = 0.0, credit = baseCash,
                        currencyId = curr.id, exchangeRate = fxRate,
                        foreignDebit = 0.0, foreignCredit = if (isForeign) v.amount else 0.0,
                        supplierId = sup.id, branchId = v.branchId, note = "صرف نقدي/بنكي - سند #${v.no}"
                    )
                )
                // If AP settled > cash paid => FX Gain; if cash paid > AP settled => FX Loss
                val fxDiff = MoneyMath.subtract(apDebitBase, baseCash)
                if (fxDiff > 0.005) {
                    val fxGainAcc = dao.getAccountBySystemKey("FX_GAIN")!!
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = fxGainAcc.id, accountCode = fxGainAcc.code, accountName = fxGainAcc.name,
                            debit = 0.0, credit = fxDiff, supplierId = sup.id, branchId = v.branchId, note = "ربح فرق عملة - سند صرف #${v.no}"
                        )
                    )
                } else if (fxDiff < -0.005) {
                    val fxLossAcc = dao.getAccountBySystemKey("FX_LOSS")!!
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = fxLossAcc.id, accountCode = fxLossAcc.code, accountName = fxLossAcc.name,
                            debit = abs(fxDiff), credit = 0.0, supplierId = sup.id, branchId = v.branchId, note = "خسارة فرق عملة - سند صرف #${v.no}"
                        )
                    )
                }
                dao.updateSupplier(sup.copy(currentBalance = MoneyMath.subtract(sup.currentBalance, apDebitBase)))
            } else {
                if (v.expenseId != null) {
                    val alreadyPaid = dao.getPaymentVouchers().any {
                        it.id != v.id && it.expenseId == v.expenseId && it.status == "posted"
                    }
                    if (alreadyPaid) throw IllegalStateException("المصروف مسدد مسبقاً بسند صرف آخر")
                }
                val targetAcc = v.targetAccountId?.let { dao.getAccountById(it) }
                    ?: throw IllegalStateException("الحساب المقابل غير موجود")
                if (!targetAcc.isLeaf || !targetAcc.isActive) {
                    throw IllegalStateException("الحساب المقابل غير نشط أو غير قابل للترحيل")
                }
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = targetAcc.id, accountCode = targetAcc.code, accountName = targetAcc.name,
                        debit = baseCash, credit = 0.0,
                        currencyId = curr.id, exchangeRate = fxRate,
                        foreignDebit = if (isForeign) v.amount else 0.0, foreignCredit = 0.0,
                        branchId = v.branchId, note = v.note ?: "سند صرف #${v.no}"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name,
                        debit = 0.0, credit = baseCash,
                        currencyId = curr.id, exchangeRate = fxRate,
                        foreignDebit = 0.0, foreignCredit = if (isForeign) v.amount else 0.0,
                        branchId = v.branchId, note = "صرف نقدي/بنكي - سند #${v.no}"
                    )
                )
            }

            dao.updatePaymentVoucher(
                v.copy(
                    status = "posted",
                    baseAmount = baseCash,
                    financialPeriodId = period.id,
                    journalEntryId = jeId,
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("PaymentVoucher", "POST", "ترحيل سند صرف #${v.no} بمبلغ $baseCash", actor)
        }
        return getPaymentVoucherDto(id)
    }

    suspend fun reversePaymentVoucher(id: Int, req: ReversalRequest?, actor: String): PaymentVoucherDto {
        db.withTransaction {
            val v = dao.getPaymentVoucherById(id) ?: throw IllegalStateException("سند الصرف غير موجود")
            if (v.status != "posted") throw IllegalStateException("يمكن عكس سندات الصرف المرحلة فقط")
            val revDate = req?.date?.trim()?.takeIf { it.isNotBlank() } ?: engine.today()
            val period = engine.requireOpenPeriod(revDate)
            val origJe = v.journalEntryId?.let { dao.getJournalEntryById(it) }
                ?: throw IllegalStateException("القيد المحاسبي المرتبط غير موجود")
            val origLines = dao.getJournalLinesByEntry(origJe.id)

            val revJeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = revDate,
                    description = "عكس سند صرف #${v.no}${req?.reason?.let { " ($it)" } ?: ""}",
                    referenceNo = v.referenceNo,
                    sourceType = "REVERSAL",
                    sourceId = origJe.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = v.currencyId,
                    exchangeRate = v.exchangeRate,
                    createdBy = actor,
                    branchId = v.branchId,
                    reversalOfId = origJe.id,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()
            for (l in origLines) {
                dao.insertJournalLine(
                    l.copy(
                        id = 0,
                        journalEntryId = revJeId,
                        debit = l.credit,
                        credit = l.debit,
                        foreignDebit = l.foreignCredit,
                        foreignCredit = l.foreignDebit,
                        branchId = l.branchId ?: v.branchId,
                        note = "عكس: ${l.note ?: ""}".trim()
                    )
                )
            }
            dao.updateJournalEntry(origJe.copy(status = "reversed", reversedById = revJeId))

            if (v.voucherType == "SUPPLIER" && v.supplierId != null) {
                val allocs = dao.getPaymentVoucherAllocations(v.id)
                for (a in allocs) {
                    dao.getPurchaseInvoiceById(a.purchaseInvoiceId)?.let { inv ->
                        val revertedPaid = MoneyMath.subtract(inv.paidAmount, a.allocatedAmount).coerceAtLeast(0.0)
                        dao.updatePurchaseInvoice(inv.copy(paidAmount = revertedPaid))
                    }
                }
                val apLineDebit = MoneyMath.sum(origLines.filter { it.accountCode == "2101" }.map { it.debit })
                val revertBal = if (MoneyMath.isPositive(apLineDebit)) apLineDebit else v.baseAmount
                dao.getSupplierById(v.supplierId)?.let { sup ->
                    dao.updateSupplier(sup.copy(currentBalance = MoneyMath.add(sup.currentBalance, revertBal)))
                }
            }
            dao.updatePaymentVoucher(v.copy(status = "reversed", reversalJournalEntryId = revJeId))
            engine.audit("PaymentVoucher", "REVERSE", "عكس سند صرف #${v.no}", actor)
        }
        return getPaymentVoucherDto(id)
    }

    // ==================== EXPENSES ====================

    suspend fun getExpenses(): List<ExpenseDto> =
        dao.getExpenses().map { mapExpenseDto(it) }

    suspend fun getExpenseDto(id: Int): ExpenseDto {
        val e = dao.getExpenseById(id) ?: throw IllegalStateException("المصروف غير موجود")
        return mapExpenseDto(e)
    }

    private suspend fun mapExpenseDto(e: ExpenseEntity): ExpenseDto {
        val expAcc = dao.getAccountById(e.expenseAccountId)
        val cashAcc = e.cashAccountId?.let { dao.getAccountById(it) }
        val curr = dao.getCurrencies().firstOrNull { it.id == e.currencyId }
        val effTaxable = if (e.taxableAmount > 0.0) e.taxableAmount else e.amount
        return ExpenseDto(
            id = e.id,
            no = e.no,
            date = e.date,
            expenseAccountId = e.expenseAccountId,
            expenseAccountName = expAcc?.name ?: "",
            categoryName = e.categoryName.ifBlank { expAcc?.name ?: "" },
            payeeName = e.payeeName,
            paymentMode = e.paymentMode,
            cashAccountId = e.cashAccountId,
            cashAccountName = cashAcc?.name ?: "",
            currencyId = e.currencyId,
            currencyCode = curr?.code ?: "SAR",
            exchangeRate = e.exchangeRate,
            amount = e.amount,
            taxConfigId = e.taxConfigId,
            taxCode = e.taxCode,
            taxName = e.taxName,
            taxRate = e.taxRate,
            taxType = e.taxType,
            isTaxInclusive = e.isTaxInclusive,
            isTaxExempt = e.isTaxExempt,
            taxableAmount = effTaxable,
            taxAmount = e.taxAmount,
            netAmount = e.netAmount,
            baseNetAmount = e.baseNetAmount,
            referenceNo = e.referenceNo,
            note = e.note,
            status = e.status,
            branchId = e.branchId,
            financialPeriodId = e.financialPeriodId,
            journalEntryId = e.journalEntryId,
            reversalJournalEntryId = e.reversalJournalEntryId,
            createdBy = e.createdBy,
            postedAt = e.postedAt
        )
    }

    suspend fun saveExpense(dto: ExpenseDto, actor: String): ExpenseDto {
        if (dto.id > 0) {
            val existing = dao.getExpenseById(dto.id) ?: throw IllegalStateException("المصروف غير موجود")
            if (existing.status != "draft") throw IllegalStateException("لا يمكن تعديل مصروف مرحل أو معكوس")
        }
        val dateStr = dto.date.trim().ifBlank { engine.today() }
        val expAcc = dao.getAccountById(dto.expenseAccountId)
            ?: throw IllegalStateException("حساب المصروف غير موجود")
        if (!expAcc.isLeaf || !expAcc.isActive || expAcc.type != "EXPENSE") {
            throw IllegalStateException("الحساب (${expAcc.code} - ${expAcc.name}) غير صالح كحساب مصروفات نشط")
        }
        val mode = dto.paymentMode.trim().uppercase(Locale.US)
        if (mode !in setOf("PAID", "UNPAID")) {
            throw IllegalStateException("حالة دفع المصروف يجب أن تكون PAID أو UNPAID")
        }
        if (mode == "PAID") {
            val cId = dto.cashAccountId ?: throw IllegalStateException("يجب اختيار حساب الصندوق أو البنك للمصروف المدفوع")
            requireCashOrBankAccount(cId)
        }
        if (!MoneyMath.isPositive(dto.amount) || dto.taxAmount < 0.0) {
            throw IllegalStateException("مبلغ المصروف أو الضريبة غير صالح")
        }
        val (curr, fxRate) = engine.resolveCurrencyAndRate(dto.currencyId, dto.exchangeRate)
        val dec = curr.decimalPlaces.coerceIn(0, 4)

        val hasConfigOverride = dto.taxConfigId != null ||
            !dto.taxCode.isNullOrBlank() ||
            dto.taxRate != null ||
            dto.isTaxInclusive != null ||
            dto.isTaxExempt != null

        val amt: Double
        val taxableAmt: Double
        val tax: Double
        val net: Double
        val resolvedConfigId: Int?
        val resolvedCode: String
        val resolvedName: String
        val resolvedRate: Double
        val resolvedType: String
        val resolvedInclusive: Boolean
        val resolvedExempt: Boolean

        if (hasConfigOverride) {
            val profile = engine.taxEngine.resolveHeaderProfile(
                documentDate = dateStr,
                requestedTaxConfigId = dto.taxConfigId,
                requestedTaxCode = dto.taxCode,
                requestedRate = dto.taxRate,
                requestedInclusive = dto.isTaxInclusive,
                requestedExempt = dto.isTaxExempt,
                partnerIsTaxExempt = false,
                defaultZeroIfUnconfigured = true
            )
            val calc = TaxMath.computeAmountTax(
                amount = dto.amount,
                taxRate = profile.rate,
                isInclusive = profile.isInclusive,
                isExempt = profile.isExempt,
                taxType = profile.taxType,
                decimals = dec
            )
            amt = MoneyMath.round(dto.amount, dec)
            taxableAmt = calc.first
            tax = calc.second
            net = calc.third
            resolvedConfigId = profile.taxConfigId
            resolvedCode = profile.code
            resolvedName = profile.name
            resolvedRate = profile.rate
            resolvedType = profile.taxType
            resolvedInclusive = profile.isInclusive
            resolvedExempt = profile.isExempt
        } else {
            amt = MoneyMath.round(dto.amount, dec)
            taxableAmt = amt
            tax = MoneyMath.round(dto.taxAmount, dec)
            net = MoneyMath.add(amt, tax, dec)
            resolvedConfigId = null
            resolvedCode = if (tax > 0.0) "CUSTOM" else "ZERO"
            resolvedName = if (tax > 0.0) "ضريبة مدخلات" else "بدون ضريبة"
            resolvedRate = if (tax > 0.0 && amt > 0.0) MoneyMath.divide(tax, amt, 4) else 0.0
            resolvedType = if (tax > 0.0) "VAT" else "ZERO_RATED"
            resolvedInclusive = false
            resolvedExempt = false
        }
        val baseNet = MoneyMath.toBase(net, fxRate)

        val savedId = db.withTransaction {
            val no = if (dto.id > 0) {
                dao.getExpenseById(dto.id)?.no ?: engine.nextSeq("expense")
            } else {
                if (dto.no > 0) dto.no else engine.nextSeq("expense")
            }
            val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
            val entity = ExpenseEntity(
                id = dto.id,
                no = no,
                date = dateStr,
                expenseAccountId = expAcc.id,
                categoryName = dto.categoryName.trim().ifBlank { expAcc.name },
                payeeName = dto.payeeName?.trim(),
                paymentMode = mode,
                cashAccountId = if (mode == "PAID") dto.cashAccountId else null,
                currencyId = curr.id,
                exchangeRate = fxRate,
                amount = amt,
                taxConfigId = resolvedConfigId,
                taxCode = resolvedCode,
                taxName = resolvedName,
                taxRate = resolvedRate,
                taxType = resolvedType,
                isTaxInclusive = resolvedInclusive,
                isTaxExempt = resolvedExempt,
                taxableAmount = taxableAmt,
                taxAmount = tax,
                netAmount = net,
                baseNetAmount = baseNet,
                referenceNo = dto.referenceNo?.trim(),
                note = dto.note?.trim(),
                status = "draft",
                branchId = dto.branchId ?: 1,
                financialPeriodId = periodId,
                createdBy = actor
            )
            val eid = if (dto.id > 0) {
                dao.updateExpense(entity)
                dto.id
            } else {
                dao.insertExpense(entity).toInt()
            }
            engine.audit("Expense", if (dto.id > 0) "UPDATE" else "CREATE", "حفظ مصروف #$no (${expAcc.name})", actor)
            eid
        }
        return getExpenseDto(savedId)
    }

    suspend fun deleteExpense(id: Int, actor: String) {
        db.withTransaction {
            val e = dao.getExpenseById(id) ?: throw IllegalStateException("المصروف غير موجود")
            if (e.status != "draft") throw IllegalStateException("لا يمكن حذف مصروف مرحل أو معكوس")
            dao.deleteExpense(id)
            engine.audit("Expense", "DELETE", "حذف مسودة مصروف #${e.no}", actor)
        }
    }

    suspend fun postExpense(id: Int, actor: String): ExpenseDto {
        db.withTransaction {
            val e = dao.getExpenseById(id) ?: throw IllegalStateException("المصروف غير موجود")
            if (e.status != "draft" || e.journalEntryId != null) {
                throw IllegalStateException("تم ترحيل هذا المصروف مسبقاً ولا يمكن تكرار الترحيل")
            }
            val period = engine.requireOpenPeriod(e.date)
            val expAcc = dao.getAccountById(e.expenseAccountId)
                ?: throw IllegalStateException("حساب المصروف غير موجود")
            if (!expAcc.isLeaf || !expAcc.isActive || expAcc.type != "EXPENSE") {
                throw IllegalStateException("حساب المصروف غير نشط أو غير صالح")
            }
            val creditAcc = if (e.paymentMode == "PAID") {
                requireCashOrBankAccount(e.cashAccountId ?: throw IllegalStateException("حساب الدفع مطلوب"))
            } else {
                dao.getAccountBySystemKey("ACCRUED_EXPENSES")
                    ?: throw IllegalStateException("حساب المصاريف المستحقة غير موجود")
            }
            val (curr, fxRate) = engine.resolveCurrencyAndRate(e.currencyId, e.exchangeRate)
            val isForeign = !curr.isDefault

            val foreignTaxable = if (e.taxableAmount > 0.0 || e.isTaxInclusive) e.taxableAmount else e.amount
            val baseNet = MoneyMath.toBase(e.netAmount, fxRate)
            val baseTax = MoneyMath.toBase(e.taxAmount, fxRate)
            var baseExp = MoneyMath.toBase(foreignTaxable, fxRate)
            val diff = MoneyMath.subtract(baseNet, MoneyMath.add(baseExp, baseTax))
            if (!MoneyMath.isZero(diff)) baseExp = MoneyMath.add(baseExp, diff)

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = e.date,
                    description = "قيد مصروف #${e.no}: ${expAcc.name}${e.payeeName?.let { " - $it" } ?: ""}",
                    referenceNo = e.referenceNo,
                    sourceType = "EXPENSE",
                    sourceId = e.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = curr.id,
                    exchangeRate = fxRate,
                    createdBy = actor,
                    branchId = e.branchId,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()

            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = expAcc.id, accountCode = expAcc.code, accountName = expAcc.name,
                    debit = baseExp, credit = 0.0,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = if (isForeign) foreignTaxable else 0.0, foreignCredit = 0.0,
                    branchId = e.branchId, note = e.note ?: expAcc.name
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val resolvedTaxAccId = engine.taxEngine.resolveTaxAccountId(e.taxConfigId, isSalesOutput = false)
                val taxInAcc = (resolvedTaxAccId?.let { dao.getAccountById(it) }) ?: dao.getAccountBySystemKey("TAX_INPUT")!!
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = taxInAcc.id, accountCode = taxInAcc.code, accountName = taxInAcc.name,
                        debit = baseTax, credit = 0.0,
                        currencyId = curr.id, exchangeRate = fxRate,
                        foreignDebit = if (isForeign) e.taxAmount else 0.0, foreignCredit = 0.0,
                        branchId = e.branchId, note = "ضريبة مدخلات مصروف #${e.no}"
                    )
                )
            }
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name,
                    debit = 0.0, credit = baseNet,
                    currencyId = curr.id, exchangeRate = fxRate,
                    foreignDebit = 0.0, foreignCredit = if (isForeign) e.netAmount else 0.0,
                    branchId = e.branchId, note = if (e.paymentMode == "PAID") "دفع مصروف #${e.no}" else "مصروف مستحق #${e.no}"
                )
            )

            dao.updateExpense(
                e.copy(
                    status = "posted",
                    baseNetAmount = baseNet,
                    financialPeriodId = period.id,
                    journalEntryId = jeId,
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("Expense", "POST", "ترحيل مصروف #${e.no} بقيمة $baseNet", actor)
        }
        return getExpenseDto(id)
    }

    suspend fun reverseExpense(id: Int, req: ReversalRequest?, actor: String): ExpenseDto {
        db.withTransaction {
            val e = dao.getExpenseById(id) ?: throw IllegalStateException("المصروف غير موجود")
            if (e.status != "posted") throw IllegalStateException("يمكن عكس المصاريف المرحلة فقط")
            val hasPostedPayment = dao.getPaymentVouchers().any { it.expenseId == e.id && it.status == "posted" }
            if (hasPostedPayment) {
                throw IllegalStateException("يوجد سند صرف مرحل مرتبط بهذا المصروف؛ يرجى عكس سند الصرف أولاً")
            }
            val revDate = req?.date?.trim()?.takeIf { it.isNotBlank() } ?: engine.today()
            val period = engine.requireOpenPeriod(revDate)
            val origJe = e.journalEntryId?.let { dao.getJournalEntryById(it) }
                ?: throw IllegalStateException("القيد المحاسبي المرتبط غير موجود")
            val origLines = dao.getJournalLinesByEntry(origJe.id)

            val revJeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = revDate,
                    description = "عكس مصروف #${e.no}${req?.reason?.let { " ($it)" } ?: ""}",
                    referenceNo = e.referenceNo,
                    sourceType = "REVERSAL",
                    sourceId = origJe.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = e.currencyId,
                    exchangeRate = e.exchangeRate,
                    createdBy = actor,
                    branchId = e.branchId,
                    reversalOfId = origJe.id,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()
            for (l in origLines) {
                dao.insertJournalLine(
                    l.copy(
                        id = 0,
                        journalEntryId = revJeId,
                        debit = l.credit,
                        credit = l.debit,
                        foreignDebit = l.foreignCredit,
                        foreignCredit = l.foreignDebit,
                        branchId = l.branchId ?: e.branchId,
                        note = "عكس: ${l.note ?: ""}".trim()
                    )
                )
            }
            dao.updateJournalEntry(origJe.copy(status = "reversed", reversedById = revJeId))
            dao.updateExpense(e.copy(status = "reversed", reversalJournalEntryId = revJeId))
            engine.audit("Expense", "REVERSE", "عكس مصروف #${e.no}", actor)
        }
        return getExpenseDto(id)
    }
}
