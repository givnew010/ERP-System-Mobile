# حزمة تنفيذ المرحلة الثالثة — النسخة الموسعة المبنية على الكود الفعلي

## السياسة المحاسبية المعتمدة

- الفاتورة الآجلة `paymentType = "credit"`: تاريخ الاستحقاق الفعلي هو `dueDate`، وإذا كان فارغاً أو غير محدد فيستخدم تاريخ الفاتورة `date`.
- الفاتورة النقدية أو التحويل أو أي نوع غير آجل: تاريخ الاستحقاق الفعلي هو تاريخ الفاتورة دائماً، ويُتجاهل `dueDate` حتى لو وصل في الطلب.
- تقرير As-Of يعيد بناء الرصيد من الحركات المحاسبية التي كان أثرها قائماً حتى نهاية تاريخ القطع، وليس من `paidAmount` الحالي وحده.
- الدفعات المخصصة للفواتير تُحتسب من `allocatedAmount` مضروباً في سعر صرف الفاتورة التاريخي؛ لأن `postReceiptVoucher` و`postPaymentVoucher` يرحّلان أثر التخصيص إلى AR/AP باستخدام سعر صرف الفاتورة. لا تستخدم `allocatedBaseAmount` المخزن في التخصيص كبديل دون مراعاة ذلك؛ فهو يُنشأ في `saveReceiptVoucher` و`savePaymentVoucher` بسعر صرف السند.
- لا تجمع العملات الأجنبية في إجمالي واحد؛ التقارير المالية الحالية تُخرج القيم بالعملة الأساسية بعد التحويل بسعر صرف المستند، ويجب إظهار رمز العملة الأساسية في DTO والشاشة.

## الملفات الفعلية التي تم التحقق منها

### Backend
- `backend/prisma/schema.prisma`
- `backend/src/routes/api.ts`
- `backend/src/routes/phase2Routes.ts`
- `backend/src/routes/phase3Routes.ts`
- `backend/src/validation/schemas.ts`
- `backend/src/mappers/dtoMappers.ts`
- `backend/src/services/accountingPhase2Service.ts`
- `backend/src/services/reportingPhase4Service.ts`
- `backend/src/services/invoiceBalanceService.ts`
- `backend/src/services/voucherExpenseService.ts`
- `backend/src/services/inventoryPhase3Service.ts`

### Android / Local Mode
- `app/src/main/java/com/example/data/local/Entities.kt`
- `app/src/main/java/com/example/data/local/AccountingDao.kt`
- `app/src/main/java/com/example/data/local/AppDatabase.kt`
- `app/src/main/java/com/example/data/network/ApiModels.kt`
- `app/src/main/java/com/example/data/server/AccountingEngine.kt`
- `app/src/main/java/com/example/data/server/AccountingPhase2Engine.kt`
- `app/src/main/java/com/example/data/server/ReportingEngine.kt`
- `app/src/main/java/com/example/data/server/InvoiceBalanceHelper.kt`

---

# 1. إضافة dueDate إلى Prisma

**الملف:** `backend/prisma/schema.prisma`  
**العملية:** `ADD` داخل `model InvoiceSales` و`model InvoicePurchase` مباشرة بعد `date`.

في `model InvoiceSales`:

```prisma
  date               DateTime?                  @db.Date
  dueDate            DateTime?                  @db.Date
```

في `model InvoicePurchase`:

```prisma
  date               DateTime                    @default(now())
  dueDate            DateTime?                   @db.Date
```

لا تجعل الحقل `NOT NULL`؛ فالفواتير القديمة وغير الآجلة يجب أن تظل صالحة دون تغيير بياناتها التاريخية.

# 2. Prisma Migration

**الملف الجديد:** `backend/prisma/migrations/20261228000100_add_invoice_due_date/migration.sql`  
**العملية:** `ADD`

```sql
ALTER TABLE "InvoiceSales"
ADD COLUMN "dueDate" DATE;

ALTER TABLE "InvoicePurchase"
ADD COLUMN "dueDate" DATE;
```

لا تضف تحديثاً جماعياً لتاريخ الفواتير القديمة. القيمة الفعلية الاحتياطية هي `date` عند القراءة.

# 3. إضافة dueDate إلى Room Entities

**الملف:** `app/src/main/java/com/example/data/local/Entities.kt`  
**العملية:** `ADD`

داخل `InvoiceSalesEntity` مباشرة بعد `date`:

```kotlin
    val dueDate: String? = null,
```

داخل `InvoicePurchaseEntity` مباشرة بعد `date`:

```kotlin
    val dueDate: String? = null,
```

# 4. Room Migration 8 إلى 9

**الملف:** `app/src/main/java/com/example/data/local/AppDatabase.kt`  
**العملية:** `REPLACE` إصدار قاعدة البيانات، و`ADD` للترحيل وتسجيله.

اجعل إصدار Room يساوي 9 بدلاً من 8، وأضف داخل `companion object`:

```kotlin
        val MIGRATION_8_9 = object : Migration(8, 9) {
            private fun addColumnIfMissing(
                db: SupportSQLiteDatabase,
                table: String,
                column: String,
                definition: String
            ) {
                val columns = hashSetOf<String>()
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) columns.add(cursor.getString(nameIndex))
                    }
                }
                if (column !in columns) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
                }
            }

            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "invoice_sales", "dueDate", "TEXT DEFAULT NULL")
                addColumnIfMissing(db, "invoice_purchases", "dueDate", "TEXT DEFAULT NULL")
            }
        }
```

داخل `.addMigrations(...)` أضف `MIGRATION_8_9` مباشرة بعد `MIGRATION_7_8`.

لا تستخدم `fallbackToDestructiveMigration()`.

# 5. تمرير dueDate في عقد Android

**الملف:** `app/src/main/java/com/example/data/network/ApiModels.kt`  
**العملية:** `ADD`

داخل `SalesInvoiceDto` بعد `date`:

```kotlin
    val dueDate: String? = null,
```

داخل `PurchaseInvoiceDto` بعد `date`:

```kotlin
    val dueDate: String? = null,
```

يبقى الحقل `String?` بصيغة `yyyy-MM-dd`. لا تضف الحقل إلى DTO المردودات.

# 6. حفظ dueDate في Local Mode

**الملف:** `app/src/main/java/com/example/data/server/AccountingEngine.kt`  
**الدوال الفعلية:** دالة حفظ فاتورة المبيعات التي تنشئ `InvoiceSalesEntity`، ودالة حفظ فاتورة المشتريات التي تنشئ `InvoicePurchaseEntity`.

في إنشاء `InvoiceSalesEntity` أضف بعد `date = dateStr`:

```kotlin
                dueDate = if (dto.paymentType.equals("credit", ignoreCase = true)) {
                    dto.dueDate?.trim()?.takeIf { it.isNotEmpty() } ?: dateStr
                } else {
                    null
                },
```

في إنشاء `InvoicePurchaseEntity` أضف بعد `date = dateStr`:

```kotlin
                dueDate = if (dto.paymentType.equals("credit", ignoreCase = true)) {
                    dto.dueDate?.trim()?.takeIf { it.isNotEmpty() } ?: dateStr
                } else {
                    null
                },
```

في `getSalesInvoiceDto(id)` أضف إلى `SalesInvoiceDto(...)`:

```kotlin
            dueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                inv.dueDate ?: inv.date
            } else {
                inv.date
            },
```

وفي `getPurchaseInvoiceDto(id)` أضف إلى `PurchaseInvoiceDto(...)`:

```kotlin
            dueDate = if (inv.paymentType.equals("credit", ignoreCase = true)) {
                inv.dueDate ?: inv.date
            } else {
                inv.date
            },
```

عند تحديث مسودة، نفس قاعدة الحفظ مطلوبة. لا تسمح بتعديل فاتورة Posted؛ سلوك `AccountingEngine` الحالي يمنع تعديل المستند المرحّل ويجب الحفاظ عليه.

# 7. تمرير dueDate في External Mode Validation

**الملف:** `backend/src/validation/schemas.ts`  
**العملية:** `ADD`

داخل `salesInvoiceSchema` بعد `date`:

```ts
  dueDate: z.string().trim().regex(/^\d{4}-\d{2}-\d{2}$/).optional().nullable(),
```

داخل `purchaseInvoiceSchema` بعد `date`:

```ts
  dueDate: z.string().trim().regex(/^\d{4}-\d{2}-\d{2}$/).optional().nullable(),
```

# 8. حفظ dueDate في External Mode Routes

**الملف:** `backend/src/routes/api.ts`  
**العملية:** `ADD` داخل مسارات POST وPUT الحالية للفواتير، دون إعادة كتابة حساب الضريبة أو المخزون.

في `POST /sales-invoices`، داخل `data` الممرر إلى `prisma.invoiceSales.create` أضف:

```ts
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
```

في `PUT /sales-invoices/:id`، داخل `data` الممرر إلى `prisma.invoiceSales.update` أضف:

```ts
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
```

في `POST /purchase-invoices`، داخل `data` الممرر إلى `prisma.invoicePurchase.create` أضف:

```ts
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
```

في `PUT /purchase-invoices/:id`، داخل `data` الممرر إلى `prisma.invoicePurchase.update` أضف:

```ts
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
```

المسارات الأربعة تتحقق حالياً من أن التعديل يخص مسودة فقط؛ لا تغيّر ذلك.

# 9. إرجاع dueDate في DTOs الخارجية

**الملف:** `backend/src/mappers/dtoMappers.ts`  
**العملية:** `ADD`

داخل الكائن الراجع من `mapSalesInvoiceDto`:

```ts
    dueDate:
      String(inv.paymentType ?? '').trim().toLowerCase() === 'credit'
        ? formatDateIso(inv.dueDate ?? inv.date)
        : formatDateIso(inv.date),
```

داخل الكائن الراجع من `mapPurchaseInvoiceDto`:

```ts
    dueDate:
      String(paymentType).trim().toLowerCase() === 'credit'
        ? formatDateIso(inv.dueDate ?? inv.date)
        : formatDateIso(inv.date),
```

# 10. مصدر الدفعات التاريخية — Backend

**الملف:** `backend/src/services/invoiceBalanceService.ts`  
**العملية:** `ADD` بعد `loadMissingWarehouseBranches` وقبل دوال تحميل مردودات الفواتير.

السبب المثبت: `postReceiptVoucher` و`postPaymentVoucher` يحدّثان `InvoiceSales.paidAmount` و`InvoicePurchase.paidAmount` عند الترحيل، كما أن العكس يطرح التخصيص من القيمة الحالية. لذلك `paidAmount` وحده لا يصلح لتقرير As-Of تاريخي. مصدر الحقيقة التاريخي هو تخصيص السند المرتبط بقيد الترحيل وقيد العكس.

أضف:

```ts
type HistoricalAllocationInvoice = {
  id: number;
  customerId?: number | null;
  supplierId?: number | null;
  branchId?: number | null;
  warehouseId?: number | null;
  exchangeRate?: DecimalLike;
};

type HistoricalAllocationVoucher = {
  id: number;
  date: Date | string;
  status: string;
  branchId?: number | null;
  customerId?: number | null;
  supplierId?: number | null;
  journalEntryId?: number | null;
  reversalJournalEntryId?: number | null;
  allocations: Array<{
    salesInvoiceId?: number;
    purchaseInvoiceId?: number;
    allocatedAmount: Prisma.Decimal;
  }>;
};

function isVoucherEffectiveAt(
  voucher: {
    status: string;
    date: Date | string;
    journalEntryId?: number | null;
    reversalJournalEntryId?: number | null;
  },
  journalById: Map<number, { id: number; date: Date; status: string; reversedById: number | null }>,
  asOfIso: string
): boolean {
  if (voucher.status !== 'posted' && voucher.status !== 'reversed') return false;

  const original = voucher.journalEntryId
    ? journalById.get(voucher.journalEntryId)
    : undefined;

  const postingDate = original ? formatDateIso(original.date) : normalizeDateIso(voucher.date);
  if (!postingDate || postingDate > asOfIso) return false;

  const reversalId =
    voucher.reversalJournalEntryId ??
    original?.reversedById ??
    null;

  const reversal = reversalId ? journalById.get(reversalId) : undefined;

  // المستند المعكوس دون قيد عكس قابل للتحديد لا يُستخدم في تاريخ قديم
  // لأن تاريخ إلغاء أثره غير قابل للإثبات.
  if (voucher.status === 'reversed' && !reversal) return false;

  if (reversal && formatDateIso(reversal.date) <= asOfIso) return false;
  return true;
}

async function loadVoucherJournalEntries(
  ids: number[],
  db: DbClient
): Promise<Map<number, { id: number; date: Date; status: string; reversedById: number | null }>> {
  const uniqueIds = Array.from(new Set(ids.filter((id) => id > 0)));
  if (uniqueIds.length === 0) return new Map();

  const rows = await db.journalEntry.findMany({
    where: { id: { in: uniqueIds } },
    select: {
      id: true,
      date: true,
      status: true,
      reversedById: true,
    },
  });
  return new Map(rows.map((row) => [row.id, row]));
}

export async function loadSalesReceiptAllocationBaseMap(
  invoices: ReadonlyArray<HistoricalAllocationInvoice>,
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowAllocation?: (
    voucher: HistoricalAllocationVoucher,
    invoice: HistoricalAllocationInvoice
  ) => boolean
): Promise<Map<number, Prisma.Decimal>> {
  const result = new Map<number, Prisma.Decimal>();
  const invoiceById = new Map(invoices.map((invoice) => [invoice.id, invoice]));
  const ids = Array.from(invoiceById.keys());
  for (const id of ids) result.set(id, ZERO);
  if (ids.length === 0) return result;

  const asOfIso = normalizeDateIso(asOf) ?? formatDateIso(new Date());
  const vouchers = await db.receiptVoucher.findMany({
    where: {
      status: { in: ['posted', 'reversed'] },
      allocations: { some: { salesInvoiceId: { in: ids } } },
    },
    include: { allocations: true },
  });

  const journalIds = vouchers.flatMap((voucher) => [
    voucher.journalEntryId ?? 0,
    voucher.reversalJournalEntryId ?? 0,
  ]);
  const journalById = await loadVoucherJournalEntries(journalIds, db);

  for (const voucher of vouchers) {
    if (!isVoucherEffectiveAt(voucher, journalById, asOfIso)) continue;

    for (const allocation of voucher.allocations) {
      const invoice = invoiceById.get(allocation.salesInvoiceId);
      if (!invoice) continue;
      if (invoice.customerId != null && invoice.customerId !== voucher.customerId) continue;
      if (allowAllocation && !allowAllocation(voucher, invoice)) continue;

      const invoiceFx = safeFxDec(invoice.exchangeRate);
      const baseAmount = dec(allocation.allocatedAmount)
        .mul(invoiceFx)
        .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

      result.set(
        invoice.id,
        (result.get(invoice.id) ?? ZERO).add(baseAmount)
      );
    }
  }

  return result;
}

export async function loadPurchasePaymentAllocationBaseMap(
  invoices: ReadonlyArray<HistoricalAllocationInvoice>,
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowAllocation?: (
    voucher: HistoricalAllocationVoucher,
    invoice: HistoricalAllocationInvoice
  ) => boolean
): Promise<Map<number, Prisma.Decimal>> {
  const result = new Map<number, Prisma.Decimal>();
  const invoiceById = new Map(invoices.map((invoice) => [invoice.id, invoice]));
  const ids = Array.from(invoiceById.keys());
  for (const id of ids) result.set(id, ZERO);
  if (ids.length === 0) return result;

  const asOfIso = normalizeDateIso(asOf) ?? formatDateIso(new Date());
  const vouchers = await db.paymentVoucher.findMany({
    where: {
      voucherType: 'SUPPLIER',
      status: { in: ['posted', 'reversed'] },
      allocations: { some: { purchaseInvoiceId: { in: ids } } },
    },
    include: { allocations: true },
  });

  const journalIds = vouchers.flatMap((voucher) => [
    voucher.journalEntryId ?? 0,
    voucher.reversalJournalEntryId ?? 0,
  ]);
  const journalById = await loadVoucherJournalEntries(journalIds, db);

  for (const voucher of vouchers) {
    if (!isVoucherEffectiveAt(voucher, journalById, asOfIso)) continue;

    for (const allocation of voucher.allocations) {
      const invoice = invoiceById.get(allocation.purchaseInvoiceId);
      if (!invoice) continue;
      if (invoice.supplierId != null && invoice.supplierId !== voucher.supplierId) continue;
      if (allowAllocation && !allowAllocation(voucher, invoice)) continue;

      const invoiceFx = safeFxDec(invoice.exchangeRate);
      const baseAmount = dec(allocation.allocatedAmount)
        .mul(invoiceFx)
        .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

      result.set(
        invoice.id,
        (result.get(invoice.id) ?? ZERO).add(baseAmount)
      );
    }
  }

  return result;
}
```

### 10.0 Imports المطلوبة للمساعدات الجديدة

في `backend/src/services/accountingPhase2Service.ts`، وسّع قائمة الاستيراد الحالية من `invoiceBalanceService` لتشمل:

```ts
  loadSalesReceiptAllocationBaseMap,
  loadPurchasePaymentAllocationBaseMap,
```

في `backend/src/services/reportingPhase4Service.ts`، وسّع قائمة الاستيراد الحالية من `invoiceBalanceService` لتشمل:

```ts
  loadSalesReceiptAllocationBaseMap,
  loadPurchasePaymentAllocationBaseMap,
```

لا تنشئ import block مكرراً؛ أضف الاسمين إلى الكتلة الموجودة بالفعل.

# 10.1 استبدال مصدر المدفوع في Backend Aging

**الملف:** `backend/src/services/accountingPhase2Service.ts`  
**الدالة:** `getAgingReport`

بعد تحميل الفواتير المفلترة بالفرع وقبل المرور عليها، حمّل التخصيصات:

```ts
const paidBaseMap = await loadSalesReceiptAllocationBaseMap(
  scopedInvoices,
  prisma,
  asOfStr,
  (voucher, invoice) =>
    !branchId ||
    (voucher.branchId === branchId && invoice.branchId === branchId)
);
```

في تقرير الموردين استخدم:

```ts
const paidBaseMap = await loadPurchasePaymentAllocationBaseMap(
  scopedInvoices,
  prisma,
  asOfStr,
  (voucher, invoice) =>
    !branchId ||
    (voucher.branchId === branchId && invoice.branchId === branchId)
);
```

استبدل احتساب الرصيد الحالي الذي يمرر `paidAmount: invoice.paidAmount` إلى `computeInvoiceBalanceBaseDec` بهذا الشكل:

```ts
const invoiceBaseNet = dec(invoice.baseNetAmount).gt(0)
  ? dec(invoice.baseNetAmount)
  : dec(invoice.netAmount).mul(dec(invoice.exchangeRate ?? 1)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

const outstanding = computeInvoiceBalanceBaseDec({
  invoiceId: invoice.id,
  partnerId: kind === 'customer' ? invoice.customerId : invoice.supplierId,
  expectedBranchId: invoice.branchId,
  status: invoice.status,
  paymentType: invoice.paymentType,
  exchangeRate: 1,
  netAmount: invoiceBaseNet,
  baseNetAmount: invoiceBaseNet,
  paidAmount: paidBaseMap.get(invoice.id) ?? ZERO,
  postedReturnCreditBase: returnCreditBaseMap.get(invoice.id) ?? ZERO,
}).outstandingBaseDec;
```

في دالة Aging نفسها يجب أن تكون `effectiveDueDate`:

```ts
const effectiveDueDate =
  String(invoice.paymentType ?? '').trim().toLowerCase() === 'credit'
    ? invoice.dueDate ?? invoice.date
    : invoice.date;
```

ثم يمرر تاريخ الاستحقاق الفعلي إلى `addBucket`، وليس `invoice.date`.

**ملاحظة مهمة:** لا تستبدل جسم `getAgingReport` بنسخة القسم السابق في الملف القديم دون دمج هذا التعديل؛ النسخة القديمة كانت تستخدم `paidAmount` الحالي، وبالتالي لا تحقق As-Of التاريخي.

# 11. مصدر الدفعات التاريخية — Local Mode

**الملف:** `app/src/main/java/com/example/data/server/InvoiceBalanceHelper.kt`  
**العملية:** `ADD` داخل `object InvoiceBalanceHelper` قبل القوس الختامي.

```kotlin
    private fun isVoucherEffectiveAt(
        status: String,
        postingDate: String,
        reversalDate: String?,
        asOf: String
    ): Boolean {
        if (status != "posted" && status != "reversed") return false
        if (postingDate > asOf) return false
        if (status == "reversed" && reversalDate == null) return false
        if (reversalDate != null && reversalDate <= asOf) return false
        return true
    }

    fun salesReceiptAllocationBaseMap(
        invoices: List<InvoiceSalesEntity>,
        vouchers: List<ReceiptVoucherEntity>,
        allocations: List<ReceiptVoucherAllocationEntity>,
        journalEntries: List<JournalEntryEntity>,
        asOf: String,
        warehouseBranchById: Map<Int, Int?>,
        branchPredicate: ((ReceiptVoucherEntity) -> Boolean)? = null
    ): Map<Int, BigDecimal> {
        val invoiceById = invoices.associateBy { it.id }
        val journalById = journalEntries.associateBy { it.id }
        val allocationsByVoucher = allocations.groupBy { it.voucherId }
        val result = HashMap<Int, BigDecimal>(invoices.size)
        invoices.forEach { result[it.id] = BigDecimal.ZERO }

        for (voucher in vouchers) {
            if (voucher.status != "posted" && voucher.status != "reversed") continue
            if (branchPredicate != null && !branchPredicate(voucher)) continue

            val original = voucher.journalEntryId?.let { journalById[it] }
            val reversalId = voucher.reversalJournalEntryId ?: original?.reversedById
            val reversal = reversalId?.let { journalById[it] }
            val postingDate = original?.date ?: voucher.date

            if (!isVoucherEffectiveAt(voucher.status, postingDate, reversal?.date, asOf)) continue

            for (allocation in allocationsByVoucher[voucher.id].orEmpty()) {
                val invoice = invoiceById[allocation.salesInvoiceId] ?: continue
                if (invoice.status != "posted" ||
                    !invoice.paymentType.equals("credit", ignoreCase = true) ||
                    invoice.customerId != voucher.customerId
                ) continue

                val invoiceBranch = BranchResolver.resolveConsistentOptionalBranchId(
                    invoice.branchId,
                    warehouseBranchById[invoice.warehouseId]
                )
                if (invoiceBranch != null && voucher.branchId != invoiceBranch) continue

                val fx = if (invoice.exchangeRate > BigDecimal.ZERO) invoice.exchangeRate else BigDecimal.ONE
                val base = allocation.allocatedAmount.multiply(fx)
                    .setScale(2, java.math.RoundingMode.HALF_UP)
                result[invoice.id] = (result[invoice.id] ?: BigDecimal.ZERO).add(base)
            }
        }
        return result
    }

    fun purchasePaymentAllocationBaseMap(
        invoices: List<InvoicePurchaseEntity>,
        vouchers: List<PaymentVoucherEntity>,
        allocations: List<PaymentVoucherAllocationEntity>,
        journalEntries: List<JournalEntryEntity>,
        asOf: String,
        warehouseBranchById: Map<Int, Int?>,
        branchPredicate: ((PaymentVoucherEntity) -> Boolean)? = null
    ): Map<Int, BigDecimal> {
        val invoiceById = invoices.associateBy { it.id }
        val journalById = journalEntries.associateBy { it.id }
        val allocationsByVoucher = allocations.groupBy { it.voucherId }
        val result = HashMap<Int, BigDecimal>(invoices.size)
        invoices.forEach { result[it.id] = BigDecimal.ZERO }

        for (voucher in vouchers) {
            if (voucher.voucherType != "SUPPLIER") continue
            if (voucher.status != "posted" && voucher.status != "reversed") continue
            if (branchPredicate != null && !branchPredicate(voucher)) continue

            val original = voucher.journalEntryId?.let { journalById[it] }
            val reversalId = voucher.reversalJournalEntryId ?: original?.reversedById
            val reversal = reversalId?.let { journalById[it] }
            val postingDate = original?.date ?: voucher.date

            if (!isVoucherEffectiveAt(voucher.status, postingDate, reversal?.date, asOf)) continue

            for (allocation in allocationsByVoucher[voucher.id].orEmpty()) {
                val invoice = invoiceById[allocation.purchaseInvoiceId] ?: continue
                if (invoice.status != "posted" ||
                    !invoice.paymentType.equals("credit", ignoreCase = true) ||
                    invoice.supplierId != voucher.supplierId
                ) continue

                val invoiceBranch = BranchResolver.resolveConsistentOptionalBranchId(
                    invoice.branchId,
                    warehouseBranchById[invoice.warehouseId]
                )
                if (invoiceBranch != null && voucher.branchId != invoiceBranch) continue

                val fx = if (invoice.exchangeRate > BigDecimal.ZERO) invoice.exchangeRate else BigDecimal.ONE
                val base = allocation.allocatedAmount.multiply(fx)
                    .setScale(2, java.math.RoundingMode.HALF_UP)
                result[invoice.id] = (result[invoice.id] ?: BigDecimal.ZERO).add(base)
            }
        }
        return result
    }
```

## 11.1 استدعاء المساعد في Android Aging

**الملف:** `app/src/main/java/com/example/data/server/AccountingPhase2Engine.kt`  
**الدالة:** `getAgingReport`

بعد تحميل `invoices` و`whBranchById`، حمّل تخصيصات السندات:

```kotlin
val paidBaseMap = InvoiceBalanceHelper.salesReceiptAllocationBaseMap(
    invoices = invoices,
    vouchers = dao.getReceiptVouchers(),
    allocations = dao.getAllReceiptVoucherAllocations(),
    journalEntries = dao.getJournalEntries(),
    asOf = asOf,
    warehouseBranchById = whBranchById,
    branchPredicate = if (branchId != null) {
        { voucher -> voucher.branchId == branchId }
    } else null
)
```

وفي مسار الموردين:

```kotlin
val paidBaseMap = InvoiceBalanceHelper.purchasePaymentAllocationBaseMap(
    invoices = invoices,
    vouchers = dao.getPaymentVouchers(),
    allocations = dao.getAllPaymentVoucherAllocations(),
    journalEntries = dao.getJournalEntries(),
    asOf = asOf,
    warehouseBranchById = whBranchById,
    branchPredicate = if (branchId != null) {
        { voucher -> voucher.branchId == branchId }
    } else null
)
```

استبدل `paidAmount = inv.paidAmount` داخل `computeInvoiceBalanceBase` بما يلي:

```kotlin
                    exchangeRate = BigDecimal.ONE,
                    netAmount = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount
                        else inv.netAmount.multiply(inv.exchangeRate),
                    baseNetAmount = if (inv.baseNetAmount > BigDecimal.ZERO) inv.baseNetAmount
                        else inv.netAmount.multiply(inv.exchangeRate),
                    paidAmount = paidBaseMap[inv.id] ?: BigDecimal.ZERO,
```

واستخدم `dueDate ?: date` لتصنيف Aging. لا تستخدم `dueDate` لغير الآجل، مع أن Aging الحالي يعرض الفواتير الآجلة فقط.

# 12. تقارير المبيعات والمشتريات — مواضع التعديل

## 12.1 Backend Sales Report

**الملف:** `backend/src/services/reportingPhase4Service.ts`  
**الدالة:** `getSalesReport`

بعد تحميل `invoices` و`returns` وتحقيق branch filtering، وقبل المرور على `invoices`، أضف:

```ts
const reportAsOf = filter.toDate ?? formatDateIso(new Date());
const paidBaseByInvoice = await loadSalesReceiptAllocationBaseMap(
  invoices,
  prisma,
  reportAsOf,
  (voucher, invoice) =>
    matchesBranchDoc(
      filter.branchId,
      filter.warehouseId,
      voucher.branchId ?? null,
      null,
      whById
    ) &&
    matchesBranchDoc(
      filter.branchId,
      filter.warehouseId,
      resolver.resolveDocumentBranch(invoice.branchId ?? null, invoice.warehouseId ?? null),
      invoice.warehouseId ?? null,
      whById
    )
);
```

داخل حلقة الفواتير، استبدل حساب `balBase` الحالي الذي يمرر `paidAmount: inv.paidAmount` بهذا المقطع:

```ts
const invoiceNetBase = dec(inv.baseNetAmount).gt(0)
  ? dec(inv.baseNetAmount)
  : toBaseDecExact(inv.netAmount, fx);

const historicalPaidBase =
  String(inv.paymentType ?? '').trim().toLowerCase() === 'credit'
    ? paidBaseByInvoice.get(inv.id) ?? ZERO
    : toBaseDecExact(inv.paidAmount ?? 0, fx);

const balBase = computeInvoiceBalanceBaseDec({
  invoiceId: inv.id,
  partnerId: inv.customerId,
  expectedBranchId: resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId),
  status: inv.status,
  paymentType: inv.paymentType,
  exchangeRate: 1,
  netAmount: invoiceNetBase,
  baseNetAmount: invoiceNetBase,
  paidAmount: historicalPaidBase,
  postedReturnCreditBase: creditRetBaseBySale.get(inv.id) ?? ZERO,
});
```

## 12.2 Backend Purchase Report

**الملف:** `backend/src/services/reportingPhase4Service.ts`  
**الدالة:** `getPurchaseReport`

أضف قبل حلقة الفواتير:

```ts
const reportAsOf = filter.toDate ?? formatDateIso(new Date());
const paidBaseByInvoice = await loadPurchasePaymentAllocationBaseMap(
  invoices,
  prisma,
  reportAsOf,
  (voucher, invoice) =>
    matchesBranchDoc(
      filter.branchId,
      filter.warehouseId,
      voucher.branchId ?? null,
      null,
      whById
    ) &&
    matchesBranchDoc(
      filter.branchId,
      filter.warehouseId,
      resolver.resolveDocumentBranch(invoice.branchId ?? null, invoice.warehouseId ?? null),
      invoice.warehouseId ?? null,
      whById
    )
);
```

داخل الحلقة استبدل حساب `balBase` الحالي:

```ts
const invoiceNetBase = dec(inv.baseNetAmount).gt(0)
  ? dec(inv.baseNetAmount)
  : toBaseDecExact(inv.netAmount, fx);

const historicalPaidBase =
  String(inv.paymentType ?? '').trim().toLowerCase() === 'credit'
    ? paidBaseByInvoice.get(inv.id) ?? ZERO
    : toBaseDecExact(inv.paidAmount ?? 0, fx);

const balBase = computeInvoiceBalanceBaseDec({
  invoiceId: inv.id,
  partnerId: inv.supplierId,
  expectedBranchId: resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId),
  status: inv.status,
  paymentType: inv.paymentType ?? 'cash',
  exchangeRate: 1,
  netAmount: invoiceNetBase,
  baseNetAmount: invoiceNetBase,
  paidAmount: historicalPaidBase,
  postedReturnCreditBase: creditRetBaseByPurch.get(inv.id) ?? ZERO,
});
```

## 12.3 Local Sales/Purchase Reports

**الملف:** `app/src/main/java/com/example/data/server/ReportingEngine.kt`  
**الدالتان:** `getSalesReport` و`getPurchaseReport`.

قبل المرور على الفواتير، استخدم `InvoiceBalanceHelper.salesReceiptAllocationBaseMap` أو `purchasePaymentAllocationBaseMap` كما في القسم 11، مع:
- `dao.getReceiptVouchers()` و`dao.getAllReceiptVoucherAllocations()` للمبيعات.
- `dao.getPaymentVouchers()` و`dao.getAllPaymentVoucherAllocations()` للمشتريات.
- `dao.getJournalEntries()` لتحديد تاريخ الترحيل والعكس.
- `filter.toDate ?: java.time.LocalDate.now().toString()` كتاريخ القطع.
- `BranchContext.matchesBranch` لفحص الفرع والمستودع.

داخل حلقة الفاتورة الآجلة، مرر الرصيد الأساسي وسعر صرف `BigDecimal.ONE` إلى `InvoiceBalanceHelper.computeInvoiceBalanceBase`، واستخدم مبلغ التخصيص التاريخي من الخريطة بدلاً من `inv.paidAmount`. للفواتير النقدية والتحويل أبقِ `paidAmount` الأصلي؛ فهو يمثل تسوية الفاتورة غير الآجلة.

لا تغيّر حسابات WAC أو تقييم المخزون.

# 13. كشف حساب الشريك

التقرير موجود في:
- `backend/src/services/reportingPhase4Service.ts` — `getPartnerStatementReport`.
- `app/src/main/java/com/example/data/server/ReportingEngine.kt` — `getPartnerStatementReport`.

الخلل المثبت: التقرير الحالي يضيف `voucher.baseAmount` كاملاً كسداد لفاتورة، مع أن السند قد يحتوي تخصيصات لعدة فواتير أو مبلغاً غير مخصص (دفعة مقدمة). هذا يسبب اختلافاً بين كشف الحساب ورصيد كل فاتورة.

التعديل المطلوب داخل فرع العميل:
- استبدال إضافة سطر واحد لكل `ReceiptVoucher` بمجموع سطور تخصيصاته.
- إنشاء سطر مستقل لكل تخصيص، بقيمة `allocatedAmount * invoice.exchangeRate`.
- إضافة الجزء غير المخصص فقط كسطر دفعة مقدمة؛ لا توزعه على فواتير.
- استخدام تاريخ قيد السند الأصلي وتاريخ قيد العكس لتقرير As-Of.
- تطبيق branchId على السند والفاتورة معاً.

وفي فرع المورد:
- استبدال سطر `PaymentVoucher.baseAmount` بسطر لكل `PaymentVoucherAllocation`.
- احتساب الجزء غير المخصص كسداد مقدم منفصل.
- تطبيق نفس قواعد التاريخ والعكس والفرع.

لا تستخدم مبلغ السند الكامل كسداد لفاتورة محددة.

# 14. تاريخ العكس في الحركات

**الحقائق المثبتة:**
- `JournalEntry` يحتوي `reversalOfId` و`reversedById` و`date`.
- `ReceiptVoucher` و`PaymentVoucher` يحتويان `journalEntryId` و`reversalJournalEntryId`.
- `reverseReceiptVoucher` و`reversePaymentVoucher` ينشئان قيد `REVERSAL` بتاريخ العكس ويحدّثان السند إلى `reversed`.
- لذلك يجب أن تبقى الدفعة مؤثرة في تقرير تاريخ سابق للعكس، ثم تُستبعد ابتداءً من تاريخ قيد العكس.
- `SalesReturn` و`PurchaseReturn` لا يحتويان `journalEntryId` أو `reversalJournalEntryId`، لكن قيد اليومية يُنشأ بـ`sourceType = SALES_RETURN/PURCHASE_RETURN` و`sourceId = return.id`، ويمكن ربطه بجدول JournalEntry.
- دالة `reverseJournalEntry` الحالية تمنع عكس قيد مردود مباشرة من دفتر الأستاذ، ولا توجد في `phase3Routes.ts` مسارات `reverse` للمردودات.

## 14.1 قاعدة تقرير المردود المعكوس

في `invoiceBalanceService.ts` لا يكفي شرط `status === 'posted'` لاستبعاد كل مردود أصبح `reversed` الآن؛ بل يجب:
1. العثور على قيد المردود الأصلي بواسطة `sourceType` و`sourceId`.
2. قراءة `reversedById` أو قيد عكس `reversalOfId`.
3. إذا كان تاريخ قيد العكس بعد تاريخ As-Of، يبقى أثر المردود ضمن التقرير التاريخي.
4. إذا كان تاريخ قيد العكس في أو قبل تاريخ As-Of، يُستبعد أثر المردود.
5. إذا كان السجل `reversed` ولا يوجد قيد عكس يمكن إثبات تاريخه، لا تخمّن تاريخ العكس؛ أظهره كحالة بيانات غير قابلة لإعادة البناء ولا تعتبر الرصيد مطابقاً.

**لا يمكن اعتبار اختبار المردود المعكوس ناجحاً حالياً:** لا توجد وظيفة أو API لعكس مردود المبيعات/المشتريات. إضافة هذه الوظيفة ليست مجرد تعديل تقرير؛ لأنها يجب أن تعكس أيضاً حركات المخزون والدفعات/الدفعات المخزنية وتكلفة WAC داخل معاملة ذرية. لا تنفذ عكساً محاسبياً فقط وتترك أثر المخزون قائماً. يلزم تنفيذ خدمة عكس مردود متكاملة مستقلة أو اعتماد أن عكس المردود خارج نطاق المرحلة.

# 15. العملة

القيم المالية في تقارير المبيعات والمشتريات وAging الحالية مبالغ أساسية بعد التحويل بسعر صرف المستند. يجب أن يتضمن كل DTO تقرير حقل `baseCurrencyCode`، ويُقرأ من العملة التي `isDefault = true`:
- Backend: `prisma.currency.findFirst({ where: { isDefault: true }, select: { code: true } })`.
- Local: `dao.getCurrencies().firstOrNull { it.isDefault }?.code`.

لا تكتب `SAR` أو `ر.س` ثابتة في التقرير؛ استخدم رمز العملة الأساسية الفعلي. إذا أُضيفت أعمدة بعملة المستند، يجب فصلها حسب `currencyId` وعدم جمعها في إجمالي واحد.

# 16. الفروع وPagination

- لا تجمع تخصيص سند إذا كان فرع السند لا يطابق فرع الفاتورة.
- طبّق branch resolver نفسه المستخدم حالياً في `ReportingEngine` و`reportingPhase4Service`.
- احسب الإجماليات قبل `paginate`. هذا السلوك موجود حالياً في تقريري المبيعات والمشتريات، ويجب الحفاظ عليه.
- يجب أن تبقى `totalRows` والإجماليات ثابتة عند تغيير `page` أو `pageSize`.
- لا تجمع `allocatedAmount` بين عملات مختلفة؛ نظام السندات يمنع حالياً تخصيص سند بعملة مختلفة عن عملة الفاتورة. استخدم سعر صرف الفاتورة التاريخي لحساب أثر AR/AP الأساسي.

# 17. أرصدة العملاء والموردين ومطابقة الأستاذ العام

التقارير ذات الصلة المثبتة:
- Aging العملاء والموردين.
- كشف حساب العميل/المورد.
- تقارير الأستاذ العام وميزان المراجعة.

يجب أن تكون مقارنة AR/AP على:
- نفس تاريخ القطع.
- نفس الفرع.
- العملة الأساسية.
- القيود المرحلة فقط، مع احتساب قيد العكس بتاريخ قيده.
- الفواتير الآجلة، المردودات الآجلة، تخصيصات السندات، الأرصدة الافتتاحية والتسويات.

لا تساوِ إجمالي Aging الإيجابي وحده مع رصيد AR/AP؛ لأن Aging الحالي يستبعد أرصدة الشريك الدائنة. يجب إظهار الرصيد الدائن/الزائد في حقل مستقل، ثم مطابقة صافي أرصدة الشركاء مع حساب الرقابة. تُعرض الأرصدة الافتتاحية والتسويات اليدوية كمصادر فروقات صريحة، ولا تُخفى داخل إجمالي الفواتير.

# 18. معايير إغلاق المرحلة — لا تعتبرها مكتملة قبلها

1. حفظ `dueDate` وقراءته عبر Local وExternal.
2. إثبات أن cash/transfer تستخدم تاريخ الفاتورة حتى لو وصل `dueDate`.
3. Aging يستخدم تاريخ الاستحقاق لا تاريخ الفاتورة.
4. الدفعات الجزئية من تخصيصات السندات التاريخية، لا `paidAmount` الحالي.
5. دفعة بعد As-Of لا تؤثر في تقرير سابق.
6. سند Draft لا يؤثر.
7. سند معكوس بعد As-Of يبقى مؤثراً قبل تاريخ العكس ويُستبعد بعده.
8. مردود Draft لا يؤثر.
9. مردود معكوس: لا يمكن إغلاق هذا الشرط حتى توجد خدمة عكس مردود متكاملة تحفظ تاريخ قيد العكس وتعكس أثر المخزون والمحاسبة.
10. الرصيد الدائن/الزائد لا يُعرض كدين موجب؛ يجب إظهاره منفصلاً.
11. كشف حساب الشريك يعتمد تخصيصات السندات لا قيمة السند الكاملة.
12. مطابقة صافي أرصدة الشركاء مع AR/AP مع فصل الأرصدة الافتتاحية والتسويات.
13. العملة الأساسية معروضة برمزها الحقيقي.
14. نفس البيانات تنتج نفس الأرقام في Local وExternal.
15. totals لا تتغير بتغيير pagination.

---

# 19. نقاط تتطلب نطاقاً إضافياً قبل إعلان «اكتمال كامل»

لا أضع كوداً تخمينياً في هذه النقاط:

1. **عكس المردودات:** لم يوجد في الكود الحالي endpoint/service لعكس `SalesReturn` أو `PurchaseReturn`. عكسها يحتاج استرجاع حركة المخزون بطريقة تحافظ على WAC والدفعات والتكلفة، ثم قيداً عكسياً وتاريخاً محفوظاً. عكس القيد وحده ممنوع لأنه يترك المخزون غير متطابق.
2. **واجهة إدخال تاريخ الاستحقاق:** DTO وEntity وBackend route تدعم الحقل بعد تطبيق الأقسام أعلاه، لكن لم يتم تثبيت ملف شاشة إدخال الفاتورة/المكوّن المسؤول عن إدخال التاريخ في Compose؛ لا تُخترع شاشة أو اسم ViewModel. يلزم إضافة حقل تاريخ اختياري يظهر فقط عند اختيار Credit، ثم تمرير قيمته في `SalesInvoiceDto` و`PurchaseInvoiceDto`.
3. **DTO/UI للعملة والرصيد الدائن:** إضافة خصائص DTO لا تكفي وحدها لإظهارها للمستخدم؛ يجب تحديث شاشة التقارير الفعلية بعد تحديد ملفاتها من المستودع.
4. **اختبارات المطابقة:** لم يتم تشغيل المشروع أو قاعدة بيانات اختبار في هذه الحزمة؛ لا تُسجل أي نتيجة نجاح قبل تنفيذ الاختبارات على Local وExternal.

**قرار هندسي:** تطبيق أقسام dueDate والدفعات التاريخية يحسن Aging والتقارير، لكنه لا يجعل المرحلة الثالثة مكتملة تلقائياً. لا تعتمد المرحلة حتى تُنفذ خدمة عكس المردودات المتكاملة وتُحدّث واجهات Compose والتقارير، ثم تثبت المطابقة مع GL.
