package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.network.*
import com.example.util.MoneyMath
import com.example.util.TaxMath
import java.math.BigDecimal
import java.util.Locale

class AccountingVoucherExpenseEngine(private val engine: AccountingEngine) {
    private val db: AppDatabase get() = engine.db
    private val dao: AccountingDao get() = engine.dao

    private fun fmtDec(v: BigDecimal, minScale: Int = 2): String = MoneyMath.formatDecimal(v, minScale)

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
        val currencies = dao.getCurrencies()
        val currById = currencies.associateBy { it.id }
        val curr = currById[v.currencyId]
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val allocs = dao.getReceiptVoucherAllocations(v.id).map { a ->
            val inv = dao.getSalesInvoiceById(a.salesInvoiceId)
            val invDec = inv?.let { (currById[it.currencyId]?.decimalPlaces ?: dec).coerceIn(0, 6) } ?: dec
            val netBd = inv?.let { MoneyMath.round(it.netAmount, invDec) } ?: BigDecimal.ZERO
            val paidBd = inv?.let { MoneyMath.round(it.paidAmount, invDec) } ?: BigDecimal.ZERO
            val remainingBd = if (inv != null) {
                val retCreditBd = InvoiceBalanceHelper.postedSalesReturnCreditForInvoice(inv, dao)
                InvoiceBalanceHelper.computeInvoiceBalance(
                    status = inv.status,
                    paymentType = inv.paymentType,
                    netAmount = netBd,
                    paidAmount = paidBd,
                    postedReturnCredit = retCreditBd,
                    scale = invDec
                ).outstanding
            } else BigDecimal.ZERO
            VoucherAllocationDto(
                invoiceId = a.salesInvoiceId,
                invoiceNo = inv?.no ?: 0,
                invoiceDate = inv?.date ?: "",
                invoiceNetAmount = netBd.toDouble(),
                invoicePaidAmount = paidBd.toDouble(),
                invoiceRemainingAmount = remainingBd.toDouble(),
                allocatedAmount = a.allocatedAmount.toDouble(),
                allocatedBaseAmount = a.allocatedBaseAmount.toDouble(),
                invoiceNetAmountDecimal = fmtDec(netBd, invDec),
                invoicePaidAmountDecimal = fmtDec(paidBd, invDec),
                invoiceRemainingAmountDecimal = fmtDec(remainingBd, invDec),
                allocatedAmountDecimal = fmtDec(a.allocatedAmount, dec),
                allocatedBaseAmountDecimal = fmtDec(a.allocatedBaseAmount, 2)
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
            exchangeRate = v.exchangeRate.toDouble(),
            amount = v.amount.toDouble(),
            baseAmount = v.baseAmount.toDouble(),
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
            allocations = allocs,
            exchangeRateDecimal = fmtDec(v.exchangeRate, 0),
            amountDecimal = fmtDec(v.amount, dec),
            baseAmountDecimal = fmtDec(v.baseAmount, 2)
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
        val rawAmountBd = MoneyMath.bdOrNull(dto.amountDecimal) ?: MoneyMath.bdExact(dto.amount)
        val reqFxBd = MoneyMath.bdOrNull(dto.exchangeRateDecimal) ?: MoneyMath.bdExact(dto.exchangeRate)
        val (curr, fxRateBd) = engine.resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val dec = curr.decimalPlaces.coerceIn(0, 6)
        if (!MoneyMath.isPositive(rawAmountBd, dec)) {
            throw IllegalStateException("مبلغ سند القبض يجب أن يكون أكبر من صفر")
        }
        val amountBd = MoneyMath.round(rawAmountBd, dec)
        val baseAmountBd = MoneyMath.toBase(amountBd, fxRateBd)

        val savedId = db.withTransaction {
            if (dto.id > 0) {
                val existingTx = dao.getReceiptVoucherById(dto.id) ?: throw IllegalStateException("سند القبض غير موجود")
                if (existingTx.status != "draft") throw IllegalStateException("لا يمكن تعديل سند قبض مرحل أو معكوس")
            }
            val dupNo = if (dto.no > 0) dao.getReceiptVouchers().firstOrNull { it.no == dto.no && it.id != dto.id } else null
            if (dupNo != null) throw IllegalStateException("رقم سند القبض (${dto.no}) مستخدم مسبقاً")

            val currById = dao.getCurrencies().associateBy { it.id }
            val voucherTol = if (dec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
            val seenInvoiceIds = hashSetOf<Int>()
            val allocatedByInvoice = hashMapOf<Int, BigDecimal>()
            val allocPairs = mutableListOf<Pair<VoucherAllocationDto, BigDecimal>>()
            var allocTotalBd = BigDecimal.ZERO

            for (a in dto.allocations) {
                val rawAlloc = MoneyMath.bdOrNull(a.allocatedAmountDecimal) ?: MoneyMath.bdExact(a.allocatedAmount)
                if (rawAlloc <= BigDecimal.ZERO) {
                    throw IllegalStateException("قيمة التخصيص للفاتورة يجب أن تكون أكبر من صفر")
                }
                if (!seenInvoiceIds.add(a.invoiceId)) {
                    throw IllegalStateException("لا يمكن تكرار نفس الفاتورة (#${a.invoiceId}) أكثر من مرة في نفس السند")
                }
                val inv = dao.getSalesInvoiceById(a.invoiceId) ?: throw IllegalStateException("الفاتورة المخصصة غير موجودة")
                if (inv.customerId != cust.id || inv.status != "posted" || inv.paymentType != "credit") {
                    throw IllegalStateException("الفاتورة #${inv.no} غير مؤهلة للتحصيل لهذا العميل")
                }
                if (inv.currencyId != curr.id) {
                    throw IllegalStateException("عملة سند القبض لا تطابق عملة الفاتورة #${inv.no}؛ التخصيص بعملة مختلفة غير مدعوم")
                }
                val invDec = (currById[inv.currencyId]?.decimalPlaces ?: dec).coerceIn(0, 6)
                val invTol = if (invDec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
                val allocAmtBd = MoneyMath.round(rawAlloc, invDec)
                if (!MoneyMath.isPositive(allocAmtBd, invDec)) {
                    throw IllegalStateException("قيمة التخصيص للفاتورة #${inv.no} يجب أن تكون أكبر من صفر")
                }
                val cumulativeAlloc = (allocatedByInvoice[inv.id] ?: BigDecimal.ZERO).add(allocAmtBd)
                val retCreditBd = InvoiceBalanceHelper.postedSalesReturnCreditForInvoice(inv, dao)
                val remBd = InvoiceBalanceHelper.computeInvoiceBalance(
                    status = inv.status,
                    paymentType = inv.paymentType,
                    netAmount = inv.netAmount,
                    paidAmount = inv.paidAmount,
                    postedReturnCredit = retCreditBd,
                    scale = invDec
                ).outstanding
                if (cumulativeAlloc.subtract(remBd) > invTol) {
                    throw IllegalStateException("المبلغ المخصص للفاتورة #${inv.no} يتجاوز المتبقي (${fmtDec(remBd, invDec)})")
                }
                allocatedByInvoice[inv.id] = cumulativeAlloc
                allocTotalBd = allocTotalBd.add(allocAmtBd)
                allocPairs += a to allocAmtBd
            }
            if (allocTotalBd.subtract(amountBd) > voucherTol) {
                throw IllegalStateException("مجموع التخصيص على الفواتير (${fmtDec(allocTotalBd, dec)}) يتجاوز قيمة السند (${fmtDec(amountBd, dec)})")
            }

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
                exchangeRate = fxRateBd,
                amount = amountBd,
                baseAmount = baseAmountBd,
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
            for ((a, allocAmtBd) in allocPairs) {
                dao.insertReceiptVoucherAllocation(
                    ReceiptVoucherAllocationEntity(
                        voucherId = vid,
                        salesInvoiceId = a.invoiceId,
                        allocatedAmount = allocAmtBd,
                        allocatedBaseAmount = MoneyMath.toBase(allocAmtBd, fxRateBd)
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
            val (curr, fxRateBd) = engine.resolveCurrencyAndRateBd(v.currencyId, v.exchangeRate)
            val dec = curr.decimalPlaces.coerceIn(0, 6)
            val isForeign = !curr.isDefault

            val currById = dao.getCurrencies().associateBy { it.id }
            val voucherTol = if (dec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
            val seenInvoiceIds = hashSetOf<Int>()
            val allocatedByInvoice = hashMapOf<Int, BigDecimal>()
            val allocs = dao.getReceiptVoucherAllocations(v.id)
            var allocatedForeignBd = BigDecimal.ZERO
            var arCreditBaseBd = BigDecimal.ZERO

            for (a in allocs) {
                if (!seenInvoiceIds.add(a.salesInvoiceId)) {
                    throw IllegalStateException("لا يمكن تكرار نفس الفاتورة (#${a.salesInvoiceId}) أكثر من مرة في نفس السند")
                }
                val inv = dao.getSalesInvoiceById(a.salesInvoiceId)
                    ?: throw IllegalStateException("الفاتورة #${a.salesInvoiceId} غير موجودة")
                if (inv.status != "posted" || inv.paymentType != "credit" || inv.customerId != cust.id) {
                    throw IllegalStateException("الفاتورة #${inv.no} غير صالحة للسداد")
                }
                if (inv.currencyId != curr.id) {
                    throw IllegalStateException("عملة سند القبض لا تطابق عملة الفاتورة #${inv.no}؛ التخصيص بعملة مختلفة غير مدعوم")
                }
                val invDec = (currById[inv.currencyId]?.decimalPlaces ?: dec).coerceIn(0, 6)
                val invTol = if (invDec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
                val allocDec = MoneyMath.round(a.allocatedAmount, invDec)
                if (!MoneyMath.isPositive(allocDec, invDec)) {
                    throw IllegalStateException("قيمة التخصيص للفاتورة #${inv.no} يجب أن تكون أكبر من صفر")
                }
                val cumulativeAlloc = (allocatedByInvoice[inv.id] ?: BigDecimal.ZERO).add(allocDec)
                val retCreditBd = InvoiceBalanceHelper.postedSalesReturnCreditForInvoice(inv, dao)
                val remBd = InvoiceBalanceHelper.computeInvoiceBalance(
                    status = inv.status,
                    paymentType = inv.paymentType,
                    netAmount = inv.netAmount,
                    paidAmount = inv.paidAmount,
                    postedReturnCredit = retCreditBd,
                    scale = invDec
                ).outstanding
                if (cumulativeAlloc.subtract(remBd) > invTol) {
                    throw IllegalStateException("المبلغ المخصص للفاتورة #${inv.no} يتجاوز الرصيد المتبقي (${fmtDec(remBd, invDec)})")
                }
                allocatedByInvoice[inv.id] = cumulativeAlloc
                val invNet = MoneyMath.round(inv.netAmount, invDec)
                val newPaid = MoneyMath.round(inv.paidAmount.add(allocDec), invDec).min(invNet)
                dao.updateSalesInvoice(inv.copy(paidAmount = newPaid))
                allocatedForeignBd = allocatedForeignBd.add(allocDec)
                val invRate = if (inv.exchangeRate > BigDecimal.ZERO) inv.exchangeRate else BigDecimal.ONE
                arCreditBaseBd = arCreditBaseBd.add(allocDec.multiply(invRate))
            }

            if (allocatedForeignBd.subtract(v.amount) > voucherTol) {
                throw IllegalStateException("مجموع التخصيصات يتجاوز قيمة السند")
            }
            val unallocatedForeignBd = v.amount.subtract(allocatedForeignBd)
            if (unallocatedForeignBd > BigDecimal.ZERO) {
                arCreditBaseBd = arCreditBaseBd.add(unallocatedForeignBd.multiply(fxRateBd))
            }
            val arCreditBase = MoneyMath.round2(arCreditBaseBd)
            val baseCash = MoneyMath.toBase(v.amount, fxRateBd)
            val fxDiff = baseCash.subtract(arCreditBase)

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
                    exchangeRate = fxRateBd,
                    createdBy = actor,
                    branchId = v.branchId,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()

            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name,
                    debit = baseCash, credit = BigDecimal.ZERO,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = if (isForeign) v.amount else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                    customerId = cust.id, branchId = v.branchId, note = "تحصيل سند قبض #${v.no}"
                )
            )
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = arAcc.id, accountCode = arAcc.code, accountName = arAcc.name,
                    debit = BigDecimal.ZERO, credit = arCreditBase,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) v.amount else BigDecimal.ZERO,
                    customerId = cust.id, branchId = v.branchId, note = "تسوية ذمم العميل - سند #${v.no}"
                )
            )
            if (fxDiff > BigDecimal("0.005")) {
                val fxGainAcc = dao.getAccountBySystemKey("FX_GAIN")!!
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = fxGainAcc.id, accountCode = fxGainAcc.code, accountName = fxGainAcc.name,
                        debit = BigDecimal.ZERO, credit = fxDiff, customerId = cust.id, branchId = v.branchId, note = "ربح فرق عملة - سند قبض #${v.no}"
                    )
                )
            } else if (fxDiff < BigDecimal("-0.005")) {
                val fxLossAcc = dao.getAccountBySystemKey("FX_LOSS")!!
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = fxLossAcc.id, accountCode = fxLossAcc.code, accountName = fxLossAcc.name,
                        debit = fxDiff.abs(), credit = BigDecimal.ZERO, customerId = cust.id, branchId = v.branchId, note = "خسارة فرق عملة - سند قبض #${v.no}"
                    )
                )
            }

            dao.updateCustomer(cust.copy(currentBalance = MoneyMath.round2(cust.currentBalance.subtract(arCreditBase))))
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

            val currById = dao.getCurrencies().associateBy { it.id }
            val allocs = dao.getReceiptVoucherAllocations(v.id)
            for (a in allocs) {
                dao.getSalesInvoiceById(a.salesInvoiceId)?.let { inv ->
                    if (inv.currencyId != v.currencyId) {
                        throw IllegalStateException("لا يمكن عكس تخصيص سند القبض على الفاتورة #${inv.no} لاختلاف العملة")
                    }
                    val invDec = (currById[inv.currencyId]?.decimalPlaces ?: 2).coerceIn(0, 6)
                    val revertedPaid = MoneyMath.round(
                        inv.paidAmount.subtract(a.allocatedAmount).max(BigDecimal.ZERO),
                        invDec
                    )
                    dao.updateSalesInvoice(inv.copy(paidAmount = revertedPaid))
                }
            }
            val arLineCredit = MoneyMath.sumBd(origLines.filter { it.accountCode == "1103" }.map { it.credit })
            val revertBal = if (MoneyMath.isPositive(arLineCredit)) arLineCredit else v.baseAmount
            dao.getCustomerById(v.customerId)?.let { cust ->
                dao.updateCustomer(cust.copy(currentBalance = MoneyMath.round2(cust.currentBalance.add(revertBal))))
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
        val currById = dao.getCurrencies().associateBy { it.id }
        val curr = currById[v.currencyId]
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val allocs = dao.getPaymentVoucherAllocations(v.id).map { a ->
            val inv = dao.getPurchaseInvoiceById(a.purchaseInvoiceId)
            val invDec = inv?.let { (currById[it.currencyId]?.decimalPlaces ?: dec).coerceIn(0, 6) } ?: dec
            val netBd = inv?.let { MoneyMath.round(it.netAmount, invDec) } ?: BigDecimal.ZERO
            val paidBd = inv?.let { MoneyMath.round(it.paidAmount, invDec) } ?: BigDecimal.ZERO
            val remainingBd = if (inv != null) {
                val retCreditBd = InvoiceBalanceHelper.postedPurchaseReturnCreditForInvoice(inv, dao)
                InvoiceBalanceHelper.computeInvoiceBalance(
                    status = inv.status,
                    paymentType = inv.paymentType,
                    netAmount = netBd,
                    paidAmount = paidBd,
                    postedReturnCredit = retCreditBd,
                    scale = invDec
                ).outstanding
            } else BigDecimal.ZERO
            VoucherAllocationDto(
                invoiceId = a.purchaseInvoiceId,
                invoiceNo = inv?.invoiceNo ?: 0,
                invoiceDate = inv?.date ?: "",
                invoiceNetAmount = netBd.toDouble(),
                invoicePaidAmount = paidBd.toDouble(),
                invoiceRemainingAmount = remainingBd.toDouble(),
                allocatedAmount = a.allocatedAmount.toDouble(),
                allocatedBaseAmount = a.allocatedBaseAmount.toDouble(),
                invoiceNetAmountDecimal = fmtDec(netBd, invDec),
                invoicePaidAmountDecimal = fmtDec(paidBd, invDec),
                invoiceRemainingAmountDecimal = fmtDec(remainingBd, invDec),
                allocatedAmountDecimal = fmtDec(a.allocatedAmount, dec),
                allocatedBaseAmountDecimal = fmtDec(a.allocatedBaseAmount, 2)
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
            exchangeRate = v.exchangeRate.toDouble(),
            amount = v.amount.toDouble(),
            baseAmount = v.baseAmount.toDouble(),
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
            allocations = allocs,
            exchangeRateDecimal = fmtDec(v.exchangeRate, 0),
            amountDecimal = fmtDec(v.amount, dec),
            baseAmountDecimal = fmtDec(v.baseAmount, 2)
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
        val rawAmountBd = MoneyMath.bdOrNull(dto.amountDecimal) ?: MoneyMath.bdExact(dto.amount)
        val reqFxBd = MoneyMath.bdOrNull(dto.exchangeRateDecimal) ?: MoneyMath.bdExact(dto.exchangeRate)
        val (curr, fxRateBd) = engine.resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val dec = curr.decimalPlaces.coerceIn(0, 6)
        if (!MoneyMath.isPositive(rawAmountBd, dec)) {
            throw IllegalStateException("مبلغ سند الصرف يجب أن يكون أكبر من صفر")
        }
        val amountBd = MoneyMath.round(rawAmountBd, dec)
        val baseAmountBd = MoneyMath.toBase(amountBd, fxRateBd)

        val resolvedTargetAccountId: Int?
        if (vType == "SUPPLIER") {
            val supId = dto.supplierId ?: throw IllegalStateException("يجب اختيار المورد")
            dao.getSupplierById(supId) ?: throw IllegalStateException("المورد غير موجود")
            val apAcc = dao.getAccountBySystemKey("AP") ?: throw IllegalStateException("حساب الموردين غير موجود")
            resolvedTargetAccountId = apAcc.id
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

        val savedId = db.withTransaction {
            if (dto.id > 0) {
                val existingTx = dao.getPaymentVoucherById(dto.id) ?: throw IllegalStateException("سند الصرف غير موجود")
                if (existingTx.status != "draft") throw IllegalStateException("لا يمكن تعديل سند صرف مرحل أو معكوس")
            }
            val dupNo = if (dto.no > 0) dao.getPaymentVouchers().firstOrNull { it.no == dto.no && it.id != dto.id } else null
            if (dupNo != null) throw IllegalStateException("رقم سند الصرف (${dto.no}) مستخدم مسبقاً")

            val allocPairs = mutableListOf<Pair<VoucherAllocationDto, BigDecimal>>()
            if (vType == "SUPPLIER") {
                val supId = dto.supplierId ?: throw IllegalStateException("يجب اختيار المورد")
                val currById = dao.getCurrencies().associateBy { it.id }
                val voucherTol = if (dec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
                val seenInvoiceIds = hashSetOf<Int>()
                val allocatedByInvoice = hashMapOf<Int, BigDecimal>()
                var allocTotalBd = BigDecimal.ZERO
                for (a in dto.allocations) {
                    val rawAlloc = MoneyMath.bdOrNull(a.allocatedAmountDecimal) ?: MoneyMath.bdExact(a.allocatedAmount)
                    if (rawAlloc <= BigDecimal.ZERO) {
                        throw IllegalStateException("مبلغ التخصيص يجب أن يكون أكبر من صفر")
                    }
                    if (!seenInvoiceIds.add(a.invoiceId)) {
                        throw IllegalStateException("لا يمكن تكرار نفس الفاتورة (#${a.invoiceId}) أكثر من مرة في نفس السند")
                    }
                    val inv = dao.getPurchaseInvoiceById(a.invoiceId) ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
                    if (inv.supplierId != supId || inv.status != "posted" || inv.paymentType != "credit") {
                        throw IllegalStateException("فاتورة المشتريات #${inv.invoiceNo} غير مؤهلة للسداد لهذا المورد")
                    }
                    if (inv.currencyId != curr.id) {
                        throw IllegalStateException("عملة سند الصرف لا تطابق عملة الفاتورة #${inv.invoiceNo}؛ التخصيص بعملة مختلفة غير مدعوم")
                    }
                    val invDec = (currById[inv.currencyId]?.decimalPlaces ?: dec).coerceIn(0, 6)
                    val invTol = if (invDec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
                    val allocAmtBd = MoneyMath.round(rawAlloc, invDec)
                    if (!MoneyMath.isPositive(allocAmtBd, invDec)) {
                        throw IllegalStateException("مبلغ التخصيص للفاتورة #${inv.invoiceNo} يجب أن يكون أكبر من صفر")
                    }
                    val cumulativeAlloc = (allocatedByInvoice[inv.id] ?: BigDecimal.ZERO).add(allocAmtBd)
                    val retCreditBd = InvoiceBalanceHelper.postedPurchaseReturnCreditForInvoice(inv, dao)
                    val remBd = InvoiceBalanceHelper.computeInvoiceBalance(
                        status = inv.status,
                        paymentType = inv.paymentType,
                        netAmount = inv.netAmount,
                        paidAmount = inv.paidAmount,
                        postedReturnCredit = retCreditBd,
                        scale = invDec
                    ).outstanding
                    if (cumulativeAlloc.subtract(remBd) > invTol) {
                        throw IllegalStateException("المبلغ المخصص للفاتورة #${inv.invoiceNo} يتجاوز المتبقي (${fmtDec(remBd, invDec)})")
                    }
                    allocatedByInvoice[inv.id] = cumulativeAlloc
                    allocTotalBd = allocTotalBd.add(allocAmtBd)
                    allocPairs += a to allocAmtBd
                }
                if (allocTotalBd.subtract(amountBd) > voucherTol) {
                    throw IllegalStateException("مجموع التخصيص يتجاوز قيمة سند الصرف")
                }
            }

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
                exchangeRate = fxRateBd,
                amount = amountBd,
                baseAmount = baseAmountBd,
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
                for ((a, allocAmtBd) in allocPairs) {
                    dao.insertPaymentVoucherAllocation(
                        PaymentVoucherAllocationEntity(
                            voucherId = vid,
                            purchaseInvoiceId = a.invoiceId,
                            allocatedAmount = allocAmtBd,
                            allocatedBaseAmount = MoneyMath.toBase(allocAmtBd, fxRateBd)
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
            val (curr, fxRateBd) = engine.resolveCurrencyAndRateBd(v.currencyId, v.exchangeRate)
            val dec = curr.decimalPlaces.coerceIn(0, 6)
            val isForeign = !curr.isDefault
            val baseCash = MoneyMath.toBase(v.amount, fxRateBd)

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
                    exchangeRate = fxRateBd,
                    createdBy = actor,
                    branchId = v.branchId,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()

            if (v.voucherType == "SUPPLIER") {
                val sup = v.supplierId?.let { dao.getSupplierById(it) }
                    ?: throw IllegalStateException("المورد غير موجود")
                val apAcc = dao.getAccountBySystemKey("AP")!!
                val currById = dao.getCurrencies().associateBy { it.id }
                val voucherTol = if (dec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
                val seenInvoiceIds = hashSetOf<Int>()
                val allocatedByInvoice = hashMapOf<Int, BigDecimal>()
                val allocs = dao.getPaymentVoucherAllocations(v.id)
                var allocForeignBd = BigDecimal.ZERO
                var apDebitBaseBd = BigDecimal.ZERO
                for (a in allocs) {
                    if (!seenInvoiceIds.add(a.purchaseInvoiceId)) {
                        throw IllegalStateException("لا يمكن تكرار نفس الفاتورة (#${a.purchaseInvoiceId}) أكثر من مرة في نفس السند")
                    }
                    val inv = dao.getPurchaseInvoiceById(a.purchaseInvoiceId)
                        ?: throw IllegalStateException("فاتورة المشتريات غير موجودة")
                    if (inv.status != "posted" || inv.paymentType != "credit" || inv.supplierId != sup.id) {
                        throw IllegalStateException("فاتورة المشتريات #${inv.invoiceNo} غير مؤهلة للسداد")
                    }
                    if (inv.currencyId != curr.id) {
                        throw IllegalStateException("عملة سند الصرف لا تطابق عملة الفاتورة #${inv.invoiceNo}؛ التخصيص بعملة مختلفة غير مدعوم")
                    }
                    val invDec = (currById[inv.currencyId]?.decimalPlaces ?: dec).coerceIn(0, 6)
                    val invTol = if (invDec >= 3) BigDecimal("0.001") else BigDecimal("0.01")
                    val allocDec = MoneyMath.round(a.allocatedAmount, invDec)
                    if (!MoneyMath.isPositive(allocDec, invDec)) {
                        throw IllegalStateException("قيمة التخصيص للفاتورة #${inv.invoiceNo} يجب أن تكون أكبر من صفر")
                    }
                    val cumulativeAlloc = (allocatedByInvoice[inv.id] ?: BigDecimal.ZERO).add(allocDec)
                    val retCreditBd = InvoiceBalanceHelper.postedPurchaseReturnCreditForInvoice(inv, dao)
                    val remBd = InvoiceBalanceHelper.computeInvoiceBalance(
                        status = inv.status,
                        paymentType = inv.paymentType,
                        netAmount = inv.netAmount,
                        paidAmount = inv.paidAmount,
                        postedReturnCredit = retCreditBd,
                        scale = invDec
                    ).outstanding
                    if (cumulativeAlloc.subtract(remBd) > invTol) {
                        throw IllegalStateException("المبلغ المخصص يتجاوز المتبقي على الفاتورة #${inv.invoiceNo} (${fmtDec(remBd, invDec)})")
                    }
                    allocatedByInvoice[inv.id] = cumulativeAlloc
                    val invNet = MoneyMath.round(inv.netAmount, invDec)
                    dao.updatePurchaseInvoice(
                        inv.copy(paidAmount = MoneyMath.round(inv.paidAmount.add(allocDec), invDec).min(invNet))
                    )
                    allocForeignBd = allocForeignBd.add(allocDec)
                    val invRate = if (inv.exchangeRate > BigDecimal.ZERO) inv.exchangeRate else BigDecimal.ONE
                    apDebitBaseBd = apDebitBaseBd.add(allocDec.multiply(invRate))
                }
                if (allocForeignBd.subtract(v.amount) > voucherTol) {
                    throw IllegalStateException("مجموع التخصيصات يتجاوز قيمة السند")
                }
                val unallocatedBd = v.amount.subtract(allocForeignBd)
                if (unallocatedBd > BigDecimal.ZERO) {
                    apDebitBaseBd = apDebitBaseBd.add(unallocatedBd.multiply(fxRateBd))
                }
                val apDebitBase = MoneyMath.round2(apDebitBaseBd)

                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = apAcc.id, accountCode = apAcc.code, accountName = apAcc.name,
                        debit = apDebitBase, credit = BigDecimal.ZERO,
                        currencyId = curr.id, exchangeRate = fxRateBd,
                        foreignDebit = if (isForeign) v.amount else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                        supplierId = sup.id, branchId = v.branchId, note = "سداد ذمم المورد - سند #${v.no}"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name,
                        debit = BigDecimal.ZERO, credit = baseCash,
                        currencyId = curr.id, exchangeRate = fxRateBd,
                        foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) v.amount else BigDecimal.ZERO,
                        supplierId = sup.id, branchId = v.branchId, note = "صرف نقدي/بنكي - سند #${v.no}"
                    )
                )
                // If AP settled > cash paid => FX Gain; if cash paid > AP settled => FX Loss
                val fxDiff = apDebitBase.subtract(baseCash)
                if (fxDiff > BigDecimal("0.005")) {
                    val fxGainAcc = dao.getAccountBySystemKey("FX_GAIN")!!
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = fxGainAcc.id, accountCode = fxGainAcc.code, accountName = fxGainAcc.name,
                            debit = BigDecimal.ZERO, credit = fxDiff, supplierId = sup.id, branchId = v.branchId, note = "ربح فرق عملة - سند صرف #${v.no}"
                        )
                    )
                } else if (fxDiff < BigDecimal("-0.005")) {
                    val fxLossAcc = dao.getAccountBySystemKey("FX_LOSS")!!
                    dao.insertJournalLine(
                        JournalLineEntity(
                            journalEntryId = jeId, accountId = fxLossAcc.id, accountCode = fxLossAcc.code, accountName = fxLossAcc.name,
                            debit = fxDiff.abs(), credit = BigDecimal.ZERO, supplierId = sup.id, branchId = v.branchId, note = "خسارة فرق عملة - سند صرف #${v.no}"
                        )
                    )
                }
                dao.updateSupplier(sup.copy(currentBalance = MoneyMath.round2(sup.currentBalance.subtract(apDebitBase))))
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
                        debit = baseCash, credit = BigDecimal.ZERO,
                        currencyId = curr.id, exchangeRate = fxRateBd,
                        foreignDebit = if (isForeign) v.amount else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                        branchId = v.branchId, note = v.note ?: "سند صرف #${v.no}"
                    )
                )
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = cashAcc.id, accountCode = cashAcc.code, accountName = cashAcc.name,
                        debit = BigDecimal.ZERO, credit = baseCash,
                        currencyId = curr.id, exchangeRate = fxRateBd,
                        foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) v.amount else BigDecimal.ZERO,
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
                val currById = dao.getCurrencies().associateBy { it.id }
                val allocs = dao.getPaymentVoucherAllocations(v.id)
                for (a in allocs) {
                    dao.getPurchaseInvoiceById(a.purchaseInvoiceId)?.let { inv ->
                        if (inv.currencyId != v.currencyId) {
                            throw IllegalStateException("لا يمكن عكس تخصيص سند الصرف على الفاتورة #${inv.invoiceNo} لاختلاف العملة")
                        }
                        val invDec = (currById[inv.currencyId]?.decimalPlaces ?: 2).coerceIn(0, 6)
                        val revertedPaid = MoneyMath.round(
                            inv.paidAmount.subtract(a.allocatedAmount).max(BigDecimal.ZERO),
                            invDec
                        )
                        dao.updatePurchaseInvoice(inv.copy(paidAmount = revertedPaid))
                    }
                }
                val apLineDebit = MoneyMath.sumBd(origLines.filter { it.accountCode == "2101" }.map { it.debit })
                val revertBal = if (MoneyMath.isPositive(apLineDebit)) apLineDebit else v.baseAmount
                dao.getSupplierById(v.supplierId)?.let { sup ->
                    dao.updateSupplier(sup.copy(currentBalance = MoneyMath.round2(sup.currentBalance.add(revertBal))))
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
        val dec = (curr?.decimalPlaces ?: 2).coerceIn(0, 6)
        val effTaxable = if (e.taxableAmount > BigDecimal.ZERO) e.taxableAmount else e.amount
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
            exchangeRate = e.exchangeRate.toDouble(),
            amount = e.amount.toDouble(),
            taxConfigId = e.taxConfigId,
            taxCode = e.taxCode,
            taxName = e.taxName,
            taxRate = e.taxRate.toDouble(),
            taxType = e.taxType,
            isTaxInclusive = e.isTaxInclusive,
            isTaxExempt = e.isTaxExempt,
            taxableAmount = effTaxable.toDouble(),
            taxAmount = e.taxAmount.toDouble(),
            netAmount = e.netAmount.toDouble(),
            baseNetAmount = e.baseNetAmount.toDouble(),
            referenceNo = e.referenceNo,
            note = e.note,
            status = e.status,
            branchId = e.branchId,
            financialPeriodId = e.financialPeriodId,
            journalEntryId = e.journalEntryId,
            reversalJournalEntryId = e.reversalJournalEntryId,
            createdBy = e.createdBy,
            postedAt = e.postedAt,
            exchangeRateDecimal = fmtDec(e.exchangeRate, 0),
            amountDecimal = fmtDec(e.amount, dec),
            taxAmountDecimal = fmtDec(e.taxAmount, dec),
            netAmountDecimal = fmtDec(e.netAmount, dec),
            baseNetAmountDecimal = fmtDec(e.baseNetAmount, 2),
            taxRateDecimal = fmtDec(e.taxRate, 0),
            taxableAmountDecimal = fmtDec(effTaxable, dec)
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
        val rawAmountBd = MoneyMath.bdOrNull(dto.amountDecimal) ?: MoneyMath.bdExact(dto.amount)
        val rawTaxAmtBd = MoneyMath.bdOrNull(dto.taxAmountDecimal) ?: MoneyMath.bdExact(dto.taxAmount)
        val reqFxBd = MoneyMath.bdOrNull(dto.exchangeRateDecimal) ?: MoneyMath.bdExact(dto.exchangeRate)
        val (curr, fxRateBd) = engine.resolveCurrencyAndRateBd(dto.currencyId, reqFxBd)
        val dec = curr.decimalPlaces.coerceIn(0, 6)
        if (!MoneyMath.isPositive(rawAmountBd, dec) || rawTaxAmtBd < BigDecimal.ZERO) {
            throw IllegalStateException("مبلغ المصروف أو الضريبة غير صالح")
        }

        val reqRateBd = MoneyMath.bdOrNull(dto.taxRateDecimal) ?: dto.taxRate?.let { MoneyMath.bdExact(it) }
        val hasConfigOverride = dto.taxConfigId != null ||
            !dto.taxCode.isNullOrBlank() ||
            reqRateBd != null ||
            dto.isTaxInclusive != null ||
            dto.isTaxExempt != null

        val amtBd: BigDecimal
        val taxableAmtBd: BigDecimal
        val taxBd: BigDecimal
        val netBd: BigDecimal
        val resolvedConfigId: Int?
        val resolvedCode: String
        val resolvedName: String
        val resolvedRateBd: BigDecimal
        val resolvedType: String
        val resolvedInclusive: Boolean
        val resolvedExempt: Boolean

        if (hasConfigOverride) {
            val profile = engine.taxEngine.resolveHeaderProfile(
                documentDate = dateStr,
                requestedTaxConfigId = dto.taxConfigId,
                requestedTaxCode = dto.taxCode,
                requestedRate = reqRateBd?.toDouble(),
                requestedRateBd = reqRateBd,
                requestedInclusive = dto.isTaxInclusive,
                requestedExempt = dto.isTaxExempt,
                partnerIsTaxExempt = false,
                defaultZeroIfUnconfigured = true
            )
            val calc = TaxMath.computeAmountTaxBd(
                amount = rawAmountBd,
                taxRate = profile.rateBd,
                isInclusive = profile.isInclusive,
                isExempt = profile.isExempt,
                taxType = profile.taxType,
                decimals = dec
            )
            amtBd = MoneyMath.round(rawAmountBd, dec)
            taxableAmtBd = calc.first
            taxBd = calc.second
            netBd = calc.third
            resolvedConfigId = profile.taxConfigId
            resolvedCode = profile.code
            resolvedName = profile.name
            resolvedRateBd = profile.rateBd
            resolvedType = profile.taxType
            resolvedInclusive = profile.isInclusive
            resolvedExempt = profile.isExempt
        } else {
            amtBd = MoneyMath.round(rawAmountBd, dec)
            taxableAmtBd = amtBd
            taxBd = MoneyMath.round(rawTaxAmtBd, dec)
            netBd = MoneyMath.round(amtBd.add(taxBd), dec)
            resolvedConfigId = null
            resolvedCode = if (taxBd > BigDecimal.ZERO) "CUSTOM" else "ZERO"
            resolvedName = if (taxBd > BigDecimal.ZERO) "ضريبة مدخلات" else "بدون ضريبة"
            resolvedRateBd = if (taxBd > BigDecimal.ZERO && amtBd > BigDecimal.ZERO) {
                taxBd.divide(amtBd, 6, java.math.RoundingMode.HALF_UP)
            } else {
                BigDecimal.ZERO
            }
            resolvedType = if (taxBd > BigDecimal.ZERO) "VAT" else "ZERO_RATED"
            resolvedInclusive = false
            resolvedExempt = false
        }
        val baseNetBd = MoneyMath.toBase(netBd, fxRateBd)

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
                exchangeRate = fxRateBd,
                amount = amtBd,
                taxConfigId = resolvedConfigId,
                taxCode = resolvedCode,
                taxName = resolvedName,
                taxRate = resolvedRateBd,
                taxType = resolvedType,
                isTaxInclusive = resolvedInclusive,
                isTaxExempt = resolvedExempt,
                taxableAmount = taxableAmtBd,
                taxAmount = taxBd,
                netAmount = netBd,
                baseNetAmount = baseNetBd,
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
            val (curr, fxRateBd) = engine.resolveCurrencyAndRateBd(e.currencyId, e.exchangeRate)
            val isForeign = !curr.isDefault

            val foreignTaxable = if (e.taxableAmount > BigDecimal.ZERO || e.isTaxInclusive) e.taxableAmount else e.amount
            val baseNet = MoneyMath.toBase(e.netAmount, fxRateBd)
            val baseTax = MoneyMath.toBase(e.taxAmount, fxRateBd)
            var baseExp = MoneyMath.toBase(foreignTaxable, fxRateBd)
            val diff = baseNet.subtract(baseExp.add(baseTax))
            if (!MoneyMath.isZero2(diff)) baseExp = MoneyMath.round2(baseExp.add(diff))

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
                    exchangeRate = fxRateBd,
                    createdBy = actor,
                    branchId = e.branchId,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()

            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = expAcc.id, accountCode = expAcc.code, accountName = expAcc.name,
                    debit = baseExp, credit = BigDecimal.ZERO,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = if (isForeign) foreignTaxable else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                    branchId = e.branchId, note = e.note ?: expAcc.name
                )
            )
            if (MoneyMath.isPositive(baseTax)) {
                val resolvedTaxAccId = engine.taxEngine.resolveTaxAccountId(e.taxConfigId, isSalesOutput = false)
                val taxInAcc = (resolvedTaxAccId?.let { dao.getAccountById(it) }) ?: dao.getAccountBySystemKey("TAX_INPUT")!!
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = jeId, accountId = taxInAcc.id, accountCode = taxInAcc.code, accountName = taxInAcc.name,
                        debit = baseTax, credit = BigDecimal.ZERO,
                        currencyId = curr.id, exchangeRate = fxRateBd,
                        foreignDebit = if (isForeign) e.taxAmount else BigDecimal.ZERO, foreignCredit = BigDecimal.ZERO,
                        branchId = e.branchId, note = "ضريبة مدخلات مصروف #${e.no}"
                    )
                )
            }
            dao.insertJournalLine(
                JournalLineEntity(
                    journalEntryId = jeId, accountId = creditAcc.id, accountCode = creditAcc.code, accountName = creditAcc.name,
                    debit = BigDecimal.ZERO, credit = baseNet,
                    currencyId = curr.id, exchangeRate = fxRateBd,
                    foreignDebit = BigDecimal.ZERO, foreignCredit = if (isForeign) e.netAmount else BigDecimal.ZERO,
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
