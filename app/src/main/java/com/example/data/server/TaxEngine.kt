package com.example.data.server

import androidx.room.withTransaction
import com.example.data.local.AccountingDao
import com.example.data.local.AppDatabase
import com.example.data.local.AuditLogEntity
import com.example.data.local.TaxConfigEntity
import com.example.data.network.InvoiceItemDto
import com.example.data.network.TaxConfigDto
import com.example.data.network.TaxConfigSaveRequest
import com.example.util.DocumentTaxAggregate
import com.example.util.LineTaxInput
import com.example.util.LineTaxResult
import com.example.util.MoneyMath
import com.example.util.TaxMath
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ResolvedTaxProfile(
    val taxConfigId: Int?,
    val code: String,
    val name: String,
    val rate: Double,
    val taxType: String,
    val calculationMode: String,
    val isInclusive: Boolean,
    val isExempt: Boolean,
    val salesAccountId: Int?,
    val purchaseAccountId: Int?,
    val rateBd: BigDecimal = MoneyMath.bdExact(rate)
)

/**
 * Configurable Tax Engine for Local Mode (Room).
 * Manages TaxConfig CRUD, validation, hierarchical tax resolution
 * (Partner Exemption -> Product Exemption -> Line Tax -> Product Tax -> Header Tax -> Active Default),
 * and document snapshot preservation.
 */
class TaxEngine(private val db: AppDatabase) {
    private val dao: AccountingDao get() = db.dao()

    private fun nowString(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private fun todayDate(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private suspend fun audit(table: String, action: String, user: String, summary: String) {
        dao.insertAuditLog(
            AuditLogEntity(
                tableName = table,
                action = action,
                userName = user,
                summary = summary,
                createdAt = nowString()
            )
        )
    }

    suspend fun ensureDefaultTaxConfigs() {
        val existing = dao.getTaxConfigs()
        val accounts = dao.getAccounts()
        val salesTaxAccId = accounts.firstOrNull { it.systemKey == "TAX_OUTPUT" || it.code == "6101" }?.id
        val purchTaxAccId = accounts.firstOrNull { it.systemKey == "TAX_INPUT" || it.code == "6102" }?.id
        val ts = nowString()

        if (existing.isEmpty()) {
            dao.insertTaxConfig(
                TaxConfigEntity(
                    code = "VAT15",
                    name = "ضريبة القيمة المضافة",
                    rate = BigDecimal("0.15"),
                    taxType = "VAT",
                    calculationMode = "EXCLUSIVE",
                    isDefault = true,
                    isActive = true,
                    salesAccountId = salesTaxAccId,
                    purchaseAccountId = purchTaxAccId,
                    description = "الضريبة القياسية الافتراضية 15% (غير شاملة للضريبة)",
                    createdAt = ts
                )
            )
            dao.insertTaxConfig(
                TaxConfigEntity(
                    code = "ZERO",
                    name = "خاضع بنسبة صفرية (0%)",
                    rate = BigDecimal.ZERO,
                    taxType = "ZERO_RATED",
                    calculationMode = "EXCLUSIVE",
                    isDefault = false,
                    isActive = true,
                    salesAccountId = salesTaxAccId,
                    purchaseAccountId = purchTaxAccId,
                    description = "معاملات خاضعة للضريبة بنسبة 0%",
                    createdAt = ts
                )
            )
            dao.insertTaxConfig(
                TaxConfigEntity(
                    code = "EXEMPT",
                    name = "معفى من الضريبة",
                    rate = BigDecimal.ZERO,
                    taxType = "EXEMPT",
                    calculationMode = "EXCLUSIVE",
                    isDefault = false,
                    isActive = true,
                    salesAccountId = salesTaxAccId,
                    purchaseAccountId = purchTaxAccId,
                    description = "معاملات وأصناف معفاة من الضريبة",
                    createdAt = ts
                )
            )
        } else {
            // Backfill missing account links if accounts were seeded after migration
            existing.forEach { tc ->
                if (tc.salesAccountId == null || tc.purchaseAccountId == null) {
                    dao.updateTaxConfig(
                        tc.copy(
                            salesAccountId = tc.salesAccountId ?: salesTaxAccId,
                            purchaseAccountId = tc.purchaseAccountId ?: purchTaxAccId
                        )
                    )
                }
            }
        }
    }

    private suspend fun countTaxConfigUsage(taxConfigId: Int): Int =
        dao.countProductsByTaxConfig(taxConfigId) +
            dao.countSalesByTaxConfig(taxConfigId) +
            dao.countSalesItemsByTaxConfig(taxConfigId) +
            dao.countSalesReturnsByTaxConfig(taxConfigId) +
            dao.countSalesReturnItemsByTaxConfig(taxConfigId) +
            dao.countPurchasesByTaxConfig(taxConfigId) +
            dao.countPurchaseItemsByTaxConfig(taxConfigId) +
            dao.countPurchaseReturnsByTaxConfig(taxConfigId) +
            dao.countPurchaseReturnItemsByTaxConfig(taxConfigId) +
            dao.countExpensesByTaxConfig(taxConfigId)

    suspend fun getTaxConfigs(): List<TaxConfigDto> {
        ensureDefaultTaxConfigs()
        val accountsById = dao.getAccounts().associateBy { it.id }
        return dao.getTaxConfigs().map { tc ->
            val salesAcc = tc.salesAccountId?.let { accountsById[it] }
            val purchAcc = tc.purchaseAccountId?.let { accountsById[it] }
            val usage = countTaxConfigUsage(tc.id)
            TaxConfigDto(
                id = tc.id,
                code = tc.code,
                name = tc.name,
                rate = tc.rate.toDouble(),
                taxType = tc.taxType,
                calculationMode = tc.calculationMode,
                isDefault = tc.isDefault,
                isActive = tc.isActive,
                effectiveFrom = tc.effectiveFrom,
                effectiveTo = tc.effectiveTo,
                salesAccountId = tc.salesAccountId,
                salesAccountCode = salesAcc?.code,
                salesAccountName = salesAcc?.name,
                purchaseAccountId = tc.purchaseAccountId,
                purchaseAccountCode = purchAcc?.code,
                purchaseAccountName = purchAcc?.name,
                description = tc.description,
                usageCount = usage,
                createdAt = tc.createdAt,
                updatedAt = tc.updatedAt,
                rateDecimal = MoneyMath.formatDecimal(tc.rate, 2)
            )
        }
    }

    suspend fun saveTaxConfig(req: TaxConfigSaveRequest, actorName: String): TaxConfigDto {
        ensureDefaultTaxConfigs()
        val code = req.code.trim().uppercase(Locale.US)
        val name = req.name.trim()
        require(code.isNotBlank() && code.matches(Regex("^[A-Z0-9_-]{2,24}$"))) {
            "رمز الضريبة يجب أن يكون من 2 إلى 24 حرفاً إنجليزياً أو رقماً"
        }
        require(name.isNotBlank()) { "اسم الضريبة مطلوب" }
        val reqRateBd = MoneyMath.bdOrNull(req.rateDecimal) ?: MoneyMath.bd(req.rate)
        require(reqRateBd >= BigDecimal.ZERO && reqRateBd <= BigDecimal.ONE) {
            "نسبة الضريبة يجب أن تكون بين 0% و 100%"
        }

        val validTypes = setOf("VAT", "SALES", "WITHHOLDING", "ZERO_RATED", "EXEMPT")
        val taxType = req.taxType.trim().uppercase(Locale.US)
        require(taxType in validTypes) { "نوع الضريبة غير صالح" }

        val validModes = setOf("EXCLUSIVE", "INCLUSIVE")
        val calcMode = req.calculationMode.trim().uppercase(Locale.US)
        require(calcMode in validModes) { "طريقة احتساب الضريبة غير صالحة" }

        if (taxType == "EXEMPT" || taxType == "ZERO_RATED") {
            require(reqRateBd.compareTo(BigDecimal.ZERO) == 0) { "الضريبة المعفاة أو الصفرية يجب أن تكون نسبتها 0%" }
        }

        val fromDate = req.effectiveFrom?.trim()?.takeIf { it.isNotBlank() }
        val toDate = req.effectiveTo?.trim()?.takeIf { it.isNotBlank() }
        if (fromDate != null && toDate != null) {
            require(fromDate <= toDate) { "تاريخ بداية السريان يجب أن يكون قبل أو مساوياً لتاريخ النهاية" }
        }

        if (req.isDefault && !req.isActive) {
            throw IllegalArgumentException("لا يمكن تعيين ضريبة غير مفعلة كضريبة افتراضية")
        }

        val accounts = dao.getAccounts()
        val accountsById = accounts.associateBy { it.id }
        val defaultSalesId = accounts.firstOrNull { it.systemKey == "TAX_OUTPUT" || it.code == "6101" }?.id
        val defaultPurchId = accounts.firstOrNull { it.systemKey == "TAX_INPUT" || it.code == "6102" }?.id
        val salesAccountId = req.salesAccountId ?: defaultSalesId
        val purchaseAccountId = req.purchaseAccountId ?: defaultPurchId

        salesAccountId?.let { id ->
            val acc = accountsById[id] ?: throw IllegalArgumentException("حساب ضريبة المخرجات غير موجود")
            require(acc.isActive && acc.isLeaf) { "حساب ضريبة المخرجات يجب أن يكون حساباً فرعياً نشطاً" }
        }
        purchaseAccountId?.let { id ->
            val acc = accountsById[id] ?: throw IllegalArgumentException("حساب ضريبة المدخلات غير موجود")
            require(acc.isActive && acc.isLeaf) { "حساب ضريبة المدخلات يجب أن يكون حساباً فرعياً نشطاً" }
        }

        val duplicateCode = dao.getTaxConfigByCode(code)
        if (duplicateCode != null && duplicateCode.id != req.id) {
            throw IllegalArgumentException("رمز الضريبة '$code' مستخدم مسبقاً")
        }

        // Prevent overlapping active configurations that share the exact same type + rate + mode + default flag
        val allExisting = dao.getTaxConfigs().filter { it.id != req.id && it.isActive }
        if (req.isActive) {
            allExisting.forEach { other ->
                val sameSignature = other.taxType == taxType &&
                    other.calculationMode == calcMode &&
                    other.rate.subtract(reqRateBd).abs() < BigDecimal("0.000001") &&
                    other.isDefault == req.isDefault &&
                    datesOverlap(fromDate, toDate, other.effectiveFrom, other.effectiveTo)
                if (sameSignature && other.code != code) {
                    throw IllegalArgumentException(
                        "تتداخل فترة سريان هذه الضريبة مع إعداد نشط مطابق (${other.code} - ${other.name})"
                    )
                }
            }
        }

        val pctLabel = MoneyMath.formatDecimal(reqRateBd.multiply(BigDecimal("100")), 0)
        val savedId = db.withTransaction {
            if (req.isDefault) {
                dao.getTaxConfigs().filter { it.id != req.id && it.isDefault }.forEach { other ->
                    dao.updateTaxConfig(other.copy(isDefault = false, updatedAt = nowString()))
                }
            }
            val now = nowString()
            if (req.id > 0) {
                val existing = dao.getTaxConfigById(req.id)
                    ?: throw IllegalArgumentException("إعداد الضريبة غير موجود")
                dao.updateTaxConfig(
                    existing.copy(
                        code = code,
                        name = name,
                        rate = reqRateBd,
                        taxType = taxType,
                        calculationMode = calcMode,
                        isDefault = req.isDefault,
                        isActive = req.isActive,
                        effectiveFrom = fromDate,
                        effectiveTo = toDate,
                        salesAccountId = salesAccountId,
                        purchaseAccountId = purchaseAccountId,
                        description = req.description?.trim(),
                        updatedAt = now
                    )
                )
                audit("tax_configs", "UPDATE", actorName, "تحديث ضريبة $code ($name - $pctLabel%)")
                existing.id
            } else {
                val id = dao.insertTaxConfig(
                    TaxConfigEntity(
                        code = code,
                        name = name,
                        rate = reqRateBd,
                        taxType = taxType,
                        calculationMode = calcMode,
                        isDefault = req.isDefault,
                        isActive = req.isActive,
                        effectiveFrom = fromDate,
                        effectiveTo = toDate,
                        salesAccountId = salesAccountId,
                        purchaseAccountId = purchaseAccountId,
                        description = req.description?.trim(),
                        createdAt = now,
                        updatedAt = now
                    )
                ).toInt()
                audit("tax_configs", "CREATE", actorName, "إنشاء ضريبة $code ($name - $pctLabel%)")
                id
            }
        }
        return getTaxConfigs().first { it.id == savedId }
    }

    suspend fun toggleTaxConfigActive(id: Int, actorName: String): TaxConfigDto {
        ensureDefaultTaxConfigs()
        val existing = dao.getTaxConfigById(id) ?: throw IllegalArgumentException("إعداد الضريبة غير موجود")
        val nextActive = !existing.isActive
        if (!nextActive && existing.isDefault) {
            val anotherActiveDefault = dao.getTaxConfigs().any { it.id != id && it.isActive && it.isDefault }
            if (!anotherActiveDefault) {
                throw IllegalArgumentException("لا يمكن تعطيل الضريبة الافتراضية الوحيدة؛ عيّن ضريبة افتراضية أخرى أولاً")
            }
        }
        dao.updateTaxConfig(existing.copy(isActive = nextActive, updatedAt = nowString()))
        audit("tax_configs", "UPDATE", actorName, "${if (nextActive) "تفعيل" else "تعطيل"} الضريبة ${existing.code}")
        return getTaxConfigs().first { it.id == id }
    }

    suspend fun deleteTaxConfig(id: Int, actorName: String) {
        ensureDefaultTaxConfigs()
        val existing = dao.getTaxConfigById(id) ?: throw IllegalArgumentException("إعداد الضريبة غير موجود")
        if (existing.isDefault) {
            throw IllegalArgumentException("لا يمكن حذف الضريبة الافتراضية")
        }
        val refs = countTaxConfigUsage(id)
        if (refs > 0) {
            throw IllegalArgumentException("لا يمكن حذف الضريبة لارتباطها بسجلات وفواتير تاريخية؛ يمكنك تعطيلها بدلاً من ذلك")
        }
        dao.deleteTaxConfig(id)
        audit("tax_configs", "DELETE", actorName, "حذف إعداد الضريبة ${existing.code}")
    }

    private fun datesOverlap(
        fromA: String?,
        toA: String?,
        fromB: String?,
        toB: String?
    ): Boolean {
        val startA = fromA ?: "0000-01-01"
        val endA = toA ?: "9999-12-31"
        val startB = fromB ?: "0000-01-01"
        val endB = toB ?: "9999-12-31"
        return startA <= endB && startB <= endA
    }

    private fun isEffectiveOnDate(tc: TaxConfigEntity, dateStr: String): Boolean {
        if (!tc.isActive) return false
        val d = dateStr.take(10)
        val afterFrom = tc.effectiveFrom.isNullOrBlank() || d >= tc.effectiveFrom
        val beforeTo = tc.effectiveTo.isNullOrBlank() || d <= tc.effectiveTo
        return afterFrom && beforeTo
    }

    suspend fun findDefaultTaxForDate(dateStr: String): TaxConfigEntity? {
        ensureDefaultTaxConfigs()
        val all = dao.getTaxConfigs()
        return all.firstOrNull { it.isDefault && isEffectiveOnDate(it, dateStr) }
            ?: all.firstOrNull { it.isDefault && it.isActive }
            ?: all.firstOrNull { it.code == "VAT15" }
            ?: all.firstOrNull()
    }

    suspend fun resolveHeaderProfile(
        documentDate: String,
        requestedTaxConfigId: Int?,
        requestedTaxCode: String? = null,
        requestedRate: Double? = null,
        requestedInclusive: Boolean? = null,
        requestedExempt: Boolean? = null,
        partnerIsTaxExempt: Boolean = false,
        defaultZeroIfUnconfigured: Boolean = false,
        requestedRateBd: BigDecimal? = null
    ): ResolvedTaxProfile {
        ensureDefaultTaxConfigs()
        val allTaxes = dao.getTaxConfigs()
        val accounts = dao.getAccounts()
        val fallbackSalesAcc = accounts.firstOrNull { it.systemKey == "TAX_OUTPUT" || it.code == "6101" }?.id
        val fallbackPurchAcc = accounts.firstOrNull { it.systemKey == "TAX_INPUT" || it.code == "6102" }?.id

        if (partnerIsTaxExempt || requestedExempt == true) {
            val exemptCfg = allTaxes.firstOrNull { it.taxType == "EXEMPT" }
            return ResolvedTaxProfile(
                taxConfigId = exemptCfg?.id,
                code = exemptCfg?.code ?: "EXEMPT",
                name = exemptCfg?.name ?: "معفى من الضريبة",
                rate = 0.0,
                taxType = "EXEMPT",
                calculationMode = "EXCLUSIVE",
                isInclusive = false,
                isExempt = true,
                salesAccountId = exemptCfg?.salesAccountId ?: fallbackSalesAcc,
                purchaseAccountId = exemptCfg?.purchaseAccountId ?: fallbackPurchAcc,
                rateBd = BigDecimal.ZERO
            )
        }

        val chosen: TaxConfigEntity? = when {
            requestedTaxConfigId != null -> allTaxes.firstOrNull { it.id == requestedTaxConfigId }
                ?: throw IllegalArgumentException("إعداد الضريبة المحدد غير موجود")
            !requestedTaxCode.isNullOrBlank() -> allTaxes.firstOrNull {
                it.code.equals(requestedTaxCode.trim(), ignoreCase = true)
            }
            defaultZeroIfUnconfigured -> allTaxes.firstOrNull { it.taxType == "ZERO_RATED" }
            else -> findDefaultTaxForDate(documentDate.ifBlank { todayDate() })
        }

        if (chosen != null && requestedTaxConfigId != null) {
            require(chosen.isActive) { "الضريبة المختارة (${chosen.name}) غير مفعلة" }
            require(isEffectiveOnDate(chosen, documentDate.ifBlank { todayDate() })) {
                "الضريبة المختارة (${chosen.name}) خارج نطاق تاريخ السريان لتاريخ المستند"
            }
        }

        val reqRateBd = requestedRateBd ?: requestedRate?.let { MoneyMath.bd(it) }
        val resolvedRateBd = (reqRateBd ?: chosen?.rate ?: if (defaultZeroIfUnconfigured) BigDecimal.ZERO else BigDecimal("0.15"))
            .also {
                require(it >= BigDecimal.ZERO && it <= BigDecimal.ONE) { "نسبة الضريبة يجب أن تكون بين 0 و 1" }
            }
        val resolvedInclusive = requestedInclusive ?: (chosen?.calculationMode == "INCLUSIVE")
        val resolvedType = chosen?.taxType ?: if (resolvedRateBd.compareTo(BigDecimal.ZERO) == 0) "ZERO_RATED" else "VAT"
        val isExempt = resolvedType == "EXEMPT"
        val effectiveRateBd = if (isExempt || resolvedType == "ZERO_RATED") BigDecimal.ZERO else resolvedRateBd
        val isZeroRate = effectiveRateBd.compareTo(BigDecimal.ZERO) == 0

        return ResolvedTaxProfile(
            taxConfigId = chosen?.id,
            code = chosen?.code ?: if (isExempt) "EXEMPT" else if (isZeroRate) "ZERO" else "VAT15",
            name = chosen?.name ?: if (isExempt) "معفى من الضريبة" else if (isZeroRate) "بدون ضريبة" else "ضريبة القيمة المضافة",
            rate = effectiveRateBd.toDouble(),
            taxType = resolvedType,
            calculationMode = if (resolvedInclusive) "INCLUSIVE" else "EXCLUSIVE",
            isInclusive = resolvedInclusive,
            isExempt = isExempt,
            salesAccountId = chosen?.salesAccountId ?: fallbackSalesAcc,
            purchaseAccountId = chosen?.purchaseAccountId ?: fallbackPurchAcc,
            rateBd = effectiveRateBd
        )
    }

    suspend fun computeInvoiceLinesTax(
        documentDate: String,
        headerProfile: ResolvedTaxProfile,
        partnerIsTaxExempt: Boolean,
        items: List<InvoiceItemDto>,
        decimals: Int = 2
    ): Pair<DocumentTaxAggregate, List<ResolvedTaxProfile>> {
        ensureDefaultTaxConfigs()
        val allTaxesById = dao.getTaxConfigs().associateBy { it.id }
        val productsById = dao.getProducts().associateBy { it.id }
        val lineInputs = ArrayList<LineTaxInput>(items.size)
        val lineProfiles = ArrayList<ResolvedTaxProfile>(items.size)
        val docDate = documentDate.ifBlank { todayDate() }

        for (item in items) {
            val product = productsById[item.productId]
            val itemRateBd = MoneyMath.resolveOptionalDtoDecimal(item.taxRate, item.taxRateDecimal)
            val lineProfile = when {
                partnerIsTaxExempt || headerProfile.isExempt -> headerProfile
                item.isTaxExempt == true || product?.isTaxExempt == true -> ResolvedTaxProfile(
                    taxConfigId = allTaxesById.values.firstOrNull { it.taxType == "EXEMPT" }?.id,
                    code = "EXEMPT",
                    name = "معفى من الضريبة",
                    rate = 0.0,
                    taxType = "EXEMPT",
                    calculationMode = "EXCLUSIVE",
                    isInclusive = false,
                    isExempt = true,
                    salesAccountId = headerProfile.salesAccountId,
                    purchaseAccountId = headerProfile.purchaseAccountId,
                    rateBd = BigDecimal.ZERO
                )
                item.taxConfigId != null -> {
                    val tc = allTaxesById[item.taxConfigId]
                        ?: throw IllegalArgumentException("إعداد الضريبة للبند غير موجود")
                    require(tc.isActive && isEffectiveOnDate(tc, docDate)) {
                        "ضريبة البند (${tc.name}) غير سارية بتاريخ الفاتورة"
                    }
                    val incl = item.isTaxInclusive ?: (tc.calculationMode == "INCLUSIVE")
                    val rBd = itemRateBd ?: tc.rate
                    require(rBd >= BigDecimal.ZERO && rBd <= BigDecimal.ONE) { "نسبة ضريبة البند غير صالحة" }
                    val effRateBd = if (tc.taxType == "EXEMPT" || tc.taxType == "ZERO_RATED") BigDecimal.ZERO else rBd
                    ResolvedTaxProfile(
                        taxConfigId = tc.id,
                        code = tc.code,
                        name = tc.name,
                        rate = effRateBd.toDouble(),
                        taxType = tc.taxType,
                        calculationMode = if (incl) "INCLUSIVE" else "EXCLUSIVE",
                        isInclusive = incl,
                        isExempt = tc.taxType == "EXEMPT",
                        salesAccountId = tc.salesAccountId ?: headerProfile.salesAccountId,
                        purchaseAccountId = tc.purchaseAccountId ?: headerProfile.purchaseAccountId,
                        rateBd = effRateBd
                    )
                }
                product?.taxConfigId != null && itemRateBd == null -> {
                    val tc = allTaxesById[product.taxConfigId]
                    if (tc != null && tc.isActive && isEffectiveOnDate(tc, docDate)) {
                        val incl = item.isTaxInclusive ?: (tc.calculationMode == "INCLUSIVE")
                        ResolvedTaxProfile(
                            taxConfigId = tc.id,
                            code = tc.code,
                            name = tc.name,
                            rate = tc.rate.toDouble(),
                            taxType = tc.taxType,
                            calculationMode = if (incl) "INCLUSIVE" else "EXCLUSIVE",
                            isInclusive = incl,
                            isExempt = tc.taxType == "EXEMPT",
                            salesAccountId = tc.salesAccountId ?: headerProfile.salesAccountId,
                            purchaseAccountId = tc.purchaseAccountId ?: headerProfile.purchaseAccountId,
                            rateBd = tc.rate
                        )
                    } else {
                        headerProfile
                    }
                }
                itemRateBd != null || item.isTaxInclusive != null -> {
                    val rBd = itemRateBd ?: headerProfile.rateBd
                    require(rBd >= BigDecimal.ZERO && rBd <= BigDecimal.ONE) { "نسبة ضريبة البند غير صالحة" }
                    val incl = item.isTaxInclusive ?: headerProfile.isInclusive
                    headerProfile.copy(
                        rate = rBd.toDouble(),
                        isInclusive = incl,
                        calculationMode = if (incl) "INCLUSIVE" else "EXCLUSIVE",
                        rateBd = rBd
                    )
                }
                else -> headerProfile
            }

            val qtyBd = MoneyMath.resolveDtoDecimal(item.quantity, item.quantityDecimal)
            val priceBd = MoneyMath.resolveDtoDecimal(item.price, item.priceDecimal)
            val discBd = MoneyMath.resolveDtoDecimal(item.discount, item.discountDecimal)

            lineProfiles += lineProfile
            lineInputs += LineTaxInput(
                quantity = qtyBd.toDouble(),
                price = priceBd.toDouble(),
                discount = discBd.toDouble(),
                taxRate = lineProfile.rateBd.toDouble(),
                isInclusive = lineProfile.isInclusive,
                isExempt = lineProfile.isExempt,
                taxType = lineProfile.taxType,
                taxConfigId = lineProfile.taxConfigId,
                taxCode = lineProfile.code,
                taxName = lineProfile.name,
                quantityBd = qtyBd,
                priceBd = priceBd,
                discountBd = discBd,
                taxRateBd = lineProfile.rateBd
            )
        }

        val aggregate = TaxMath.aggregateDocumentLines(lineInputs, decimals.coerceIn(0, 6))
        return aggregate to lineProfiles
    }

    suspend fun resolveTaxAccountId(taxConfigId: Int?, isSalesOutput: Boolean): Int? {
        val accounts = dao.getAccounts()
        val tc = taxConfigId?.let { dao.getTaxConfigById(it) }
        val configuredId = if (isSalesOutput) tc?.salesAccountId else tc?.purchaseAccountId
        if (configuredId != null && accounts.any { it.id == configuredId && it.isActive && it.isLeaf }) {
            return configuredId
        }
        val key = if (isSalesOutput) "TAX_OUTPUT" else "TAX_INPUT"
        val code = if (isSalesOutput) "6101" else "6102"
        return accounts.firstOrNull { it.systemKey == key || it.code == code }?.id
    }
}
