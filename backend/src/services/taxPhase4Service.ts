import { Prisma, SystemAccountKey } from '@prisma/client';
import {
  DbClient,
  DomainError,
  dec,
  formatDateIso,
  getSystemAccountId,
  prisma,
  recordAuditLog,
  roundMoney,
  toUtcDateOnly,
} from './accountingService';

export interface LineTaxInput {
  quantity: number;
  price: number;
  discount?: number;
  taxRate?: number;
  isInclusive?: boolean;
  isExempt?: boolean;
  taxType?: string;
  taxConfigId?: number | null;
  taxCode?: string;
  taxName?: string;
}

export interface LineTaxResult {
  grossAmount: number;
  discountAmount: number;
  taxableAmount: number;
  taxAmount: number;
  netAmount: number;
  effectiveRate: number;
  isInclusive: boolean;
  isExempt: boolean;
  taxType: string;
  taxConfigId: number | null;
  taxCode: string;
  taxName: string;
}

export interface ResolvedTaxProfile {
  taxConfigId: number | null;
  code: string;
  name: string;
  rate: number;
  taxType: string;
  calculationMode: string;
  isInclusive: boolean;
  isExempt: boolean;
  salesAccountId: number | null;
  purchaseAccountId: number | null;
}

export function isZeroTaxType(taxType: string | null | undefined, isExempt: boolean, rate: number): boolean {
  if (isExempt) return true;
  const t = (taxType ?? '').toUpperCase();
  if (t === 'EXEMPT' || t === 'ZERO_RATED') return true;
  return dec(rate).lte(0);
}

export function computeLineTax(input: LineTaxInput, decimals = 2): LineTaxResult {
  const scale = Math.max(0, Math.min(6, decimals));
  const qty = dec(input.quantity).lt(0) ? new Prisma.Decimal(0) : dec(input.quantity);
  const price = dec(input.price).lt(0) ? new Prisma.Decimal(0) : dec(input.price);
  const gross = qty.mul(price).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const discRaw = dec(input.discount ?? 0).lt(0) ? new Prisma.Decimal(0) : dec(input.discount ?? 0);
  const disc = discRaw.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const afterDisc = gross.sub(disc).lt(0) ? new Prisma.Decimal(0) : gross.sub(disc);

  const taxType = (input.taxType ?? 'VAT').toUpperCase();
  const isExempt = Boolean(input.isExempt) || taxType === 'EXEMPT';
  const isZero = taxType === 'ZERO_RATED';
  const rate = dec(input.taxRate ?? 0.15).lt(0) ? new Prisma.Decimal(0) : dec(input.taxRate ?? 0.15);

  if (isExempt || isZero || rate.eq(0)) {
    return {
      grossAmount: gross.toNumber(),
      discountAmount: disc.toNumber(),
      taxableAmount: afterDisc.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
      taxAmount: 0,
      netAmount: afterDisc.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
      effectiveRate: 0,
      isInclusive: Boolean(input.isInclusive),
      isExempt,
      taxType: isExempt ? 'EXEMPT' : isZero ? 'ZERO_RATED' : taxType,
      taxConfigId: input.taxConfigId ?? null,
      taxCode: input.taxCode ?? (isExempt ? 'EXEMPT' : 'ZERO'),
      taxName: input.taxName ?? (isExempt ? 'معفى من الضريبة' : 'بدون ضريبة'),
    };
  }

  if (input.isInclusive) {
    const divisor = new Prisma.Decimal(1).add(rate);
    const tax = afterDisc.mul(rate).div(divisor).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const taxable = afterDisc.sub(tax).lt(0) ? new Prisma.Decimal(0) : afterDisc.sub(tax).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const net = afterDisc.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    return {
      grossAmount: gross.toNumber(),
      discountAmount: disc.toNumber(),
      taxableAmount: taxable.toNumber(),
      taxAmount: tax.toNumber(),
      netAmount: net.toNumber(),
      effectiveRate: rate.toNumber(),
      isInclusive: true,
      isExempt: false,
      taxType,
      taxConfigId: input.taxConfigId ?? null,
      taxCode: input.taxCode ?? 'VAT15',
      taxName: input.taxName ?? 'ضريبة القيمة المضافة',
    };
  }

  const taxable = afterDisc.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const tax = taxable.mul(rate).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const net = taxable.add(tax).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  return {
    grossAmount: gross.toNumber(),
    discountAmount: disc.toNumber(),
    taxableAmount: taxable.toNumber(),
    taxAmount: tax.toNumber(),
    netAmount: net.toNumber(),
    effectiveRate: rate.toNumber(),
    isInclusive: false,
    isExempt: false,
    taxType,
    taxConfigId: input.taxConfigId ?? null,
    taxCode: input.taxCode ?? 'VAT15',
    taxName: input.taxName ?? 'ضريبة القيمة المضافة',
  };
}

export function aggregateDocumentLines(lines: LineTaxInput[], decimals = 2) {
  const scale = Math.max(0, Math.min(6, decimals));
  const computed = lines.map((l) => computeLineTax(l, scale));
  let totalAmount = new Prisma.Decimal(0);
  let discountTotal = new Prisma.Decimal(0);
  let taxableAmount = new Prisma.Decimal(0);
  let taxAmount = new Prisma.Decimal(0);
  let netAmount = new Prisma.Decimal(0);
  for (const c of computed) {
    totalAmount = totalAmount.add(dec(c.grossAmount));
    discountTotal = discountTotal.add(dec(c.discountAmount));
    taxableAmount = taxableAmount.add(dec(c.taxableAmount));
    taxAmount = taxAmount.add(dec(c.taxAmount));
    netAmount = netAmount.add(dec(c.netAmount));
  }
  return {
    totalAmount: totalAmount.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    discountTotal: discountTotal.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    taxableAmount: taxableAmount.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    taxAmount: taxAmount.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    netAmount: netAmount.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    lines: computed,
  };
}

export function computeAmountTax(
  amount: number,
  taxRate: number,
  isInclusive = false,
  isExempt = false,
  taxType = 'VAT',
  decimals = 2
) {
  const res = computeLineTax(
    { quantity: 1, price: amount, discount: 0, taxRate, isInclusive, isExempt, taxType },
    decimals
  );
  return { taxableAmount: res.taxableAmount, taxAmount: res.taxAmount, netAmount: res.netAmount };
}

export function computeProportionalReturnLine(params: {
  returnQuantity: number;
  returnUnitPrice: number;
  originalQuantity: number;
  originalTaxableAmount: number;
  originalTaxAmount: number;
  originalTaxRate: number;
  isInclusive: boolean;
  isExempt: boolean;
  taxType: string;
  decimals?: number;
}): LineTaxResult {
  const scale = Math.max(0, Math.min(6, params.decimals ?? 2));
  const retQty = dec(params.returnQuantity).lt(0) ? new Prisma.Decimal(0) : dec(params.returnQuantity);
  const origQty = dec(params.originalQuantity);

  if (isZeroTaxType(params.taxType, params.isExempt, params.originalTaxRate)) {
    const gross = retQty.mul(dec(params.returnUnitPrice)).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber();
    return {
      grossAmount: gross,
      discountAmount: 0,
      taxableAmount: gross,
      taxAmount: 0,
      netAmount: gross,
      effectiveRate: 0,
      isInclusive: params.isInclusive,
      isExempt: params.isExempt || params.taxType.toUpperCase() === 'EXEMPT',
      taxType: params.isExempt ? 'EXEMPT' : params.taxType.toUpperCase(),
      taxConfigId: null,
      taxCode: params.isExempt ? 'EXEMPT' : 'ZERO',
      taxName: '',
    };
  }

  if (origQty.gt(0) && params.originalTaxableAmount > 0) {
    const rawRatio = retQty.div(origQty);
    const ratio = rawRatio.gt(1) ? new Prisma.Decimal(1) : rawRatio;
    const retTaxable = dec(params.originalTaxableAmount).mul(ratio).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const retTax = dec(params.originalTaxAmount).mul(ratio).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const retNet = retTaxable.add(retTax).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const gross = retQty.mul(dec(params.returnUnitPrice)).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    return {
      grossAmount: gross.toNumber(),
      discountAmount: 0,
      taxableAmount: retTaxable.toNumber(),
      taxAmount: retTax.toNumber(),
      netAmount: retNet.toNumber(),
      effectiveRate: dec(params.originalTaxRate).toNumber(),
      isInclusive: params.isInclusive,
      isExempt: false,
      taxType: params.taxType.toUpperCase(),
      taxConfigId: null,
      taxCode: '',
      taxName: '',
    };
  }

  return computeLineTax(
    {
      quantity: params.returnQuantity,
      price: params.returnUnitPrice,
      discount: 0,
      taxRate: params.originalTaxRate,
      isInclusive: params.isInclusive,
      isExempt: params.isExempt,
      taxType: params.taxType,
    },
    scale
  );
}

export function comparePeriodAmounts(current: number, previous: number, decimals = 2) {
  const cur = roundMoney(current, decimals);
  const prev = roundMoney(previous, decimals);
  const diff = roundMoney(dec(cur).sub(dec(prev)), decimals);
  const percentChange = prev === 0 ? null : roundMoney(dec(diff).div(dec(Math.abs(prev))).mul(100), 2);
  return { current: cur, previous: prev, difference: diff, percentChange };
}

function datesOverlap(
  fromA: Date | null | undefined,
  toA: Date | null | undefined,
  fromB: Date | null | undefined,
  toB: Date | null | undefined
) {
  const sA = fromA ? formatDateIso(fromA) : '0000-01-01';
  const eA = toA ? formatDateIso(toA) : '9999-12-31';
  const sB = fromB ? formatDateIso(fromB) : '0000-01-01';
  const eB = toB ? formatDateIso(toB) : '9999-12-31';
  return sA <= eB && sB <= eA;
}

function isEffectiveOnDate(tc: { isActive: boolean; effectiveFrom: Date | null; effectiveTo: Date | null }, dateStr: string): boolean {
  if (!tc.isActive) return false;
  const d = dateStr.slice(0, 10);
  if (tc.effectiveFrom && d < formatDateIso(tc.effectiveFrom)) return false;
  if (tc.effectiveTo && d > formatDateIso(tc.effectiveTo)) return false;
  return true;
}

export async function ensureDefaultTaxConfigs(db: DbClient = prisma) {
  const existing = await db.taxConfig.findMany();
  const salesAccId = await getSystemAccountId(SystemAccountKey.TAX_OUTPUT, db).catch(() => null);
  const purchAccId = await getSystemAccountId(SystemAccountKey.TAX_INPUT, db).catch(() => null);

  if (existing.length === 0) {
    await db.taxConfig.createMany({
      data: [
        {
          code: 'VAT15',
          name: 'ضريبة القيمة المضافة',
          rate: 0.15,
          taxType: 'VAT',
          calculationMode: 'EXCLUSIVE',
          isDefault: true,
          isActive: true,
          salesAccountId: salesAccId,
          purchaseAccountId: purchAccId,
          description: 'الضريبة القياسية الافتراضية 15% (غير شاملة للضريبة)',
        },
        {
          code: 'ZERO',
          name: 'خاضع بنسبة صفرية (0%)',
          rate: 0,
          taxType: 'ZERO_RATED',
          calculationMode: 'EXCLUSIVE',
          isDefault: false,
          isActive: true,
          salesAccountId: salesAccId,
          purchaseAccountId: purchAccId,
          description: 'معاملات خاضعة للضريبة بنسبة 0%',
        },
        {
          code: 'EXEMPT',
          name: 'معفى من الضريبة',
          rate: 0,
          taxType: 'EXEMPT',
          calculationMode: 'EXCLUSIVE',
          isDefault: false,
          isActive: true,
          salesAccountId: salesAccId,
          purchaseAccountId: purchAccId,
          description: 'معاملات وأصناف معفاة من الضريبة',
        },
      ],
    });
  } else {
    for (const tc of existing) {
      if (!tc.salesAccountId || !tc.purchaseAccountId) {
        await db.taxConfig.update({
          where: { id: tc.id },
          data: {
            salesAccountId: tc.salesAccountId ?? salesAccId,
            purchaseAccountId: tc.purchaseAccountId ?? purchAccId,
          },
        });
      }
    }
  }
}

export async function countTaxConfigUsage(taxConfigId: number, db: DbClient = prisma): Promise<number> {
  const counts = await Promise.all([
    db.product.count({ where: { taxConfigId } }),
    db.invoiceSales.count({ where: { taxConfigId } }),
    db.invoiceSalesItem.count({ where: { taxConfigId } }),
    db.salesReturn.count({ where: { taxConfigId } }),
    db.salesReturnItem.count({ where: { taxConfigId } }),
    db.invoicePurchase.count({ where: { taxConfigId } }),
    db.invoicePurchaseItem.count({ where: { taxConfigId } }),
    db.purchaseReturn.count({ where: { taxConfigId } }),
    db.purchaseReturnItem.count({ where: { taxConfigId } }),
    db.expense.count({ where: { taxConfigId } }),
  ]);
  return counts.reduce((sum, n) => sum + n, 0);
}

export async function getTaxConfigsDto(db: DbClient = prisma) {
  await ensureDefaultTaxConfigs(db);
  const rows = await db.taxConfig.findMany({
    include: {
      salesAccount: true,
      purchaseAccount: true,
    },
    orderBy: [{ isDefault: 'desc' }, { id: 'asc' }],
  });
  const usageCounts = await Promise.all(rows.map((r) => countTaxConfigUsage(r.id, db)));
  return rows.map((r, idx) => ({
    id: r.id,
    code: r.code,
    name: r.name,
    rate: Number(r.rate),
    taxType: r.taxType,
    calculationMode: r.calculationMode,
    isDefault: r.isDefault,
    isActive: r.isActive,
    effectiveFrom: r.effectiveFrom ? formatDateIso(r.effectiveFrom) : null,
    effectiveTo: r.effectiveTo ? formatDateIso(r.effectiveTo) : null,
    salesAccountId: r.salesAccountId ?? null,
    salesAccountCode: r.salesAccount?.code ?? null,
    salesAccountName: r.salesAccount?.name ?? null,
    purchaseAccountId: r.purchaseAccountId ?? null,
    purchaseAccountCode: r.purchaseAccount?.code ?? null,
    purchaseAccountName: r.purchaseAccount?.name ?? null,
    description: r.description ?? null,
    usageCount: usageCounts[idx] ?? 0,
    createdAt: r.createdAt.toISOString(),
    updatedAt: r.updatedAt.toISOString(),
  }));
}

export async function saveTaxConfig(
  id: number | null,
  input: any,
  userId?: number | null
) {
  return prisma.$transaction(async (tx) => {
    await ensureDefaultTaxConfigs(tx);
    const code = String(input.code ?? '').trim().toUpperCase();
    const name = String(input.name ?? '').trim();
    if (!/^[A-Z0-9_-]{2,24}$/.test(code)) {
      throw new DomainError(400, 'رمز الضريبة يجب أن يكون من 2 إلى 24 حرفاً إنجليزياً أو رقماً');
    }
    if (!name) throw new DomainError(400, 'اسم الضريبة مطلوب');
    const rate = Number(input.rate ?? 0);
    if (!Number.isFinite(rate) || rate < 0 || rate > 1) {
      throw new DomainError(400, 'نسبة الضريبة يجب أن تكون بين 0 و 1');
    }
    const taxType = String(input.taxType ?? 'VAT').trim().toUpperCase();
    const calcMode = String(input.calculationMode ?? 'EXCLUSIVE').trim().toUpperCase();
    if ((taxType === 'EXEMPT' || taxType === 'ZERO_RATED') && rate !== 0) {
      throw new DomainError(400, 'الضريبة المعفاة أو الصفرية يجب أن تكون نسبتها 0%');
    }
    const fromDt = input.effectiveFrom?.trim() ? toUtcDateOnly(input.effectiveFrom) : null;
    const toDt = input.effectiveTo?.trim() ? toUtcDateOnly(input.effectiveTo) : null;
    if (fromDt && toDt && fromDt.getTime() > toDt.getTime()) {
      throw new DomainError(400, 'تاريخ بداية السريان يجب أن يكون قبل أو مساوياً لتاريخ النهاية');
    }
    if (input.isDefault && input.isActive === false) {
      throw new DomainError(400, 'لا يمكن تعيين ضريبة غير مفعلة كضريبة افتراضية');
    }

    const salesAccId =
      input.salesAccountId ??
      (await getSystemAccountId(SystemAccountKey.TAX_OUTPUT, tx).catch(() => null));
    const purchAccId =
      input.purchaseAccountId ??
      (await getSystemAccountId(SystemAccountKey.TAX_INPUT, tx).catch(() => null));

    if (salesAccId) {
      const acc = await tx.account.findUnique({ where: { id: salesAccId } });
      if (!acc || !acc.isActive || !acc.isLeaf) {
        throw new DomainError(400, 'حساب ضريبة المخرجات يجب أن يكون حساباً فرعياً نشطاً');
      }
    }
    if (purchAccId) {
      const acc = await tx.account.findUnique({ where: { id: purchAccId } });
      if (!acc || !acc.isActive || !acc.isLeaf) {
        throw new DomainError(400, 'حساب ضريبة المدخلات يجب أن يكون حساباً فرعياً نشطاً');
      }
    }

    const dup = await tx.taxConfig.findUnique({ where: { code } });
    if (dup && dup.id !== (id ?? 0)) {
      throw new DomainError(400, `رمز الضريبة '${code}' مستخدم مسبقاً`);
    }

    if (input.isActive !== false) {
      const others = await tx.taxConfig.findMany({
        where: { isActive: true, ...(id && id > 0 ? { id: { not: id } } : {}) },
      });
      for (const other of others) {
        if (
          other.taxType === taxType &&
          other.calculationMode === calcMode &&
          dec(other.rate).sub(dec(rate)).abs().lt(new Prisma.Decimal('0.000001')) &&
          other.isDefault === Boolean(input.isDefault) &&
          other.code !== code &&
          datesOverlap(fromDt, toDt, other.effectiveFrom, other.effectiveTo)
        ) {
          throw new DomainError(
            400,
            `تتداخل فترة سريان هذه الضريبة مع إعداد نشط مطابق (${other.code} - ${other.name})`
          );
        }
      }
    }

    if (input.isDefault) {
      await tx.taxConfig.updateMany({
        where: { isDefault: true, ...(id && id > 0 ? { id: { not: id } } : {}) },
        data: { isDefault: false },
      });
    }

    let savedId: number;
    if (id && id > 0) {
      const existing = await tx.taxConfig.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'إعداد الضريبة غير موجود');
      await tx.taxConfig.update({
        where: { id },
        data: {
          code,
          name,
          rate,
          taxType,
          calculationMode: calcMode,
          isDefault: Boolean(input.isDefault),
          isActive: input.isActive !== false,
          effectiveFrom: fromDt,
          effectiveTo: toDt,
          salesAccountId: salesAccId,
          purchaseAccountId: purchAccId,
          description: input.description ?? null,
        },
      });
      await recordAuditLog('TaxConfig', 'UPDATE', userId, existing, { id, code, rate }, tx);
      savedId = id;
    } else {
      const created = await tx.taxConfig.create({
        data: {
          code,
          name,
          rate,
          taxType,
          calculationMode: calcMode,
          isDefault: Boolean(input.isDefault),
          isActive: input.isActive !== false,
          effectiveFrom: fromDt,
          effectiveTo: toDt,
          salesAccountId: salesAccId,
          purchaseAccountId: purchAccId,
          description: input.description ?? null,
        },
      });
      await recordAuditLog('TaxConfig', 'CREATE', userId, null, { id: created.id, code, rate }, tx);
      savedId = created.id;
    }
    const list = await getTaxConfigsDto(tx);
    return list.find((t) => t.id === savedId)!;
  });
}

export async function toggleTaxConfigActive(id: number, userId?: number | null) {
  return prisma.$transaction(async (tx) => {
    await ensureDefaultTaxConfigs(tx);
    const existing = await tx.taxConfig.findUnique({ where: { id } });
    if (!existing) throw new DomainError(404, 'إعداد الضريبة غير موجود');
    const nextActive = !existing.isActive;
    if (!nextActive && existing.isDefault) {
      const otherDefault = await tx.taxConfig.findFirst({
        where: { id: { not: id }, isActive: true, isDefault: true },
      });
      if (!otherDefault) {
        throw new DomainError(400, 'لا يمكن تعطيل الضريبة الافتراضية الوحيدة؛ عيّن ضريبة افتراضية أخرى أولاً');
      }
    }
    await tx.taxConfig.update({ where: { id }, data: { isActive: nextActive } });
    await recordAuditLog('TaxConfig', 'UPDATE', userId, { isActive: existing.isActive }, { isActive: nextActive }, tx);
    const list = await getTaxConfigsDto(tx);
    return list.find((t) => t.id === id)!;
  });
}

export async function deleteTaxConfig(id: number, userId?: number | null) {
  return prisma.$transaction(async (tx) => {
    await ensureDefaultTaxConfigs(tx);
    const existing = await tx.taxConfig.findUnique({ where: { id } });
    if (!existing) throw new DomainError(404, 'إعداد الضريبة غير موجود');
    if (existing.isDefault) throw new DomainError(400, 'لا يمكن حذف الضريبة الافتراضية');
    const refs = await countTaxConfigUsage(id, tx);
    if (refs > 0) {
      throw new DomainError(400, 'لا يمكن حذف الضريبة لارتباطها بسجلات وفواتير تاريخية؛ يمكنك تعطيلها بدلاً من ذلك');
    }
    await tx.taxConfig.delete({ where: { id } });
    await recordAuditLog('TaxConfig', 'DELETE', userId, existing, null, tx);
  });
}

export async function resolveHeaderTaxProfile(
  params: {
    documentDate: string;
    taxConfigId?: number | null;
    taxCode?: string | null;
    taxRate?: number | null;
    isTaxInclusive?: boolean | null;
    isTaxExempt?: boolean | null;
    partnerIsTaxExempt?: boolean;
    defaultZeroIfUnconfigured?: boolean;
  },
  db: DbClient = prisma
): Promise<ResolvedTaxProfile> {
  await ensureDefaultTaxConfigs(db);
  const all = await db.taxConfig.findMany();
  const fallbackSalesAcc = await getSystemAccountId(SystemAccountKey.TAX_OUTPUT, db).catch(() => null);
  const fallbackPurchAcc = await getSystemAccountId(SystemAccountKey.TAX_INPUT, db).catch(() => null);

  if (params.partnerIsTaxExempt || params.isTaxExempt === true) {
    const exemptCfg = all.find((t) => t.taxType === 'EXEMPT');
    return {
      taxConfigId: exemptCfg?.id ?? null,
      code: exemptCfg?.code ?? 'EXEMPT',
      name: exemptCfg?.name ?? 'معفى من الضريبة',
      rate: 0,
      taxType: 'EXEMPT',
      calculationMode: 'EXCLUSIVE',
      isInclusive: false,
      isExempt: true,
      salesAccountId: exemptCfg?.salesAccountId ?? fallbackSalesAcc,
      purchaseAccountId: exemptCfg?.purchaseAccountId ?? fallbackPurchAcc,
    };
  }

  let chosen = null;
  if (params.taxConfigId) {
    chosen = all.find((t) => t.id === params.taxConfigId) ?? null;
    if (!chosen) throw new DomainError(400, 'إعداد الضريبة المحدد غير موجود');
    if (!chosen.isActive || !isEffectiveOnDate(chosen, params.documentDate)) {
      throw new DomainError(400, `الضريبة المختارة (${chosen.name}) غير مفعلة أو خارج نطاق السريان`);
    }
  } else if (params.taxCode?.trim()) {
    chosen = all.find((t) => t.code.toUpperCase() === params.taxCode!.trim().toUpperCase()) ?? null;
  } else if (params.defaultZeroIfUnconfigured) {
    chosen = all.find((t) => t.taxType === 'ZERO_RATED') ?? null;
  } else {
    chosen =
      all.find((t) => t.isDefault && isEffectiveOnDate(t, params.documentDate)) ??
      all.find((t) => t.isDefault && t.isActive) ??
      all.find((t) => t.code === 'VAT15') ??
      all[0] ??
      null;
  }

  const rate =
    params.taxRate !== undefined && params.taxRate !== null
      ? Number(params.taxRate)
      : chosen
      ? Number(chosen.rate)
      : params.defaultZeroIfUnconfigured
      ? 0
      : 0.15;
  if (!Number.isFinite(rate) || rate < 0 || rate > 1) {
    throw new DomainError(400, 'نسبة الضريبة يجب أن تكون بين 0 و 1');
  }
  const isInclusive =
    params.isTaxInclusive !== undefined && params.isTaxInclusive !== null
      ? Boolean(params.isTaxInclusive)
      : chosen?.calculationMode === 'INCLUSIVE';
  const taxType = chosen?.taxType ?? (rate === 0 ? 'ZERO_RATED' : 'VAT');
  const isExempt = taxType === 'EXEMPT';

  return {
    taxConfigId: chosen?.id ?? null,
    code: chosen?.code ?? (isExempt ? 'EXEMPT' : rate === 0 ? 'ZERO' : 'VAT15'),
    name: chosen?.name ?? (isExempt ? 'معفى من الضريبة' : rate === 0 ? 'بدون ضريبة' : 'ضريبة القيمة المضافة'),
    rate: isExempt || taxType === 'ZERO_RATED' ? 0 : rate,
    taxType,
    calculationMode: isInclusive ? 'INCLUSIVE' : 'EXCLUSIVE',
    isInclusive,
    isExempt,
    salesAccountId: chosen?.salesAccountId ?? fallbackSalesAcc,
    purchaseAccountId: chosen?.purchaseAccountId ?? fallbackPurchAcc,
  };
}

export async function computeInvoiceLinesTax(
  params: {
    documentDate: string;
    headerProfile: ResolvedTaxProfile;
    partnerIsTaxExempt: boolean;
    decimals?: number;
    items: Array<{
      productId?: number | null;
      quantity: number;
      price: number;
      discount?: number;
      taxConfigId?: number | null;
      taxRate?: number | null;
      isTaxInclusive?: boolean | null;
      isTaxExempt?: boolean | null;
    }>;
  },
  db: DbClient = prisma
) {
  await ensureDefaultTaxConfigs(db);
  const allTaxes = await db.taxConfig.findMany();
  const taxById = new Map(allTaxes.map((t) => [t.id, t]));
  const prodIds = [...new Set(params.items.map((i) => i.productId).filter((v): v is number => Boolean(v)))];
  const products = prodIds.length
    ? await db.product.findMany({ where: { id: { in: prodIds } } })
    : [];
  const prodById = new Map(products.map((p) => [p.id, p]));

  const lineProfiles: ResolvedTaxProfile[] = [];
  const lineInputs: LineTaxInput[] = [];

  for (const item of params.items) {
    const product = item.productId ? prodById.get(item.productId) : undefined;
    let lp: ResolvedTaxProfile = params.headerProfile;

    if (params.partnerIsTaxExempt || params.headerProfile.isExempt) {
      lp = params.headerProfile;
    } else if (item.isTaxExempt === true || product?.isTaxExempt === true) {
      const exemptCfg = allTaxes.find((t) => t.taxType === 'EXEMPT');
      lp = {
        taxConfigId: exemptCfg?.id ?? null,
        code: 'EXEMPT',
        name: 'معفى من الضريبة',
        rate: 0,
        taxType: 'EXEMPT',
        calculationMode: 'EXCLUSIVE',
        isInclusive: false,
        isExempt: true,
        salesAccountId: params.headerProfile.salesAccountId,
        purchaseAccountId: params.headerProfile.purchaseAccountId,
      };
    } else if (item.taxConfigId) {
      const tc = taxById.get(item.taxConfigId);
      if (!tc) throw new DomainError(400, 'إعداد الضريبة للبند غير موجود');
      if (!tc.isActive || !isEffectiveOnDate(tc, params.documentDate)) {
        throw new DomainError(400, `ضريبة البند (${tc.name}) غير سارية بتاريخ الفاتورة`);
      }
      const incl =
        item.isTaxInclusive !== undefined && item.isTaxInclusive !== null
          ? Boolean(item.isTaxInclusive)
          : tc.calculationMode === 'INCLUSIVE';
      const rate =
        item.taxRate !== undefined && item.taxRate !== null ? Number(item.taxRate) : Number(tc.rate);
      lp = {
        taxConfigId: tc.id,
        code: tc.code,
        name: tc.name,
        rate: tc.taxType === 'EXEMPT' || tc.taxType === 'ZERO_RATED' ? 0 : rate,
        taxType: tc.taxType,
        calculationMode: incl ? 'INCLUSIVE' : 'EXCLUSIVE',
        isInclusive: incl,
        isExempt: tc.taxType === 'EXEMPT',
        salesAccountId: tc.salesAccountId ?? params.headerProfile.salesAccountId,
        purchaseAccountId: tc.purchaseAccountId ?? params.headerProfile.purchaseAccountId,
      };
    } else if (product?.taxConfigId && (item.taxRate === undefined || item.taxRate === null)) {
      const tc = taxById.get(product.taxConfigId);
      if (tc && tc.isActive && isEffectiveOnDate(tc, params.documentDate)) {
        const incl =
          item.isTaxInclusive !== undefined && item.isTaxInclusive !== null
            ? Boolean(item.isTaxInclusive)
            : tc.calculationMode === 'INCLUSIVE';
        lp = {
          taxConfigId: tc.id,
          code: tc.code,
          name: tc.name,
          rate: Number(tc.rate),
          taxType: tc.taxType,
          calculationMode: incl ? 'INCLUSIVE' : 'EXCLUSIVE',
          isInclusive: incl,
          isExempt: tc.taxType === 'EXEMPT',
          salesAccountId: tc.salesAccountId ?? params.headerProfile.salesAccountId,
          purchaseAccountId: tc.purchaseAccountId ?? params.headerProfile.purchaseAccountId,
        };
      }
    } else if (item.taxRate !== undefined || item.isTaxInclusive !== undefined) {
      const rate =
        item.taxRate !== undefined && item.taxRate !== null
          ? Number(item.taxRate)
          : params.headerProfile.rate;
      const incl =
        item.isTaxInclusive !== undefined && item.isTaxInclusive !== null
          ? Boolean(item.isTaxInclusive)
          : params.headerProfile.isInclusive;
      lp = {
        ...params.headerProfile,
        rate,
        isInclusive: incl,
        calculationMode: incl ? 'INCLUSIVE' : 'EXCLUSIVE',
      };
    }

    lineProfiles.push(lp);
    lineInputs.push({
      quantity: item.quantity,
      price: item.price,
      discount: item.discount ?? 0,
      taxRate: lp.rate,
      isInclusive: lp.isInclusive,
      isExempt: lp.isExempt,
      taxType: lp.taxType,
      taxConfigId: lp.taxConfigId,
      taxCode: lp.code,
      taxName: lp.name,
    });
  }

  return {
    aggregate: aggregateDocumentLines(lineInputs, params.decimals ?? 2),
    lineProfiles,
  };
}

export async function resolveTaxAccountId(
  taxConfigId: number | null | undefined,
  isSalesOutput: boolean,
  db: DbClient = prisma
): Promise<number> {
  if (taxConfigId) {
    const tc = await db.taxConfig.findUnique({ where: { id: taxConfigId } });
    const configured = isSalesOutput ? tc?.salesAccountId : tc?.purchaseAccountId;
    if (configured) {
      const acc = await db.account.findUnique({ where: { id: configured } });
      if (acc && acc.isActive && acc.isLeaf) return acc.id;
    }
  }
  return getSystemAccountId(
    isSalesOutput ? SystemAccountKey.TAX_OUTPUT : SystemAccountKey.TAX_INPUT,
    db
  );
}
