import { PrismaClient, SystemAccountKey, Prisma } from '@prisma/client';

export const prisma = new PrismaClient();

export async function nextSequence(name: string): Promise<number> {
  const seq = await prisma.sequence.upsert({
    where: { name },
    update: { currentNo: { increment: 1 } },
    create: { name, currentNo: 1 },
  });
  return seq.currentNo;
}

async function getSystemAccountId(key: SystemAccountKey): Promise<number> {
  const mapped = await prisma.systemAccountMap.findUnique({ where: { key } });
  if (!mapped) {
    throw new Error(`System account mapping missing for ${key}`);
  }
  return mapped.accountId;
}

const SENSITIVE_AUDIT_KEYS = new Set([
  'password',
  'passwordhash',
  'token',
  'refreshtoken',
  'jwt',
  'secret',
  'authorization',
  'cookie',
]);

function sanitizeAuditString(input: string): string {
  return input
    .replace(/[\u0000-\u001F\u007F-\u009F]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 500);
}

function redactAuditValue(value: unknown, depth = 0): unknown {
  if (value === null || value === undefined) return value;
  if (depth > 4) return '[TRUNCATED]';
  if (typeof value === 'string') return sanitizeAuditString(value);
  if (typeof value === 'number' || typeof value === 'boolean') return value;
  if (value instanceof Date) return value.toISOString();
  if (Array.isArray(value)) {
    return value.slice(0, 50).map((item) => redactAuditValue(item, depth + 1));
  }
  if (typeof value === 'object') {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      if (SENSITIVE_AUDIT_KEYS.has(k.toLowerCase())) {
        out[k] = '[REDACTED]';
      } else {
        out[k] = redactAuditValue(v, depth + 1);
      }
    }
    return out;
  }
  return String(value);
}

export async function recordAuditLog(
  tableName: string,
  action: string,
  userId?: number | null,
  oldData?: unknown,
  newData?: unknown
) {
  const safeOld = oldData !== undefined && oldData !== null ? redactAuditValue(oldData) : null;
  const safeNew = newData !== undefined && newData !== null ? redactAuditValue(newData) : null;
  await prisma.auditLog.create({
    data: {
      tableName: sanitizeAuditString(tableName).slice(0, 80) || 'System',
      action: sanitizeAuditString(action).slice(0, 80) || 'EVENT',
      userId: userId ?? null,
      oldData: safeOld !== null ? (safeOld as Prisma.InputJsonValue) : Prisma.JsonNull,
      newData: safeNew !== null ? (safeNew as Prisma.InputJsonValue) : Prisma.JsonNull,
    },
  });
}

async function createBalancedJournalEntry(params: {
  description: string;
  sourceType: string;
  sourceId: number;
  branchId?: number | null;
  userId?: number | null;
  lines: Array<{
    accountId: number;
    debit: number;
    credit: number;
    customerId?: number | null;
    supplierId?: number | null;
    invoiceNo?: number | null;
    note?: string;
  }>;
}) {
  const totalDebit = params.lines.reduce((acc, l) => acc + l.debit, 0);
  const totalCredit = params.lines.reduce((acc, l) => acc + l.credit, 0);
  if (Math.abs(totalDebit - totalCredit) > 0.01) {
    throw new Error(`Unbalanced journal entry: debit=${totalDebit}, credit=${totalCredit}`);
  }

  const now = new Date();
  const year = now.getFullYear();
  const month = now.getMonth() + 1;

  const entry = await prisma.journalEntry.create({
    data: {
      description: params.description,
      sourceType: params.sourceType,
      sourceId: params.sourceId,
      branchId: params.branchId ?? null,
      userId: params.userId ?? null,
      status: 'posted',
      postedAt: now,
      lines: {
        create: params.lines.map((l) => ({
          accountId: l.accountId,
          debit: l.debit,
          credit: l.credit,
          customerId: l.customerId ?? null,
          supplierId: l.supplierId ?? null,
          invoiceNo: l.invoiceNo ?? null,
          branchId: params.branchId ?? null,
          note: l.note ?? null,
        })),
      },
    },
    include: { lines: true },
  });

  for (const line of params.lines) {
    const existing = await prisma.glBalance.findFirst({
      where: {
        accountId: line.accountId,
        year,
        month,
        branchId: params.branchId ?? null,
      },
    });
    if (existing) {
      await prisma.glBalance.update({
        where: { id: existing.id },
        data: {
          debit: { increment: line.debit },
          credit: { increment: line.credit },
        },
      });
    } else {
      await prisma.glBalance.create({
        data: {
          accountId: line.accountId,
          year,
          month,
          branchId: params.branchId ?? null,
          debit: line.debit,
          credit: line.credit,
        },
      });
    }
  }

  return entry;
}

export async function postSalesInvoice(invoiceId: number, userId?: number | null) {
  const invoice = await prisma.invoiceSales.findUnique({
    where: { id: invoiceId },
    include: { items: { include: { productStock: true } }, customer: true },
  });
  if (!invoice) throw new Error('فاتورة المبيعات غير موجودة');
  if (invoice.status === 'posted') throw new Error('الفاتورة مرحلة مسبقاً');

  const cashId = await getSystemAccountId(SystemAccountKey.CASH);
  const bankId = await getSystemAccountId(SystemAccountKey.BANK);
  const arId = await getSystemAccountId(SystemAccountKey.AR);
  const revenueId = await getSystemAccountId(SystemAccountKey.REVENUE);
  const taxOutputId = await getSystemAccountId(SystemAccountKey.TAX_OUTPUT);
  const inventoryId = await getSystemAccountId(SystemAccountKey.INVENTORY);
  const cogsId = await getSystemAccountId(SystemAccountKey.COGS);

  let totalCost = 0;

  for (const item of invoice.items) {
    const baseQty = item.quantity * (item.factor || 1);
    const stock = item.productStock;
    const beforeQty = stock.quantity;
    const afterQty = beforeQty - baseQty;

    await prisma.productStock.update({
      where: { id: stock.id },
      data: { quantity: afterQty },
    });

    const baseUnit = await prisma.productUnit.findFirst({
      where: { productStockId: stock.id, isBaseUnit: true },
    });
    const unitCost = baseUnit?.costPrice ?? 0;
    const lineCost = unitCost * baseQty;
    totalCost += lineCost;

    await prisma.stockMovement.create({
      data: {
        productId: stock.productId,
        warehouseId: stock.warehouseId,
        movementType: 'SALE_OUT',
        referenceType: 'INVOICE_SALES',
        referenceId: invoice.id,
        userId: userId ?? null,
        branchId: invoice.branchId ?? null,
        quantity: baseQty,
        quantityBaseOut: baseQty,
        beforeQtyBase: beforeQty,
        afterQtyBase: afterQty,
        unitCostBase: unitCost,
        totalCost: lineCost,
        note: `ترحيل فاتورة مبيعات رقم ${invoice.no}`,
      },
    });
  }

  const debitAccountId =
    invoice.paymentType === 'cash'
      ? cashId
      : invoice.paymentType === 'transfer'
      ? bankId
      : arId;

  if (invoice.paymentType === 'credit' && invoice.customerId) {
    await prisma.customer.update({
      where: { id: invoice.customerId },
      data: { currentBalance: { increment: invoice.netAmount } },
    });
  }

  const subtotal = Math.max(0, invoice.totalAmount - invoice.discountTotal);
  const lines = [
    {
      accountId: debitAccountId,
      debit: invoice.netAmount,
      credit: 0,
      customerId: invoice.customerId,
      invoiceNo: invoice.no,
      note: `فاتورة مبيعات #${invoice.no}`,
    },
    {
      accountId: revenueId,
      debit: 0,
      credit: subtotal,
      invoiceNo: invoice.no,
      note: `إيراد مبيعات #${invoice.no}`,
    },
  ];
  if (invoice.taxAmount > 0) {
    lines.push({
      accountId: taxOutputId,
      debit: 0,
      credit: invoice.taxAmount,
      invoiceNo: invoice.no,
      note: `ضريبة مخرجات #${invoice.no}`,
    });
  }
  if (totalCost > 0) {
    lines.push(
      { accountId: cogsId, debit: totalCost, credit: 0, invoiceNo: invoice.no, note: 'تكلفة بضاعة مباعة' },
      { accountId: inventoryId, debit: 0, credit: totalCost, invoiceNo: invoice.no, note: 'صرف مخزني' }
    );
  }

  await createBalancedJournalEntry({
    description: `ترحيل فاتورة مبيعات رقم ${invoice.no}`,
    sourceType: 'INVOICE_SALES',
    sourceId: invoice.id,
    branchId: invoice.branchId,
    userId,
    lines,
  });

  const updated = await prisma.invoiceSales.update({
    where: { id: invoice.id },
    data: { status: 'posted' },
    include: { items: true, customer: true },
  });

  await recordAuditLog('InvoiceSales', 'POST', userId, invoice, updated);
  return updated;
}

export async function postPurchaseInvoice(invoiceId: number, userId?: number | null) {
  const invoice = await prisma.invoicePurchase.findUnique({
    where: { id: invoiceId },
    include: { items: true, supplier: true },
  });
  if (!invoice) throw new Error('فاتورة المشتريات غير موجودة');
  if (invoice.status === 'posted') throw new Error('الفاتورة مرحلة مسبقاً');

  const cashId = await getSystemAccountId(SystemAccountKey.CASH);
  const bankId = await getSystemAccountId(SystemAccountKey.BANK);
  const apId = await getSystemAccountId(SystemAccountKey.AP);
  const inventoryId = await getSystemAccountId(SystemAccountKey.INVENTORY);
  const taxInputId = await getSystemAccountId(SystemAccountKey.TAX_INPUT);

  for (const item of invoice.items) {
    let factor = 1;
    if (item.productUnitId) {
      const pu = await prisma.productUnit.findUnique({ where: { id: item.productUnitId } });
      if (pu) factor = pu.factor;
    }
    const qty = Number(item.quantity);
    const baseQty = qty * factor;

    let stock = await prisma.productStock.findFirst({
      where: { productId: item.productId, warehouseId: invoice.warehouseId },
    });
    if (!stock) {
      stock = await prisma.productStock.create({
        data: { productId: item.productId, warehouseId: invoice.warehouseId, quantity: 0 },
      });
    }
    const beforeQty = stock.quantity;
    const afterQty = beforeQty + baseQty;

    await prisma.productStock.update({
      where: { id: stock.id },
      data: { quantity: afterQty },
    });

    await prisma.stockMovement.create({
      data: {
        productId: item.productId,
        warehouseId: invoice.warehouseId,
        productUnitId: item.productUnitId,
        movementType: 'PURCHASE_IN',
        referenceType: 'INVOICE_PURCHASE',
        referenceId: invoice.id,
        userId: userId ?? null,
        branchId: invoice.branchId ?? null,
        quantity: baseQty,
        quantityBaseIn: baseQty,
        beforeQtyBase: beforeQty,
        afterQtyBase: afterQty,
        unitCostBase: Number(item.price) / factor,
        totalCost: Number(item.total),
        note: `ترحيل فاتورة مشتريات رقم ${invoice.invoiceNo}`,
      },
    });
  }

  const creditAccountId =
    invoice.paymentType === 'cash'
      ? cashId
      : invoice.paymentType === 'transfer'
      ? bankId
      : apId;

  if (invoice.paymentType === 'credit') {
    await prisma.supplier.update({
      where: { id: invoice.supplierId },
      data: { currentBalance: { increment: invoice.netAmount } },
    });
  }

  const subtotal = Math.max(0, invoice.totalAmount - invoice.discountTotal);
  const lines = [
    {
      accountId: inventoryId,
      debit: subtotal,
      credit: 0,
      invoiceNo: invoice.invoiceNo,
      note: `توريد مخزني فاتورة مشتريات #${invoice.invoiceNo}`,
    },
    {
      accountId: creditAccountId,
      debit: 0,
      credit: invoice.netAmount,
      supplierId: invoice.supplierId,
      invoiceNo: invoice.invoiceNo,
      note: `مستحقات فاتورة مشتريات #${invoice.invoiceNo}`,
    },
  ];
  if (invoice.taxAmount > 0) {
    lines.push({
      accountId: taxInputId,
      debit: invoice.taxAmount,
      credit: 0,
      invoiceNo: invoice.invoiceNo,
      note: `ضريبة مدخلات #${invoice.invoiceNo}`,
    });
  }

  await createBalancedJournalEntry({
    description: `ترحيل فاتورة مشتريات رقم ${invoice.invoiceNo}`,
    sourceType: 'INVOICE_PURCHASE',
    sourceId: invoice.id,
    branchId: invoice.branchId,
    userId,
    lines,
  });

  const updated = await prisma.invoicePurchase.update({
    where: { id: invoice.id },
    data: { status: 'posted' },
    include: { items: true, supplier: true },
  });

  await recordAuditLog('InvoicePurchase', 'POST', userId, invoice, updated);
  return updated;
}
