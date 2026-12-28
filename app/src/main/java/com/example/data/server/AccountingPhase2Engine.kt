package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.*
import com.example.data.network.*
import com.example.util.MoneyMath
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class AccountingPhase2Engine(private val engine: AccountingEngine) {
    private val db: AppDatabase get() = engine.db
    private val dao: AccountingDao get() = engine.dao

    private suspend fun postedJeIds(): Set<Int> =
        dao.getJournalEntries()
            .filter { it.status == "posted" || it.status == "reversed" }
            .map { it.id }
            .toSet()

    private fun computeAccountDepth(acc: AccountEntity, byId: Map<Int, AccountEntity>): Int {
        var depth = 0
        var cur = acc.parentId
        val visited = hashSetOf(acc.id)
        while (cur != null && cur !in visited && depth < 10) {
            visited.add(cur)
            depth++
            cur = byId[cur]?.parentId
        }
        return depth
    }

    private fun sortAccountsHierarchically(accounts: List<AccountEntity>): List<AccountEntity> {
        val childrenMap = accounts.groupBy { it.parentId }
        val result = mutableListOf<AccountEntity>()
        val visited = hashSetOf<Int>()
        fun visit(parentId: Int?) {
            val kids = childrenMap[parentId].orEmpty().sortedBy { it.code }
            for (k in kids) {
                if (visited.add(k.id)) {
                    result.add(k)
                    visit(k.id)
                }
            }
        }
        visit(null)
        for (acc in accounts.sortedBy { it.code }) {
            if (visited.add(acc.id)) result.add(acc)
        }
        return result
    }

    // ==================== CHART OF ACCOUNTS ====================

    suspend fun getAccounts(branchId: Int? = null): List<AccountDto> {
        val accounts = dao.getAccounts()
        val byId = accounts.associateBy { it.id }
        val nonDraftEntries = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
        val entriesById = nonDraftEntries.associateBy { it.id }
        val resolver = if (branchId != null) BranchResolver.load(dao) else null

        val debitByAcc = HashMap<Int, BigDecimal>()
        val creditByAcc = HashMap<Int, BigDecimal>()
        for (line in dao.getAllJournalLines()) {
            val je = entriesById[line.journalEntryId] ?: continue
            if (branchId != null && resolver != null) {
                val lineRes = resolver.resolveJournalLine(line, je)
                if (lineRes.effectiveBranchId != branchId) continue
            }
            debitByAcc[line.accountId] = (debitByAcc[line.accountId] ?: BigDecimal.ZERO).add(line.debit)
            creditByAcc[line.accountId] = (creditByAcc[line.accountId] ?: BigDecimal.ZERO).add(line.credit)
        }

        val ordered = sortAccountsHierarchically(accounts)
        return ordered.map { acc ->
            val debitBd = debitByAcc[acc.id] ?: BigDecimal.ZERO
            val creditBd = creditByAcc[acc.id] ?: BigDecimal.ZERO
            val balBd = if (acc.normalBalance == "DEBIT") {
                debitBd.subtract(creditBd)
            } else {
                creditBd.subtract(debitBd)
            }
            AccountDto(
                id = acc.id,
                code = acc.code,
                name = acc.name,
                type = acc.type,
                normalBalance = acc.normalBalance,
                systemKey = acc.systemKey,
                parentId = acc.parentId,
                parentName = acc.parentId?.let { byId[it]?.name },
                isSystem = acc.isSystem,
                isLeaf = acc.isLeaf,
                isActive = acc.isActive,
                level = computeAccountDepth(acc, byId),
                debitTotal = MoneyMath.round2Double(debitBd),
                creditTotal = MoneyMath.round2Double(creditBd),
                balance = MoneyMath.round2Double(balBd),
                debitTotalDecimal = MoneyMath.formatDecimal(debitBd),
                creditTotalDecimal = MoneyMath.formatDecimal(creditBd),
                balanceDecimal = MoneyMath.formatDecimal(balBd)
            )
        }
    }

    suspend fun saveAccount(req: AccountSaveRequest, actor: String): AccountDto {
        val code = req.code.trim()
        val name = req.name.trim()
        val type = req.type.trim().uppercase(Locale.US)
        val normalBalance = req.normalBalance.trim().uppercase(Locale.US)
        if (code.isBlank() || name.isBlank()) {
            throw IllegalStateException("رقم الحساب واسم الحساب مطلوبان")
        }
        if (type !in setOf("ASSET", "LIABILITY", "EQUITY", "REVENUE", "EXPENSE")) {
            throw IllegalStateException("تصنيف الحساب غير صالح")
        }
        if (normalBalance !in setOf("DEBIT", "CREDIT")) {
            throw IllegalStateException("الطبيعة المحاسبية للحساب غير صالحة")
        }

        val dup = dao.getAccountByCode(code)
        if (dup != null && dup.id != req.id) {
            throw IllegalStateException("رقم الحساب ($code) مسجل مسبقاً لحساب آخر")
        }

        val savedId = db.withTransaction {
            if (req.id > 0) {
                val existing = dao.getAccountById(req.id)
                    ?: throw IllegalStateException("الحساب غير موجود")
                if (existing.isSystem) {
                    if (existing.code != code || existing.type != type || existing.normalBalance != normalBalance) {
                        throw IllegalStateException("لا يمكن تغيير رقم أو نوع الحسابات النظامية الأساسية")
                    }
                    if (!req.isActive) {
                        throw IllegalStateException("لا يمكن تعطيل حساب نظامي أساسي")
                    }
                }
                if (req.parentId == req.id) {
                    throw IllegalStateException("لا يمكن أن يكون الحساب أباً لنفسه")
                }
                if (req.parentId != null) {
                    val byId = dao.getAccounts().associateBy { it.id }
                    val parent = byId[req.parentId] ?: throw IllegalStateException("الحساب الأب غير موجود")
                    var cursor: Int? = parent.id
                    val seen = hashSetOf<Int>()
                    while (cursor != null && seen.add(cursor)) {
                        if (cursor == req.id) {
                            throw IllegalStateException("تداخل دائري في شجرة الحسابات: الحساب الأب من فروع هذا الحساب")
                        }
                        cursor = byId[cursor]?.parentId
                    }
                    if (parent.isLeaf) {
                        if (dao.countJournalLinesByAccount(parent.id) > 0) {
                            throw IllegalStateException("لا يمكن جعل حساب له قيود مالية أباً لحساب فرعي")
                        }
                        dao.updateAccount(parent.copy(isLeaf = false))
                    }
                }
                if (req.isLeaf && dao.countChildAccounts(req.id) > 0) {
                    throw IllegalStateException("لا يمكن تحويل حساب يحتوي على حسابات فرعية إلى حساب قابل للترحيل المباشر")
                }
                if (!req.isLeaf && dao.countJournalLinesByAccount(req.id) > 0) {
                    throw IllegalStateException("لا يمكن تحويل حساب مرتبط بقيود مالية إلى حساب تجميعي")
                }
                dao.updateAccount(
                    existing.copy(
                        code = code,
                        name = name,
                        type = type,
                        normalBalance = normalBalance,
                        parentId = req.parentId,
                        isLeaf = req.isLeaf,
                        isActive = if (existing.isSystem) true else req.isActive
                    )
                )
                engine.audit("Account", "UPDATE", "تحديث الحساب $code - $name", actor)
                req.id
            } else {
                if (req.parentId != null) {
                    val parent = dao.getAccountById(req.parentId)
                        ?: throw IllegalStateException("الحساب الأب غير موجود")
                    if (parent.isLeaf) {
                        if (dao.countJournalLinesByAccount(parent.id) > 0) {
                            throw IllegalStateException("لا يمكن إضافة حساب فرعي تحت حساب مستخدم في القيود المالية")
                        }
                        dao.updateAccount(parent.copy(isLeaf = false))
                    }
                }
                val newId = dao.insertAccount(
                    AccountEntity(
                        code = code,
                        name = name,
                        type = type,
                        normalBalance = normalBalance,
                        systemKey = null,
                        parentId = req.parentId,
                        isSystem = false,
                        isLeaf = req.isLeaf,
                        isActive = req.isActive
                    )
                ).toInt()
                engine.audit("Account", "CREATE", "إنشاء حساب جديد $code - $name", actor)
                newId
            }
        }
        return getAccounts().first { it.id == savedId }
    }

    suspend fun toggleAccountActive(id: Int, actor: String): AccountDto {
        val acc = dao.getAccountById(id) ?: throw IllegalStateException("الحساب غير موجود")
        if (acc.isSystem && acc.isActive) {
            throw IllegalStateException("لا يمكن تعطيل حساب نظامي أساسي")
        }
        val next = !acc.isActive
        dao.updateAccount(acc.copy(isActive = next))
        engine.audit("Account", "TOGGLE_ACTIVE", "${if (next) "تفعيل" else "تعطيل"} الحساب ${acc.code} - ${acc.name}", actor)
        return getAccounts().first { it.id == id }
    }

    suspend fun deleteAccount(id: Int, actor: String) {
        val acc = dao.getAccountById(id) ?: throw IllegalStateException("الحساب غير موجود")
        if (acc.isSystem) {
            throw IllegalStateException("لا يمكن حذف حساب نظامي أساسي")
        }
        if (dao.countChildAccounts(id) > 0) {
            throw IllegalStateException("لا يمكن حذف حساب يحتوي على حسابات فرعية")
        }
        if (dao.countJournalLinesByAccount(id) > 0) {
            throw IllegalStateException("لا يمكن حذف حساب مرتبط بحركات أو قيود محاسبية")
        }
        dao.deleteAccount(id)
        engine.audit("Account", "DELETE", "حذف الحساب ${acc.code} - ${acc.name}", actor)
    }

    suspend fun getAccountLedger(
        accountId: Int,
        fromDate: String?,
        toDate: String?,
        branchId: Int? = null
    ): AccountLedgerDto {
        val accDto = getAccounts(branchId).firstOrNull { it.id == accountId }
            ?: throw IllegalStateException("الحساب غير موجود")
        val nonDraftEntries = dao.getJournalEntries()
            .filter { it.status == "posted" || it.status == "reversed" }
        val entriesById = nonDraftEntries.associateBy { it.id }
        val resolver = if (branchId != null) BranchResolver.load(dao) else null
        val rawLines = dao.getJournalLinesByAccount(accountId)
            .mapNotNull { line ->
                val je = entriesById[line.journalEntryId] ?: return@mapNotNull null
                if (branchId != null && resolver != null) {
                    val lineRes = resolver.resolveJournalLine(line, je)
                    if (lineRes.effectiveBranchId != branchId) return@mapNotNull null
                }
                line to je
            }
            .sortedWith(compareBy({ it.second.date }, { it.second.entryNo }, { it.second.id }, { it.first.id }))

        val from = fromDate?.trim()?.takeIf { it.isNotBlank() }
        val to = toDate?.trim()?.takeIf { it.isNotBlank() }

        var openingBd = BigDecimal.ZERO
        for ((line, je) in rawLines) {
            if (from != null && je.date < from) {
                val lDebit = line.debit
                val lCredit = line.credit
                val delta = if (accDto.normalBalance == "DEBIT") {
                    lDebit.subtract(lCredit)
                } else {
                    lCredit.subtract(lDebit)
                }
                openingBd = openingBd.add(delta)
            }
        }

        var runningBd = openingBd
        var totalDebitBd = BigDecimal.ZERO
        var totalCreditBd = BigDecimal.ZERO
        val ledgerLines = mutableListOf<AccountLedgerLineDto>()
        for ((line, je) in rawLines) {
            if (from != null && je.date < from) continue
            if (to != null && je.date > to) continue
            val lDebit = line.debit
            val lCredit = line.credit
            totalDebitBd = totalDebitBd.add(lDebit)
            totalCreditBd = totalCreditBd.add(lCredit)
            val delta = if (accDto.normalBalance == "DEBIT") {
                lDebit.subtract(lCredit)
            } else {
                lCredit.subtract(lDebit)
            }
            runningBd = runningBd.add(delta)
            ledgerLines.add(
                AccountLedgerLineDto(
                    lineId = line.id,
                    journalEntryId = je.id,
                    entryNo = if (je.entryNo > 0) je.entryNo else je.id,
                    date = je.date,
                    description = je.description,
                    sourceType = je.sourceType,
                    status = je.status,
                    debit = MoneyMath.round2Double(lDebit),
                    credit = MoneyMath.round2Double(lCredit),
                    runningBalance = MoneyMath.round2Double(runningBd),
                    currencyId = line.currencyId,
                    exchangeRate = line.exchangeRate.toDouble(),
                    foreignDebit = line.foreignDebit.toDouble(),
                    foreignCredit = line.foreignCredit.toDouble(),
                    note = line.note,
                    debitDecimal = MoneyMath.formatDecimal(lDebit),
                    creditDecimal = MoneyMath.formatDecimal(lCredit),
                    runningBalanceDecimal = MoneyMath.formatDecimal(runningBd),
                    exchangeRateDecimal = MoneyMath.formatDecimal(line.exchangeRate, 2),
                    foreignDebitDecimal = MoneyMath.formatDecimal(line.foreignDebit),
                    foreignCreditDecimal = MoneyMath.formatDecimal(line.foreignCredit)
                )
            )
        }

        return AccountLedgerDto(
            account = accDto,
            openingBalance = MoneyMath.round2Double(openingBd),
            totalDebit = MoneyMath.round2Double(totalDebitBd),
            totalCredit = MoneyMath.round2Double(totalCreditBd),
            closingBalance = MoneyMath.round2Double(runningBd),
            lines = ledgerLines,
            openingBalanceDecimal = MoneyMath.formatDecimal(openingBd),
            totalDebitDecimal = MoneyMath.formatDecimal(totalDebitBd),
            totalCreditDecimal = MoneyMath.formatDecimal(totalCreditBd),
            closingBalanceDecimal = MoneyMath.formatDecimal(runningBd)
        )
    }

    // ==================== MANUAL JOURNAL ENTRIES ====================

    suspend fun getJournalEntries(): List<JournalEntryDto> {
        return dao.getJournalEntries().map { je -> mapJournalEntryDto(je) }
    }

    suspend fun getJournalEntryDto(id: Int): JournalEntryDto {
        val je = dao.getJournalEntryById(id) ?: throw IllegalStateException("القيد المحاسبي غير موجود")
        return mapJournalEntryDto(je)
    }

    private suspend fun mapJournalEntryDto(je: JournalEntryEntity): JournalEntryDto {
        val rawLines = dao.getJournalLinesByEntry(je.id)
        val lines = rawLines.map {
            JournalLineDto(
                id = it.id,
                accountId = it.accountId,
                accountCode = it.accountCode,
                accountName = it.accountName,
                debit = it.debit.toDouble(),
                credit = it.credit.toDouble(),
                currencyId = it.currencyId,
                exchangeRate = it.exchangeRate.toDouble(),
                foreignDebit = it.foreignDebit.toDouble(),
                foreignCredit = it.foreignCredit.toDouble(),
                customerId = it.customerId,
                supplierId = it.supplierId,
                invoiceNo = it.invoiceNo,
                branchId = it.branchId,
                note = it.note,
                debitDecimal = MoneyMath.formatDecimal(it.debit),
                creditDecimal = MoneyMath.formatDecimal(it.credit),
                exchangeRateDecimal = MoneyMath.formatDecimal(it.exchangeRate, 2),
                foreignDebitDecimal = MoneyMath.formatDecimal(it.foreignDebit),
                foreignCreditDecimal = MoneyMath.formatDecimal(it.foreignCredit)
            )
        }
        val totDebBd = MoneyMath.sumBd(rawLines.map { it.debit }, 2)
        val totCredBd = MoneyMath.sumBd(rawLines.map { it.credit }, 2)
        return JournalEntryDto(
            id = je.id,
            entryNo = if (je.entryNo > 0) je.entryNo else je.id,
            date = je.date,
            description = je.description,
            referenceNo = je.referenceNo,
            sourceType = je.sourceType,
            sourceId = je.sourceId,
            status = je.status,
            financialPeriodId = je.financialPeriodId,
            currencyId = je.currencyId,
            exchangeRate = je.exchangeRate.toDouble(),
            createdBy = je.createdBy,
            branchId = je.branchId,
            reversalOfId = je.reversalOfId,
            reversedById = je.reversedById,
            postedAt = je.postedAt,
            totalDebit = totDebBd.toDouble(),
            totalCredit = totCredBd.toDouble(),
            lines = lines,
            exchangeRateDecimal = MoneyMath.formatDecimal(je.exchangeRate, 2),
            totalDebitDecimal = MoneyMath.formatDecimal(totDebBd),
            totalCreditDecimal = MoneyMath.formatDecimal(totCredBd)
        )
    }

    suspend fun saveManualJournalEntry(req: JournalEntrySaveRequest, actor: String): JournalEntryDto {
        val dateStr = req.date.trim().ifBlank { engine.today() }
        val desc = req.description.trim()
        if (desc.isBlank()) throw IllegalStateException("وصف القيد المحاسبي مطلوب")
        if (req.lines.isEmpty()) throw IllegalStateException("يجب إضافة أسطر للقيد المحاسبي")

        val reqFx = MoneyMath.bdOrNull(req.exchangeRateDecimal) ?: MoneyMath.bdExact(req.exchangeRate)
        val (curr, fxRate) = engine.resolveCurrencyAndRateBd(req.currencyId, reqFx)
        val isForeign = !curr.isDefault
        val dec = curr.decimalPlaces.coerceIn(0, 6)

        val validatedLines = mutableListOf<JournalLineEntity>()
        for ((idx, line) in req.lines.withIndex()) {
            val acc = dao.getAccountById(line.accountId)
                ?: throw IllegalStateException("الحساب في السطر ${idx + 1} غير موجود")
            if (!acc.isLeaf) {
                throw IllegalStateException("الحساب (${acc.code} - ${acc.name}) تجميعي غير قابل للترحيل المباشر")
            }
            if (!acc.isActive) {
                throw IllegalStateException("الحساب (${acc.code} - ${acc.name}) معطل")
            }
            val inDebit = MoneyMath.bdOrNull(line.debitDecimal) ?: MoneyMath.bdExact(line.debit)
            val inCredit = MoneyMath.bdOrNull(line.creditDecimal) ?: MoneyMath.bdExact(line.credit)
            val inForeignD = MoneyMath.bdOrNull(line.foreignDebitDecimal) ?: MoneyMath.bdExact(line.foreignDebit)
            val inForeignC = MoneyMath.bdOrNull(line.foreignCreditDecimal) ?: MoneyMath.bdExact(line.foreignCredit)

            val rawD = if (isForeign && inForeignD.compareTo(BigDecimal.ZERO) > 0 && inDebit.compareTo(BigDecimal.ZERO) == 0) {
                MoneyMath.toBase(inForeignD, fxRate)
            } else MoneyMath.round2(inDebit)
            val rawC = if (isForeign && inForeignC.compareTo(BigDecimal.ZERO) > 0 && inCredit.compareTo(BigDecimal.ZERO) == 0) {
                MoneyMath.toBase(inForeignC, fxRate)
            } else MoneyMath.round2(inCredit)

            if (rawD.compareTo(BigDecimal.ZERO) < 0 || rawC.compareTo(BigDecimal.ZERO) < 0 ||
                inForeignD.compareTo(BigDecimal.ZERO) < 0 || inForeignC.compareTo(BigDecimal.ZERO) < 0
            ) {
                throw IllegalStateException("المبالغ السالبة غير مسموحة في سطور القيد")
            }
            if (MoneyMath.isPositive(rawD) && MoneyMath.isPositive(rawC)) {
                throw IllegalStateException("لا يمكن إدخال مبلغ مدين ودائن معاً في نفس السطر (${idx + 1})")
            }
            if (!MoneyMath.isPositive(rawD) && !MoneyMath.isPositive(rawC)) {
                throw IllegalStateException("السطر ${idx + 1} يجب أن يحتوي على مبلغ مدين أو دائن أكبر من صفر")
            }
            val fD = if (isForeign) {
                if (inForeignD.compareTo(BigDecimal.ZERO) > 0) MoneyMath.round(inForeignD, dec)
                else rawD.divide(fxRate, dec, java.math.RoundingMode.HALF_UP)
            } else BigDecimal.ZERO
            val fC = if (isForeign) {
                if (inForeignC.compareTo(BigDecimal.ZERO) > 0) MoneyMath.round(inForeignC, dec)
                else rawC.divide(fxRate, dec, java.math.RoundingMode.HALF_UP)
            } else BigDecimal.ZERO

            validatedLines.add(
                JournalLineEntity(
                    journalEntryId = 0,
                    accountId = acc.id,
                    accountCode = acc.code,
                    accountName = acc.name,
                    debit = rawD,
                    credit = rawC,
                    currencyId = curr.id,
                    exchangeRate = fxRate,
                    foreignDebit = fD,
                    foreignCredit = fC,
                    customerId = line.customerId,
                    supplierId = line.supplierId,
                    invoiceNo = line.invoiceNo,
                    branchId = line.branchId,
                    note = line.note?.trim()
                )
            )
        }

        val distinctLineBranches = validatedLines.mapNotNull { it.branchId }.distinct()
        val isMultiBranch = distinctLineBranches.size > 1

        val savedId = db.withTransaction {
            val periodId = dao.findFinancialPeriodForDate(dateStr)?.id
            val resolvedHeaderBranchId: Int?
            val targetId = if (req.id > 0) {
                val existing = dao.getJournalEntryById(req.id)
                    ?: throw IllegalStateException("القيد المحاسبي غير موجود")
                if (existing.status != "draft") {
                    throw IllegalStateException("لا يمكن تعديل قيد مرحل أو معكوس؛ استخدم إجراء العكس")
                }
                if (existing.sourceType != "MANUAL") {
                    throw IllegalStateException("لا يمكن تعديل القيود التلقائية يدوياً")
                }
                resolvedHeaderBranchId = if (isMultiBranch) {
                    null
                } else {
                    BranchResolver.resolveRequiredBranchId(
                        req.branchId ?: existing.branchId,
                        *distinctLineBranches.toTypedArray()
                    )
                }
                val eNo = if (existing.entryNo > 0) existing.entryNo else engine.nextSeq("journal_entry")
                dao.updateJournalEntry(
                    existing.copy(
                        entryNo = eNo,
                        date = dateStr,
                        description = desc,
                        referenceNo = req.referenceNo?.trim(),
                        financialPeriodId = periodId,
                        currencyId = curr.id,
                        exchangeRate = fxRate,
                        branchId = resolvedHeaderBranchId
                    )
                )
                dao.deleteJournalLinesByEntry(req.id)
                req.id
            } else {
                resolvedHeaderBranchId = if (isMultiBranch) {
                    null
                } else {
                    BranchResolver.resolveRequiredBranchId(
                        req.branchId,
                        *distinctLineBranches.toTypedArray()
                    )
                }
                val eNo = engine.nextSeq("journal_entry")
                dao.insertJournalEntry(
                    JournalEntryEntity(
                        entryNo = eNo,
                        date = dateStr,
                        description = desc,
                        referenceNo = req.referenceNo?.trim(),
                        sourceType = "MANUAL",
                        sourceId = 0,
                        status = "draft",
                        financialPeriodId = periodId,
                        currencyId = curr.id,
                        exchangeRate = fxRate,
                        createdBy = actor,
                        branchId = resolvedHeaderBranchId
                    )
                ).toInt()
            }
            for (vl in validatedLines) {
                dao.insertJournalLine(
                    vl.copy(
                        journalEntryId = targetId,
                        branchId = vl.branchId ?: resolvedHeaderBranchId
                    )
                )
            }
            engine.audit("JournalEntry", if (req.id > 0) "UPDATE_DRAFT" else "CREATE_DRAFT", "حفظ مسودة قيد يومية: $desc", actor)
            targetId
        }
        return getJournalEntryDto(savedId)
    }

    suspend fun deleteDraftJournalEntry(id: Int, actor: String) {
        db.withTransaction {
            val je = dao.getJournalEntryById(id) ?: throw IllegalStateException("القيد المحاسبي غير موجود")
            if (je.status != "draft") {
                throw IllegalStateException("لا يمكن حذف قيد مرحل أو معكوس")
            }
            if (je.sourceType != "MANUAL") {
                throw IllegalStateException("لا يمكن حذف هذا القيد من شاشة القيود اليدوية")
            }
            dao.deleteJournalLinesByEntry(id)
            dao.deleteJournalEntry(id)
            engine.audit("JournalEntry", "DELETE_DRAFT", "حذف مسودة القيد #${je.entryNo}", actor)
        }
    }

    suspend fun postJournalEntry(id: Int, actor: String): JournalEntryDto {
        db.withTransaction {
            val je = dao.getJournalEntryById(id) ?: throw IllegalStateException("القيد المحاسبي غير موجود")
            if (je.status != "draft") {
                throw IllegalStateException("القيد مرحل أو معكوس مسبقاً")
            }
            val period = engine.requireOpenPeriod(je.date)
            val lines = dao.getJournalLinesByEntry(je.id)
            if (lines.size < 2) {
                throw IllegalStateException("يجب أن يحتوي القيد على سطرين على الأقل قبل الترحيل")
            }
            for ((idx, line) in lines.withIndex()) {
                val acc = dao.getAccountById(line.accountId)
                    ?: throw IllegalStateException("الحساب في السطر ${idx + 1} غير موجود")
                if (!acc.isLeaf || !acc.isActive) {
                    throw IllegalStateException("الحساب (${acc.code} - ${acc.name}) غير نشط أو غير قابل للترحيل")
                }
                if (line.debit.compareTo(BigDecimal.ZERO) < 0 || line.credit.compareTo(BigDecimal.ZERO) < 0 ||
                    (MoneyMath.isPositive(line.debit) && MoneyMath.isPositive(line.credit))
                ) {
                    throw IllegalStateException("قيم السطر ${idx + 1} غير صالحة")
                }
                if (!MoneyMath.isPositive(line.debit) && !MoneyMath.isPositive(line.credit)) {
                    throw IllegalStateException("السطر ${idx + 1} صفري القيمة")
                }
            }
            val totalD = MoneyMath.sumBd(lines.map { it.debit }, 2)
            val totalC = MoneyMath.sumBd(lines.map { it.credit }, 2)
            if (!MoneyMath.areBalanced(totalD, totalC) || !MoneyMath.isPositive(totalD)) {
                throw IllegalStateException("القيد غير متوازن (المدين: ${MoneyMath.formatDecimal(totalD)}، الدائن: ${MoneyMath.formatDecimal(totalC)})")
            }
            val eNo = if (je.entryNo > 0) je.entryNo else engine.nextSeq("journal_entry")
            dao.updateJournalEntry(
                je.copy(
                    entryNo = eNo,
                    status = "posted",
                    financialPeriodId = period.id,
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("JournalEntry", "POST", "ترحيل قيد يومية #$eNo بقيمة ${MoneyMath.formatDecimal(totalD)}", actor)
        }
        return getJournalEntryDto(id)
    }

    suspend fun reverseJournalEntry(id: Int, req: ReversalRequest?, actor: String): JournalEntryDto {
        val revId = db.withTransaction {
            val je = dao.getJournalEntryById(id) ?: throw IllegalStateException("القيد المحاسبي غير موجود")
            if (je.status != "posted") {
                throw IllegalStateException("يمكن عكس القيود المرحلة فقط")
            }
            if (je.sourceType in setOf("RECEIPT_VOUCHER", "PAYMENT_VOUCHER", "EXPENSE", "OPENING_BALANCE", "SALES_RETURN", "PURCHASE_RETURN")) {
                throw IllegalStateException("لا يمكن عكس قيد المردود أو السند أو المصروف أو الرصيد الافتتاحي مباشرة من دفتر الأستاذ لضمان سلامة المخزون والأرصدة")
            }
            val revDate = req?.date?.trim()?.takeIf { it.isNotBlank() } ?: engine.today()
            val period = engine.requireOpenPeriod(revDate)
            val lines = dao.getJournalLinesByEntry(je.id)
            if (lines.isEmpty()) throw IllegalStateException("القيد الأصلي لا يحتوي على أسطر")

            val reasonSuffix = req?.reason?.trim()?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            val revNo = engine.nextSeq("journal_entry")
            val createdRevId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = revNo,
                    date = revDate,
                    description = "عكس القيد #${if (je.entryNo > 0) je.entryNo else je.id}: ${je.description}$reasonSuffix",
                    referenceNo = je.referenceNo,
                    sourceType = "REVERSAL",
                    sourceId = je.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    currencyId = je.currencyId,
                    exchangeRate = je.exchangeRate,
                    createdBy = actor,
                    branchId = je.branchId,
                    reversalOfId = je.id,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()
            for (l in lines) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = createdRevId,
                        accountId = l.accountId,
                        accountCode = l.accountCode,
                        accountName = l.accountName,
                        debit = l.credit,
                        credit = l.debit,
                        currencyId = l.currencyId,
                        exchangeRate = l.exchangeRate,
                        foreignDebit = l.foreignCredit,
                        foreignCredit = l.foreignDebit,
                        customerId = l.customerId,
                        supplierId = l.supplierId,
                        invoiceNo = l.invoiceNo,
                        branchId = l.branchId ?: je.branchId,
                        note = "عكس: ${l.note ?: ""}".trim()
                    )
                )
            }
            dao.updateJournalEntry(je.copy(status = "reversed", reversedById = createdRevId))
            engine.audit("JournalEntry", "REVERSE", "عكس القيد #${je.entryNo} بقيد عكسي #$revNo$reasonSuffix", actor)
            createdRevId
        }
        return getJournalEntryDto(revId)
    }

    // ==================== OPENING BALANCES ====================

    suspend fun getOpeningBalances(): List<OpeningBalanceBatchDto> {
        return dao.getOpeningBalanceBatches().map { mapOpeningBatchDto(it) }
    }

    private suspend fun mapOpeningBatchDto(batch: OpeningBalanceBatchEntity): OpeningBalanceBatchDto {
        val accounts = dao.getAccounts().associateBy { it.id }
        val customers = dao.getCustomers().associateBy { it.id }
        val suppliers = dao.getSuppliers().associateBy { it.id }
        val currencies = dao.getCurrencies().associateBy { it.id }
        val rawLines = dao.getOpeningBalanceLines(batch.id)
        val lines = rawLines.map { l ->
            val acc = accounts[l.accountId]
            OpeningBalanceLineDto(
                id = l.id,
                targetType = l.targetType,
                accountId = l.accountId,
                accountCode = acc?.code ?: "",
                accountName = acc?.name ?: "",
                customerId = l.customerId,
                customerName = l.customerId?.let { customers[it]?.name },
                supplierId = l.supplierId,
                supplierName = l.supplierId?.let { suppliers[it]?.name },
                currencyId = l.currencyId,
                currencyCode = currencies[l.currencyId]?.code ?: "SAR",
                exchangeRate = l.exchangeRate.toDouble(),
                debitForeign = l.debitForeign.toDouble(),
                creditForeign = l.creditForeign.toDouble(),
                debitBase = l.debitBase.toDouble(),
                creditBase = l.creditBase.toDouble(),
                note = l.note,
                exchangeRateDecimal = MoneyMath.formatDecimal(l.exchangeRate, 2),
                debitForeignDecimal = MoneyMath.formatDecimal(l.debitForeign),
                creditForeignDecimal = MoneyMath.formatDecimal(l.creditForeign),
                debitBaseDecimal = MoneyMath.formatDecimal(l.debitBase),
                creditBaseDecimal = MoneyMath.formatDecimal(l.creditBase)
            )
        }
        val totDebBd = MoneyMath.sumBd(rawLines.map { it.debitBase }, 2)
        val totCredBd = MoneyMath.sumBd(rawLines.map { it.creditBase }, 2)
        return OpeningBalanceBatchDto(
            id = batch.id,
            no = batch.no,
            effectiveDate = batch.effectiveDate,
            fiscalYearId = batch.fiscalYearId,
            financialPeriodId = batch.financialPeriodId,
            autoOffsetEquity = batch.autoOffsetEquity,
            note = batch.note,
            status = batch.status,
            journalEntryId = batch.journalEntryId,
            reversalJournalEntryId = batch.reversalJournalEntryId,
            createdBy = batch.createdBy,
            postedAt = batch.postedAt,
            totalDebitBase = totDebBd.toDouble(),
            totalCreditBase = totCredBd.toDouble(),
            lines = lines,
            totalDebitBaseDecimal = MoneyMath.formatDecimal(totDebBd),
            totalCreditBaseDecimal = MoneyMath.formatDecimal(totCredBd)
        )
    }

    suspend fun saveOpeningBalance(dto: OpeningBalanceBatchDto, actor: String): OpeningBalanceBatchDto {
        val dateStr = dto.effectiveDate.trim().ifBlank { engine.today() }
        if (dto.lines.isEmpty()) throw IllegalStateException("يجب إضافة سطر واحد على الأقل للأرصدة الافتتاحية")

        val arAcc = dao.getAccountBySystemKey("AR")
        val apAcc = dao.getAccountBySystemKey("AP")

        val normalizedLines = mutableListOf<OpeningBalanceLineEntity>()
        for ((idx, line) in dto.lines.withIndex()) {
            val tType = line.targetType.trim().uppercase(Locale.US)
            if (tType !in setOf("ACCOUNT", "CUSTOMER", "SUPPLIER", "CASH_BANK")) {
                throw IllegalStateException("نوع البند غير صالح في السطر ${idx + 1}")
            }
            val resolvedAccount = when (tType) {
                "CUSTOMER" -> {
                    if (line.customerId == null) throw IllegalStateException("يجب اختيار العميل في السطر ${idx + 1}")
                    dao.getCustomerById(line.customerId) ?: throw IllegalStateException("العميل غير موجود")
                    arAcc ?: dao.getAccountById(line.accountId) ?: throw IllegalStateException("حساب العملاء غير موجود")
                }
                "SUPPLIER" -> {
                    if (line.supplierId == null) throw IllegalStateException("يجب اختيار المورد في السطر ${idx + 1}")
                    dao.getSupplierById(line.supplierId) ?: throw IllegalStateException("المورد غير موجود")
                    apAcc ?: dao.getAccountById(line.accountId) ?: throw IllegalStateException("حساب الموردين غير موجود")
                }
                else -> {
                    val acc = dao.getAccountById(line.accountId)
                        ?: throw IllegalStateException("الحساب في السطر ${idx + 1} غير موجود")
                    if (!acc.isLeaf || !acc.isActive) {
                        throw IllegalStateException("الحساب (${acc.code} - ${acc.name}) غير نشط أو تجميعي")
                    }
                    acc
                }
            }
            val reqFx = MoneyMath.bdOrNull(line.exchangeRateDecimal) ?: MoneyMath.bdExact(line.exchangeRate)
            val (curr, fxRate) = engine.resolveCurrencyAndRateBd(line.currencyId, reqFx)
            val dec = curr.decimalPlaces.coerceIn(0, 6)
            val inDF = MoneyMath.bdOrNull(line.debitForeignDecimal) ?: MoneyMath.bdExact(line.debitForeign)
            val inDB = MoneyMath.bdOrNull(line.debitBaseDecimal) ?: MoneyMath.bdExact(line.debitBase)
            val inCF = MoneyMath.bdOrNull(line.creditForeignDecimal) ?: MoneyMath.bdExact(line.creditForeign)
            val inCB = MoneyMath.bdOrNull(line.creditBaseDecimal) ?: MoneyMath.bdExact(line.creditBase)

            val dF = if (inDF.compareTo(BigDecimal.ZERO) > 0) MoneyMath.round(inDF, dec) else MoneyMath.round2(inDB)
            val cF = if (inCF.compareTo(BigDecimal.ZERO) > 0) MoneyMath.round(inCF, dec) else MoneyMath.round2(inCB)
            if (dF.compareTo(BigDecimal.ZERO) < 0 || cF.compareTo(BigDecimal.ZERO) < 0 || (MoneyMath.isPositive(dF) && MoneyMath.isPositive(cF))) {
                throw IllegalStateException("مبالغ السطر ${idx + 1} غير صالحة")
            }
            if (!MoneyMath.isPositive(dF) && !MoneyMath.isPositive(cF)) {
                throw IllegalStateException("السطر ${idx + 1} يجب أن يحتوي على رصيد مدين أو دائن")
            }
            val dBase = if (curr.isDefault) dF else MoneyMath.toBase(dF, fxRate)
            val cBase = if (curr.isDefault) cF else MoneyMath.toBase(cF, fxRate)
            normalizedLines.add(
                OpeningBalanceLineEntity(
                    batchId = 0,
                    targetType = tType,
                    accountId = resolvedAccount.id,
                    customerId = line.customerId,
                    supplierId = line.supplierId,
                    currencyId = curr.id,
                    exchangeRate = fxRate,
                    debitForeign = dF,
                    creditForeign = cF,
                    debitBase = dBase,
                    creditBase = cBase,
                    note = line.note?.trim()
                )
            )
        }

        val savedId = db.withTransaction {
            val period = dao.findFinancialPeriodForDate(dateStr)
            val fyId = dto.fiscalYearId ?: period?.fiscalYearId
            if (dto.id > 0) {
                val existing = dao.getOpeningBalanceBatchById(dto.id)
                    ?: throw IllegalStateException("دفعة الأرصدة الافتتاحية غير موجودة")
                if (existing.status != "draft") {
                    throw IllegalStateException("لا يمكن تعديل أرصدة افتتاحية مرحلة")
                }
                dao.updateOpeningBalanceBatch(
                    existing.copy(
                        effectiveDate = dateStr,
                        fiscalYearId = fyId,
                        financialPeriodId = period?.id,
                        autoOffsetEquity = dto.autoOffsetEquity,
                        note = dto.note?.trim()
                    )
                )
                dao.deleteOpeningBalanceLines(dto.id)
                for (nl in normalizedLines) dao.insertOpeningBalanceLine(nl.copy(batchId = dto.id))
                engine.audit("OpeningBalance", "UPDATE", "تحديث مسودة أرصدة افتتاحية #${existing.no}", actor)
                dto.id
            } else {
                val no = if (dto.no > 0) dto.no else engine.nextSeq("opening_batch")
                val id = dao.insertOpeningBalanceBatch(
                    OpeningBalanceBatchEntity(
                        no = no,
                        effectiveDate = dateStr,
                        fiscalYearId = fyId,
                        financialPeriodId = period?.id,
                        autoOffsetEquity = dto.autoOffsetEquity,
                        note = dto.note?.trim(),
                        status = "draft",
                        createdBy = actor
                    )
                ).toInt()
                for (nl in normalizedLines) dao.insertOpeningBalanceLine(nl.copy(batchId = id))
                engine.audit("OpeningBalance", "CREATE", "إنشاء مسودة أرصدة افتتاحية #$no", actor)
                id
            }
        }
        return mapOpeningBatchDto(dao.getOpeningBalanceBatchById(savedId)!!)
    }

    suspend fun deleteOpeningBalance(id: Int, actor: String) {
        db.withTransaction {
            val existing = dao.getOpeningBalanceBatchById(id) ?: throw IllegalStateException("السجل غير موجود")
            if (existing.status != "draft") throw IllegalStateException("لا يمكن حذف أرصدة افتتاحية مرحلة")
            dao.deleteOpeningBalanceLines(id)
            dao.deleteOpeningBalanceBatch(id)
            engine.audit("OpeningBalance", "DELETE", "حذف مسودة أرصدة افتتاحية #${existing.no}", actor)
        }
    }

    suspend fun postOpeningBalance(id: Int, actor: String): OpeningBalanceBatchDto {
        db.withTransaction {
            val batch = dao.getOpeningBalanceBatchById(id) ?: throw IllegalStateException("الدفعة غير موجودة")
            if (batch.status != "draft") throw IllegalStateException("الأرصدة الافتتاحية مرحلة مسبقاً")
            val period = engine.requireOpenPeriod(batch.effectiveDate)
            val lines = dao.getOpeningBalanceLines(batch.id)
            if (lines.isEmpty()) throw IllegalStateException("لا توجد بنود للترحيل")

            val targetFyId = batch.fiscalYearId ?: period.fiscalYearId
            val postedBatches = dao.getOpeningBalanceBatches()
                .filter { it.id != batch.id && it.status == "posted" && (it.fiscalYearId ?: targetFyId) == targetFyId }
            val existingKeys = hashSetOf<String>()
            for (pb in postedBatches) {
                for (pl in dao.getOpeningBalanceLines(pb.id)) {
                    existingKeys.add("${pl.targetType}:${pl.accountId}:${pl.customerId ?: 0}:${pl.supplierId ?: 0}")
                }
            }
            val inBatchKeys = hashSetOf<String>()
            for (l in lines) {
                val key = "${l.targetType}:${l.accountId}:${l.customerId ?: 0}:${l.supplierId ?: 0}"
                if (!inBatchKeys.add(key)) {
                    throw IllegalStateException("يوجد تكرار لنفس الحساب أو الشريك داخل نفس دفعة الأرصدة الافتتاحية")
                }
                if (key in existingKeys) {
                    throw IllegalStateException("تم ترحيل رصيد افتتاحي مسبقاً لهذا الحساب/الشريك في نفس السنة المالية؛ قم بعكس الدفعة السابقة أولاً")
                }
            }

            val totalD = MoneyMath.sumBd(lines.map { it.debitBase }, 2)
            val totalC = MoneyMath.sumBd(lines.map { it.creditBase }, 2)
            val jeLines = mutableListOf<JournalLineEntity>()
            val accounts = dao.getAccounts().associateBy { it.id }

            for (l in lines) {
                val acc = accounts[l.accountId] ?: throw IllegalStateException("الحساب غير موجود")
                val isForeign = l.currencyId != 1 && l.exchangeRate.compareTo(BigDecimal.ONE) != 0
                jeLines.add(
                    JournalLineEntity(
                        journalEntryId = 0,
                        accountId = acc.id,
                        accountCode = acc.code,
                        accountName = acc.name,
                        debit = l.debitBase,
                        credit = l.creditBase,
                        currencyId = l.currencyId,
                        exchangeRate = l.exchangeRate,
                        foreignDebit = if (isForeign) l.debitForeign else BigDecimal.ZERO,
                        foreignCredit = if (isForeign) l.creditForeign else BigDecimal.ZERO,
                        customerId = l.customerId,
                        supplierId = l.supplierId,
                        note = l.note ?: "رصيد افتتاحي #${batch.no}"
                    )
                )
            }

            val diff = MoneyMath.round2(totalD.subtract(totalC))
            if (!MoneyMath.isZero2(diff)) {
                if (!batch.autoOffsetEquity) {
                    throw IllegalStateException("الأرصدة الافتتاحية غير متوازنة (المدين: ${MoneyMath.formatDecimal(totalD)}، الدائن: ${MoneyMath.formatDecimal(totalC)})")
                }
                val offsetAcc = dao.getAccountBySystemKey("OPENING_EQUITY")
                    ?: dao.getAccountByCode("5103")
                    ?: throw IllegalStateException("حساب تسوية الأرصدة الافتتاحية (5103) غير موجود")
                jeLines.add(
                    JournalLineEntity(
                        journalEntryId = 0,
                        accountId = offsetAcc.id,
                        accountCode = offsetAcc.code,
                        accountName = offsetAcc.name,
                        debit = if (diff.compareTo(BigDecimal.ZERO) < 0) diff.abs() else BigDecimal.ZERO,
                        credit = if (diff.compareTo(BigDecimal.ZERO) > 0) diff else BigDecimal.ZERO,
                        note = "مقابل تسوية الأرصدة الافتتاحية #${batch.no}"
                    )
                )
            }

            val jeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = batch.effectiveDate,
                    description = "قيد أرصدة افتتاحية #${batch.no}",
                    sourceType = "OPENING_BALANCE",
                    sourceId = batch.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    createdBy = actor,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()
            for (jl in jeLines) dao.insertJournalLine(jl.copy(journalEntryId = jeId))

            for (l in lines) {
                if (l.targetType == "CUSTOMER" && l.customerId != null) {
                    val cust = dao.getCustomerById(l.customerId)
                    if (cust != null) {
                        val delta = MoneyMath.round2(l.debitBase.subtract(l.creditBase))
                        dao.updateCustomer(
                            cust.copy(
                                currentBalance = MoneyMath.round2(cust.currentBalance.add(delta)),
                                openingBalance = MoneyMath.round2(cust.openingBalance.add(delta))
                            )
                        )
                    }
                } else if (l.targetType == "SUPPLIER" && l.supplierId != null) {
                    val sup = dao.getSupplierById(l.supplierId)
                    if (sup != null) {
                        val delta = MoneyMath.round2(l.creditBase.subtract(l.debitBase))
                        dao.updateSupplier(
                            sup.copy(
                                currentBalance = MoneyMath.round2(sup.currentBalance.add(delta)),
                                openingBalance = MoneyMath.round2(sup.openingBalance.add(delta))
                            )
                        )
                    }
                }
            }

            dao.updateOpeningBalanceBatch(
                batch.copy(
                    status = "posted",
                    fiscalYearId = targetFyId,
                    financialPeriodId = period.id,
                    journalEntryId = jeId,
                    postedAt = engine.nowTimestamp()
                )
            )
            engine.audit("OpeningBalance", "POST", "ترحيل دفعة الأرصدة الافتتاحية #${batch.no}", actor)
        }
        return mapOpeningBatchDto(dao.getOpeningBalanceBatchById(id)!!)
    }

    suspend fun reverseOpeningBalance(id: Int, req: ReversalRequest?, actor: String): OpeningBalanceBatchDto {
        db.withTransaction {
            val batch = dao.getOpeningBalanceBatchById(id) ?: throw IllegalStateException("الدفعة غير موجودة")
            if (batch.status != "posted") throw IllegalStateException("يمكن عكس الدفعات المرحلة فقط")
            val revDate = req?.date?.trim()?.takeIf { it.isNotBlank() } ?: engine.today()
            val period = engine.requireOpenPeriod(revDate)
            val lines = dao.getOpeningBalanceLines(batch.id)
            val origJe = batch.journalEntryId?.let { dao.getJournalEntryById(it) }
                ?: throw IllegalStateException("القيد المحاسبي المرتبط غير موجود")
            val origJeLines = dao.getJournalLinesByEntry(origJe.id)

            val revJeId = dao.insertJournalEntry(
                JournalEntryEntity(
                    entryNo = engine.nextSeq("journal_entry"),
                    date = revDate,
                    description = "عكس أرصدة افتتاحية #${batch.no}",
                    sourceType = "REVERSAL",
                    sourceId = origJe.id,
                    status = "posted",
                    financialPeriodId = period.id,
                    createdBy = actor,
                    branchId = origJe.branchId,
                    reversalOfId = origJe.id,
                    postedAt = engine.nowTimestamp()
                )
            ).toInt()
            for (l in origJeLines) {
                dao.insertJournalLine(
                    JournalLineEntity(
                        journalEntryId = revJeId,
                        accountId = l.accountId,
                        accountCode = l.accountCode,
                        accountName = l.accountName,
                        debit = l.credit,
                        credit = l.debit,
                        currencyId = l.currencyId,
                        exchangeRate = l.exchangeRate,
                        foreignDebit = l.foreignCredit,
                        foreignCredit = l.foreignDebit,
                        customerId = l.customerId,
                        supplierId = l.supplierId,
                        branchId = l.branchId ?: origJe.branchId,
                        note = "عكس رصيد افتتاحي #${batch.no}"
                    )
                )
            }
            dao.updateJournalEntry(origJe.copy(status = "reversed", reversedById = revJeId))

            for (l in lines) {
                if (l.targetType == "CUSTOMER" && l.customerId != null) {
                    dao.getCustomerById(l.customerId)?.let { c ->
                        val delta = MoneyMath.round2(l.debitBase.subtract(l.creditBase))
                        dao.updateCustomer(
                            c.copy(
                                currentBalance = MoneyMath.round2(c.currentBalance.subtract(delta)),
                                openingBalance = MoneyMath.round2(c.openingBalance.subtract(delta))
                            )
                        )
                    }
                } else if (l.targetType == "SUPPLIER" && l.supplierId != null) {
                    dao.getSupplierById(l.supplierId)?.let { s ->
                        val delta = MoneyMath.round2(l.creditBase.subtract(l.debitBase))
                        dao.updateSupplier(
                            s.copy(
                                currentBalance = MoneyMath.round2(s.currentBalance.subtract(delta)),
                                openingBalance = MoneyMath.round2(s.openingBalance.subtract(delta))
                            )
                        )
                    }
                }
            }

            dao.updateOpeningBalanceBatch(
                batch.copy(status = "reversed", reversalJournalEntryId = revJeId)
            )
            engine.audit("OpeningBalance", "REVERSE", "عكس دفعة الأرصدة الافتتاحية #${batch.no}", actor)
        }
        return mapOpeningBatchDto(dao.getOpeningBalanceBatchById(id)!!)
    }

    // ==================== FISCAL YEARS & PERIODS ====================

    suspend fun getFiscalYears(): List<FiscalYearDto> {
        val years = dao.getFiscalYears()
        val periods = dao.getFinancialPeriods()
        return years.map { fy ->
            FiscalYearDto(
                id = fy.id,
                code = fy.code,
                name = fy.name,
                startDate = fy.startDate,
                endDate = fy.endDate,
                status = fy.status,
                isDefault = fy.isDefault,
                closedAt = fy.closedAt,
                closedBy = fy.closedBy,
                closingJournalEntryId = fy.closingJournalEntryId,
                periods = periods.filter { it.fiscalYearId == fy.id }.map { it.toDto() }
            )
        }
    }

    private fun FinancialPeriodEntity.toDto() = FinancialPeriodDto(
        id = id,
        fiscalYearId = fiscalYearId,
        periodNumber = periodNumber,
        name = name,
        periodType = periodType,
        startDate = startDate,
        endDate = endDate,
        status = status,
        closedAt = closedAt,
        closedBy = closedBy,
        reopenedAt = reopenedAt,
        reopenedBy = reopenedBy,
        reopenReason = reopenReason
    )

    suspend fun createFiscalYear(req: FiscalYearCreateRequest, actor: String): FiscalYearDto {
        val code = req.code.trim()
        val name = req.name.trim()
        val start = req.startDate.trim()
        val end = req.endDate.trim()
        if (code.isBlank() || name.isBlank()) throw IllegalStateException("رمز واسم السنة المالية مطلوبان")
        val dateRegex = Regex("\\d{4}-\\d{2}-\\d{2}")
        if (!dateRegex.matches(start) || !dateRegex.matches(end) || start > end) {
            throw IllegalStateException("تواريخ بداية ونهاية السنة المالية غير صالحة")
        }
        val existing = dao.getFiscalYears()
        if (existing.any { it.code.equals(code, ignoreCase = true) }) {
            throw IllegalStateException("رمز السنة المالية ($code) مستخدم مسبقاً")
        }
        if (existing.any { !(end < it.startDate || start > it.endDate) }) {
            throw IllegalStateException("نطاق التواريخ يتداخل مع سنة مالية موجودة مسبقاً")
        }

        val fyId = db.withTransaction {
            val id = dao.insertFiscalYear(
                FiscalYearEntity(
                    code = code,
                    name = name,
                    startDate = start,
                    endDate = end,
                    status = "open",
                    isDefault = req.isDefault
                )
            ).toInt()
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val startCal = Calendar.getInstance().apply { time = fmt.parse(start)!! }
            val endCal = Calendar.getInstance().apply { time = fmt.parse(end)!! }

            when (req.periodType.trim().uppercase(Locale.US)) {
                "QUARTERLY" -> {
                    val cur = startCal.clone() as Calendar
                    var num = 1
                    while (!cur.after(endCal)) {
                        val pStart = fmt.format(cur.time)
                        val pEndCal = (cur.clone() as Calendar).apply {
                            add(Calendar.MONTH, 3)
                            add(Calendar.DAY_OF_MONTH, -1)
                        }
                        val clampedEnd = if (pEndCal.after(endCal)) end else fmt.format(pEndCal.time)
                        dao.insertFinancialPeriod(
                            FinancialPeriodEntity(
                                fiscalYearId = id,
                                periodNumber = num,
                                name = "الربع $num - $code",
                                periodType = "QUARTERLY",
                                startDate = pStart,
                                endDate = clampedEnd,
                                status = "open"
                            )
                        )
                        num++
                        cur.add(Calendar.MONTH, 3)
                    }
                }
                "NONE" -> {
                    dao.insertFinancialPeriod(
                        FinancialPeriodEntity(
                            fiscalYearId = id,
                            periodNumber = 1,
                            name = name,
                            periodType = "CUSTOM",
                            startDate = start,
                            endDate = end,
                            status = "open"
                        )
                    )
                }
                else -> {
                    val monthNames = listOf(
                        "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
                        "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"
                    )
                    val cur = startCal.clone() as Calendar
                    var num = 1
                    while (!cur.after(endCal)) {
                        val pStart = fmt.format(cur.time)
                        val pEndCal = (cur.clone() as Calendar).apply {
                            set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                        }
                        val clampedEnd = if (pEndCal.after(endCal)) end else fmt.format(pEndCal.time)
                        val mName = monthNames[cur.get(Calendar.MONTH)]
                        dao.insertFinancialPeriod(
                            FinancialPeriodEntity(
                                fiscalYearId = id,
                                periodNumber = num,
                                name = "$mName ${cur.get(Calendar.YEAR)}",
                                periodType = "MONTHLY",
                                startDate = pStart,
                                endDate = clampedEnd,
                                status = "open"
                            )
                        )
                        num++
                        cur.add(Calendar.MONTH, 1)
                        cur.set(Calendar.DAY_OF_MONTH, 1)
                    }
                }
            }
            engine.audit("FiscalYear", "CREATE", "إنشاء السنة المالية $name ($start .. $end)", actor)
            id
        }
        return getFiscalYears().first { it.id == fyId }
    }

    suspend fun previewClosePeriod(periodId: Int): PeriodClosePreviewDto {
        val period = dao.getFinancialPeriodById(periodId)
            ?: throw IllegalStateException("الفترة المالية غير موجودة")
        val allJEs = dao.getJournalEntries()
        val postedJEs = allJEs.filter { it.status == "posted" || it.status == "reversed" }
        val periodPostedJEs = postedJEs.filter { it.date >= period.startDate && it.date <= period.endDate }

        val unbalancedIds = mutableListOf<Int>()
        for (je in periodPostedJEs) {
            val lines = dao.getJournalLinesByEntry(je.id)
            val d = MoneyMath.sumBd(lines.map { it.debit }, 2)
            val c = MoneyMath.sumBd(lines.map { it.credit }, 2)
            if (!MoneyMath.areBalanced(d, c)) {
                unbalancedIds.add(je.id)
            }
        }

        val allPostedIds = postedJEs.map { it.id }.toSet()
        val allPostedLines = dao.getAllJournalLines().filter { it.journalEntryId in allPostedIds }
        val tbDebit = MoneyMath.sumBd(allPostedLines.map { it.debit }, 2)
        val tbCredit = MoneyMath.sumBd(allPostedLines.map { it.credit }, 2)
        val tbDiff = MoneyMath.round2(tbDebit.subtract(tbCredit))
        val tbBalanced = MoneyMath.isZero2(tbDiff)

        fun inRange(date: String) = date >= period.startDate && date <= period.endDate
        val draftSales = dao.getSalesInvoices().count { it.status == "draft" && inRange(it.date) }
        val draftPurchases = dao.getPurchaseInvoices().count { it.status == "draft" && inRange(it.date) }
        val draftJournals = allJEs.count { it.status == "draft" && inRange(it.date) }
        val draftReceipts = dao.getReceiptVouchers().count { it.status == "draft" && inRange(it.date) }
        val draftPayments = dao.getPaymentVouchers().count { it.status == "draft" && inRange(it.date) }
        val draftExpenses = dao.getExpenses().count { it.status == "draft" && inRange(it.date) }
        val draftOpenings = dao.getOpeningBalanceBatches().count { it.status == "draft" && inRange(it.effectiveDate) }

        val blocking = mutableListOf<String>()
        if (period.status != "open") blocking.add("الفترة المالية مقفلة بالفعل")
        if (unbalancedIds.isNotEmpty()) blocking.add("يوجد ${unbalancedIds.size} قيود غير متوازنة داخل الفترة")
        if (!tbBalanced) blocking.add("ميزان المراجعة العام غير متوازن بفارق ${MoneyMath.formatDecimal(tbDiff)} ر.س")

        val warnings = mutableListOf<String>()
        val totalDrafts = draftSales + draftPurchases + draftJournals + draftReceipts + draftPayments + draftExpenses + draftOpenings
        if (totalDrafts > 0) {
            warnings.add("يوجد $totalDrafts معاملات بحالة مسودة ضمن نطاق هذه الفترة لم يتم ترحيلها بعد")
        }

        return PeriodClosePreviewDto(
            periodId = period.id,
            periodName = period.name,
            canClose = blocking.isEmpty(),
            isTrialBalanceBalanced = tbBalanced,
            trialBalanceDifference = tbDiff.toDouble(),
            unbalancedJournalEntryIds = unbalancedIds,
            pendingDraftSalesCount = draftSales,
            pendingDraftPurchasesCount = draftPurchases,
            pendingDraftJournalsCount = draftJournals,
            pendingDraftReceiptsCount = draftReceipts,
            pendingDraftPaymentsCount = draftPayments,
            pendingDraftExpensesCount = draftExpenses,
            pendingDraftOpeningCount = draftOpenings,
            blockingReasons = blocking,
            warnings = warnings,
            trialBalanceDifferenceDecimal = MoneyMath.formatDecimal(tbDiff)
        )
    }

    suspend fun closePeriod(periodId: Int, actor: String): FinancialPeriodDto {
        val preview = previewClosePeriod(periodId)
        if (!preview.canClose) {
            throw IllegalStateException(preview.blockingReasons.joinToString("؛ "))
        }
        val period = dao.getFinancialPeriodById(periodId)!!
        val updated = period.copy(
            status = "closed",
            closedAt = engine.nowTimestamp(),
            closedBy = actor
        )
        dao.updateFinancialPeriod(updated)
        engine.audit("FinancialPeriod", "CLOSE", "إقفال الفترة المالية ${period.name}", actor)
        return updated.toDto()
    }

    suspend fun reopenPeriod(periodId: Int, reason: String, actor: String): FinancialPeriodDto {
        val cleanReason = reason.trim()
        if (cleanReason.length < 3) {
            throw IllegalStateException("يجب إدخال سبب واضح لإعادة فتح الفترة المالية")
        }
        val period = dao.getFinancialPeriodById(periodId)
            ?: throw IllegalStateException("الفترة المالية غير موجودة")
        if (period.status == "open") {
            throw IllegalStateException("الفترة المالية مفتوحة بالفعل")
        }
        val fy = dao.getFiscalYearById(period.fiscalYearId)
        if (fy != null && fy.status != "open") {
            throw IllegalStateException("لا يمكن إعادة فتح فترة ضمن سنة مالية مقفلة نهائياً")
        }
        val updated = period.copy(
            status = "open",
            reopenedAt = engine.nowTimestamp(),
            reopenedBy = actor,
            reopenReason = cleanReason
        )
        dao.updateFinancialPeriod(updated)
        engine.audit("FinancialPeriod", "REOPEN", "إعادة فتح الفترة ${period.name} - السبب: $cleanReason", actor)
        return updated.toDto()
    }

    suspend fun closeFiscalYear(fiscalYearId: Int, actor: String): FiscalYearDto {
        db.withTransaction {
            val fy = dao.getFiscalYearById(fiscalYearId)
                ?: throw IllegalStateException("السنة المالية غير موجودة")
            if (fy.status != "open") {
                throw IllegalStateException("السنة المالية مقفلة مسبقاً")
            }
            val periods = dao.getFinancialPeriodsByYear(fiscalYearId)
            val allJEs = dao.getJournalEntries().filter { it.status == "posted" || it.status == "reversed" }
            val fyJEIds = allJEs.filter { it.date >= fy.startDate && it.date <= fy.endDate }.map { it.id }.toSet()
            val allLines = dao.getAllJournalLines()
            val tbD = MoneyMath.sumBd(allLines.filter { it.journalEntryId in allJEs.map { j -> j.id }.toSet() }.map { it.debit }, 2)
            val tbC = MoneyMath.sumBd(allLines.filter { it.journalEntryId in allJEs.map { j -> j.id }.toSet() }.map { it.credit }, 2)
            if (!MoneyMath.areBalanced(tbD, tbC)) {
                throw IllegalStateException("لا يمكن إقفال السنة المالية وميزان المراجعة غير متوازن")
            }

            val retainedAcc = dao.getAccountByCode("5102")
                ?: dao.getAccounts().firstOrNull { it.type == "EQUITY" && it.isLeaf }
                ?: throw IllegalStateException("حساب الأرباح والخسائر (5102) غير موجود")

            val accounts = dao.getAccounts().filter { it.isLeaf && (it.type == "REVENUE" || it.type == "EXPENSE") }
            val fyLines = allLines.filter { it.journalEntryId in fyJEIds }
            val closingLines = mutableListOf<JournalLineEntity>()
            var netProfitBd = BigDecimal.ZERO

            for (acc in accounts) {
                val accLines = fyLines.filter { it.accountId == acc.id }
                var dBd = BigDecimal.ZERO
                var cBd = BigDecimal.ZERO
                for (al in accLines) {
                    dBd = dBd.add(al.debit)
                    cBd = cBd.add(al.credit)
                }
                val creditNetBd = MoneyMath.round2(cBd.subtract(dBd))
                if (MoneyMath.isExactZero(creditNetBd)) continue
                netProfitBd = netProfitBd.add(creditNetBd)
                if (creditNetBd > BigDecimal.ZERO) {
                    closingLines.add(
                        JournalLineEntity(
                            journalEntryId = 0, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = creditNetBd, credit = BigDecimal.ZERO, note = "إقفال حساب ${acc.name} بنهاية ${fy.code}"
                        )
                    )
                } else {
                    closingLines.add(
                        JournalLineEntity(
                            journalEntryId = 0, accountId = acc.id, accountCode = acc.code, accountName = acc.name,
                            debit = BigDecimal.ZERO, credit = creditNetBd.abs(), note = "إقفال حساب ${acc.name} بنهاية ${fy.code}"
                        )
                    )
                }
            }

            val netProfitRounded = MoneyMath.round2(netProfitBd)
            val netProfit = netProfitRounded.toDouble()
            var closingJeId: Int? = null
            if (closingLines.isNotEmpty()) {
                if (!MoneyMath.isZero2(netProfitRounded)) {
                    closingLines.add(
                        JournalLineEntity(
                            journalEntryId = 0,
                            accountId = retainedAcc.id,
                            accountCode = retainedAcc.code,
                            accountName = retainedAcc.name,
                            debit = if (netProfitRounded < BigDecimal.ZERO) netProfitRounded.abs() else BigDecimal.ZERO,
                            credit = if (netProfitRounded > BigDecimal.ZERO) netProfitRounded else BigDecimal.ZERO,
                            note = if (netProfitRounded >= BigDecimal.ZERO) "ترحيل صافي ربح ${fy.code}" else "ترحيل صافي خسارة ${fy.code}"
                        )
                    )
                }
                val lastPeriodId = periods.lastOrNull()?.id
                closingJeId = dao.insertJournalEntry(
                    JournalEntryEntity(
                        entryNo = engine.nextSeq("journal_entry"),
                        date = fy.endDate,
                        description = "قيد إقفال السنة المالية ${fy.name}",
                        sourceType = "YEAR_CLOSING",
                        sourceId = fy.id,
                        status = "posted",
                        financialPeriodId = lastPeriodId,
                        createdBy = actor,
                        postedAt = engine.nowTimestamp()
                    )
                ).toInt()
                for (cl in closingLines) dao.insertJournalLine(cl.copy(journalEntryId = closingJeId))
            }

            val ts = engine.nowTimestamp()
            for (p in periods) {
                if (p.status == "open") {
                    dao.updateFinancialPeriod(p.copy(status = "closed", closedAt = ts, closedBy = actor))
                }
            }
            dao.updateFiscalYear(
                fy.copy(
                    status = "closed",
                    closedAt = ts,
                    closedBy = actor,
                    closingJournalEntryId = closingJeId
                )
            )
            engine.audit("FiscalYear", "CLOSE_YEAR", "إقفال السنة المالية ${fy.name} وترحيل صافي النتيجة ($netProfit)", actor)
        }
        return getFiscalYears().first { it.id == fiscalYearId }
    }

    // ==================== AGING & CASH/BANK REPORTS ====================

    suspend fun getAgingReport(type: String, asOfDate: String?, branchId: Int? = null): AgingReportDto {
        val kind = if (type.equals("supplier", ignoreCase = true)) "supplier" else "customer"
        val asOf = asOfDate?.trim()?.takeIf { it.isNotBlank() } ?: engine.today()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val asOfTime = runCatching { fmt.parse(asOf)?.time }.getOrNull() ?: System.currentTimeMillis()
        val resolver = if (branchId != null) BranchResolver.load(dao) else null
        val baseCurrencyCode = dao.getCurrencies().firstOrNull { it.isDefault }?.code

        val whBranchById = dao.getWarehouses().associate { it.id to it.branchId }
        val allJournalEntries = dao.getJournalEntries()

        val rowsMap = linkedMapOf<Int, MutableAgingAccumulator>()
        if (kind == "customer") {
            val customers = dao.getCustomers().associateBy { it.id }
            val invoices = dao.getSalesInvoices()
                .filter {
                    it.status == "posted" &&
                        it.paymentType == "credit" &&
                        it.customerId != null &&
                        it.date <= asOf &&
                        (branchId == null || resolver!!.resolveDocumentBranch(it.branchId, it.warehouseId) == branchId)
                }
            val retCreditBaseMap = InvoiceBalanceHelper.salesReturnCreditBaseMap(
                invoices = invoices,
                allReturns = dao.getSalesReturns(),
                asOf = asOf,
                warehouseBranchById = whBranchById,
                branchPredicate = if (branchId != null) {
                    { ret -> resolver!!.resolveDocumentBranch(ret.branchId, ret.warehouseId) == branchId }
                } else null
            )
            val paidBaseMap = InvoiceBalanceHelper.salesReceiptAllocationBaseMap(
                invoices = invoices,
                vouchers = dao.getReceiptVouchers(),
                allocations = dao.getAllReceiptVoucherAllocations(),
                journalEntries = allJournalEntries,
                asOf = asOf,
                warehouseBranchById = whBranchById,
                branchPredicate = if (branchId != null) {
                    { voucher -> voucher.branchId == branchId }
                } else null
            )
            for (inv in invoices) {
                val baseNet = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount
                else inv.netAmount.multiply(inv.exchangeRate)
                val bal = InvoiceBalanceHelper.computeInvoiceBalanceBase(
                    status = inv.status,
                    paymentType = inv.paymentType,
                    exchangeRate = BigDecimal.ONE,
                    netAmount = baseNet,
                    baseNetAmount = baseNet,
                    paidAmount = paidBaseMap[inv.id] ?: BigDecimal.ZERO,
                    postedReturnCreditBase = retCreditBaseMap[inv.id] ?: BigDecimal.ZERO
                )
                val cid = inv.customerId!!
                if (bal.creditBalanceBase > BigDecimal.ZERO) {
                    val acc = rowsMap.getOrPut(cid) {
                        MutableAgingAccumulator(cid, customers[cid]?.name ?: "عميل #$cid")
                    }
                    acc.creditBalance = acc.creditBalance.add(bal.creditBalanceBase)
                }
                if (bal.outstandingBase <= BigDecimal.ZERO) continue
                val acc = rowsMap.getOrPut(cid) {
                    MutableAgingAccumulator(cid, customers[cid]?.name ?: "عميل #$cid")
                }
                val effectiveDueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                    inv.dueDate?.takeIf { it.isNotBlank() } ?: inv.date
                } else inv.date
                val days = daysBetween(fmt, effectiveDueDate, asOfTime)
                acc.add(days, bal.outstandingBase)
            }
        } else {
            val suppliers = dao.getSuppliers().associateBy { it.id }
            val invoices = dao.getPurchaseInvoices()
                .filter {
                    it.status == "posted" &&
                        it.paymentType == "credit" &&
                        it.date <= asOf &&
                        (branchId == null || resolver!!.resolveDocumentBranch(it.branchId, it.warehouseId) == branchId)
                }
            val retCreditBaseMap = InvoiceBalanceHelper.purchaseReturnCreditBaseMap(
                invoices = invoices,
                allReturns = dao.getPurchaseReturns(),
                asOf = asOf,
                warehouseBranchById = whBranchById,
                branchPredicate = if (branchId != null) {
                    { ret -> resolver!!.resolveDocumentBranch(ret.branchId, ret.warehouseId) == branchId }
                } else null
            )
            val paidBaseMap = InvoiceBalanceHelper.purchasePaymentAllocationBaseMap(
                invoices = invoices,
                vouchers = dao.getPaymentVouchers(),
                allocations = dao.getAllPaymentVoucherAllocations(),
                journalEntries = allJournalEntries,
                asOf = asOf,
                warehouseBranchById = whBranchById,
                branchPredicate = if (branchId != null) {
                    { voucher -> voucher.branchId == branchId }
                } else null
            )
            for (inv in invoices) {
                val baseNet = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount
                else inv.netAmount.multiply(inv.exchangeRate)
                val bal = InvoiceBalanceHelper.computeInvoiceBalanceBase(
                    status = inv.status,
                    paymentType = inv.paymentType,
                    exchangeRate = BigDecimal.ONE,
                    netAmount = baseNet,
                    baseNetAmount = baseNet,
                    paidAmount = paidBaseMap[inv.id] ?: BigDecimal.ZERO,
                    postedReturnCreditBase = retCreditBaseMap[inv.id] ?: BigDecimal.ZERO
                )
                val sid = inv.supplierId
                if (bal.creditBalanceBase > BigDecimal.ZERO) {
                    val acc = rowsMap.getOrPut(sid) {
                        MutableAgingAccumulator(sid, suppliers[sid]?.name ?: "مورد #$sid")
                    }
                    acc.creditBalance = acc.creditBalance.add(bal.creditBalanceBase)
                }
                if (bal.outstandingBase <= BigDecimal.ZERO) continue
                val acc = rowsMap.getOrPut(sid) {
                    MutableAgingAccumulator(sid, suppliers[sid]?.name ?: "مورد #$sid")
                }
                val effectiveDueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                    inv.dueDate?.takeIf { it.isNotBlank() } ?: inv.date
                } else inv.date
                val days = daysBetween(fmt, effectiveDueDate, asOfTime)
                acc.add(days, bal.outstandingBase)
            }
        }

        var tot0 = BigDecimal.ZERO
        var tot31 = BigDecimal.ZERO
        var tot61 = BigDecimal.ZERO
        var tot90 = BigDecimal.ZERO
        var grandTot = BigDecimal.ZERO
        var totCredit = BigDecimal.ZERO
        val sortedAccs = rowsMap.values.sortedByDescending { it.total() }
        val rows = sortedAccs.map { acc ->
            val rTot = acc.total()
            tot0 = tot0.add(acc.b0_30)
            tot31 = tot31.add(acc.b31_60)
            tot61 = tot61.add(acc.b61_90)
            tot90 = tot90.add(acc.b90p)
            grandTot = grandTot.add(rTot)
            totCredit = totCredit.add(acc.creditBalance)
            AgingEntityRowDto(
                entityId = acc.id,
                entityName = acc.name,
                current0To30 = MoneyMath.round2Double(acc.b0_30),
                days31To60 = MoneyMath.round2Double(acc.b31_60),
                days61To90 = MoneyMath.round2Double(acc.b61_90),
                over90Days = MoneyMath.round2Double(acc.b90p),
                totalOutstanding = MoneyMath.round2Double(rTot),
                current0To30Decimal = MoneyMath.formatDecimal(acc.b0_30),
                days31To60Decimal = MoneyMath.formatDecimal(acc.b31_60),
                days61To90Decimal = MoneyMath.formatDecimal(acc.b61_90),
                over90DaysDecimal = MoneyMath.formatDecimal(acc.b90p),
                totalOutstandingDecimal = MoneyMath.formatDecimal(rTot),
                creditBalance = MoneyMath.round2Double(acc.creditBalance),
                creditBalanceDecimal = MoneyMath.formatDecimal(acc.creditBalance)
            )
        }

        return AgingReportDto(
            type = kind,
            asOfDate = asOf,
            branchId = branchId,
            baseCurrencyCode = baseCurrencyCode,
            rows = rows,
            total0To30 = MoneyMath.round2Double(tot0),
            total31To60 = MoneyMath.round2Double(tot31),
            total61To90 = MoneyMath.round2Double(tot61),
            totalOver90 = MoneyMath.round2Double(tot90),
            grandTotal = MoneyMath.round2Double(grandTot),
            totalCreditBalance = MoneyMath.round2Double(totCredit),
            total0To30Decimal = MoneyMath.formatDecimal(tot0),
            total31To60Decimal = MoneyMath.formatDecimal(tot31),
            total61To90Decimal = MoneyMath.formatDecimal(tot61),
            totalOver90Decimal = MoneyMath.formatDecimal(tot90),
            grandTotalDecimal = MoneyMath.formatDecimal(grandTot),
            totalCreditBalanceDecimal = MoneyMath.formatDecimal(totCredit)
        )
    }

    private fun daysBetween(fmt: SimpleDateFormat, startDate: String, endTimeMs: Long): Long {
        val t = runCatching { fmt.parse(startDate)?.time }.getOrNull() ?: return 0L
        return TimeUnit.MILLISECONDS.toDays((endTimeMs - t).coerceAtLeast(0L))
    }

    private class MutableAgingAccumulator(val id: Int, val name: String) {
        var b0_30: BigDecimal = BigDecimal.ZERO
        var b31_60: BigDecimal = BigDecimal.ZERO
        var b61_90: BigDecimal = BigDecimal.ZERO
        var b90p: BigDecimal = BigDecimal.ZERO
        var creditBalance: BigDecimal = BigDecimal.ZERO
        fun add(days: Long, amount: BigDecimal) {
            when {
                days <= 30 -> b0_30 = b0_30.add(amount)
                days <= 60 -> b31_60 = b31_60.add(amount)
                days <= 90 -> b61_90 = b61_90.add(amount)
                else -> b90p = b90p.add(amount)
            }
        }
        fun total(): BigDecimal = b0_30.add(b31_60).add(b61_90).add(b90p)
    }

    suspend fun getCashBankSummary(fromDate: String?, toDate: String?, branchId: Int? = null): CashBankSummaryDto {
        val from = fromDate?.trim()?.takeIf { it.isNotBlank() }
        val to = toDate?.trim()?.takeIf { it.isNotBlank() }
        val resolver = if (branchId != null) BranchResolver.load(dao) else null
        val accounts = dao.getAccounts().filter {
            it.isLeaf && it.type == "ASSET" && (
                it.systemKey in setOf("CASH", "BANK") ||
                    it.code.startsWith("1101") ||
                    it.code.startsWith("1102")
                )
        }
        val entriesById = dao.getJournalEntries()
            .filter { it.status == "posted" || it.status == "reversed" }
            .associateBy { it.id }
        val allLines = dao.getAllJournalLines()

        var totIn = BigDecimal.ZERO
        var totOut = BigDecimal.ZERO
        val summaries = accounts.map { acc ->
            var inflow = BigDecimal.ZERO
            var outflow = BigDecimal.ZERO
            for (l in allLines) {
                if (l.accountId != acc.id) continue
                val je = entriesById[l.journalEntryId] ?: continue
                if (from != null && je.date < from) continue
                if (to != null && je.date > to) continue
                if (branchId != null && resolver!!.resolveJournalLine(l, je).effectiveBranchId != branchId) continue
                inflow = inflow.add(l.debit)
                outflow = outflow.add(l.credit)
            }
            val net = inflow.subtract(outflow)
            totIn = totIn.add(inflow)
            totOut = totOut.add(outflow)
            CashBankAccountSummaryDto(
                accountId = acc.id,
                accountCode = acc.code,
                accountName = acc.name,
                inflowTotal = MoneyMath.round2Double(inflow),
                outflowTotal = MoneyMath.round2Double(outflow),
                netBalance = MoneyMath.round2Double(net),
                inflowTotalDecimal = MoneyMath.formatDecimal(inflow),
                outflowTotalDecimal = MoneyMath.formatDecimal(outflow),
                netBalanceDecimal = MoneyMath.formatDecimal(net)
            )
        }
        val totNet = totIn.subtract(totOut)
        return CashBankSummaryDto(
            fromDate = from,
            toDate = to,
            branchId = branchId,
            accounts = summaries,
            totalInflow = MoneyMath.round2Double(totIn),
            totalOutflow = MoneyMath.round2Double(totOut),
            totalNetBalance = MoneyMath.round2Double(totNet),
            totalInflowDecimal = MoneyMath.formatDecimal(totIn),
            totalOutflowDecimal = MoneyMath.formatDecimal(totOut),
            totalNetBalanceDecimal = MoneyMath.formatDecimal(totNet)
        )
    }
}
