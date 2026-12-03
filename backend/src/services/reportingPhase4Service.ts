import { AccountType, Prisma, SystemAccountKey } from '@prisma/client';
import {
  DomainError,
  dec,
  formatDateIso,
  prisma,
  roundMoney,
  toBaseAmount,
  toUtcDateOnly,
} from './accountingService';
import { getCashBankSummary } from './accountingPhase2Service';
import {
  effectiveAvgCostForStock,
  getAdjustmentsDto,
  getCountSessionsDto,
  getExpiryAlertsDto,
  getInventoryReconciliationReport,
  getStockMovementsFiltered,
  getTransfersDto,
} from './inventoryPhase3Service';
import { comparePeriodAmounts, resolveTaxAccountId } from './taxPhase4Service';

export interface ReportFilterInput {
  fromDate?: string | null;
  toDate?: string | null;
  compareFromDate?: string | null;
  compareToDate?: string | null;
  periodId?: number | null;
  branchId?: number | null;
  warehouseId?: number | null;
  customerId?: number | null;
  supplierId?: number | null;
  accountId?: number | null;
  productId?: number | null;
  paymentMethod?: string | null;
  status?: string | null;
  taxConfigId?: number | null;
  includeZeroBalances?: boolean;
  search?: string | null;
  sortBy?: string | null;
  sortDir?: string | null;
  page?: number;
  pageSize?: number;
}

const ISO_DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

function validateDateOpt(val: string | null | undefined, label: string): string | null {
  const s = val ? String(val).trim() : '';
  if (!s) return null;
  if (!ISO_DATE_RE.test(s)) {
    throw new DomainError(400, `صيغة ${label} غير صالحة (المطلوب YYYY-MM-DD)`);
  }
  toUtcDateOnly(s);
  return s;
}

async function normalizeFilter(raw: ReportFilterInput) {
  let fromDate = validateDateOpt(raw.fromDate, 'تاريخ البداية');
  let toDate = validateDateOpt(raw.toDate, 'تاريخ النهاية');
  const compareFromDate = validateDateOpt(raw.compareFromDate, 'تاريخ بداية المقارنة');
  const compareToDate = validateDateOpt(raw.compareToDate, 'تاريخ نهاية المقارنة');

  if (raw.periodId && (!fromDate || !toDate)) {
    const period = await prisma.financialPeriod.findUnique({ where: { id: raw.periodId } });
    if (!period) {
      throw new DomainError(404, 'الفترة المالية المحددة غير موجودة');
    }
    if (!fromDate) fromDate = formatDateIso(period.startDate);
    if (!toDate) toDate = formatDateIso(period.endDate);
  }
  if (fromDate && toDate && fromDate > toDate) {
    throw new DomainError(400, 'تاريخ البداية يجب أن يكون قبل أو مساوياً لتاريخ النهاية');
  }
  if (compareFromDate && compareToDate && compareFromDate > compareToDate) {
    throw new DomainError(400, 'تاريخ بداية المقارنة يجب أن يكون قبل أو مساوياً لتاريخ نهايتها');
  }

  return {
    fromDate,
    toDate,
    compareFromDate,
    compareToDate,
    periodId: raw.periodId ?? null,
    branchId: raw.branchId ?? null,
    warehouseId: raw.warehouseId ?? null,
    customerId: raw.customerId ?? null,
    supplierId: raw.supplierId ?? null,
    accountId: raw.accountId ?? null,
    productId: raw.productId ?? null,
    paymentMethod: raw.paymentMethod?.trim() || null,
    status: raw.status?.trim() || null,
    taxConfigId: raw.taxConfigId ?? null,
    includeZeroBalances: Boolean(raw.includeZeroBalances),
    search: raw.search?.trim() || null,
    sortBy: raw.sortBy?.trim() || null,
    sortDir: (raw.sortDir ?? 'DESC').toUpperCase() === 'ASC' ? 'ASC' : 'DESC',
    page: Math.max(1, Number(raw.page ?? 1) || 1),
    pageSize: Math.max(1, Math.min(500, Number(raw.pageSize ?? 50) || 50)),
  };
}

function paginate<T>(rows: T[], page: number, pageSize: number): T[] {
  const start = Math.max(0, (page - 1) * pageSize);
  return rows.slice(start, start + pageSize);
}

function isZeroMoney(val: number): boolean {
  return dec(val).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).eq(0);
}

function effectiveTaxableForeign(
  totalAmount: number | Prisma.Decimal,
  discountTotal: number | Prisma.Decimal,
  taxableAmount: any,
  isTaxInclusive: boolean
): number {
  const t = Number(taxableAmount ?? 0);
  if (t > 0 || isTaxInclusive) return Math.max(0, t);
  return Math.max(0, roundMoney(dec(totalAmount).sub(dec(discountTotal))));
}

async function resolveAllowedWarehouses(branchId: number | null, warehouseId: number | null) {
  const warehouses = await prisma.warehouse.findMany();
  const whById = new Map(warehouses.map((w) => [w.id, w]));
  let allowedIds: Set<number> | null = null;
  if (warehouseId) {
    allowedIds = new Set([warehouseId]);
  } else if (branchId) {
    allowedIds = new Set(warehouses.filter((w) => (w.branchId ?? 1) === branchId).map((w) => w.id));
  }
  return { whById, allowedIds };
}

function matchesBranchDoc(
  branchId: number | null,
  warehouseId: number | null,
  docBranchId: number | null | undefined,
  docWarehouseId: number | null | undefined,
  whById: Map<number, { branchId: number | null }>
): boolean {
  if (warehouseId && docWarehouseId && docWarehouseId !== warehouseId) return false;
  if (!branchId) return true;
  const resolved = docBranchId ?? (docWarehouseId ? whById.get(docWarehouseId)?.branchId : null) ?? 1;
  return resolved === branchId;
}

// ==================== 1. TRIAL BALANCE ====================

export async function getTrialBalanceReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const accounts = await prisma.account.findMany({
    where: { isLeaf: true },
    orderBy: { code: 'asc' },
  });

  const lines = await prisma.journalLine.findMany({
    where: {
      ...(filter.branchId ? { OR: [{ branchId: filter.branchId }, { journalEntry: { branchId: filter.branchId } }] } : {}),
      journalEntry: { status: { in: ['posted', 'reversed'] } },
    },
    include: { journalEntry: { select: { id: true, date: true } } },
  });

  const openD = new Map<number, Prisma.Decimal>();
  const openC = new Map<number, Prisma.Decimal>();
  const perD = new Map<number, Prisma.Decimal>();
  const perC = new Map<number, Prisma.Decimal>();

  for (const l of lines) {
    const dt = formatDateIso(l.journalEntry.date);
    const d = dec(l.debit);
    const c = dec(l.credit);
    if (filter.fromDate && dt < filter.fromDate) {
      openD.set(l.accountId, (openD.get(l.accountId) ?? new Prisma.Decimal(0)).add(d));
      openC.set(l.accountId, (openC.get(l.accountId) ?? new Prisma.Decimal(0)).add(c));
    } else if ((!filter.fromDate || dt >= filter.fromDate) && (!filter.toDate || dt <= filter.toDate)) {
      perD.set(l.accountId, (perD.get(l.accountId) ?? new Prisma.Decimal(0)).add(d));
      perC.set(l.accountId, (perC.get(l.accountId) ?? new Prisma.Decimal(0)).add(c));
    }
  }

  const rows: any[] = [];
  let totOpenD = new Prisma.Decimal(0);
  let totOpenC = new Prisma.Decimal(0);
  let totPerD = new Prisma.Decimal(0);
  let totPerC = new Prisma.Decimal(0);
  let totCloseD = new Prisma.Decimal(0);
  let totCloseC = new Prisma.Decimal(0);

  for (const acc of accounts) {
    if (filter.accountId && acc.id !== filter.accountId) continue;
    if (filter.search) {
      const q = filter.search.toLowerCase();
      if (!acc.name.toLowerCase().includes(q) && !acc.code.toLowerCase().includes(q)) continue;
    }

    const oNet = (openD.get(acc.id) ?? new Prisma.Decimal(0))
      .sub(openC.get(acc.id) ?? new Prisma.Decimal(0))
      .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const openingDebit = oNet.gte(0) ? oNet : new Prisma.Decimal(0);
    const openingCredit = oNet.lt(0) ? oNet.abs() : new Prisma.Decimal(0);

    const periodDebit = (perD.get(acc.id) ?? new Prisma.Decimal(0)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const periodCredit = (perC.get(acc.id) ?? new Prisma.Decimal(0)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

    const closeNet = oNet.add(periodDebit).sub(periodCredit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const closingDebit = closeNet.gte(0) ? closeNet : new Prisma.Decimal(0);
    const closingCredit = closeNet.lt(0) ? closeNet.abs() : new Prisma.Decimal(0);

    const allZero =
      openingDebit.eq(0) &&
      openingCredit.eq(0) &&
      periodDebit.eq(0) &&
      periodCredit.eq(0) &&
      closingDebit.eq(0) &&
      closingCredit.eq(0);
    if (allZero && !filter.includeZeroBalances) continue;

    totOpenD = totOpenD.add(openingDebit);
    totOpenC = totOpenC.add(openingCredit);
    totPerD = totPerD.add(periodDebit);
    totPerC = totPerC.add(periodCredit);
    totCloseD = totCloseD.add(closingDebit);
    totCloseC = totCloseC.add(closingCredit);

    rows.push({
      accountId: acc.id,
      code: acc.code,
      name: acc.name,
      type: acc.type,
      normalBalance: acc.normalBalance,
      openingDebit: openingDebit.toNumber(),
      openingCredit: openingCredit.toNumber(),
      periodDebit: periodDebit.toNumber(),
      periodCredit: periodCredit.toNumber(),
      closingDebit: closingDebit.toNumber(),
      closingCredit: closingCredit.toNumber(),
    });
  }

  const cD = totCloseD.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const cC = totCloseC.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const diff = cD.sub(cC).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    accountId: filter.accountId,
    rows,
    totalOpeningDebit: totOpenD.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    totalOpeningCredit: totOpenC.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    totalPeriodDebit: totPerD.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    totalPeriodCredit: totPerC.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    totalClosingDebit: cD.toNumber(),
    totalClosingCredit: cC.toNumber(),
    difference: diff.toNumber(),
    isBalanced: diff.eq(0),
  };
}

// ==================== 2. GENERAL LEDGER ====================

export async function getGeneralLedgerReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  if (!filter.accountId) {
    throw new DomainError(400, 'يرجى تحديد الحساب لعرض دفتر الأستاذ العام');
  }
  const acc = await prisma.account.findUnique({
    where: { id: filter.accountId },
    include: { parent: { select: { name: true } } },
  });
  if (!acc) {
    throw new DomainError(404, 'الحساب المحدد غير موجود');
  }

  const lines = await prisma.journalLine.findMany({
    where: {
      accountId: acc.id,
      ...(filter.branchId ? { OR: [{ branchId: filter.branchId }, { journalEntry: { branchId: filter.branchId } }] } : {}),
      journalEntry: { status: { in: ['posted', 'reversed'] } },
    },
    include: { journalEntry: true },
    orderBy: [{ journalEntry: { date: 'asc' } }, { journalEntry: { id: 'asc' } }, { id: 'asc' }],
  });

  let opening = new Prisma.Decimal(0);
  for (const l of lines) {
    const dt = formatDateIso(l.journalEntry.date);
    if (filter.fromDate && dt < filter.fromDate) {
      const delta = acc.normalBalance === 'DEBIT' ? dec(l.debit).sub(dec(l.credit)) : dec(l.credit).sub(dec(l.debit));
      opening = opening.add(delta);
    }
  }
  opening = opening.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

  let running = opening;
  let totalDebit = new Prisma.Decimal(0);
  let totalCredit = new Prisma.Decimal(0);
  const periodRows: any[] = [];

  for (const l of lines) {
    const je = l.journalEntry;
    const dt = formatDateIso(je.date);
    if (filter.fromDate && dt < filter.fromDate) continue;
    if (filter.toDate && dt > filter.toDate) continue;
    if (filter.search) {
      const q = filter.search.toLowerCase();
      const hit =
        (je.description ?? '').toLowerCase().includes(q) ||
        (je.referenceNo ?? '').toLowerCase().includes(q) ||
        (l.note ?? '').toLowerCase().includes(q) ||
        String(je.entryNo ?? je.id).includes(q);
      if (!hit) continue;
    }

    const d = dec(l.debit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const c = dec(l.credit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    totalDebit = totalDebit.add(d);
    totalCredit = totalCredit.add(c);
    const delta = acc.normalBalance === 'DEBIT' ? d.sub(c) : c.sub(d);
    running = running.add(delta).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

    periodRows.push({
      lineId: l.id,
      journalEntryId: je.id,
      entryNo: je.entryNo ?? je.id,
      date: dt,
      description: je.description ?? '',
      referenceNo: je.referenceNo ?? null,
      sourceType: je.sourceType ?? 'MANUAL',
      sourceId: je.sourceId ?? 0,
      invoiceNo: l.invoiceNo ?? null,
      branchId: je.branchId ?? l.branchId ?? null,
      debit: d.toNumber(),
      credit: c.toNumber(),
      runningBalance: running.toNumber(),
      createdBy: je.createdBy ?? null,
      note: l.note ?? null,
    });
  }

  return {
    account: {
      id: acc.id,
      code: acc.code,
      name: acc.name,
      type: acc.type,
      normalBalance: acc.normalBalance,
      systemKey: null,
      parentId: acc.parentId,
      parentName: acc.parent?.name ?? null,
      isSystem: acc.isSystem,
      isLeaf: acc.isLeaf,
      isActive: acc.isActive,
      debitTotal: totalDebit.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
      creditTotal: totalCredit.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
      balance: running.toNumber(),
    },
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    openingBalance: opening.toNumber(),
    totalDebit: totalDebit.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    totalCredit: totalCredit.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    closingBalance: running.toNumber(),
    totalRows: periodRows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(periodRows, filter.page, filter.pageSize),
  };
}

// ==================== 3. PROFIT & LOSS ====================

async function computePnLWindow(
  fromDate: string | null,
  toDate: string | null,
  branchId: number | null,
  includeZeroBalances: boolean
) {
  const accounts = await prisma.account.findMany({
    where: { isLeaf: true, type: { in: [AccountType.REVENUE, AccountType.EXPENSE] } },
    include: { systemAccountMap: true },
    orderBy: { code: 'asc' },
  });

  const dateFilter: any = {};
  if (fromDate) dateFilter.gte = toUtcDateOnly(fromDate);
  if (toDate) dateFilter.lte = toUtcDateOnly(toDate);

  const lines = await prisma.journalLine.findMany({
    where: {
      accountId: { in: accounts.map((a) => a.id) },
      ...(branchId ? { OR: [{ branchId }, { journalEntry: { branchId } }] } : {}),
      journalEntry: {
        status: { in: ['posted', 'reversed'] },
        NOT: { sourceType: 'YEAR_CLOSING' },
        ...(fromDate || toDate ? { date: dateFilter } : {}),
      },
    },
    select: { accountId: true, debit: true, credit: true },
  });

  const dMap = new Map<number, Prisma.Decimal>();
  const cMap = new Map<number, Prisma.Decimal>();
  for (const l of lines) {
    dMap.set(l.accountId, (dMap.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.debit)));
    cMap.set(l.accountId, (cMap.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.credit)));
  }

  let grossRevenue = new Prisma.Decimal(0);
  let salesReturns = new Prisma.Decimal(0);
  let salesDiscounts = new Prisma.Decimal(0);
  let otherIncome = new Prisma.Decimal(0);
  let cogs = new Prisma.Decimal(0);
  let operatingExpenses = new Prisma.Decimal(0);
  let otherExpenses = new Prisma.Decimal(0);

  const revenueLines: any[] = [];
  const cogsLines: any[] = [];
  const operatingExpenseLines: any[] = [];
  const otherIncomeLines: any[] = [];
  const otherExpenseLines: any[] = [];

  for (const acc of accounts) {
    const d = dMap.get(acc.id) ?? new Prisma.Decimal(0);
    const c = cMap.get(acc.id) ?? new Prisma.Decimal(0);
    const sKey = acc.systemAccountMap?.key ?? null;

    if (acc.type === AccountType.REVENUE) {
      const creditNet = c.sub(d).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const debitNet = d.sub(c).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const nonZero = !creditNet.eq(0);
      if (sKey === SystemAccountKey.SALES_RETURN || acc.code === '3102') {
        salesReturns = salesReturns.add(debitNet);
        if (nonZero || includeZeroBalances) {
          revenueLines.push({ code: acc.code, label: acc.name, amount: -debitNet.toNumber(), section: 'REVENUE_CONTRA' });
        }
      } else if (acc.code === '3103') {
        salesDiscounts = salesDiscounts.add(debitNet);
        if (nonZero || includeZeroBalances) {
          revenueLines.push({ code: acc.code, label: acc.name, amount: -debitNet.toNumber(), section: 'REVENUE_CONTRA' });
        }
      } else if (sKey === SystemAccountKey.REVENUE || acc.code.startsWith('31')) {
        grossRevenue = grossRevenue.add(creditNet);
        if (nonZero || includeZeroBalances) {
          revenueLines.push({ code: acc.code, label: acc.name, amount: creditNet.toNumber(), section: 'REVENUE' });
        }
      } else {
        otherIncome = otherIncome.add(creditNet);
        if (nonZero || includeZeroBalances) {
          otherIncomeLines.push({ code: acc.code, label: acc.name, amount: creditNet.toNumber(), section: 'OTHER_INCOME' });
        }
      }
    } else {
      const debitNet = d.sub(c).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const nonZero = !debitNet.eq(0);
      if (
        sKey === SystemAccountKey.COGS ||
        sKey === SystemAccountKey.PURCHASES ||
        sKey === SystemAccountKey.PURCHASE_RETURN ||
        ['4101', '4102', '4103', '4104'].includes(acc.code)
      ) {
        cogs = cogs.add(debitNet);
        if (nonZero || includeZeroBalances) {
          cogsLines.push({ code: acc.code, label: acc.name, amount: debitNet.toNumber(), section: 'COGS' });
        }
      } else if (sKey === SystemAccountKey.ADJUSTMENT || sKey === SystemAccountKey.FX_LOSS || sKey === SystemAccountKey.FX_GAIN) {
        if (sKey === SystemAccountKey.FX_GAIN || (debitNet.lt(0) && sKey !== SystemAccountKey.ADJUSTMENT)) {
          otherIncome = otherIncome.add(debitNet.neg());
          if (nonZero || includeZeroBalances) {
            otherIncomeLines.push({ code: acc.code, label: acc.name, amount: debitNet.neg().toNumber(), section: 'OTHER_INCOME' });
          }
        } else {
          otherExpenses = otherExpenses.add(debitNet);
          if (nonZero || includeZeroBalances) {
            otherExpenseLines.push({ code: acc.code, label: acc.name, amount: debitNet.toNumber(), section: 'OTHER_EXPENSE' });
          }
        }
      } else {
        operatingExpenses = operatingExpenses.add(debitNet);
        if (nonZero || includeZeroBalances) {
          operatingExpenseLines.push({ code: acc.code, label: acc.name, amount: debitNet.toNumber(), section: 'OPERATING_EXPENSE' });
        }
      }
    }
  }

  const netSales = grossRevenue.sub(salesReturns).sub(salesDiscounts).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const grossProfit = netSales.sub(cogs).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const netProfit = grossProfit.sub(operatingExpenses).add(otherIncome).sub(otherExpenses).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

  return {
    grossRevenue: grossRevenue.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    salesReturns: salesReturns.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    salesDiscounts: salesDiscounts.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    netSales: netSales.toNumber(),
    cogs: cogs.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    grossProfit: grossProfit.toNumber(),
    operatingExpenses: operatingExpenses.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    otherIncome: otherIncome.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    otherExpenses: otherExpenses.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    netProfit: netProfit.toNumber(),
    revenueLines,
    cogsLines,
    operatingExpenseLines,
    otherIncomeLines,
    otherExpenseLines,
  };
}

export async function getProfitAndLossReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const cur = await computePnLWindow(filter.fromDate, filter.toDate, filter.branchId, filter.includeZeroBalances);
  const hasCompare = Boolean(filter.compareFromDate || filter.compareToDate);
  const prev = hasCompare
    ? await computePnLWindow(filter.compareFromDate, filter.compareToDate, filter.branchId, true)
    : null;

  const mergeCmp = (curLines: any[], prevLines?: any[]) => {
    if (!prevLines) return curLines;
    const pMap = new Map(prevLines.map((l) => [l.code, l.amount]));
    return curLines.map((l) => {
      const d = comparePeriodAmounts(l.amount, Number(pMap.get(l.code) ?? 0));
      return {
        ...l,
        comparisonAmount: d.previous,
        difference: d.difference,
        percentChange: d.percentChange,
      };
    });
  };

  const comparison = prev
    ? [
        ['grossRevenue', 'إجمالي الإيرادات', cur.grossRevenue, prev.grossRevenue],
        ['netSales', 'صافي المبيعات', cur.netSales, prev.netSales],
        ['cogs', 'تكلفة البضاعة المباعة', cur.cogs, prev.cogs],
        ['grossProfit', 'مجمل الربح', cur.grossProfit, prev.grossProfit],
        ['operatingExpenses', 'المصاريف التشغيلية', cur.operatingExpenses, prev.operatingExpenses],
        ['netProfit', 'صافي الربح / الخسارة', cur.netProfit, prev.netProfit],
      ].map(([key, label, cVal, pVal]) => {
        const d = comparePeriodAmounts(Number(cVal), Number(pVal));
        return {
          key: String(key),
          label: String(label),
          currentAmount: d.current,
          previousAmount: d.previous,
          difference: d.difference,
          percentChange: d.percentChange,
        };
      })
    : [];

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    compareFromDate: filter.compareFromDate,
    compareToDate: filter.compareToDate,
    branchId: filter.branchId,
    grossRevenue: cur.grossRevenue,
    salesReturns: cur.salesReturns,
    salesDiscounts: cur.salesDiscounts,
    netSales: cur.netSales,
    cogs: cur.cogs,
    grossProfit: cur.grossProfit,
    operatingExpenses: cur.operatingExpenses,
    otherIncome: cur.otherIncome,
    otherExpenses: cur.otherExpenses,
    netProfit: cur.netProfit,
    revenueLines: mergeCmp(cur.revenueLines, prev?.revenueLines),
    cogsLines: mergeCmp(cur.cogsLines, prev?.cogsLines),
    operatingExpenseLines: mergeCmp(cur.operatingExpenseLines, prev?.operatingExpenseLines),
    otherIncomeLines: mergeCmp(cur.otherIncomeLines, prev?.otherIncomeLines),
    otherExpenseLines: mergeCmp(cur.otherExpenseLines, prev?.otherExpenseLines),
    comparison,
  };
}

// ==================== 4. BALANCE SHEET ====================

export async function getBalanceSheetReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const asOf = filter.toDate ?? formatDateIso(new Date());
  const asOfDt = toUtcDateOnly(asOf);

  const accounts = await prisma.account.findMany({
    where: { isLeaf: true },
    include: { systemAccountMap: true },
    orderBy: { code: 'asc' },
  });

  const lines = await prisma.journalLine.findMany({
    where: {
      ...(filter.branchId ? { OR: [{ branchId: filter.branchId }, { journalEntry: { branchId: filter.branchId } }] } : {}),
      journalEntry: {
        status: { in: ['posted', 'reversed'] },
        date: { lte: asOfDt },
      },
    },
    select: { accountId: true, debit: true, credit: true },
  });

  const dMap = new Map<number, Prisma.Decimal>();
  const cMap = new Map<number, Prisma.Decimal>();
  for (const l of lines) {
    dMap.set(l.accountId, (dMap.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.debit)));
    cMap.set(l.accountId, (cMap.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.credit)));
  }

  const currentAssets: any[] = [];
  const nonCurrentAssets: any[] = [];
  const currentLiabilities: any[] = [];
  const nonCurrentLiabilities: any[] = [];
  const equityLines: any[] = [];

  let totCurA = new Prisma.Decimal(0);
  let totNonCurA = new Prisma.Decimal(0);
  let totCurL = new Prisma.Decimal(0);
  let totNonCurL = new Prisma.Decimal(0);
  let totEqAcc = new Prisma.Decimal(0);
  let retainedEarnings = new Prisma.Decimal(0);
  let unclosedRev = new Prisma.Decimal(0);
  let unclosedExp = new Prisma.Decimal(0);

  for (const acc of accounts) {
    const d = dMap.get(acc.id) ?? new Prisma.Decimal(0);
    const c = cMap.get(acc.id) ?? new Prisma.Decimal(0);
    if (acc.type === AccountType.ASSET) {
      const bal = d.sub(c).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const isNonCur = acc.code.startsWith('12') || acc.code.startsWith('13');
      if (!bal.eq(0) || filter.includeZeroBalances) {
        const item = { code: acc.code, label: acc.name, amount: bal.toNumber(), section: isNonCur ? 'NON_CURRENT_ASSET' : 'CURRENT_ASSET' };
        if (isNonCur) nonCurrentAssets.push(item);
        else currentAssets.push(item);
      }
      if (isNonCur) totNonCurA = totNonCurA.add(bal);
      else totCurA = totCurA.add(bal);
    } else if (acc.type === AccountType.LIABILITY) {
      const bal = c.sub(d).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const isNonCur = acc.code.startsWith('22') || acc.code.startsWith('23');
      if (!bal.eq(0) || filter.includeZeroBalances) {
        const item = { code: acc.code, label: acc.name, amount: bal.toNumber(), section: isNonCur ? 'NON_CURRENT_LIABILITY' : 'CURRENT_LIABILITY' };
        if (isNonCur) nonCurrentLiabilities.push(item);
        else currentLiabilities.push(item);
      }
      if (isNonCur) totNonCurL = totNonCurL.add(bal);
      else totCurL = totCurL.add(bal);
    } else if (acc.type === AccountType.EQUITY) {
      const bal = c.sub(d).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      if (acc.code === '5102' || acc.systemAccountMap?.key === SystemAccountKey.RETAINED_EARNINGS) {
        retainedEarnings = retainedEarnings.add(bal);
      }
      if (!bal.eq(0) || filter.includeZeroBalances) {
        equityLines.push({ code: acc.code, label: acc.name, amount: bal.toNumber(), section: 'EQUITY' });
      }
      totEqAcc = totEqAcc.add(bal);
    } else if (acc.type === AccountType.REVENUE) {
      unclosedRev = unclosedRev.add(c.sub(d));
    } else if (acc.type === AccountType.EXPENSE) {
      unclosedExp = unclosedExp.add(d.sub(c));
    }
  }

  const unclosedNetProfit = unclosedRev.sub(unclosedExp).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const totalAssets = totCurA.add(totNonCurA).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const totalLiabilities = totCurL.add(totNonCurL).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const totalEquity = totEqAcc.add(unclosedNetProfit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const totalLiabilitiesAndEquity = totalLiabilities.add(totalEquity).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const eqDiff = totalAssets.sub(totalLiabilitiesAndEquity).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

  return {
    asOfDate: asOf,
    branchId: filter.branchId,
    currentAssets,
    nonCurrentAssets,
    totalCurrentAssets: totCurA.toNumber(),
    totalNonCurrentAssets: totNonCurA.toNumber(),
    totalAssets: totalAssets.toNumber(),
    currentLiabilities,
    nonCurrentLiabilities,
    totalCurrentLiabilities: totCurL.toNumber(),
    totalNonCurrentLiabilities: totNonCurL.toNumber(),
    totalLiabilities: totalLiabilities.toNumber(),
    equityLines,
    retainedEarnings: retainedEarnings.toNumber(),
    unclosedNetProfit: unclosedNetProfit.toNumber(),
    totalEquity: totalEquity.toNumber(),
    totalLiabilitiesAndEquity: totalLiabilitiesAndEquity.toNumber(),
    equationDifference: eqDiff.toNumber(),
    isBalanced: eqDiff.eq(0),
  };
}

// ==================== 5. CASH FLOW ====================

export async function getCashFlowReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const allAccounts = await prisma.account.findMany({ where: { isLeaf: true }, include: { systemAccountMap: true } });
  const accById = new Map(allAccounts.map((a) => [a.id, a]));
  const cashAccountIds = new Set(
    allAccounts
      .filter(
        (a) =>
          a.type === AccountType.ASSET &&
          (a.systemAccountMap?.key === SystemAccountKey.CASH ||
            a.systemAccountMap?.key === SystemAccountKey.BANK ||
            a.code.startsWith('1101') ||
            a.code.startsWith('1102'))
      )
      .map((a) => a.id)
  );

  const jes = await prisma.journalEntry.findMany({
    where: {
      status: { in: ['posted', 'reversed'] },
      ...(filter.branchId ? { branchId: filter.branchId } : {}),
    },
    include: { lines: true },
  });

  let openingCash = new Prisma.Decimal(0);
  let opIn = new Prisma.Decimal(0);
  let opOut = new Prisma.Decimal(0);
  let invIn = new Prisma.Decimal(0);
  let invOut = new Prisma.Decimal(0);
  let finIn = new Prisma.Decimal(0);
  let finOut = new Prisma.Decimal(0);
  let actualGlClosing = new Prisma.Decimal(0);
  let hasMixedSplits = false;

  for (const je of jes) {
    const dt = formatDateIso(je.date);
    const cashLines = je.lines.filter((l) => cashAccountIds.has(l.accountId));
    if (cashLines.length === 0) continue;

    const cashDelta = cashLines.reduce((s, l) => s.add(dec(l.debit)).sub(dec(l.credit)), new Prisma.Decimal(0));
    if (!filter.toDate || dt <= filter.toDate) {
      actualGlClosing = actualGlClosing.add(cashDelta);
    }
    if (cashDelta.eq(0)) continue;

    if (filter.fromDate && dt < filter.fromDate) {
      openingCash = openingCash.add(cashDelta);
      continue;
    }
    if (filter.toDate && dt > filter.toDate) continue;

    const nonCash = je.lines.filter((l) => !cashAccountIds.has(l.accountId));
    const absDelta = cashDelta.abs();
    if (nonCash.length === 0) {
      if (cashDelta.gt(0)) opIn = opIn.add(absDelta);
      else opOut = opOut.add(absDelta);
      continue;
    }

    let opW = new Prisma.Decimal(0);
    let invW = new Prisma.Decimal(0);
    let finW = new Prisma.Decimal(0);
    for (const nl of nonCash) {
      const acc = accById.get(nl.accountId);
      const mag = dec(nl.debit).add(dec(nl.credit));
      if (acc && acc.type === AccountType.ASSET && (acc.code.startsWith('12') || acc.code.startsWith('13'))) {
        invW = invW.add(mag);
      } else if (acc && (acc.type === AccountType.EQUITY || (acc.type === AccountType.LIABILITY && acc.code.startsWith('22')))) {
        finW = finW.add(mag);
      } else {
        opW = opW.add(mag);
      }
    }

    const totW = opW.add(invW).add(finW);
    if ([opW, invW, finW].filter((w) => w.gt(0)).length > 1) hasMixedSplits = true;
    if (totW.lte(0)) {
      if (cashDelta.gt(0)) opIn = opIn.add(absDelta);
      else opOut = opOut.add(absDelta);
    } else {
      const opPart = absDelta.mul(opW).div(totW).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const invPart = absDelta.mul(invW).div(totW).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const finPart = absDelta.sub(opPart).sub(invPart).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      if (cashDelta.gt(0)) {
        opIn = opIn.add(opPart);
        invIn = invIn.add(invPart);
        finIn = finIn.add(finPart);
      } else {
        opOut = opOut.add(opPart);
        invOut = invOut.add(invPart);
        finOut = finOut.add(finPart);
      }
    }
  }

  const opNet = opIn.sub(opOut).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const invNet = invIn.sub(invOut).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const finNet = finIn.sub(finOut).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const netChange = opNet.add(invNet).add(finNet).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const closingCash = openingCash.add(netChange).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const glClosingRounded = actualGlClosing.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    openingCashBalance: roundMoney(openingCash),
    totalInflows: roundMoney(opIn.add(invIn).add(finIn)),
    totalOutflows: roundMoney(opOut.add(invOut).add(finOut)),
    operatingNet: opNet.toNumber(),
    investingNet: invNet.toNumber(),
    financingNet: finNet.toNumber(),
    netCashChange: netChange.toNumber(),
    closingCashBalance: closingCash.toNumber(),
    isReconciled: closingCash.eq(glClosingRounded),
    accountingNote: hasMixedSplits
      ? 'القيود المركبة المصنفة ضمن أكثر من نشاط وزّعت نسبياً وفق أوزان الحسابات المقابلة لحسابات النقدية والبنك.'
      : 'التدفقات مشتقة بالكامل من قيود الأستاذ العام المرحلة المرتبطة بحسابات الصندوق والبنك.',
    rows: [
      { activityType: 'OPERATING', label: 'التدفقات النقدية من الأنشطة التشغيلية', inflow: roundMoney(opIn), outflow: roundMoney(opOut), netCash: opNet.toNumber() },
      { activityType: 'INVESTING', label: 'التدفقات النقدية من الأنشطة الاستثمارية', inflow: roundMoney(invIn), outflow: roundMoney(invOut), netCash: invNet.toNumber() },
      { activityType: 'FINANCING', label: 'التدفقات النقدية من الأنشطة التمويلية', inflow: roundMoney(finIn), outflow: roundMoney(finOut), netCash: finNet.toNumber() },
    ],
  };
}

class MutableGroupAcc {
  count = 0;
  qty = 0;
  gross = 0;
  disc = 0;
  ret = 0;
  tax = 0;
  net = 0;
  paid = 0;
  outstanding = 0;
  constructor(public key: string, public label: string) {}
  add(c: number, q: number, g: number, d: number, r: number, t: number, n: number, p: number, o: number) {
    this.count += c;
    this.qty = roundMoney(dec(this.qty).add(dec(q)), 4);
    this.gross = roundMoney(dec(this.gross).add(dec(g)));
    this.disc = roundMoney(dec(this.disc).add(dec(d)));
    this.ret = roundMoney(dec(this.ret).add(dec(r)));
    this.tax = roundMoney(dec(this.tax).add(dec(t)));
    this.net = roundMoney(dec(this.net).add(dec(n)));
    this.paid = roundMoney(dec(this.paid).add(dec(p)));
    this.outstanding = roundMoney(dec(this.outstanding).add(dec(o)));
  }
  toDto() {
    return {
      key: this.key,
      label: this.label,
      count: this.count,
      quantity: this.qty,
      grossAmount: this.gross,
      discountAmount: this.disc,
      returnsAmount: this.ret,
      taxAmount: this.tax,
      netAmount: this.net,
      paidAmount: this.paid,
      outstandingAmount: this.outstanding,
    };
  }
}

// ==================== 6. SALES REPORT ====================

export async function getSalesReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const branches = new Map((await prisma.branch.findMany()).map((b) => [b.id, b.name]));
  const targetStatus = filter.status && filter.status !== 'all' ? filter.status.toLowerCase() : null;
  const effectiveStatus = filter.status ? targetStatus : 'posted';

  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [invoices, returns] = await Promise.all([
    prisma.invoiceSales.findMany({
      where: {
        ...(effectiveStatus ? { status: effectiveStatus } : {}),
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.customerId ? { customerId: filter.customerId } : {}),
        ...(filter.paymentMethod ? { paymentType: filter.paymentMethod } : {}),
      },
      include: {
        customer: true,
        items: { include: { productStock: { include: { product: true } } } },
      },
    }),
    prisma.salesReturn.findMany({
      where: {
        status: 'posted',
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.customerId ? { customerId: filter.customerId } : {}),
      },
      include: { items: { include: { product: true } } },
    }),
  ]);

  const filteredRets = returns.filter((r) => matchesBranchDoc(filter.branchId, filter.warehouseId, r.branchId, r.warehouseId, whById));
  const retsBySale = new Map<number, typeof filteredRets>();
  for (const r of filteredRets) {
    const arr = retsBySale.get(r.saleId) ?? [];
    arr.push(r);
    retsBySale.set(r.saleId, arr);
  }

  const byDate = new Map<string, MutableGroupAcc>();
  const byCustomer = new Map<string, MutableGroupAcc>();
  const byBranch = new Map<string, MutableGroupAcc>();
  const byMethod = new Map<string, MutableGroupAcc>();
  const byProduct = new Map<string, MutableGroupAcc>();

  let totGross = 0;
  let totDisc = 0;
  let totRet = 0;
  let totTax = 0;
  let totNetInv = 0;
  let totPaid = 0;
  let totOut = 0;
  const rows: any[] = [];

  for (const inv of invoices) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) continue;
    if (filter.taxConfigId && inv.taxConfigId !== filter.taxConfigId && !inv.items.some((i) => i.taxConfigId === filter.taxConfigId)) continue;
    if (filter.productId && !inv.items.some((i) => i.productStock.productId === filter.productId)) continue;
    const custName = inv.customer?.name ?? 'عميل نقدي';
    if (filter.search) {
      const q = filter.search.toLowerCase();
      if (!String(inv.no ?? inv.id).includes(q) && !custName.toLowerCase().includes(q) && !(inv.note ?? '').toLowerCase().includes(q)) continue;
    }

    const dt = formatDateIso(inv.date);
    const fx = Number(inv.exchangeRate ?? 1) || 1;
    const grossB = toBaseAmount(inv.totalAmount, fx);
    const discB = toBaseAmount(inv.discountTotal, fx);
    const taxableB = toBaseAmount(effectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive), fx);
    const taxB = toBaseAmount(inv.taxAmount, fx);
    const netB = Number(inv.baseNetAmount ?? 0) > 0 ? roundMoney(inv.baseNetAmount) : toBaseAmount(inv.netAmount, fx);
    const paidB = inv.status === 'posted' ? Math.min(netB, toBaseAmount(Number(inv.paidAmount ?? 0), fx)) : 0;
    const outB = inv.status === 'posted' && inv.paymentType === 'credit' ? Math.max(0, roundMoney(netB - paidB)) : 0;

    const rets = retsBySale.get(inv.id) ?? [];
    const retB = roundMoney(rets.reduce((s, r) => s + (Number(r.baseNetAmount ?? 0) > 0 ? Number(r.baseNetAmount) : toBaseAmount(r.netAmount, Number(r.exchangeRate ?? 1) || 1)), 0));
    const netAfterRet = roundMoney(netB - retB);
    const brId = inv.branchId ?? (inv.warehouseId ? whById.get(inv.warehouseId)?.branchId : null) ?? 1;
    const brName = branches.get(brId) ?? 'الفرع الرئيسي';

    totGross = roundMoney(totGross + grossB);
    totDisc = roundMoney(totDisc + discB);
    totRet = roundMoney(totRet + retB);
    totTax = roundMoney(totTax + taxB);
    totNetInv = roundMoney(totNetInv + netB);
    totPaid = roundMoney(totPaid + paidB);
    totOut = roundMoney(totOut + outB);

    rows.push({
      id: inv.id,
      invoiceNo: inv.no ?? inv.id,
      date: dt,
      customerId: inv.customerId,
      customerName: custName,
      branchId: brId,
      branchName: brName,
      paymentType: inv.paymentType,
      status: inv.status,
      grossAmount: grossB,
      discountTotal: discB,
      taxableAmount: taxableB,
      taxAmount: taxB,
      returnsAmount: retB,
      netAmount: netAfterRet,
      paidAmount: paidB,
      outstandingAmount: outB,
    });

    const getAcc = (m: Map<string, MutableGroupAcc>, k: string, label: string) => {
      let a = m.get(k);
      if (!a) {
        a = new MutableGroupAcc(k, label);
        m.set(k, a);
      }
      return a;
    };
    getAcc(byDate, dt, dt).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    getAcc(byCustomer, String(inv.customerId ?? 0), custName).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    getAcc(byBranch, String(brId), brName).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    const mLabel = inv.paymentType === 'cash' ? 'نقداً' : inv.paymentType === 'transfer' ? 'تحويل بنكي' : 'آجل';
    getAcc(byMethod, inv.paymentType, mLabel).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);

    for (const item of inv.items) {
      if (filter.productId && item.productStock.productId !== filter.productId) continue;
      const qty = Number(item.quantity);
      const price = Number(item.price);
      const disc = Number(item.discount);
      const factor = Number(item.factor || 1);
      const iGross = toBaseAmount(qty * price, fx);
      const iDisc = toBaseAmount(disc, fx);
      const iTax = toBaseAmount(Number(item.taxAmount ?? 0), fx);
      const iTaxable = toBaseAmount(
        Number(item.taxableAmount ?? 0) > 0 || item.isTaxInclusive
          ? Number(item.taxableAmount)
          : Math.max(0, qty * price - disc),
        fx
      );
      const iNet = roundMoney(iTaxable + iTax);
      const baseQty = roundMoney(qty * factor, 4);
      getAcc(byProduct, String(item.productStock.productId), item.productStock.product.name).add(1, baseQty, iGross, iDisc, 0, iTax, iNet, 0, 0);
    }
    for (const r of rets) {
      const rfx = Number(r.exchangeRate ?? 1) || 1;
      for (const ri of r.items) {
        if (filter.productId && ri.productId !== filter.productId) continue;
        const rTaxable = toBaseAmount(Number(ri.taxableAmount ?? 0) > 0 ? Number(ri.taxableAmount) : Number(ri.total), rfx);
        const rTax = toBaseAmount(Number(ri.taxAmount ?? 0), rfx);
        const rNet = roundMoney(rTaxable + rTax);
        getAcc(byProduct, String(ri.productId), ri.product.name).add(0, -Number(ri.quantity), 0, 0, rNet, -rTax, -rNet, 0, 0);
      }
    }
  }

  rows.sort((a, b) => {
    if (filter.sortBy === 'amount' || filter.sortBy === 'net') {
      return filter.sortDir === 'ASC' ? a.netAmount - b.netAmount : b.netAmount - a.netAmount;
    }
    const cmp = a.date.localeCompare(b.date) || a.id - b.id;
    return filter.sortDir === 'ASC' ? cmp : -cmp;
  });

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    totalInvoices: rows.length,
    grossSales: totGross,
    totalDiscounts: totDisc,
    totalReturns: totRet,
    totalTax: totTax,
    netSales: roundMoney(totNetInv - totRet),
    totalPaid: totPaid,
    outstandingReceivables: totOut,
    byDate: Array.from(byDate.values()).sort((a, b) => b.key.localeCompare(a.key)).map((g) => g.toDto()),
    byCustomer: Array.from(byCustomer.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byProduct: Array.from(byProduct.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byBranch: Array.from(byBranch.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byPaymentMethod: Array.from(byMethod.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    totalRows: rows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(rows, filter.page, filter.pageSize),
  };
}

// ==================== 7. PURCHASE REPORT ====================

export async function getPurchaseReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const branches = new Map((await prisma.branch.findMany()).map((b) => [b.id, b.name]));
  const targetStatus = filter.status && filter.status !== 'all' ? filter.status.toLowerCase() : null;
  const effectiveStatus = filter.status ? targetStatus : 'posted';

  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [invoices, returns] = await Promise.all([
    prisma.invoicePurchase.findMany({
      where: {
        ...(effectiveStatus ? { status: effectiveStatus } : {}),
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.supplierId ? { supplierId: filter.supplierId } : {}),
        ...(filter.paymentMethod ? { paymentType: filter.paymentMethod } : {}),
      },
      include: {
        supplier: true,
        items: { include: { product: true, productUnit: true } },
      },
    }),
    prisma.purchaseReturn.findMany({
      where: {
        status: 'posted',
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.supplierId ? { supplierId: filter.supplierId } : {}),
      },
      include: { items: { include: { product: true } } },
    }),
  ]);

  const filteredRets = returns.filter((r) => matchesBranchDoc(filter.branchId, filter.warehouseId, r.branchId, r.warehouseId, whById));
  const retsByPurch = new Map<number, typeof filteredRets>();
  for (const r of filteredRets) {
    const arr = retsByPurch.get(r.purchaseId) ?? [];
    arr.push(r);
    retsByPurch.set(r.purchaseId, arr);
  }

  const byDate = new Map<string, MutableGroupAcc>();
  const bySupplier = new Map<string, MutableGroupAcc>();
  const byMethod = new Map<string, MutableGroupAcc>();
  const byProduct = new Map<string, MutableGroupAcc>();

  let totGross = 0;
  let totDisc = 0;
  let totRet = 0;
  let totTax = 0;
  let totNetInv = 0;
  let totPaid = 0;
  let totOut = 0;
  const rows: any[] = [];

  for (const inv of invoices) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) continue;
    if (filter.taxConfigId && inv.taxConfigId !== filter.taxConfigId && !inv.items.some((i) => i.taxConfigId === filter.taxConfigId)) continue;
    if (filter.productId && !inv.items.some((i) => i.productId === filter.productId)) continue;
    const supName = inv.supplier?.name ?? `مورد #${inv.supplierId}`;
    if (filter.search) {
      const q = filter.search.toLowerCase();
      if (!String(inv.invoiceNo ?? inv.id).includes(q) && !supName.toLowerCase().includes(q) && !(inv.note ?? '').toLowerCase().includes(q)) continue;
    }

    const dt = formatDateIso(inv.date);
    const fx = Number(inv.exchangeRate ?? 1) || 1;
    const grossB = toBaseAmount(inv.totalAmount, fx);
    const discB = toBaseAmount(inv.discountTotal, fx);
    const taxableB = toBaseAmount(effectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive), fx);
    const taxB = toBaseAmount(inv.taxAmount, fx);
    const netB = Number(inv.baseNetAmount ?? 0) > 0 ? roundMoney(inv.baseNetAmount) : toBaseAmount(inv.netAmount, fx);
    const paidB = inv.status === 'posted' ? Math.min(netB, toBaseAmount(Number(inv.paidAmount ?? 0), fx)) : 0;
    const outB = inv.status === 'posted' && (inv.paymentType ?? 'cash') === 'credit' ? Math.max(0, roundMoney(netB - paidB)) : 0;

    const rets = retsByPurch.get(inv.id) ?? [];
    const retB = roundMoney(rets.reduce((s, r) => s + (Number(r.baseNetAmount ?? 0) > 0 ? Number(r.baseNetAmount) : toBaseAmount(r.netAmount, Number(r.exchangeRate ?? 1) || 1)), 0));
    const netAfterRet = roundMoney(netB - retB);
    const brId = inv.branchId ?? whById.get(inv.warehouseId)?.branchId ?? 1;
    const brName = branches.get(brId) ?? 'الفرع الرئيسي';

    totGross = roundMoney(totGross + grossB);
    totDisc = roundMoney(totDisc + discB);
    totRet = roundMoney(totRet + retB);
    totTax = roundMoney(totTax + taxB);
    totNetInv = roundMoney(totNetInv + netB);
    totPaid = roundMoney(totPaid + paidB);
    totOut = roundMoney(totOut + outB);

    rows.push({
      id: inv.id,
      invoiceNo: inv.invoiceNo ?? inv.id,
      date: dt,
      supplierId: inv.supplierId,
      supplierName: supName,
      branchId: brId,
      branchName: brName,
      paymentType: inv.paymentType ?? 'cash',
      status: inv.status,
      grossAmount: grossB,
      discountTotal: discB,
      taxableAmount: taxableB,
      taxAmount: taxB,
      returnsAmount: retB,
      netAmount: netAfterRet,
      paidAmount: paidB,
      outstandingAmount: outB,
    });

    const getAcc = (m: Map<string, MutableGroupAcc>, k: string, label: string) => {
      let a = m.get(k);
      if (!a) {
        a = new MutableGroupAcc(k, label);
        m.set(k, a);
      }
      return a;
    };
    getAcc(byDate, dt, dt).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    getAcc(bySupplier, String(inv.supplierId), supName).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    const pt = inv.paymentType ?? 'cash';
    const mLabel = pt === 'cash' ? 'نقداً' : pt === 'transfer' ? 'تحويل بنكي' : 'آجل';
    getAcc(byMethod, pt, mLabel).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);

    for (const item of inv.items) {
      if (filter.productId && item.productId !== filter.productId) continue;
      const qty = Number(item.quantity);
      const price = Number(item.price);
      const iGross = toBaseAmount(qty * price, fx);
      const iDisc = toBaseAmount(item.discount, fx);
      const iTax = toBaseAmount(Number(item.taxAmount ?? 0), fx);
      const iTaxable = toBaseAmount(Number(item.taxableAmount ?? 0) > 0 || item.isTaxInclusive ? Number(item.taxableAmount) : Math.max(0, qty * price - Number(item.discount)), fx);
      const iNet = roundMoney(iTaxable + iTax);
      const factor = Number(item.productUnit?.factor ?? 1);
      getAcc(byProduct, String(item.productId), item.product.name).add(1, roundMoney(qty * factor, 4), iGross, iDisc, 0, iTax, iNet, 0, 0);
    }
    for (const r of rets) {
      const rfx = Number(r.exchangeRate ?? 1) || 1;
      for (const ri of r.items) {
        if (filter.productId && ri.productId !== filter.productId) continue;
        const rTaxable = toBaseAmount(Number(ri.taxableAmount ?? 0) > 0 ? Number(ri.taxableAmount) : Number(ri.total), rfx);
        const rTax = toBaseAmount(Number(ri.taxAmount ?? 0), rfx);
        const rNet = roundMoney(rTaxable + rTax);
        getAcc(byProduct, String(ri.productId), ri.product.name).add(0, -Number(ri.quantity), 0, 0, rNet, -rTax, -rNet, 0, 0);
      }
    }
  }

  rows.sort((a, b) => {
    if (filter.sortBy === 'amount' || filter.sortBy === 'net') {
      return filter.sortDir === 'ASC' ? a.netAmount - b.netAmount : b.netAmount - a.netAmount;
    }
    const cmp = a.date.localeCompare(b.date) || a.id - b.id;
    return filter.sortDir === 'ASC' ? cmp : -cmp;
  });

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    totalInvoices: rows.length,
    grossPurchases: totGross,
    totalDiscounts: totDisc,
    totalReturns: totRet,
    totalTax: totTax,
    netPurchases: roundMoney(totNetInv - totRet),
    totalPaid: totPaid,
    outstandingPayables: totOut,
    byDate: Array.from(byDate.values()).sort((a, b) => b.key.localeCompare(a.key)).map((g) => g.toDto()),
    bySupplier: Array.from(bySupplier.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byProduct: Array.from(byProduct.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byPaymentMethod: Array.from(byMethod.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    totalRows: rows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(rows, filter.page, filter.pageSize),
  };
}

// ==================== 8. PARTNER STATEMENT ====================

export async function getPartnerStatementReport(
  partnerTypeRaw: string,
  partnerId: number,
  rawFilter: ReportFilterInput
) {
  const filter = await normalizeFilter(rawFilter);
  const kind = partnerTypeRaw.toLowerCase() === 'supplier' ? 'supplier' : 'customer';
  const { whById } = await resolveAllowedWarehouses(filter.branchId, null);

  interface RawLine {
    date: string;
    order: number;
    sourceType: string;
    sourceId: number;
    documentNo: number | null;
    referenceNo: string | null;
    description: string;
    debit: number;
    credit: number;
  }
  const allLines: RawLine[] = [];
  let partnerNo = 0;
  let partnerName = '';
  let isTaxExempt = false;
  let initialStaticOpening = 0;

  if (kind === 'customer') {
    const cust = await prisma.customer.findUnique({ where: { id: partnerId } });
    if (!cust) throw new DomainError(404, 'العميل المحدد غير موجود');
    partnerNo = cust.no ?? cust.id;
    partnerName = cust.name;
    isTaxExempt = cust.isTaxExempt;

    const batchLines = await prisma.openingBalanceLine.findMany({
      where: { customerId: partnerId, batch: { status: 'posted' } },
    });
    const postedBatchNet = roundMoney(batchLines.reduce((s, l) => s + Number(l.debitBase) - Number(l.creditBase), 0));
    const staticOpen = Number(cust.openingBalance ?? 0);
    const signedStatic = cust.balanceType === 'credit' ? -staticOpen : staticOpen;
    initialStaticOpening = roundMoney(signedStatic - postedBatchNet);

    const [sales, rets, receipts, manualJLines] = await Promise.all([
      prisma.invoiceSales.findMany({ where: { customerId: partnerId, status: 'posted' } }),
      prisma.salesReturn.findMany({ where: { customerId: partnerId, status: 'posted' } }),
      prisma.receiptVoucher.findMany({ where: { customerId: partnerId, status: { in: ['posted', 'reversed'] } } }),
      prisma.journalLine.findMany({
        where: {
          customerId: partnerId,
          journalEntry: {
            status: { in: ['posted', 'reversed'] },
            sourceType: { in: ['MANUAL', 'OPENING_BALANCE', 'REVERSAL'] },
          },
        },
        include: { journalEntry: true },
      }),
    ]);

    for (const inv of sales) {
      if (!matchesBranchDoc(filter.branchId, null, inv.branchId, inv.warehouseId, whById)) continue;
      const fx = Number(inv.exchangeRate ?? 1) || 1;
      const baseNet = Number(inv.baseNetAmount ?? 0) > 0 ? roundMoney(inv.baseNetAmount) : toBaseAmount(inv.netAmount, fx);
      const dt = formatDateIso(inv.date);
      if (inv.paymentType === 'credit') {
        allLines.push({ date: dt, order: 1, sourceType: 'SALES_INVOICE', sourceId: inv.id, documentNo: inv.no ?? inv.id, referenceNo: null, description: `فاتورة مبيعات آجلة #${inv.no ?? inv.id}`, debit: baseNet, credit: 0 });
      } else {
        allLines.push({ date: dt, order: 1, sourceType: 'SALES_INVOICE', sourceId: inv.id, documentNo: inv.no ?? inv.id, referenceNo: null, description: `فاتورة مبيعات (${inv.paymentType === 'transfer' ? 'تحويل' : 'نقدي'}) #${inv.no ?? inv.id}`, debit: baseNet, credit: baseNet });
      }
    }
    for (const ret of rets) {
      if (!matchesBranchDoc(filter.branchId, null, ret.branchId, ret.warehouseId, whById)) continue;
      const fx = Number(ret.exchangeRate ?? 1) || 1;
      const baseNet = Number(ret.baseNetAmount ?? 0) > 0 ? roundMoney(ret.baseNetAmount) : toBaseAmount(ret.netAmount, fx);
      const dt = formatDateIso(ret.date);
      if (ret.paymentType === 'credit') {
        allLines.push({ date: dt, order: 2, sourceType: 'SALES_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مبيعات آجل #${ret.invoiceNo ?? ret.id}`, debit: 0, credit: baseNet });
      } else {
        allLines.push({ date: dt, order: 2, sourceType: 'SALES_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مبيعات نقدي/تحويل #${ret.invoiceNo ?? ret.id}`, debit: baseNet, credit: baseNet });
      }
    }
    for (const v of receipts) {
      if (filter.branchId && (v.branchId ?? 1) !== filter.branchId) continue;
      allLines.push({ date: formatDateIso(v.date), order: 3, sourceType: 'RECEIPT_VOUCHER', sourceId: v.id, documentNo: v.no, referenceNo: v.referenceNo ?? null, description: `سند قبض #${v.no}${v.note ? ` - ${v.note}` : ''}`, debit: 0, credit: roundMoney(v.baseAmount) });
    }
    for (const jl of manualJLines) {
      const je = jl.journalEntry;
      if (filter.branchId && (je.branchId ?? 1) !== filter.branchId) continue;
      allLines.push({ date: formatDateIso(je.date), order: 4, sourceType: je.sourceType ?? 'MANUAL', sourceId: je.sourceId ?? je.id, documentNo: je.entryNo ?? je.id, referenceNo: je.referenceNo ?? null, description: je.description ?? '', debit: roundMoney(jl.debit), credit: roundMoney(jl.credit) });
    }
  } else {
    const sup = await prisma.supplier.findUnique({ where: { id: partnerId } });
    if (!sup) throw new DomainError(404, 'المورد المحدد غير موجود');
    partnerNo = sup.no ?? sup.id;
    partnerName = sup.name;
    isTaxExempt = sup.isTaxExempt;

    const batchLines = await prisma.openingBalanceLine.findMany({
      where: { supplierId: partnerId, batch: { status: 'posted' } },
    });
    const postedBatchNet = roundMoney(batchLines.reduce((s, l) => s + Number(l.creditBase) - Number(l.debitBase), 0));
    const staticOpen = Number(sup.openingBalance ?? 0);
    const signedStatic = sup.balanceType === 'debit' ? -staticOpen : staticOpen;
    initialStaticOpening = roundMoney(signedStatic - postedBatchNet);

    const [purchases, rets, payments, manualJLines] = await Promise.all([
      prisma.invoicePurchase.findMany({ where: { supplierId: partnerId, status: 'posted' } }),
      prisma.purchaseReturn.findMany({ where: { supplierId: partnerId, status: 'posted' } }),
      prisma.paymentVoucher.findMany({ where: { supplierId: partnerId, status: { in: ['posted', 'reversed'] } } }),
      prisma.journalLine.findMany({
        where: {
          supplierId: partnerId,
          journalEntry: {
            status: { in: ['posted', 'reversed'] },
            sourceType: { in: ['MANUAL', 'OPENING_BALANCE', 'REVERSAL'] },
          },
        },
        include: { journalEntry: true },
      }),
    ]);

    for (const inv of purchases) {
      if (!matchesBranchDoc(filter.branchId, null, inv.branchId, inv.warehouseId, whById)) continue;
      const fx = Number(inv.exchangeRate ?? 1) || 1;
      const baseNet = Number(inv.baseNetAmount ?? 0) > 0 ? roundMoney(inv.baseNetAmount) : toBaseAmount(inv.netAmount, fx);
      const dt = formatDateIso(inv.date);
      if ((inv.paymentType ?? 'cash') === 'credit') {
        allLines.push({ date: dt, order: 1, sourceType: 'PURCHASE_INVOICE', sourceId: inv.id, documentNo: inv.invoiceNo ?? inv.id, referenceNo: null, description: `فاتورة مشتريات آجلة #${inv.invoiceNo ?? inv.id}`, debit: 0, credit: baseNet });
      } else {
        allLines.push({ date: dt, order: 1, sourceType: 'PURCHASE_INVOICE', sourceId: inv.id, documentNo: inv.invoiceNo ?? inv.id, referenceNo: null, description: `فاتورة مشتريات (${inv.paymentType === 'transfer' ? 'تحويل' : 'نقدي'}) #${inv.invoiceNo ?? inv.id}`, debit: baseNet, credit: baseNet });
      }
    }
    for (const ret of rets) {
      if (!matchesBranchDoc(filter.branchId, null, ret.branchId, ret.warehouseId, whById)) continue;
      const fx = Number(ret.exchangeRate ?? 1) || 1;
      const baseNet = Number(ret.baseNetAmount ?? 0) > 0 ? roundMoney(ret.baseNetAmount) : toBaseAmount(ret.netAmount, fx);
      const dt = formatDateIso(ret.date);
      if (ret.paymentType === 'credit') {
        allLines.push({ date: dt, order: 2, sourceType: 'PURCHASE_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مشتريات آجل #${ret.invoiceNo ?? ret.id}`, debit: baseNet, credit: 0 });
      } else {
        allLines.push({ date: dt, order: 2, sourceType: 'PURCHASE_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مشتريات نقدي/تحويل #${ret.invoiceNo ?? ret.id}`, debit: baseNet, credit: baseNet });
      }
    }
    for (const v of payments) {
      if (filter.branchId && (v.branchId ?? 1) !== filter.branchId) continue;
      allLines.push({ date: formatDateIso(v.date), order: 3, sourceType: 'PAYMENT_VOUCHER', sourceId: v.id, documentNo: v.no, referenceNo: v.referenceNo ?? null, description: `سند صرف #${v.no}${v.note ? ` - ${v.note}` : ''}`, debit: roundMoney(v.baseAmount), credit: 0 });
    }
    for (const jl of manualJLines) {
      const je = jl.journalEntry;
      if (filter.branchId && (je.branchId ?? 1) !== filter.branchId) continue;
      allLines.push({ date: formatDateIso(je.date), order: 4, sourceType: je.sourceType ?? 'MANUAL', sourceId: je.sourceId ?? je.id, documentNo: je.entryNo ?? je.id, referenceNo: je.referenceNo ?? null, description: je.description ?? '', debit: roundMoney(jl.debit), credit: roundMoney(jl.credit) });
    }
  }

  allLines.sort((a, b) => a.date.localeCompare(b.date) || a.order - b.order || a.sourceId - b.sourceId);

  let openingBalance = initialStaticOpening;
  for (const l of allLines) {
    if (filter.fromDate && l.date < filter.fromDate) {
      const delta = kind === 'customer' ? l.debit - l.credit : l.credit - l.debit;
      openingBalance = roundMoney(openingBalance + delta);
    }
  }

  let running = openingBalance;
  let totalDebit = 0;
  let totalCredit = 0;
  let totalInvoices = 0;
  let totalReceiptsOrPayments = 0;
  let totalReturns = 0;
  let totalAdjustments = 0;
  const outLines: any[] = [];

  for (const l of allLines) {
    if (filter.fromDate && l.date < filter.fromDate) continue;
    if (filter.toDate && l.date > filter.toDate) continue;
    totalDebit = roundMoney(totalDebit + l.debit);
    totalCredit = roundMoney(totalCredit + l.credit);
    const delta = kind === 'customer' ? roundMoney(l.debit - l.credit) : roundMoney(l.credit - l.debit);
    running = roundMoney(running + delta);
    if (l.sourceType === 'SALES_INVOICE') totalInvoices = roundMoney(totalInvoices + l.debit);
    else if (l.sourceType === 'PURCHASE_INVOICE') totalInvoices = roundMoney(totalInvoices + l.credit);
    else if (l.sourceType === 'SALES_RETURN') totalReturns = roundMoney(totalReturns + l.credit);
    else if (l.sourceType === 'PURCHASE_RETURN') totalReturns = roundMoney(totalReturns + l.debit);
    else if (l.sourceType === 'RECEIPT_VOUCHER') totalReceiptsOrPayments = roundMoney(totalReceiptsOrPayments + l.credit);
    else if (l.sourceType === 'PAYMENT_VOUCHER') totalReceiptsOrPayments = roundMoney(totalReceiptsOrPayments + l.debit);
    else totalAdjustments = roundMoney(totalAdjustments + delta);

    outLines.push({
      date: l.date,
      sourceType: l.sourceType,
      sourceId: l.sourceId,
      documentNo: l.documentNo,
      referenceNo: l.referenceNo,
      description: l.description,
      debit: l.debit,
      credit: l.credit,
      runningBalance: running,
    });
  }

  return {
    partnerType: kind,
    partnerId,
    partnerNo,
    partnerName,
    isTaxExempt,
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    openingBalance,
    totalInvoices,
    totalReceiptsOrPayments,
    totalReturns,
    totalAdjustments,
    totalDebit,
    totalCredit,
    closingBalance: running,
    lines: outLines,
  };
}

// ==================== 9. EXPENSE REPORT ====================

export async function getExpenseReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const targetStatus = filter.status && filter.status !== 'all' ? filter.status.toLowerCase() : null;
  const effectiveStatus = filter.status ? targetStatus : 'posted';

  const fetchWindow = async (fDate: string | null, tDate: string | null) => {
    const df: any = {};
    if (fDate) df.gte = toUtcDateOnly(fDate);
    if (tDate) df.lte = toUtcDateOnly(tDate);
    return prisma.expense.findMany({
      where: {
        ...(effectiveStatus ? { status: effectiveStatus } : {}),
        ...(fDate || tDate ? { date: df } : {}),
        ...(filter.branchId ? { branchId: filter.branchId } : {}),
        ...(filter.accountId ? { expenseAccountId: filter.accountId } : {}),
        ...(filter.paymentMethod ? { paymentMode: filter.paymentMethod.toUpperCase() } : {}),
        ...(filter.taxConfigId ? { taxConfigId: filter.taxConfigId } : {}),
      },
      include: { expenseAccount: true },
    });
  };

  const list = await fetchWindow(filter.fromDate, filter.toDate);
  const byCat = new Map<string, MutableGroupAcc>();
  const byAcc = new Map<string, MutableGroupAcc>();
  const byDate = new Map<string, MutableGroupAcc>();
  const byMode = new Map<string, MutableGroupAcc>();

  let totTaxable = 0;
  let totTax = 0;
  let totNet = 0;
  const rows: any[] = [];

  for (const e of list) {
    const accName = e.expenseAccount.name;
    const cat = e.categoryName?.trim() || accName || 'مصروفات عامة';
    if (filter.search) {
      const q = filter.search.toLowerCase();
      if (!String(e.no).includes(q) && !cat.toLowerCase().includes(q) && !(e.payeeName ?? '').toLowerCase().includes(q) && !(e.note ?? '').toLowerCase().includes(q) && !accName.toLowerCase().includes(q)) continue;
    }

    const dt = formatDateIso(e.date);
    const fx = Number(e.exchangeRate ?? 1) || 1;
    const taxableF = Number(e.taxableAmount ?? 0) > 0 || e.isTaxInclusive ? Number(e.taxableAmount) : Number(e.amount);
    const taxableB = toBaseAmount(taxableF, fx);
    const taxB = toBaseAmount(Number(e.taxAmount), fx);
    const netB = Number(e.baseNetAmount ?? 0) > 0 ? roundMoney(e.baseNetAmount) : toBaseAmount(Number(e.netAmount), fx);

    totTaxable = roundMoney(totTaxable + taxableB);
    totTax = roundMoney(totTax + taxB);
    totNet = roundMoney(totNet + netB);

    rows.push({
      id: e.id,
      no: e.no,
      date: dt,
      expenseAccountId: e.expenseAccountId,
      expenseAccountName: accName,
      categoryName: cat,
      payeeName: e.payeeName ?? null,
      paymentMode: e.paymentMode,
      branchId: e.branchId,
      status: e.status,
      taxableAmount: taxableB,
      taxAmount: taxB,
      netAmount: netB,
      note: e.note ?? null,
    });

    const getAcc = (m: Map<string, MutableGroupAcc>, k: string, label: string) => {
      let a = m.get(k);
      if (!a) {
        a = new MutableGroupAcc(k, label);
        m.set(k, a);
      }
      return a;
    };
    getAcc(byCat, cat, cat).add(1, 0, taxableB, 0, 0, taxB, netB, e.paymentMode === 'PAID' ? netB : 0, e.paymentMode === 'UNPAID' ? netB : 0);
    getAcc(byAcc, String(e.expenseAccountId), accName || cat).add(1, 0, taxableB, 0, 0, taxB, netB, 0, 0);
    getAcc(byDate, dt, dt).add(1, 0, taxableB, 0, 0, taxB, netB, 0, 0);
    getAcc(byMode, e.paymentMode, e.paymentMode === 'PAID' ? 'مدفوع مباشرة' : 'مستحق (غير مدفوع)').add(1, 0, taxableB, 0, 0, taxB, netB, 0, 0);
  }

  let comparisonTotalExpenses: number | null = null;
  let comparisonDifference: number | null = null;
  let comparisonPercentChange: number | null = null;
  if (filter.compareFromDate || filter.compareToDate) {
    const prevList = await fetchWindow(filter.compareFromDate, filter.compareToDate);
    const prevTot = roundMoney(
      prevList.reduce((s, e) => s + (Number(e.baseNetAmount ?? 0) > 0 ? Number(e.baseNetAmount) : toBaseAmount(Number(e.netAmount), Number(e.exchangeRate ?? 1) || 1)), 0)
    );
    const cmp = comparePeriodAmounts(totNet, prevTot);
    comparisonTotalExpenses = cmp.previous;
    comparisonDifference = cmp.difference;
    comparisonPercentChange = cmp.percentChange;
  }

  rows.sort((a, b) => (filter.sortDir === 'ASC' ? a.date.localeCompare(b.date) || a.id - b.id : b.date.localeCompare(a.date) || b.id - a.id));

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    compareFromDate: filter.compareFromDate,
    compareToDate: filter.compareToDate,
    totalCount: rows.length,
    totalAmountBeforeTax: totTaxable,
    totalTax: totTax,
    totalExpenses: totNet,
    comparisonTotalExpenses,
    comparisonDifference,
    comparisonPercentChange,
    byCategory: Array.from(byCat.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byAccount: Array.from(byAcc.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    byDate: Array.from(byDate.values()).sort((a, b) => b.key.localeCompare(a.key)).map((g) => g.toDto()),
    byPaymentMode: Array.from(byMode.values()).sort((a, b) => b.net - a.net).map((g) => g.toDto()),
    totalRows: rows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(rows, filter.page, filter.pageSize),
  };
}

// ==================== 10. INVENTORY REPORT ====================

export async function getInventoryReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { allowedIds } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const recon = await getInventoryReconciliationReport(filter.branchId);
  const expiryAlerts = await getExpiryAlertsDto(filter.branchId);

  const stockBalances = recon.rows.filter((r: any) => {
    if (allowedIds && !allowedIds.has(r.warehouseId)) return false;
    if (filter.productId && r.productId !== filter.productId) return false;
    if (filter.search) {
      const q = filter.search.toLowerCase();
      if (!r.productName.toLowerCase().includes(q) && !r.warehouseName.toLowerCase().includes(q)) return false;
    }
    return true;
  });

  const stocks = await prisma.productStock.findMany({
    where: {
      ...(filter.productId ? { productId: filter.productId } : {}),
      ...(allowedIds ? { warehouseId: { in: Array.from(allowedIds) } } : {}),
    },
    include: { product: true, warehouse: true, productUnits: true },
  });

  const lowStockItems = (
    await Promise.all(
      stocks
        .filter((st) => Number(st.quantity) <= Number(st.product.minStockLevel ?? 5))
        .map(async (st) => ({
          productId: st.productId,
          productNo: st.product.no ?? st.productId,
          productName: st.product.name,
          warehouseId: st.warehouseId,
          warehouseName: st.warehouse.name,
          currentQty: Number(st.quantity),
          minStockLevel: Number(st.product.minStockLevel ?? 5),
          deficitQty: Math.max(0, roundMoney(Number(st.product.minStockLevel ?? 5) - Number(st.quantity), 4)),
          avgCostBase: await effectiveAvgCostForStock(st),
        }))
    )
  ).sort((a, b) => b.deficitQty - a.deficitQty);

  const expiredBatches = expiryAlerts.expiredBatches.filter(
    (b: any) => (!allowedIds || allowedIds.has(b.warehouseId)) && (!filter.productId || b.productId === filter.productId)
  );
  const expiringSoonBatches = expiryAlerts.expiringSoonBatches.filter(
    (b: any) => (!allowedIds || allowedIds.has(b.warehouseId)) && (!filter.productId || b.productId === filter.productId)
  );

  const [movements, adjustments, countSessions, transfers] = await Promise.all([
    getStockMovementsFiltered(
      {
        productId: filter.productId ?? undefined,
        warehouseId: filter.warehouseId ?? undefined,
        fromDate: filter.fromDate ?? undefined,
        toDate: filter.toDate ?? undefined,
      },
      filter.branchId
    ),
    getAdjustmentsDto(filter.branchId),
    getCountSessionsDto(filter.branchId),
    getTransfersDto(filter.branchId),
  ]);

  const inRange = (dt: string) => (!filter.fromDate || dt >= filter.fromDate) && (!filter.toDate || dt <= filter.toDate);
  const filteredAdj = adjustments.filter((a: any) => inRange(a.date) && (!allowedIds || allowedIds.has(a.warehouseId)));
  const filteredCounts = countSessions.filter((c: any) => inRange(c.date) && (!allowedIds || allowedIds.has(c.warehouseId)));
  const filteredTransfers = transfers.filter(
    (t: any) => inRange(t.date) && (!allowedIds || allowedIds.has(t.fromWarehouseId) || allowedIds.has(t.toWarehouseId))
  );

  const totalValuation = roundMoney(stockBalances.reduce((s: number, r: any) => s + r.totalValue, 0));
  const totalQuantityBase = roundMoney(stockBalances.reduce((s: number, r: any) => s + r.quantityBase, 0), 4);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    warehouseId: filter.warehouseId,
    totalValuation,
    totalQuantityBase,
    inventoryGlBalance: recon.inventoryGlBalance,
    isGlReconciled: recon.isGlReconciled,
    glVariance: recon.glValuationVariance,
    lowStockCount: lowStockItems.length,
    expiredBatchesCount: expiredBatches.length,
    expiringSoonBatchesCount: expiringSoonBatches.length,
    adjustmentsCount: filteredAdj.length,
    stockCountsCount: filteredCounts.length,
    transfersCount: filteredTransfers.length,
    stockBalances,
    lowStockItems,
    expiredBatches,
    expiringSoonBatches,
    recentMovements: movements.slice(0, 200),
    adjustments: filteredAdj,
    countSessions: filteredCounts,
    transfers: filteredTransfers,
  };
}

// ==================== 11. TAX REPORT & 4-WAY RECONCILIATION ====================

export async function getTaxReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [taxConfigs, sales, sRets, purchs, pRets, exps] = await Promise.all([
    prisma.taxConfig.findMany(),
    prisma.invoiceSales.findMany({
      where: {
        status: 'posted',
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.customerId ? { customerId: filter.customerId } : {}),
      },
      include: { customer: true, items: true },
    }),
    prisma.salesReturn.findMany({
      where: {
        status: 'posted',
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.customerId ? { customerId: filter.customerId } : {}),
      },
      include: { customer: true, items: true },
    }),
    prisma.invoicePurchase.findMany({
      where: {
        status: 'posted',
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.supplierId ? { supplierId: filter.supplierId } : {}),
      },
      include: { supplier: true, items: true },
    }),
    prisma.purchaseReturn.findMany({
      where: {
        status: 'posted',
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
        ...(filter.supplierId ? { supplierId: filter.supplierId } : {}),
      },
      include: { supplier: true, items: true },
    }),
    filter.customerId || filter.supplierId
      ? Promise.resolve([])
      : prisma.expense.findMany({
          where: {
            status: 'posted',
            ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
            ...(filter.branchId ? { branchId: filter.branchId } : {}),
          },
        }),
  ]);

  const tcById = new Map(taxConfigs.map((t) => [t.id, t]));
  const byRate = new Map<string, { taxCode: string; taxName: string; taxType: string; taxRate: number; count: number; salesTaxable: number; outputTax: number; purchTaxable: number; inputTax: number }>();
  const byPeriod = new Map<string, { periodLabel: string; salesTaxable: number; outputTax: number; purchTaxable: number; inputTax: number }>();
  const docRows: any[] = [];

  const addBreakdown = (
    dateStr: string,
    code: string,
    name: string,
    type: string,
    rate: number,
    sTaxable: number,
    outTax: number,
    pTaxable: number,
    inTax: number,
    incDoc: boolean
  ) => {
    const rk = `${code}|${roundMoney(rate, 4)}|${type}`;
    const r = byRate.get(rk) ?? { taxCode: code, taxName: name, taxType: type, taxRate: rate, count: 0, salesTaxable: 0, outputTax: 0, purchTaxable: 0, inputTax: 0 };
    if (incDoc) r.count++;
    r.salesTaxable = roundMoney(r.salesTaxable + sTaxable);
    r.outputTax = roundMoney(r.outputTax + outTax);
    r.purchTaxable = roundMoney(r.purchTaxable + pTaxable);
    r.inputTax = roundMoney(r.inputTax + inTax);
    byRate.set(rk, r);

    const pk = dateStr.slice(0, 7) || 'غير محدد';
    const p = byPeriod.get(pk) ?? { periodLabel: pk, salesTaxable: 0, outputTax: 0, purchTaxable: 0, inputTax: 0 };
    p.salesTaxable = roundMoney(p.salesTaxable + sTaxable);
    p.outputTax = roundMoney(p.outputTax + outTax);
    p.purchTaxable = roundMoney(p.purchTaxable + pTaxable);
    p.inputTax = roundMoney(p.inputTax + inTax);
    byPeriod.set(pk, p);
  };

  let salesTaxableTot = 0;
  let salesRetTaxableTot = 0;
  let taxCollectedGross = 0;
  let salesRetTaxReduction = 0;
  let purchTaxableTot = 0;
  let purchRetTaxableTot = 0;
  let expenseTaxableTot = 0;
  let purchInputTaxGross = 0;
  let purchRetTaxReduction = 0;
  let expenseInputTax = 0;
  let exemptSalesTot = 0;
  let zeroSalesTot = 0;
  let exemptPurchTot = 0;
  let zeroPurchTot = 0;

  for (const inv of sales) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) continue;
    const fx = Number(inv.exchangeRate ?? 1) || 1;
    const dt = formatDateIso(inv.date);
    const taxableB = toBaseAmount(effectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive), fx);
    const taxB = toBaseAmount(inv.taxAmount, fx);
    const netB = Number(inv.baseNetAmount ?? 0) > 0 ? roundMoney(inv.baseNetAmount) : toBaseAmount(inv.netAmount, fx);
    const rate = Number(inv.taxRate ?? 0.15);
    const tCode = inv.taxCode || (inv.isTaxExempt ? 'EXEMPT' : rate === 0 ? 'ZERO' : 'VAT15');
    const tType = inv.taxType || (inv.isTaxExempt ? 'EXEMPT' : rate === 0 ? 'ZERO_RATED' : 'VAT');

    salesTaxableTot = roundMoney(salesTaxableTot + taxableB);
    taxCollectedGross = roundMoney(taxCollectedGross + taxB);

    if (inv.items.some((i) => Number(i.taxableAmount ?? 0) > 0 || Number(i.taxAmount ?? 0) > 0 || i.isTaxExempt)) {
      const seen = new Set<string>();
      for (const it of inv.items) {
        const lt = toBaseAmount(Number(it.taxableAmount ?? 0) > 0 || it.isTaxInclusive ? Number(it.taxableAmount) : Math.max(0, Number(it.quantity) * Number(it.price) - Number(it.discount)), fx);
        const lTax = toBaseAmount(Number(it.taxAmount ?? 0), fx);
        const lRate = Number(it.taxRate ?? rate);
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? inv.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptSalesTot = roundMoney(exemptSalesTot + lt);
        else if (lType === 'ZERO_RATED' || lRate === 0) zeroSalesTot = roundMoney(zeroSalesTot + lt);
        addBreakdown(dt, lCode, lName, lType, lRate, lt, lTax, 0, 0, !seen.has(lCode));
        seen.add(lCode);
      }
    } else {
      if (inv.isTaxExempt || tType === 'EXEMPT') exemptSalesTot = roundMoney(exemptSalesTot + taxableB);
      else if (tType === 'ZERO_RATED' || rate === 0) zeroSalesTot = roundMoney(zeroSalesTot + taxableB);
      addBreakdown(dt, tCode, inv.taxName || tCode, tType, rate, taxableB, taxB, 0, 0, true);
    }

    docRows.push({
      sourceType: 'SALES_INVOICE',
      sourceId: inv.id,
      documentNo: inv.no ?? inv.id,
      date: dt,
      partnerOrPayee: inv.customer?.name ?? 'عميل نقدي',
      taxCode: tCode,
      taxType: tType,
      taxRate: rate,
      isTaxInclusive: inv.isTaxInclusive,
      isTaxExempt: inv.isTaxExempt,
      taxableAmount: taxableB,
      taxAmount: taxB,
      netAmount: netB,
      taxDirection: inv.isTaxExempt ? 'EXEMPT' : taxB === 0 ? 'ZERO' : 'OUTPUT',
    });
  }

  for (const ret of sRets) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, ret.branchId, ret.warehouseId, whById)) continue;
    const fx = Number(ret.exchangeRate ?? 1) || 1;
    const dt = formatDateIso(ret.date);
    const taxableB = toBaseAmount(Number(ret.taxableAmount ?? 0) > 0 || ret.isTaxInclusive ? Number(ret.taxableAmount) : Number(ret.total), fx);
    const taxB = toBaseAmount(ret.taxAmount, fx);
    const netB = Number(ret.baseNetAmount ?? 0) > 0 ? roundMoney(ret.baseNetAmount) : toBaseAmount(ret.netAmount, fx);
    const rate = Number(ret.taxRate ?? 0.15);
    const tCode = ret.taxCode || 'VAT15';
    const tType = ret.taxType || 'VAT';

    salesRetTaxableTot = roundMoney(salesRetTaxableTot + taxableB);
    salesRetTaxReduction = roundMoney(salesRetTaxReduction + taxB);
    addBreakdown(dt, tCode, ret.taxName || tCode, tType, rate, -taxableB, -taxB, 0, 0, true);

    docRows.push({
      sourceType: 'SALES_RETURN',
      sourceId: ret.id,
      documentNo: ret.invoiceNo ?? ret.id,
      date: dt,
      partnerOrPayee: ret.customer?.name ?? '',
      taxCode: tCode,
      taxType: tType,
      taxRate: rate,
      isTaxInclusive: ret.isTaxInclusive,
      isTaxExempt: ret.isTaxExempt,
      taxableAmount: -taxableB,
      taxAmount: -taxB,
      netAmount: -netB,
      taxDirection: 'OUTPUT',
    });
  }

  for (const inv of purchs) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) continue;
    const fx = Number(inv.exchangeRate ?? 1) || 1;
    const dt = formatDateIso(inv.date);
    const taxableB = toBaseAmount(effectiveTaxableForeign(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive), fx);
    const taxB = toBaseAmount(inv.taxAmount, fx);
    const netB = Number(inv.baseNetAmount ?? 0) > 0 ? roundMoney(inv.baseNetAmount) : toBaseAmount(inv.netAmount, fx);
    const rate = Number(inv.taxRate ?? 0.15);
    const tCode = inv.taxCode || 'VAT15';
    const tType = inv.taxType || 'VAT';

    purchTaxableTot = roundMoney(purchTaxableTot + taxableB);
    purchInputTaxGross = roundMoney(purchInputTaxGross + taxB);

    if (inv.items.some((i) => Number(i.taxableAmount ?? 0) > 0 || Number(i.taxAmount ?? 0) > 0 || i.isTaxExempt)) {
      const seen = new Set<string>();
      for (const it of inv.items) {
        const lt = toBaseAmount(Number(it.taxableAmount ?? 0) > 0 || it.isTaxInclusive ? Number(it.taxableAmount) : Math.max(0, Number(it.quantity) * Number(it.price) - Number(it.discount)), fx);
        const lTax = toBaseAmount(Number(it.taxAmount ?? 0), fx);
        const lRate = Number(it.taxRate ?? rate);
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? inv.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptPurchTot = roundMoney(exemptPurchTot + lt);
        else if (lType === 'ZERO_RATED' || lRate === 0) zeroPurchTot = roundMoney(zeroPurchTot + lt);
        addBreakdown(dt, lCode, lName, lType, lRate, 0, 0, lt, lTax, !seen.has(lCode));
        seen.add(lCode);
      }
    } else {
      if (inv.isTaxExempt || tType === 'EXEMPT') exemptPurchTot = roundMoney(exemptPurchTot + taxableB);
      else if (tType === 'ZERO_RATED' || rate === 0) zeroPurchTot = roundMoney(zeroPurchTot + taxableB);
      addBreakdown(dt, tCode, inv.taxName || tCode, tType, rate, 0, 0, taxableB, taxB, true);
    }

    docRows.push({
      sourceType: 'PURCHASE_INVOICE',
      sourceId: inv.id,
      documentNo: inv.invoiceNo ?? inv.id,
      date: dt,
      partnerOrPayee: inv.supplier?.name ?? '',
      taxCode: tCode,
      taxType: tType,
      taxRate: rate,
      isTaxInclusive: inv.isTaxInclusive,
      isTaxExempt: inv.isTaxExempt,
      taxableAmount: taxableB,
      taxAmount: taxB,
      netAmount: netB,
      taxDirection: inv.isTaxExempt ? 'EXEMPT' : taxB === 0 ? 'ZERO' : 'INPUT',
    });
  }

  for (const ret of pRets) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, ret.branchId, ret.warehouseId, whById)) continue;
    const fx = Number(ret.exchangeRate ?? 1) || 1;
    const dt = formatDateIso(ret.date);
    const taxableB = toBaseAmount(Number(ret.taxableAmount ?? 0) > 0 || ret.isTaxInclusive ? Number(ret.taxableAmount) : Number(ret.total), fx);
    const taxB = toBaseAmount(ret.taxAmount, fx);
    const netB = Number(ret.baseNetAmount ?? 0) > 0 ? roundMoney(ret.baseNetAmount) : toBaseAmount(ret.netAmount, fx);
    const rate = Number(ret.taxRate ?? 0.15);
    const tCode = ret.taxCode || 'VAT15';
    const tType = ret.taxType || 'VAT';

    purchRetTaxableTot = roundMoney(purchRetTaxableTot + taxableB);
    purchRetTaxReduction = roundMoney(purchRetTaxReduction + taxB);
    addBreakdown(dt, tCode, ret.taxName || tCode, tType, rate, 0, 0, -taxableB, -taxB, true);

    docRows.push({
      sourceType: 'PURCHASE_RETURN',
      sourceId: ret.id,
      documentNo: ret.invoiceNo ?? ret.id,
      date: dt,
      partnerOrPayee: ret.supplier?.name ?? '',
      taxCode: tCode,
      taxType: tType,
      taxRate: rate,
      isTaxInclusive: ret.isTaxInclusive,
      isTaxExempt: ret.isTaxExempt,
      taxableAmount: -taxableB,
      taxAmount: -taxB,
      netAmount: -netB,
      taxDirection: 'INPUT',
    });
  }

  for (const exp of exps) {
    const fx = Number(exp.exchangeRate ?? 1) || 1;
    const dt = formatDateIso(exp.date);
    const taxableB = toBaseAmount(Number(exp.taxableAmount ?? 0) > 0 || exp.isTaxInclusive ? Number(exp.taxableAmount) : Number(exp.amount), fx);
    const taxB = toBaseAmount(Number(exp.taxAmount), fx);
    const netB = Number(exp.baseNetAmount ?? 0) > 0 ? roundMoney(exp.baseNetAmount) : toBaseAmount(Number(exp.netAmount), fx);
    const rate = Number(exp.taxRate ?? 0);
    const tCode = exp.taxCode || (taxB > 0 ? 'VAT15' : 'ZERO');
    const tType = exp.taxType || (taxB > 0 ? 'VAT' : 'ZERO_RATED');

    expenseTaxableTot = roundMoney(expenseTaxableTot + taxableB);
    expenseInputTax = roundMoney(expenseInputTax + taxB);
    if (exp.isTaxExempt || tType === 'EXEMPT') exemptPurchTot = roundMoney(exemptPurchTot + taxableB);
    else if (tType === 'ZERO_RATED' || rate === 0) zeroPurchTot = roundMoney(zeroPurchTot + taxableB);

    addBreakdown(dt, tCode, exp.taxName || tCode, tType, rate, 0, 0, taxableB, taxB, true);

    docRows.push({
      sourceType: 'EXPENSE',
      sourceId: exp.id,
      documentNo: exp.no,
      date: dt,
      partnerOrPayee: exp.payeeName || exp.categoryName,
      taxCode: tCode,
      taxType: tType,
      taxRate: rate,
      isTaxInclusive: exp.isTaxInclusive,
      isTaxExempt: exp.isTaxExempt,
      taxableAmount: taxableB,
      taxAmount: taxB,
      netAmount: netB,
      taxDirection: exp.isTaxExempt ? 'EXEMPT' : taxB === 0 ? 'ZERO' : 'INPUT',
    });
  }

  // Manual tax adjustments on tax GL accounts
  const sysOutMap = await prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_OUTPUT } });
  const sysInMap = await prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_INPUT } });
  const outAccIds = new Set<number>([...(sysOutMap ? [sysOutMap.accountId] : []), ...taxConfigs.map((t) => t.salesAccountId).filter((x): x is number => x !== null)]);
  const inAccIds = new Set<number>([...(sysInMap ? [sysInMap.accountId] : []), ...taxConfigs.map((t) => t.purchaseAccountId).filter((x): x is number => x !== null)]);

  const excludedTaxSources = new Set([
    'INVOICE_SALES', 'SALES_INVOICE', 'SALES_RETURN',
    'INVOICE_PURCHASE', 'PURCHASE_INVOICE', 'PURCHASE_RETURN', 'EXPENSE',
  ]);
  const manualLines = await prisma.journalLine.findMany({
    where: {
      accountId: { in: Array.from(new Set([...outAccIds, ...inAccIds])) },
      ...(filter.branchId ? { OR: [{ branchId: filter.branchId }, { journalEntry: { branchId: filter.branchId } }] } : {}),
      journalEntry: {
        status: { in: ['posted', 'reversed'] },
        sourceType: { notIn: Array.from(excludedTaxSources) },
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
      },
    },
    select: {
      accountId: true,
      debit: true,
      credit: true,
      journalEntry: { select: { sourceType: true, reversalOfId: true } },
    },
  });

  const revOrigIds = Array.from(
    new Set(
      manualLines
        .filter((ml) => ml.journalEntry.sourceType === 'REVERSAL' && ml.journalEntry.reversalOfId != null)
        .map((ml) => ml.journalEntry.reversalOfId as number),
    ),
  );
  const revOrigSourceById = new Map<number, string>();
  if (revOrigIds.length > 0) {
    const origJes = await prisma.journalEntry.findMany({
      where: { id: { in: revOrigIds } },
      select: { id: true, sourceType: true },
    });
    for (const o of origJes) revOrigSourceById.set(o.id, o.sourceType ?? '');
  }

  let manualTaxAdjustments = 0;
  for (const ml of manualLines) {
    if (
      ml.journalEntry.sourceType === 'REVERSAL' &&
      ml.journalEntry.reversalOfId != null &&
      excludedTaxSources.has(revOrigSourceById.get(ml.journalEntry.reversalOfId) ?? '')
    ) {
      continue;
    }
    if (outAccIds.has(ml.accountId) && !inAccIds.has(ml.accountId)) {
      manualTaxAdjustments = roundMoney(manualTaxAdjustments + (Number(ml.credit) - Number(ml.debit)));
    } else if (inAccIds.has(ml.accountId) && !outAccIds.has(ml.accountId)) {
      manualTaxAdjustments = roundMoney(manualTaxAdjustments - (Number(ml.debit) - Number(ml.credit)));
    }
  }

  const netSalesTaxableAmount = roundMoney(salesTaxableTot - salesRetTaxableTot);
  const netOutputTax = roundMoney(taxCollectedGross - salesRetTaxReduction);
  const netInputTaxableAmount = roundMoney(purchTaxableTot - purchRetTaxableTot + expenseTaxableTot);
  const netRecoverableInputTax = roundMoney(purchInputTaxGross - purchRetTaxReduction + expenseInputTax);
  const netTaxPayable = roundMoney(netOutputTax - netRecoverableInputTax + manualTaxAdjustments);

  const filteredDocs = docRows
    .filter((r) => {
      if (filter.search) {
        const q = filter.search.toLowerCase();
        if (!r.partnerOrPayee.toLowerCase().includes(q) && !String(r.documentNo).includes(q) && !r.taxCode.toLowerCase().includes(q)) return false;
      }
      if (filter.taxConfigId && tcById.get(filter.taxConfigId)?.code !== r.taxCode) return false;
      return true;
    })
    .sort((a, b) => b.date.localeCompare(a.date) || b.documentNo - a.documentNo);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    salesTaxableAmount: salesTaxableTot,
    salesReturnsTaxableAmount: salesRetTaxableTot,
    netSalesTaxableAmount,
    taxCollectedGross,
    salesReturnTaxReduction: salesRetTaxReduction,
    netOutputTax,
    purchaseTaxableAmount: purchTaxableTot,
    purchaseReturnsTaxableAmount: purchRetTaxableTot,
    expenseTaxableAmount: expenseTaxableTot,
    netInputTaxableAmount,
    purchaseInputTaxGross: purchInputTaxGross,
    purchaseReturnTaxReduction: purchRetTaxReduction,
    expenseInputTax,
    netRecoverableInputTax,
    netTaxPayable,
    exemptSalesTotal: exemptSalesTot,
    zeroRatedSalesTotal: zeroSalesTot,
    exemptPurchasesTotal: exemptPurchTot,
    zeroRatedPurchasesTotal: zeroPurchTot,
    manualTaxAdjustments,
    byRate: Array.from(byRate.values())
      .map((r) => ({
        taxCode: r.taxCode,
        taxName: r.taxName,
        taxType: r.taxType,
        taxRate: r.taxRate,
        documentCount: r.count,
        salesTaxableAmount: r.salesTaxable,
        outputTaxAmount: r.outputTax,
        purchaseTaxableAmount: r.purchTaxable,
        inputTaxAmount: r.inputTax,
        netTaxAmount: roundMoney(r.outputTax - r.inputTax),
      }))
      .sort((a, b) => b.taxRate - a.taxRate),
    byPeriod: Array.from(byPeriod.values())
      .map((p) => ({
        periodLabel: p.periodLabel,
        salesTaxable: p.salesTaxable,
        outputTax: p.outputTax,
        purchaseTaxable: p.purchTaxable,
        inputTax: p.inputTax,
        netTaxPayable: roundMoney(p.outputTax - p.inputTax),
      }))
      .sort((a, b) => a.periodLabel.localeCompare(b.periodLabel)),
    totalRows: filteredDocs.length,
    page: filter.page,
    pageSize: filter.pageSize,
    documents: paginate(filteredDocs, filter.page, filter.pageSize),
  };
}

export async function getTaxReconciliationReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const taxReport = await getTaxReport({ ...filter, page: 1, pageSize: 500 });

  const [taxConfigs, sysOutMap, sysInMap, allAccounts] = await Promise.all([
    prisma.taxConfig.findMany(),
    prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_OUTPUT } }),
    prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_INPUT } }),
    prisma.account.findMany(),
  ]);
  const accById = new Map(allAccounts.map((a) => [a.id, a]));
  const defaultOutId = sysOutMap?.accountId ?? allAccounts.find((a) => a.code === '6101')?.id ?? null;
  const defaultInId = sysInMap?.accountId ?? allAccounts.find((a) => a.code === '6102')?.id ?? null;

  const outAccIds = new Set<number>([...(defaultOutId ? [defaultOutId] : []), ...taxConfigs.map((t) => t.salesAccountId).filter((x): x is number => x !== null)]);
  const inAccIds = new Set<number>([...(defaultInId ? [defaultInId] : []), ...taxConfigs.map((t) => t.purchaseAccountId).filter((x): x is number => x !== null)]);
  const allTaxAccIds = Array.from(new Set([...outAccIds, ...inAccIds]));

  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [sales, sRets, purchs, pRets, exps, periodJes] = await Promise.all([
    prisma.invoiceSales.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) }, include: { items: true } }),
    prisma.salesReturn.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) } }),
    prisma.invoicePurchase.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) }, include: { items: true } }),
    prisma.purchaseReturn.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) } }),
    prisma.expense.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}), ...(filter.branchId ? { branchId: filter.branchId } : {}) } }),
    prisma.journalEntry.findMany({
      where: {
        status: { in: ['posted', 'reversed'] },
        ...(filter.branchId ? { branchId: filter.branchId } : {}),
        ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
      },
      include: { lines: true },
    }),
  ]);

  const snapByAcc = new Map<number, number>();
  const addSnap = (accId: number | null, amt: number) => {
    if (!accId || isZeroMoney(amt)) return;
    snapByAcc.set(accId, roundMoney((snapByAcc.get(accId) ?? 0) + amt));
  };

  const jeBySrc = new Map<string, typeof periodJes[number]>();
  for (const je of periodJes) {
    if (je.sourceType && je.sourceId) jeBySrc.set(`${je.sourceType}:${je.sourceId}`, je);
  }

  const discrepancies: any[] = [];

  for (const inv of sales) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) continue;
    const fx = Number(inv.exchangeRate ?? 1) || 1;
    const baseTax = toBaseAmount(inv.taxAmount, fx);
    if (inv.items.some((i) => Number(i.taxAmount ?? 0) > 0)) {
      let sumLt = 0;
      for (const it of inv.items) {
        const lt = toBaseAmount(Number(it.taxAmount ?? 0), fx);
        sumLt = roundMoney(sumLt + lt);
        const accId = (await resolveTaxAccountId(it.taxConfigId ?? inv.taxConfigId, true)) ?? defaultOutId;
        addSnap(accId, lt);
      }
      const d = roundMoney(baseTax - sumLt);
      if (!isZeroMoney(d)) addSnap((await resolveTaxAccountId(inv.taxConfigId, true)) ?? defaultOutId, d);
    } else {
      addSnap((await resolveTaxAccountId(inv.taxConfigId, true)) ?? defaultOutId, baseTax);
    }
    const je = jeBySrc.get(`INVOICE_SALES:${inv.id}`) ?? jeBySrc.get(`SALES_INVOICE:${inv.id}`);
    const jeTax = roundMoney((je?.lines ?? []).filter((l) => outAccIds.has(l.accountId)).reduce((s, l) => s + Number(l.credit) - Number(l.debit), 0));
    if (!isZeroMoney(baseTax - jeTax)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'SALES_INVOICE',
        sourceId: inv.id,
        documentNo: inv.no ?? inv.id,
        date: formatDateIso(inv.date),
        description: `اختلاف ضريبة المخرجات بين فاتورة المبيعات #${inv.no ?? inv.id} والقيد المحاسبي`,
        expectedAmount: baseTax,
        recordedAmount: jeTax,
        difference: roundMoney(baseTax - jeTax),
      });
    }
  }

  for (const ret of sRets) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, ret.branchId, ret.warehouseId, whById)) continue;
    const baseTax = toBaseAmount(ret.taxAmount, Number(ret.exchangeRate ?? 1) || 1);
    addSnap((await resolveTaxAccountId(ret.taxConfigId, true)) ?? defaultOutId, -baseTax);
    const je = jeBySrc.get(`SALES_RETURN:${ret.id}`);
    const jeTax = roundMoney((je?.lines ?? []).filter((l) => outAccIds.has(l.accountId)).reduce((s, l) => s + Number(l.debit) - Number(l.credit), 0));
    if (!isZeroMoney(baseTax - jeTax)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'SALES_RETURN',
        sourceId: ret.id,
        documentNo: ret.invoiceNo ?? ret.id,
        date: formatDateIso(ret.date),
        description: `اختلاف ضريبة مردود المبيعات #${ret.invoiceNo ?? ret.id} مع القيد المحاسبي`,
        expectedAmount: baseTax,
        recordedAmount: jeTax,
        difference: roundMoney(baseTax - jeTax),
      });
    }
  }

  for (const inv of purchs) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) continue;
    const fx = Number(inv.exchangeRate ?? 1) || 1;
    const baseTax = toBaseAmount(inv.taxAmount, fx);
    if (inv.items.some((i) => Number(i.taxAmount ?? 0) > 0)) {
      let sumLt = 0;
      for (const it of inv.items) {
        const lt = toBaseAmount(Number(it.taxAmount ?? 0), fx);
        sumLt = roundMoney(sumLt + lt);
        const accId = (await resolveTaxAccountId(it.taxConfigId ?? inv.taxConfigId, false)) ?? defaultInId;
        addSnap(accId, lt);
      }
      const d = roundMoney(baseTax - sumLt);
      if (!isZeroMoney(d)) addSnap((await resolveTaxAccountId(inv.taxConfigId, false)) ?? defaultInId, d);
    } else {
      addSnap((await resolveTaxAccountId(inv.taxConfigId, false)) ?? defaultInId, baseTax);
    }
    const je = jeBySrc.get(`INVOICE_PURCHASE:${inv.id}`) ?? jeBySrc.get(`PURCHASE_INVOICE:${inv.id}`);
    const jeTax = roundMoney((je?.lines ?? []).filter((l) => inAccIds.has(l.accountId)).reduce((s, l) => s + Number(l.debit) - Number(l.credit), 0));
    if (!isZeroMoney(baseTax - jeTax)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'PURCHASE_INVOICE',
        sourceId: inv.id,
        documentNo: inv.invoiceNo ?? inv.id,
        date: formatDateIso(inv.date),
        description: `اختلاف ضريبة المدخلات بين فاتورة المشتريات #${inv.invoiceNo ?? inv.id} والقيد المحاسبي`,
        expectedAmount: baseTax,
        recordedAmount: jeTax,
        difference: roundMoney(baseTax - jeTax),
      });
    }
  }

  for (const ret of pRets) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, ret.branchId, ret.warehouseId, whById)) continue;
    const baseTax = toBaseAmount(ret.taxAmount, Number(ret.exchangeRate ?? 1) || 1);
    addSnap((await resolveTaxAccountId(ret.taxConfigId, false)) ?? defaultInId, -baseTax);
    const je = jeBySrc.get(`PURCHASE_RETURN:${ret.id}`);
    const jeTax = roundMoney((je?.lines ?? []).filter((l) => inAccIds.has(l.accountId)).reduce((s, l) => s + Number(l.credit) - Number(l.debit), 0));
    if (!isZeroMoney(baseTax - jeTax)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'PURCHASE_RETURN',
        sourceId: ret.id,
        documentNo: ret.invoiceNo ?? ret.id,
        date: formatDateIso(ret.date),
        description: `اختلاف ضريبة مردود المشتريات #${ret.invoiceNo ?? ret.id} مع القيد المحاسبي`,
        expectedAmount: baseTax,
        recordedAmount: jeTax,
        difference: roundMoney(baseTax - jeTax),
      });
    }
  }

  for (const exp of exps) {
    const baseTax = toBaseAmount(Number(exp.taxAmount), Number(exp.exchangeRate ?? 1) || 1);
    addSnap((await resolveTaxAccountId(exp.taxConfigId, false)) ?? defaultInId, baseTax);
    const je = exp.journalEntryId ? periodJes.find((j) => j.id === exp.journalEntryId) : undefined;
    const jeTax = roundMoney((je?.lines ?? []).filter((l) => inAccIds.has(l.accountId)).reduce((s, l) => s + Number(l.debit) - Number(l.credit), 0));
    if (!isZeroMoney(baseTax - jeTax)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'EXPENSE',
        sourceId: exp.id,
        documentNo: exp.no,
        date: formatDateIso(exp.date),
        description: `اختلاف ضريبة المدخلات في المصروف #${exp.no} مع القيد المحاسبي`,
        expectedAmount: baseTax,
        recordedAmount: jeTax,
        difference: roundMoney(baseTax - jeTax),
      });
    }
  }

  const taxIdSet = new Set(allTaxAccIds);
  for (const je of periodJes) {
    const tLines = je.lines.filter((l) => taxIdSet.has(l.accountId));
    if (tLines.length > 0 && !['INVOICE_SALES', 'SALES_INVOICE', 'SALES_RETURN', 'INVOICE_PURCHASE', 'PURCHASE_INVOICE', 'PURCHASE_RETURN', 'EXPENSE', 'REVERSAL'].includes(je.sourceType ?? '')) {
      const amt = roundMoney(tLines.reduce((s, l) => s + Number(l.debit) + Number(l.credit), 0));
      discrepancies.push({
        severity: 'WARNING',
        sourceType: je.sourceType ?? 'MANUAL',
        sourceId: je.id,
        documentNo: je.entryNo ?? je.id,
        date: formatDateIso(je.date),
        description: `قيد يدوي/تسوية يؤثر على حساب الضريبة (${je.description ?? ''})`,
        expectedAmount: 0,
        recordedAmount: amt,
        difference: amt,
      });
    }
  }

  const allJeLines = periodJes.flatMap((j) => j.lines);
  const accountChecks: any[] = [];
  let outSnapTot = 0;
  let outJeTot = 0;
  let outGlTot = 0;
  let inSnapTot = 0;
  let inJeTot = 0;
  let inGlTot = 0;

  for (const accId of allTaxAccIds) {
    const acc = accById.get(accId);
    if (!acc) continue;
    const isOutput = outAccIds.has(accId) && !inAccIds.has(accId);
    const snapVal = snapByAcc.get(accId) ?? 0;
    const pLines = allJeLines.filter((l) => l.accountId === accId);
    const jeSigned = roundMoney(
      acc.normalBalance === 'CREDIT'
        ? pLines.reduce((s, l) => s + Number(l.credit) - Number(l.debit), 0)
        : pLines.reduce((s, l) => s + Number(l.debit) - Number(l.credit), 0)
    );
    const glSigned = jeSigned;
    const reportSide = isOutput && accId === defaultOutId ? taxReport.netOutputTax : !isOutput && accId === defaultInId ? taxReport.netRecoverableInputTax : snapVal;

    if (isOutput) {
      outSnapTot = roundMoney(outSnapTot + snapVal);
      outJeTot = roundMoney(outJeTot + jeSigned);
      outGlTot = roundMoney(outGlTot + glSigned);
    } else {
      inSnapTot = roundMoney(inSnapTot + snapVal);
      inJeTot = roundMoney(inJeTot + jeSigned);
      inGlTot = roundMoney(inGlTot + glSigned);
    }
    const sVsJ = roundMoney(snapVal - jeSigned);
    const jVsG = roundMoney(jeSigned - glSigned);
    const gVsR = roundMoney(glSigned - reportSide);
    accountChecks.push({
      accountId: acc.id,
      accountCode: acc.code,
      accountName: acc.name,
      normalBalance: acc.normalBalance,
      invoiceSnapshotTotal: snapVal,
      journalTaxLinesTotal: jeSigned,
      glLedgerBalance: glSigned,
      reportTaxTotal: reportSide,
      invoiceVsJournalDiff: sVsJ,
      journalVsGlDiff: jVsG,
      glVsReportDiff: gVsR,
      isReconciled: isZeroMoney(sVsJ) && isZeroMoney(jVsG) && isZeroMoney(gVsR),
    });
  }

  const netSnapPayable = roundMoney(outSnapTot - inSnapTot);
  const netJePayable = roundMoney(outJeTot - inJeTot);
  const netGlPayable = roundMoney(outGlTot - inGlTot);
  const netRepPayable = taxReport.netTaxPayable;

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    outputTaxSnapshotTotal: outSnapTot,
    outputTaxJournalTotal: outJeTot,
    outputTaxGlBalance: outGlTot,
    outputTaxReportTotal: taxReport.netOutputTax,
    inputTaxSnapshotTotal: inSnapTot,
    inputTaxJournalTotal: inJeTot,
    inputTaxGlBalance: inGlTot,
    inputTaxReportTotal: taxReport.netRecoverableInputTax,
    netSnapshotPayable: netSnapPayable,
    netJournalPayable: netJePayable,
    netGlPayable: netGlPayable,
    netReportPayable: netRepPayable,
    isFullyReconciled:
      discrepancies.every((d) => d.severity !== 'ERROR') &&
      isZeroMoney(netSnapPayable - netJePayable) &&
      isZeroMoney(netJePayable - netGlPayable) &&
      isZeroMoney(netGlPayable - netRepPayable),
    accountChecks,
    discrepancies,
  };
}

// ==================== 12. DASHBOARD SUMMARY ====================

export async function getDashboardSummary(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [salesAll, purchAll, sRetAll, pRetAll, expsAll, customers, suppliers, productsCount] = await Promise.all([
    prisma.invoiceSales.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) } }),
    prisma.invoicePurchase.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) } }),
    prisma.salesReturn.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) } }),
    prisma.purchaseReturn.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) } }),
    prisma.expense.findMany({ where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}), ...(filter.branchId ? { branchId: filter.branchId } : {}) } }),
    prisma.customer.findMany(),
    prisma.supplier.findMany(),
    prisma.product.count(),
  ]);

  const sales = salesAll.filter((s) => matchesBranchDoc(filter.branchId, filter.warehouseId, s.branchId, s.warehouseId, whById));
  const purchs = purchAll.filter((p) => matchesBranchDoc(filter.branchId, filter.warehouseId, p.branchId, p.warehouseId, whById));
  const sRets = sRetAll.filter((r) => matchesBranchDoc(filter.branchId, filter.warehouseId, r.branchId, r.warehouseId, whById));
  const pRets = pRetAll.filter((r) => matchesBranchDoc(filter.branchId, filter.warehouseId, r.branchId, r.warehouseId, whById));

  const sumDoc = (arr: Array<{ netAmount: number | Prisma.Decimal; baseNetAmount: any; exchangeRate: any }>) =>
    roundMoney(
      arr.reduce((s, r) => s + (Number(r.baseNetAmount ?? 0) > 0 ? Number(r.baseNetAmount) : toBaseAmount(r.netAmount, Number(r.exchangeRate ?? 1) || 1)), 0)
    );

  const totalSales = sumDoc(sales);
  const totalPurchases = sumDoc(purchs);
  const totalSalesReturns = sumDoc(sRets);
  const totalPurchaseReturns = sumDoc(pRets);

  const [pnl, tax, inv, expReport, cashSummary, salesReport] = await Promise.all([
    getProfitAndLossReport(filter),
    getTaxReport(filter),
    getInventoryReport(filter),
    getExpenseReport(filter),
    getCashBankSummary(filter.fromDate, filter.toDate, filter.branchId),
    getSalesReport({ ...filter, page: 1, pageSize: 500 }),
  ]);

  const cashBalance = roundMoney(cashSummary.accounts.filter((a: any) => a.accountCode === '1101').reduce((s: number, a: any) => s + a.netBalance, 0));
  const bankBalance = roundMoney(cashSummary.accounts.filter((a: any) => a.accountCode === '1102').reduce((s: number, a: any) => s + a.netBalance, 0));
  const customerReceivables = roundMoney(customers.reduce((s, c) => s + Math.max(0, Number(c.currentBalance ?? 0)), 0));
  const supplierPayables = roundMoney(suppliers.reduce((s, sp) => s + Math.max(0, Number(sp.currentBalance ?? 0)), 0));

  const dailyMap = new Map<string, { val: number; sec: number }>();
  for (const s of sales) {
    const dt = formatDateIso(s.date);
    const amt = Number(s.baseNetAmount ?? 0) > 0 ? Number(s.baseNetAmount) : toBaseAmount(s.netAmount, Number(s.exchangeRate ?? 1) || 1);
    const cur = dailyMap.get(dt) ?? { val: 0, sec: 0 };
    dailyMap.set(dt, { val: roundMoney(cur.val + amt), sec: cur.sec + 1 });
  }
  for (const r of sRets) {
    const dt = formatDateIso(r.date);
    const amt = Number(r.baseNetAmount ?? 0) > 0 ? Number(r.baseNetAmount) : toBaseAmount(r.netAmount, Number(r.exchangeRate ?? 1) || 1);
    const cur = dailyMap.get(dt) ?? { val: 0, sec: 0 };
    dailyMap.set(dt, { val: roundMoney(cur.val - amt), sec: cur.sec });
  }
  const dailySalesChart = Array.from(dailyMap.entries())
    .sort((a, b) => a[0].localeCompare(b[0]))
    .slice(-14)
    .map(([dateStr, p]) => ({
      label: dateStr.slice(5, 10),
      date: dateStr,
      value: p.val,
      secondaryValue: p.sec,
    }));

  const monthSet = new Set<string>([
    ...sales.map((s) => formatDateIso(s.date).slice(0, 7)),
    ...purchs.map((p) => formatDateIso(p.date).slice(0, 7)),
    ...expsAll.map((e) => formatDateIso(e.date).slice(0, 7)),
  ]);
  const monthlySeries = await Promise.all(
    Array.from(monthSet)
      .sort()
      .slice(-6)
      .map(async (ym) => {
        const mSales = sumDoc(sales.filter((s) => formatDateIso(s.date).startsWith(ym)));
        const mSRet = sumDoc(sRets.filter((r) => formatDateIso(r.date).startsWith(ym)));
        const mPurch = sumDoc(purchs.filter((p) => formatDateIso(p.date).startsWith(ym)));
        const mPRet = sumDoc(pRets.filter((r) => formatDateIso(r.date).startsWith(ym)));
        const mExp = roundMoney(expsAll.filter((e) => formatDateIso(e.date).startsWith(ym)).reduce((s, e) => s + Number(e.baseNetAmount), 0));
        const mPnl = await computePnLWindow(`${ym}-01`, `${ym}-31`, filter.branchId, false);
        return {
          month: ym,
          sales: roundMoney(mSales - mSRet),
          purchases: roundMoney(mPurch - mPRet),
          expenses: mExp,
          netProfit: mPnl.netProfit,
        };
      })
  );

  const products = await prisma.product.findMany({ select: { id: true, no: true } });
  const prodNoMap = new Map(products.map((p) => [p.id, p.no ?? p.id]));
  const custMap = new Map(customers.map((c) => [c.id, c]));

  const topProducts = salesReport.byProduct
    .filter((g) => g.netAmount > 0 || g.quantity > 0)
    .slice(0, 5)
    .map((g) => {
      const pid = Number(g.key) || 0;
      return {
        productId: pid,
        productNo: prodNoMap.get(pid) ?? 0,
        productName: g.label,
        quantitySold: g.quantity,
        salesTotal: g.netAmount,
      };
    });

  const topCustomers = salesReport.byCustomer
    .filter((g) => (Number(g.key) || 0) > 0)
    .slice(0, 5)
    .map((g) => {
      const cid = Number(g.key) || 0;
      const c = custMap.get(cid);
      return {
        partnerId: cid,
        partnerNo: c?.no ?? 0,
        partnerName: g.label,
        invoiceCount: g.count,
        netTotal: g.netAmount,
        outstandingBalance: Number(c?.currentBalance ?? g.outstandingAmount),
      };
    });

  const alerts: string[] = [];
  if (inv.lowStockCount > 0) alerts.push(`يوجد ${inv.lowStockCount} صنف/مستودع عند حد إعادة الطلب أو أقل`);
  if (inv.expiredBatchesCount > 0) alerts.push(`يوجد ${inv.expiredBatchesCount} دفعة منتهية الصلاحية تحتوي على رصيد`);
  if (inv.expiringSoonBatchesCount > 0) alerts.push(`يوجد ${inv.expiringSoonBatchesCount} دفعة تقترب صلاحيتها من الانتهاء`);
  if (!inv.isGlReconciled) alerts.push(`تنبيه: تقييم المخزون الفعلي يختلف عن حساب المخزون بالأستاذ العام بمقدار ${inv.glVariance}`);
  if (tax.netTaxPayable > 0) alerts.push(`صافي ضريبة مستحقة للسداد: ${tax.netTaxPayable} ر.س`);

  return {
    totalSales,
    postedSalesCount: sales.length,
    totalPurchases,
    postedPurchasesCount: purchs.length,
    totalSalesReturns,
    totalPurchaseReturns,
    inventoryValue: inv.totalValuation,
    cashBalance,
    productsCount,
    customersCount: customers.length,
    suppliersCount: suppliers.length,
    lowStockCount: inv.lowStockCount,
    netSales: roundMoney(totalSales - totalSalesReturns),
    netPurchases: roundMoney(totalPurchases - totalPurchaseReturns),
    grossProfit: pnl.grossProfit,
    netProfit: pnl.netProfit,
    totalExpenses: expReport.totalExpenses,
    customerReceivables,
    supplierPayables,
    bankBalance,
    cashAndBankBalance: cashSummary.totalNetBalance,
    outputTaxTotal: tax.netOutputTax,
    inputTaxTotal: tax.netRecoverableInputTax,
    netTaxPayable: tax.netTaxPayable,
    expiredBatchesCount: inv.expiredBatchesCount,
    expiringSoonBatchesCount: inv.expiringSoonBatchesCount,
    dailySalesChart,
    monthlySeries,
    topProducts,
    topCustomers,
    alerts,
    fromDate: filter.fromDate,
    toDate: filter.toDate,
  };
}
