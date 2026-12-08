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
import { comparePeriodAmounts } from './taxPhase4Service';
import {
  BackendBranchResolver,
  formatExactDec,
  isExactZeroDec,
  isZeroRounded2Dec,
  round2Dec,
  toBaseDecExact,
} from './branchResolution';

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

function toBaseDec(
  amount: number | string | Prisma.Decimal | null | undefined,
  fxRate: number | string | Prisma.Decimal | null | undefined
): Prisma.Decimal {
  return toBaseDecExact(amount, fxRate);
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

function effectiveTaxableForeignDec(
  totalAmount: number | Prisma.Decimal,
  discountTotal: number | Prisma.Decimal,
  taxableAmount: any,
  isTaxInclusive: boolean
): Prisma.Decimal {
  const t = dec(taxableAmount ?? 0);
  if (t.gt(0) || isTaxInclusive) return t.lt(0) ? new Prisma.Decimal(0) : t;
  const net = dec(totalAmount).sub(dec(discountTotal));
  return net.lt(0) ? new Prisma.Decimal(0) : net;
}

async function resolveAllowedWarehouses(
  branchId: number | null,
  warehouseId: number | null,
  preloadedResolver?: BackendBranchResolver
) {
  const resolver = preloadedResolver ?? (await BackendBranchResolver.load(prisma));
  const whById = resolver.warehouses;
  let allowedIds: Set<number> | null = null;
  if (warehouseId) {
    allowedIds = new Set([warehouseId]);
  } else if (branchId) {
    allowedIds = new Set(
      Array.from(whById.values())
        .filter((w) => w.branchId === branchId)
        .map((w) => w.id)
    );
  }
  return { whById, allowedIds, resolver };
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
  const resolved = docBranchId ?? (docWarehouseId != null ? whById.get(docWarehouseId)?.branchId ?? null : null);
  return resolved === branchId;
}

// ==================== 1. TRIAL BALANCE ====================

interface TbExactAccTotals {
  openDebit: Prisma.Decimal;
  openCredit: Prisma.Decimal;
  periodDebit: Prisma.Decimal;
  periodCredit: Prisma.Decimal;
  closeDebit: Prisma.Decimal;
  closeCredit: Prisma.Decimal;
}

async function computeTrialBalanceInternal(
  filter: Awaited<ReturnType<typeof normalizeFilter>>,
  preloadedResolver?: BackendBranchResolver
) {
  const accounts = await prisma.account.findMany({
    where: { isLeaf: true },
    orderBy: { code: 'asc' },
  });

  const resolver = filter.branchId ? (preloadedResolver ?? (await BackendBranchResolver.load(prisma))) : null;

  const lines = await prisma.journalLine.findMany({
    where: {
      journalEntry: { status: { in: ['posted', 'reversed'] } },
    },
    include: {
      journalEntry: {
        select: {
          id: true,
          date: true,
          sourceType: true,
          sourceId: true,
          branchId: true,
          reversalOfId: true,
        },
      },
    },
  });

  const openD = new Map<number, Prisma.Decimal>();
  const openC = new Map<number, Prisma.Decimal>();
  const perD = new Map<number, Prisma.Decimal>();
  const perC = new Map<number, Prisma.Decimal>();

  for (const l of lines) {
    if (filter.branchId && resolver) {
      const lineRes = resolver.resolveJournalLine(l, l.journalEntry);
      if (lineRes.effectiveBranchId !== filter.branchId) continue;
    }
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
  const exactByAccountId = new Map<number, TbExactAccTotals>();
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

    const oNet = (openD.get(acc.id) ?? new Prisma.Decimal(0)).sub(
      openC.get(acc.id) ?? new Prisma.Decimal(0)
    );
    const openingDebit = oNet.gte(0) ? oNet : new Prisma.Decimal(0);
    const openingCredit = oNet.lt(0) ? oNet.abs() : new Prisma.Decimal(0);

    const periodDebit = perD.get(acc.id) ?? new Prisma.Decimal(0);
    const periodCredit = perC.get(acc.id) ?? new Prisma.Decimal(0);

    const closeNet = oNet.add(periodDebit).sub(periodCredit);
    const closingDebit = closeNet.gte(0) ? closeNet : new Prisma.Decimal(0);
    const closingCredit = closeNet.lt(0) ? closeNet.abs() : new Prisma.Decimal(0);

    exactByAccountId.set(acc.id, {
      openDebit: openingDebit,
      openCredit: openingCredit,
      periodDebit,
      periodCredit,
      closeDebit: closingDebit,
      closeCredit: closingCredit,
    });

    const allZero =
      isExactZeroDec(openingDebit) &&
      isExactZeroDec(openingCredit) &&
      isExactZeroDec(periodDebit) &&
      isExactZeroDec(periodCredit) &&
      isExactZeroDec(closingDebit) &&
      isExactZeroDec(closingCredit);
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
      openingDebit: round2Dec(openingDebit),
      openingCredit: round2Dec(openingCredit),
      periodDebit: round2Dec(periodDebit),
      periodCredit: round2Dec(periodCredit),
      closingDebit: round2Dec(closingDebit),
      closingCredit: round2Dec(closingCredit),
      openingDebitDecimal: formatExactDec(openingDebit),
      openingCreditDecimal: formatExactDec(openingCredit),
      periodDebitDecimal: formatExactDec(periodDebit),
      periodCreditDecimal: formatExactDec(periodCredit),
      closingDebitDecimal: formatExactDec(closingDebit),
      closingCreditDecimal: formatExactDec(closingCredit),
    });
  }

  const diffExact = totCloseD.sub(totCloseC);

  return {
    dto: {
      fromDate: filter.fromDate,
      toDate: filter.toDate,
      branchId: filter.branchId,
      accountId: filter.accountId,
      rows,
      totalOpeningDebit: round2Dec(totOpenD),
      totalOpeningCredit: round2Dec(totOpenC),
      totalPeriodDebit: round2Dec(totPerD),
      totalPeriodCredit: round2Dec(totPerC),
      totalClosingDebit: round2Dec(totCloseD),
      totalClosingCredit: round2Dec(totCloseC),
      difference: round2Dec(diffExact),
      isBalanced: isExactZeroDec(diffExact),
      totalOpeningDebitDecimal: formatExactDec(totOpenD),
      totalOpeningCreditDecimal: formatExactDec(totOpenC),
      totalPeriodDebitDecimal: formatExactDec(totPerD),
      totalPeriodCreditDecimal: formatExactDec(totPerC),
      totalClosingDebitDecimal: formatExactDec(totCloseD),
      totalClosingCreditDecimal: formatExactDec(totCloseC),
      differenceDecimal: formatExactDec(diffExact),
    },
    exactByAccountId,
  };
}

export async function getTrialBalanceReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  return (await computeTrialBalanceInternal(filter)).dto;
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

  const resolver = await BackendBranchResolver.load(prisma);

  const lines = await prisma.journalLine.findMany({
    where: {
      accountId: acc.id,
      journalEntry: { status: { in: ['posted', 'reversed'] } },
    },
    include: { journalEntry: true },
    orderBy: [{ journalEntry: { date: 'asc' } }, { journalEntry: { id: 'asc' } }, { id: 'asc' }],
  });

  const scopedLines = filter.branchId
    ? lines.filter((l) => resolver.resolveJournalLine(l, l.journalEntry).effectiveBranchId === filter.branchId)
    : lines;

  let opening = new Prisma.Decimal(0);
  for (const l of scopedLines) {
    const dt = formatDateIso(l.journalEntry.date);
    if (filter.fromDate && dt < filter.fromDate) {
      const delta = acc.normalBalance === 'DEBIT' ? dec(l.debit).sub(dec(l.credit)) : dec(l.credit).sub(dec(l.debit));
      opening = opening.add(delta);
    }
  }

  let running = opening;
  let totalDebit = new Prisma.Decimal(0);
  let totalCredit = new Prisma.Decimal(0);
  const periodRows: any[] = [];

  for (const l of scopedLines) {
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

    const d = dec(l.debit);
    const c = dec(l.credit);
    totalDebit = totalDebit.add(d);
    totalCredit = totalCredit.add(c);
    const delta = acc.normalBalance === 'DEBIT' ? d.sub(c) : c.sub(d);
    running = running.add(delta);
    const resolvedBranch = resolver.resolveJournalLine(l, je).effectiveBranchId;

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
      branchId: resolvedBranch ?? je.branchId ?? l.branchId ?? null,
      debit: round2Dec(d),
      credit: round2Dec(c),
      runningBalance: round2Dec(running),
      createdBy: je.createdBy ?? null,
      note: l.note ?? null,
      debitDecimal: formatExactDec(d),
      creditDecimal: formatExactDec(c),
      runningBalanceDecimal: formatExactDec(running),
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
      debitTotal: round2Dec(totalDebit),
      creditTotal: round2Dec(totalCredit),
      balance: round2Dec(running),
      debitTotalDecimal: formatExactDec(totalDebit),
      creditTotalDecimal: formatExactDec(totalCredit),
      balanceDecimal: formatExactDec(running),
    },
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    openingBalance: round2Dec(opening),
    totalDebit: round2Dec(totalDebit),
    totalCredit: round2Dec(totalCredit),
    closingBalance: round2Dec(running),
    totalRows: periodRows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(periodRows, filter.page, filter.pageSize),
    openingBalanceDecimal: formatExactDec(opening),
    totalDebitDecimal: formatExactDec(totalDebit),
    totalCreditDecimal: formatExactDec(totalCredit),
    closingBalanceDecimal: formatExactDec(running),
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

  const resolver = branchId ? await BackendBranchResolver.load(prisma) : null;
  const lines = await prisma.journalLine.findMany({
    where: {
      accountId: { in: accounts.map((a) => a.id) },
      journalEntry: {
        status: { in: ['posted', 'reversed'] },
        NOT: { sourceType: 'YEAR_CLOSING' },
        ...(fromDate || toDate ? { date: dateFilter } : {}),
      },
    },
    include: {
      journalEntry: {
        select: { id: true, sourceType: true, sourceId: true, branchId: true, reversalOfId: true },
      },
    },
  });

  const dMap = new Map<number, Prisma.Decimal>();
  const cMap = new Map<number, Prisma.Decimal>();
  for (const l of lines) {
    if (branchId && resolver && resolver.resolveJournalLine(l, l.journalEntry).effectiveBranchId !== branchId) {
      continue;
    }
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

  const resolver = filter.branchId ? await BackendBranchResolver.load(prisma) : null;
  const lines = await prisma.journalLine.findMany({
    where: {
      journalEntry: {
        status: { in: ['posted', 'reversed'] },
        date: { lte: asOfDt },
      },
    },
    include: {
      journalEntry: {
        select: { id: true, sourceType: true, sourceId: true, branchId: true, reversalOfId: true },
      },
    },
  });

  const dMap = new Map<number, Prisma.Decimal>();
  const cMap = new Map<number, Prisma.Decimal>();
  for (const l of lines) {
    if (filter.branchId && resolver && resolver.resolveJournalLine(l, l.journalEntry).effectiveBranchId !== filter.branchId) {
      continue;
    }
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

  const resolver = filter.branchId ? await BackendBranchResolver.load(prisma) : null;
  const jes = await prisma.journalEntry.findMany({
    where: {
      status: { in: ['posted', 'reversed'] },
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
    const branchScopedLines = filter.branchId && resolver
      ? je.lines.filter((l) => resolver.resolveJournalLine(l, je).effectiveBranchId === filter.branchId)
      : je.lines;
    const cashLines = branchScopedLines.filter((l) => cashAccountIds.has(l.accountId));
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
    const brId = inv.branchId ?? (inv.warehouseId != null ? whById.get(inv.warehouseId)?.branchId ?? null : null);
    const brName = brId != null ? (branches.get(brId) ?? 'غير محدد') : 'غير محدد';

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
    getAcc(byBranch, String(brId ?? 0), brName).add(1, 0, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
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
    const brId = inv.branchId ?? whById.get(inv.warehouseId)?.branchId ?? null;
    const brName = brId != null ? (branches.get(brId) ?? 'غير محدد') : 'غير محدد';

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
  const { whById, resolver } = await resolveAllowedWarehouses(filter.branchId, null);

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
      if (filter.branchId && v.branchId !== filter.branchId) continue;
      allLines.push({ date: formatDateIso(v.date), order: 3, sourceType: 'RECEIPT_VOUCHER', sourceId: v.id, documentNo: v.no, referenceNo: v.referenceNo ?? null, description: `سند قبض #${v.no}${v.note ? ` - ${v.note}` : ''}`, debit: 0, credit: roundMoney(v.baseAmount) });
    }
    for (const jl of manualJLines) {
      const je = jl.journalEntry;
      if (filter.branchId && resolver.resolveJournalLine(jl, je).effectiveBranchId !== filter.branchId) continue;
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
      if (filter.branchId && v.branchId !== filter.branchId) continue;
      allLines.push({ date: formatDateIso(v.date), order: 3, sourceType: 'PAYMENT_VOUCHER', sourceId: v.id, documentNo: v.no, referenceNo: v.referenceNo ?? null, description: `سند صرف #${v.no}${v.note ? ` - ${v.note}` : ''}`, debit: roundMoney(v.baseAmount), credit: 0 });
    }
    for (const jl of manualJLines) {
      const je = jl.journalEntry;
      if (filter.branchId && resolver.resolveJournalLine(jl, je).effectiveBranchId !== filter.branchId) continue;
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

interface DiscoveredTaxAccountsTs {
  defaultOutId: number | null;
  defaultInId: number | null;
  outTaxAccountIds: Set<number>;
  inTaxAccountIds: Set<number>;
  linkedTaxAccountIds: Set<number>;
  extraTaxAccountIds: Set<number>;
  allTaxAccountIds: number[];
}

function discoverTaxAccountsTs(
  allAccounts: Array<{
    id: number;
    code: string;
    name: string;
    normalBalance: string;
    isLeaf: boolean;
    isActive: boolean;
    parentId: number | null;
    systemKey?: string | null;
  }>,
  allTaxConfigs: Array<{ salesAccountId: number | null; purchaseAccountId: number | null }>,
  sysOutAccountId: number | null,
  sysInAccountId: number | null
): DiscoveredTaxAccountsTs {
  const accountsById = new Map(allAccounts.map((a) => [a.id, a]));
  const defaultOutId = sysOutAccountId ?? allAccounts.find((a) => a.code === '6101')?.id ?? null;
  const defaultInId = sysInAccountId ?? allAccounts.find((a) => a.code === '6102')?.id ?? null;

  const outIds = new Set<number>();
  const inIds = new Set<number>();
  const linkedIds = new Set<number>();
  if (defaultOutId != null) {
    outIds.add(defaultOutId);
    linkedIds.add(defaultOutId);
  }
  if (defaultInId != null) {
    inIds.add(defaultInId);
    linkedIds.add(defaultInId);
  }
  for (const tc of allTaxConfigs) {
    if (tc.salesAccountId != null) {
      outIds.add(tc.salesAccountId);
      linkedIds.add(tc.salesAccountId);
    }
    if (tc.purchaseAccountId != null) {
      inIds.add(tc.purchaseAccountId);
      linkedIds.add(tc.purchaseAccountId);
    }
  }

  const childrenByParent = new Map<number, typeof allAccounts>();
  for (const acc of allAccounts) {
    if (acc.parentId != null) {
      const list = childrenByParent.get(acc.parentId);
      if (list) list.push(acc);
      else childrenByParent.set(acc.parentId, [acc]);
    }
  }
  const taxTreeIds = new Set<number>();
  const queue: number[] = allAccounts
    .filter((a) => a.code === '6000' || a.code === '6100')
    .map((a) => a.id);
  while (queue.length > 0) {
    const cur = queue.shift()!;
    if (!taxTreeIds.has(cur)) {
      taxTreeIds.add(cur);
      for (const ch of childrenByParent.get(cur) ?? []) {
        queue.push(ch.id);
      }
    }
  }

  const extraIds = new Set<number>();
  for (const acc of allAccounts) {
    const isTaxHierarchy =
      acc.isLeaf &&
      (taxTreeIds.has(acc.id) ||
        acc.code.startsWith('61') ||
        acc.systemKey === 'TAX_OUTPUT' ||
        acc.systemKey === 'TAX_INPUT');
    if (isTaxHierarchy && !linkedIds.has(acc.id)) {
      extraIds.add(acc.id);
      if (acc.normalBalance === 'CREDIT') outIds.add(acc.id);
      else inIds.add(acc.id);
    }
  }

  const allTaxAccountIds = Array.from(new Set([...outIds, ...inIds])).sort((a, b) =>
    (accountsById.get(a)?.code ?? String(a)).localeCompare(accountsById.get(b)?.code ?? String(b))
  );

  return {
    defaultOutId,
    defaultInId,
    outTaxAccountIds: outIds,
    inTaxAccountIds: inIds,
    linkedTaxAccountIds: linkedIds,
    extraTaxAccountIds: extraIds,
    allTaxAccountIds,
  };
}

function resolveTaxAccountStrictTs(
  taxConfigId: number | null | undefined,
  isSalesOutput: boolean,
  taxConfigsById: Map<number, { salesAccountId: number | null; purchaseAccountId: number | null }>,
  accountsById: Map<number, { id: number; isActive: boolean; isLeaf: boolean }>,
  defaultOutId: number | null,
  defaultInId: number | null
): number | null {
  const configuredId =
    taxConfigId != null
      ? (isSalesOutput
          ? taxConfigsById.get(taxConfigId)?.salesAccountId
          : taxConfigsById.get(taxConfigId)?.purchaseAccountId) ?? null
      : null;
  if (configuredId != null) {
    const acc = accountsById.get(configuredId);
    // Preserve historical mapping on posted documents even if the account was later deactivated
    if (acc && acc.isLeaf) return acc.id;
  }
  return isSalesOutput ? defaultOutId : defaultInId;
}

function isFullMonthRange(
  fromDate: string | null,
  toDate: string | null
): Array<{ year: number; month: number }> | null {
  if (!fromDate || !toDate) return null;
  if (!fromDate.endsWith('-01')) return null;
  const [fy, fm] = fromDate.split('-').map(Number);
  const [ty, tm, td] = toDate.split('-').map(Number);
  if (!fy || !fm || !ty || !tm || !td) return null;
  const lastDayOfToMonth = new Date(Date.UTC(ty, tm, 0)).getUTCDate();
  if (td !== lastDayOfToMonth) return null;
  const months: Array<{ year: number; month: number }> = [];
  let y = fy;
  let m = fm;
  while (y < ty || (y === ty && m <= tm)) {
    months.push({ year: y, month: m });
    m++;
    if (m > 12) {
      m = 1;
      y++;
    }
    if (months.length > 120) return null;
  }
  return months;
}

async function computeTaxReportInternal(
  filter: Awaited<ReturnType<typeof normalizeFilter>>,
  preloadedResolver?: BackendBranchResolver
) {
  const { whById, resolver } = await resolveAllowedWarehouses(
    filter.branchId,
    filter.warehouseId,
    preloadedResolver
  );
  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [taxConfigs, allAccounts, sysOutMap, sysInMap, sales, sRets, purchs, pRets, exps] =
    await Promise.all([
      prisma.taxConfig.findMany(),
      prisma.account.findMany(),
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_OUTPUT } }),
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_INPUT } }),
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
            },
          }),
    ]);

  const tcById = new Map(taxConfigs.map((t) => [t.id, t]));
  const accountsById = new Map(allAccounts.map((a) => [a.id, a]));
  const discovered = discoverTaxAccountsTs(
    allAccounts as any[],
    taxConfigs,
    sysOutMap?.accountId ?? null,
    sysInMap?.accountId ?? null
  );
  const defaultOutId = discovered.defaultOutId;
  const defaultInId = discovered.defaultInId;

  const byRate = new Map<
    string,
    {
      taxCode: string;
      taxName: string;
      taxType: string;
      taxRate: number;
      count: number;
      salesTaxable: Prisma.Decimal;
      outputTax: Prisma.Decimal;
      purchTaxable: Prisma.Decimal;
      inputTax: Prisma.Decimal;
    }
  >();
  const byPeriod = new Map<
    string,
    {
      periodLabel: string;
      salesTaxable: Prisma.Decimal;
      outputTax: Prisma.Decimal;
      purchTaxable: Prisma.Decimal;
      inputTax: Prisma.Decimal;
    }
  >();
  const byAccount = new Map<
    number,
    {
      accountId: number;
      accountCode: string;
      accountName: string;
      isOutputSide: boolean;
      grossTax: Prisma.Decimal;
      returnReduction: Prisma.Decimal;
      manualAdj: Prisma.Decimal;
    }
  >();
  const docRows: any[] = [];

  const addAccountBreakdown = (
    accId: number | null,
    isOutputSide: boolean,
    grossDelta: Prisma.Decimal,
    returnReductionDelta: Prisma.Decimal
  ) => {
    if (accId == null) return;
    const acc = accountsById.get(accId);
    if (!acc) return;
    let entry = byAccount.get(accId);
    if (!entry) {
      entry = {
        accountId: accId,
        accountCode: acc.code,
        accountName: acc.name,
        isOutputSide,
        grossTax: new Prisma.Decimal(0),
        returnReduction: new Prisma.Decimal(0),
        manualAdj: new Prisma.Decimal(0),
      };
      byAccount.set(accId, entry);
    }
    entry.grossTax = entry.grossTax.add(grossDelta);
    entry.returnReduction = entry.returnReduction.add(returnReductionDelta);
  };

  const addBreakdown = (
    dateStr: string,
    code: string,
    name: string,
    type: string,
    rate: number,
    sTaxable: Prisma.Decimal,
    outTax: Prisma.Decimal,
    pTaxable: Prisma.Decimal,
    inTax: Prisma.Decimal,
    incDoc: boolean
  ) => {
    const rk = `${code}|${roundMoney(rate, 4)}|${type}`;
    const r = byRate.get(rk) ?? {
      taxCode: code,
      taxName: name,
      taxType: type,
      taxRate: rate,
      count: 0,
      salesTaxable: new Prisma.Decimal(0),
      outputTax: new Prisma.Decimal(0),
      purchTaxable: new Prisma.Decimal(0),
      inputTax: new Prisma.Decimal(0),
    };
    if (incDoc) r.count++;
    r.salesTaxable = r.salesTaxable.add(sTaxable);
    r.outputTax = r.outputTax.add(outTax);
    r.purchTaxable = r.purchTaxable.add(pTaxable);
    r.inputTax = r.inputTax.add(inTax);
    byRate.set(rk, r);

    const pk = dateStr.slice(0, 7) || 'غير محدد';
    const p = byPeriod.get(pk) ?? {
      periodLabel: pk,
      salesTaxable: new Prisma.Decimal(0),
      outputTax: new Prisma.Decimal(0),
      purchTaxable: new Prisma.Decimal(0),
      inputTax: new Prisma.Decimal(0),
    };
    p.salesTaxable = p.salesTaxable.add(sTaxable);
    p.outputTax = p.outputTax.add(outTax);
    p.purchTaxable = p.purchTaxable.add(pTaxable);
    p.inputTax = p.inputTax.add(inTax);
    byPeriod.set(pk, p);
  };

  let salesTaxableTot = new Prisma.Decimal(0);
  let salesRetTaxableTot = new Prisma.Decimal(0);
  let taxCollectedGross = new Prisma.Decimal(0);
  let salesRetTaxReduction = new Prisma.Decimal(0);
  let purchTaxableTot = new Prisma.Decimal(0);
  let purchRetTaxableTot = new Prisma.Decimal(0);
  let expenseTaxableTot = new Prisma.Decimal(0);
  let purchInputTaxGross = new Prisma.Decimal(0);
  let purchRetTaxReduction = new Prisma.Decimal(0);
  let expenseInputTax = new Prisma.Decimal(0);
  let exemptSalesTot = new Prisma.Decimal(0);
  let zeroSalesTot = new Prisma.Decimal(0);
  let exemptPurchTot = new Prisma.Decimal(0);
  let zeroPurchTot = new Prisma.Decimal(0);

  for (const inv of sales) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById))
      continue;
    const fx = inv.exchangeRate ?? 1;
    const dt = formatDateIso(inv.date);
    const taxableB = toBaseDecExact(
      effectiveTaxableForeignDec(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive),
      fx
    );
    const taxB = toBaseDecExact(inv.taxAmount, fx);
    const netB = Number(inv.baseNetAmount ?? 0) > 0 ? dec(inv.baseNetAmount) : toBaseDecExact(inv.netAmount, fx);
    const rate = Number(inv.taxRate ?? 0.15);
    const tCode = inv.taxCode || (inv.isTaxExempt ? 'EXEMPT' : rate === 0 ? 'ZERO' : 'VAT15');
    const tType = inv.taxType || (inv.isTaxExempt ? 'EXEMPT' : rate === 0 ? 'ZERO_RATED' : 'VAT');

    salesTaxableTot = salesTaxableTot.add(taxableB);
    taxCollectedGross = taxCollectedGross.add(taxB);

    const headerOutAccId = resolveTaxAccountStrictTs(
      inv.taxConfigId,
      true,
      tcById,
      accountsById,
      defaultOutId,
      defaultInId
    );
    const items = inv.items ?? [];
    if (
      items.length > 0 &&
      items.some((i) => Number(i.taxableAmount ?? 0) > 0 || Number(i.taxAmount ?? 0) > 0 || i.isTaxExempt)
    ) {
      const seen = new Set<string>();
      let sumItemTax = new Prisma.Decimal(0);
      for (const it of items) {
        const lineForeignTaxable =
          dec(it.taxableAmount ?? 0).gt(0) || it.isTaxInclusive
            ? dec(it.taxableAmount ?? 0)
            : Prisma.Decimal.max(0, dec(it.quantity).mul(dec(it.price)).sub(dec(it.discount ?? 0)));
        const lt = toBaseDecExact(lineForeignTaxable, fx);
        const lTax = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumItemTax = sumItemTax.add(lTax);
        const lRate = Number(it.taxRate ?? rate);
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? inv.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptSalesTot = exemptSalesTot.add(lt);
        else if (lType === 'ZERO_RATED' || lRate === 0) zeroSalesTot = zeroSalesTot.add(lt);
        addBreakdown(
          dt,
          lCode,
          lName,
          lType,
          lRate,
          lt,
          lTax,
          new Prisma.Decimal(0),
          new Prisma.Decimal(0),
          !seen.has(lCode)
        );
        seen.add(lCode);
        const itemOutAcc = resolveTaxAccountStrictTs(
          it.taxConfigId ?? inv.taxConfigId,
          true,
          tcById,
          accountsById,
          defaultOutId,
          defaultInId
        );
        if (!isExactZeroDec(lTax)) addAccountBreakdown(itemOutAcc, true, lTax, new Prisma.Decimal(0));
      }
      const roundingDelta = taxB.sub(sumItemTax);
      if (!isExactZeroDec(roundingDelta)) {
        addAccountBreakdown(headerOutAccId, true, roundingDelta, new Prisma.Decimal(0));
      }
    } else {
      if (inv.isTaxExempt || tType === 'EXEMPT') exemptSalesTot = exemptSalesTot.add(taxableB);
      else if (tType === 'ZERO_RATED' || rate === 0) zeroSalesTot = zeroSalesTot.add(taxableB);
      addBreakdown(
        dt,
        tCode,
        inv.taxName || tCode,
        tType,
        rate,
        taxableB,
        taxB,
        new Prisma.Decimal(0),
        new Prisma.Decimal(0),
        true
      );
      if (!isExactZeroDec(taxB)) addAccountBreakdown(headerOutAccId, true, taxB, new Prisma.Decimal(0));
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
      taxableAmount: round2Dec(taxableB),
      taxAmount: round2Dec(taxB),
      netAmount: round2Dec(netB),
      taxDirection: inv.isTaxExempt ? 'EXEMPT' : isExactZeroDec(taxB) ? 'ZERO' : 'OUTPUT',
      taxableAmountDecimal: formatExactDec(taxableB),
      taxAmountDecimal: formatExactDec(taxB),
      netAmountDecimal: formatExactDec(netB),
    });
  }

  for (const ret of sRets) {
    const retBranch =
      resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?? resolver.getSalesBranch(ret.saleId);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, retBranch, ret.warehouseId, whById)) continue;
    const fx = ret.exchangeRate ?? 1;
    const dt = formatDateIso(ret.date);
    const taxableB = toBaseDecExact(
      Number(ret.taxableAmount ?? 0) > 0 || ret.isTaxInclusive ? ret.taxableAmount : ret.total,
      fx
    );
    const taxB = toBaseDecExact(ret.taxAmount, fx);
    const netB = Number(ret.baseNetAmount ?? 0) > 0 ? dec(ret.baseNetAmount) : toBaseDecExact(ret.netAmount, fx);
    const rate = Number(ret.taxRate ?? 0.15);
    const tCode = ret.taxCode || 'VAT15';
    const tType = ret.taxType || 'VAT';

    salesRetTaxableTot = salesRetTaxableTot.add(taxableB);
    salesRetTaxReduction = salesRetTaxReduction.add(taxB);

    const headerOutAccId = resolveTaxAccountStrictTs(
      ret.taxConfigId,
      true,
      tcById,
      accountsById,
      defaultOutId,
      defaultInId
    );
    const items = ret.items ?? [];
    if (items.length > 0 && items.some((i) => Number(i.taxableAmount ?? 0) > 0 || Number(i.taxAmount ?? 0) > 0)) {
      const seen = new Set<string>();
      let sumItemTax = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(
          Number(it.taxableAmount ?? 0) > 0 || it.isTaxInclusive ? it.taxableAmount : it.total,
          fx
        );
        const lTax = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumItemTax = sumItemTax.add(lTax);
        const lRate = Number(it.taxRate ?? rate);
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? ret.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptSalesTot = exemptSalesTot.sub(lt);
        else if (lType === 'ZERO_RATED' || lRate === 0) zeroSalesTot = zeroSalesTot.sub(lt);
        addBreakdown(
          dt,
          lCode,
          lName,
          lType,
          lRate,
          lt.neg(),
          lTax.neg(),
          new Prisma.Decimal(0),
          new Prisma.Decimal(0),
          !seen.has(lCode)
        );
        seen.add(lCode);
        const itemOutAcc = resolveTaxAccountStrictTs(
          it.taxConfigId ?? ret.taxConfigId,
          true,
          tcById,
          accountsById,
          defaultOutId,
          defaultInId
        );
        if (!isExactZeroDec(lTax)) addAccountBreakdown(itemOutAcc, true, new Prisma.Decimal(0), lTax);
      }
      const roundingDelta = taxB.sub(sumItemTax);
      if (!isExactZeroDec(roundingDelta)) {
        addAccountBreakdown(headerOutAccId, true, new Prisma.Decimal(0), roundingDelta);
      }
    } else {
      addBreakdown(
        dt,
        tCode,
        ret.taxName || tCode,
        tType,
        rate,
        taxableB.neg(),
        taxB.neg(),
        new Prisma.Decimal(0),
        new Prisma.Decimal(0),
        true
      );
      if (!isExactZeroDec(taxB)) addAccountBreakdown(headerOutAccId, true, new Prisma.Decimal(0), taxB);
    }

    const negTaxable = taxableB.neg();
    const negTax = taxB.neg();
    const negNet = netB.neg();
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
      taxableAmount: round2Dec(negTaxable),
      taxAmount: round2Dec(negTax),
      netAmount: round2Dec(negNet),
      taxDirection: 'OUTPUT',
      taxableAmountDecimal: formatExactDec(negTaxable),
      taxAmountDecimal: formatExactDec(negTax),
      netAmountDecimal: formatExactDec(negNet),
    });
  }

  for (const inv of purchs) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById))
      continue;
    const fx = inv.exchangeRate ?? 1;
    const dt = formatDateIso(inv.date);
    const taxableB = toBaseDecExact(
      effectiveTaxableForeignDec(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive),
      fx
    );
    const taxB = toBaseDecExact(inv.taxAmount, fx);
    const netB = Number(inv.baseNetAmount ?? 0) > 0 ? dec(inv.baseNetAmount) : toBaseDecExact(inv.netAmount, fx);
    const rate = Number(inv.taxRate ?? 0.15);
    const tCode = inv.taxCode || 'VAT15';
    const tType = inv.taxType || 'VAT';

    purchTaxableTot = purchTaxableTot.add(taxableB);
    purchInputTaxGross = purchInputTaxGross.add(taxB);

    const headerInAccId = resolveTaxAccountStrictTs(
      inv.taxConfigId,
      false,
      tcById,
      accountsById,
      defaultOutId,
      defaultInId
    );
    const items = inv.items ?? [];
    if (
      items.length > 0 &&
      items.some((i) => Number(i.taxableAmount ?? 0) > 0 || Number(i.taxAmount ?? 0) > 0 || i.isTaxExempt)
    ) {
      const seen = new Set<string>();
      let sumItemTax = new Prisma.Decimal(0);
      for (const it of items) {
        const lineForeignTaxable =
          dec(it.taxableAmount ?? 0).gt(0) || it.isTaxInclusive
            ? dec(it.taxableAmount ?? 0)
            : Prisma.Decimal.max(0, dec(it.quantity).mul(dec(it.price)).sub(dec(it.discount ?? 0)));
        const lt = toBaseDecExact(lineForeignTaxable, fx);
        const lTax = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumItemTax = sumItemTax.add(lTax);
        const lRate = Number(it.taxRate ?? rate);
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? inv.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptPurchTot = exemptPurchTot.add(lt);
        else if (lType === 'ZERO_RATED' || lRate === 0) zeroPurchTot = zeroPurchTot.add(lt);
        addBreakdown(
          dt,
          lCode,
          lName,
          lType,
          lRate,
          new Prisma.Decimal(0),
          new Prisma.Decimal(0),
          lt,
          lTax,
          !seen.has(lCode)
        );
        seen.add(lCode);
        const itemInAcc = resolveTaxAccountStrictTs(
          it.taxConfigId ?? inv.taxConfigId,
          false,
          tcById,
          accountsById,
          defaultOutId,
          defaultInId
        );
        if (!isExactZeroDec(lTax)) addAccountBreakdown(itemInAcc, false, lTax, new Prisma.Decimal(0));
      }
      const roundingDelta = taxB.sub(sumItemTax);
      if (!isExactZeroDec(roundingDelta)) {
        addAccountBreakdown(headerInAccId, false, roundingDelta, new Prisma.Decimal(0));
      }
    } else {
      if (inv.isTaxExempt || tType === 'EXEMPT') exemptPurchTot = exemptPurchTot.add(taxableB);
      else if (tType === 'ZERO_RATED' || rate === 0) zeroPurchTot = zeroPurchTot.add(taxableB);
      addBreakdown(
        dt,
        tCode,
        inv.taxName || tCode,
        tType,
        rate,
        new Prisma.Decimal(0),
        new Prisma.Decimal(0),
        taxableB,
        taxB,
        true
      );
      if (!isExactZeroDec(taxB)) addAccountBreakdown(headerInAccId, false, taxB, new Prisma.Decimal(0));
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
      taxableAmount: round2Dec(taxableB),
      taxAmount: round2Dec(taxB),
      netAmount: round2Dec(netB),
      taxDirection: inv.isTaxExempt ? 'EXEMPT' : isExactZeroDec(taxB) ? 'ZERO' : 'INPUT',
      taxableAmountDecimal: formatExactDec(taxableB),
      taxAmountDecimal: formatExactDec(taxB),
      netAmountDecimal: formatExactDec(netB),
    });
  }

  for (const ret of pRets) {
    const retBranch =
      resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?? resolver.getPurchaseBranch(ret.purchaseId);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, retBranch, ret.warehouseId, whById)) continue;
    const fx = ret.exchangeRate ?? 1;
    const dt = formatDateIso(ret.date);
    const taxableB = toBaseDecExact(
      Number(ret.taxableAmount ?? 0) > 0 || ret.isTaxInclusive ? ret.taxableAmount : ret.total,
      fx
    );
    const taxB = toBaseDecExact(ret.taxAmount, fx);
    const netB = Number(ret.baseNetAmount ?? 0) > 0 ? dec(ret.baseNetAmount) : toBaseDecExact(ret.netAmount, fx);
    const rate = Number(ret.taxRate ?? 0.15);
    const tCode = ret.taxCode || 'VAT15';
    const tType = ret.taxType || 'VAT';

    purchRetTaxableTot = purchRetTaxableTot.add(taxableB);
    purchRetTaxReduction = purchRetTaxReduction.add(taxB);

    const headerInAccId = resolveTaxAccountStrictTs(
      ret.taxConfigId,
      false,
      tcById,
      accountsById,
      defaultOutId,
      defaultInId
    );
    const items = ret.items ?? [];
    if (items.length > 0 && items.some((i) => Number(i.taxableAmount ?? 0) > 0 || Number(i.taxAmount ?? 0) > 0)) {
      const seen = new Set<string>();
      let sumItemTax = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(
          Number(it.taxableAmount ?? 0) > 0 || it.isTaxInclusive ? it.taxableAmount : it.total,
          fx
        );
        const lTax = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumItemTax = sumItemTax.add(lTax);
        const lRate = Number(it.taxRate ?? rate);
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? ret.taxName ?? lCode;
        addBreakdown(
          dt,
          lCode,
          lName,
          lType,
          lRate,
          new Prisma.Decimal(0),
          new Prisma.Decimal(0),
          lt.neg(),
          lTax.neg(),
          !seen.has(lCode)
        );
        seen.add(lCode);
        const itemInAcc = resolveTaxAccountStrictTs(
          it.taxConfigId ?? ret.taxConfigId,
          false,
          tcById,
          accountsById,
          defaultOutId,
          defaultInId
        );
        if (!isExactZeroDec(lTax)) addAccountBreakdown(itemInAcc, false, new Prisma.Decimal(0), lTax);
      }
      const roundingDelta = taxB.sub(sumItemTax);
      if (!isExactZeroDec(roundingDelta)) {
        addAccountBreakdown(headerInAccId, false, new Prisma.Decimal(0), roundingDelta);
      }
    } else {
      addBreakdown(
        dt,
        tCode,
        ret.taxName || tCode,
        tType,
        rate,
        new Prisma.Decimal(0),
        new Prisma.Decimal(0),
        taxableB.neg(),
        taxB.neg(),
        true
      );
      if (!isExactZeroDec(taxB)) addAccountBreakdown(headerInAccId, false, new Prisma.Decimal(0), taxB);
    }

    const negTaxable = taxableB.neg();
    const negTax = taxB.neg();
    const negNet = netB.neg();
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
      taxableAmount: round2Dec(negTaxable),
      taxAmount: round2Dec(negTax),
      netAmount: round2Dec(negNet),
      taxDirection: 'INPUT',
      taxableAmountDecimal: formatExactDec(negTaxable),
      taxAmountDecimal: formatExactDec(negTax),
      netAmountDecimal: formatExactDec(negNet),
    });
  }

  for (const exp of exps) {
    if (!matchesBranchDoc(filter.branchId, null, exp.branchId, null, whById)) continue;
    const fx = exp.exchangeRate ?? 1;
    const dt = formatDateIso(exp.date);
    const taxableB = toBaseDecExact(
      Number(exp.taxableAmount ?? 0) > 0 || exp.isTaxInclusive ? exp.taxableAmount : exp.amount,
      fx
    );
    const taxB = toBaseDecExact(exp.taxAmount, fx);
    const netB = Number(exp.baseNetAmount ?? 0) > 0 ? dec(exp.baseNetAmount) : toBaseDecExact(exp.netAmount, fx);
    const rate = Number(exp.taxRate ?? 0);
    const tCode = exp.taxCode || (!isExactZeroDec(taxB) ? 'VAT15' : 'ZERO');
    const tType = exp.taxType || (!isExactZeroDec(taxB) ? 'VAT' : 'ZERO_RATED');

    expenseTaxableTot = expenseTaxableTot.add(taxableB);
    expenseInputTax = expenseInputTax.add(taxB);
    if (exp.isTaxExempt || tType === 'EXEMPT') exemptPurchTot = exemptPurchTot.add(taxableB);
    else if (tType === 'ZERO_RATED' || rate === 0) zeroPurchTot = zeroPurchTot.add(taxableB);

    addBreakdown(
      dt,
      tCode,
      exp.taxName || tCode,
      tType,
      rate,
      new Prisma.Decimal(0),
      new Prisma.Decimal(0),
      taxableB,
      taxB,
      true
    );
    if (!isExactZeroDec(taxB)) {
      const expInAccId = resolveTaxAccountStrictTs(
        exp.taxConfigId,
        false,
        tcById,
        accountsById,
        defaultOutId,
        defaultInId
      );
      addAccountBreakdown(expInAccId, false, taxB, new Prisma.Decimal(0));
    }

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
      taxableAmount: round2Dec(taxableB),
      taxAmount: round2Dec(taxB),
      netAmount: round2Dec(netB),
      taxDirection: exp.isTaxExempt ? 'EXEMPT' : isExactZeroDec(taxB) ? 'ZERO' : 'INPUT',
      taxableAmountDecimal: formatExactDec(taxableB),
      taxAmountDecimal: formatExactDec(taxB),
      netAmountDecimal: formatExactDec(netB),
    });
  }

  const outAccIds = discovered.outTaxAccountIds;
  const inAccIds = discovered.inTaxAccountIds;

  const excludedTaxSources = new Set([
    'INVOICE_SALES',
    'SALES_INVOICE',
    'SALES_RETURN',
    'INVOICE_PURCHASE',
    'PURCHASE_INVOICE',
    'PURCHASE_RETURN',
    'EXPENSE',
  ]);
  const manualLines = await prisma.journalLine.findMany({
    where: {
      accountId: { in: discovered.allTaxAccountIds },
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
      branchId: true,
      journalEntryId: true,
      journalEntry: {
        select: { id: true, sourceType: true, sourceId: true, branchId: true, reversalOfId: true },
      },
    },
  });

  const revJesById = new Map<number, { sourceType: string | null; reversalOfId: number | null }>();
  let frontierIds = Array.from(
    new Set(
      manualLines
        .filter((ml) => ml.journalEntry.sourceType === 'REVERSAL' && ml.journalEntry.reversalOfId != null)
        .map((ml) => ml.journalEntry.reversalOfId as number)
    )
  );
  for (let hop = 0; hop < 5 && frontierIds.length > 0; hop++) {
    const missingIds = frontierIds.filter((id) => !revJesById.has(id));
    if (missingIds.length === 0) break;
    const origJes = await prisma.journalEntry.findMany({
      where: { id: { in: missingIds } },
      select: { id: true, sourceType: true, reversalOfId: true },
    });
    const nextFrontier: number[] = [];
    for (const o of origJes) {
      revJesById.set(o.id, { sourceType: o.sourceType ?? null, reversalOfId: o.reversalOfId ?? null });
      if (o.sourceType === 'REVERSAL' && o.reversalOfId != null && !revJesById.has(o.reversalOfId)) {
        nextFrontier.push(o.reversalOfId);
      }
    }
    frontierIds = nextFrontier;
  }

  const resolveRootRevSource = (startJeId: number, firstOrigId: number): string => {
    let currId: number | null = firstOrigId;
    const visited = new Set<number>([startJeId]);
    for (let hop = 0; hop <= 5 && currId != null; hop++) {
      if (visited.has(currId)) break;
      visited.add(currId);
      const node = revJesById.get(currId);
      if (!node) return '';
      if (node.sourceType !== 'REVERSAL') return node.sourceType ?? '';
      currId = node.reversalOfId;
    }
    return '';
  };

  let manualTaxAdjustments = new Prisma.Decimal(0);
  for (const ml of manualLines) {
    if (filter.branchId != null) {
      const lineRes = resolver.resolveJournalLine(ml, ml.journalEntry);
      if (lineRes.effectiveBranchId !== filter.branchId) continue;
    }
    if (
      ml.journalEntry.sourceType === 'REVERSAL' &&
      ml.journalEntry.reversalOfId != null &&
      excludedTaxSources.has(resolveRootRevSource(ml.journalEntry.id, ml.journalEntry.reversalOfId))
    ) {
      continue;
    }
    const acc = accountsById.get(ml.accountId);
    if (!acc) continue;
    const inOut = outAccIds.has(ml.accountId);
    const inIn = inAccIds.has(ml.accountId);
    if (!inOut && !inIn) continue;
    const isOutputAccount =
      inOut && !inIn ? true : inIn && !inOut ? false : acc.normalBalance === 'CREDIT';
    const creditMinusDebit = dec(ml.credit).sub(dec(ml.debit));
    const debitMinusCredit = dec(ml.debit).sub(dec(ml.credit));
    const signedInAccountDir = isOutputAccount ? creditMinusDebit : debitMinusCredit;
    const netPayableImpact = isOutputAccount ? creditMinusDebit : debitMinusCredit.neg();
    manualTaxAdjustments = manualTaxAdjustments.add(netPayableImpact);

    let accEntry = byAccount.get(ml.accountId);
    if (!accEntry) {
      accEntry = {
        accountId: ml.accountId,
        accountCode: acc.code,
        accountName: acc.name,
        isOutputSide: isOutputAccount,
        grossTax: new Prisma.Decimal(0),
        returnReduction: new Prisma.Decimal(0),
        manualAdj: new Prisma.Decimal(0),
      };
      byAccount.set(ml.accountId, accEntry);
    }
    accEntry.manualAdj = accEntry.manualAdj.add(signedInAccountDir);
  }

  const netSalesTaxableAmount = salesTaxableTot.sub(salesRetTaxableTot);
  const netOutputTax = taxCollectedGross.sub(salesRetTaxReduction);
  const netInputTaxableAmount = purchTaxableTot.sub(purchRetTaxableTot).add(expenseTaxableTot);
  const netRecoverableInputTax = purchInputTaxGross.sub(purchRetTaxReduction).add(expenseInputTax);
  const netTaxPayable = netOutputTax.sub(netRecoverableInputTax).add(manualTaxAdjustments);

  const netSubledgerTaxByAccount = new Map<number, Prisma.Decimal>();
  for (const [accId, accVal] of byAccount.entries()) {
    netSubledgerTaxByAccount.set(accId, accVal.grossTax.sub(accVal.returnReduction));
  }

  const filteredDocs = docRows
    .filter((r) => {
      if (filter.search) {
        const q = filter.search.toLowerCase();
        if (
          !r.partnerOrPayee.toLowerCase().includes(q) &&
          !String(r.documentNo).includes(q) &&
          !r.taxCode.toLowerCase().includes(q)
        )
          return false;
      }
      if (filter.taxConfigId && tcById.get(filter.taxConfigId)?.code !== r.taxCode) return false;
      return true;
    })
    .sort((a, b) => b.date.localeCompare(a.date) || b.documentNo - a.documentNo);

  const dto = {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    salesTaxableAmount: round2Dec(salesTaxableTot),
    salesReturnsTaxableAmount: round2Dec(salesRetTaxableTot),
    netSalesTaxableAmount: round2Dec(netSalesTaxableAmount),
    taxCollectedGross: round2Dec(taxCollectedGross),
    salesReturnTaxReduction: round2Dec(salesRetTaxReduction),
    netOutputTax: round2Dec(netOutputTax),
    purchaseTaxableAmount: round2Dec(purchTaxableTot),
    purchaseReturnsTaxableAmount: round2Dec(purchRetTaxableTot),
    expenseTaxableAmount: round2Dec(expenseTaxableTot),
    netInputTaxableAmount: round2Dec(netInputTaxableAmount),
    purchaseInputTaxGross: round2Dec(purchInputTaxGross),
    purchaseReturnTaxReduction: round2Dec(purchRetTaxReduction),
    expenseInputTax: round2Dec(expenseInputTax),
    netRecoverableInputTax: round2Dec(netRecoverableInputTax),
    netTaxPayable: round2Dec(netTaxPayable),
    exemptSalesTotal: round2Dec(exemptSalesTot),
    zeroRatedSalesTotal: round2Dec(zeroSalesTot),
    exemptPurchasesTotal: round2Dec(exemptPurchTot),
    zeroRatedPurchasesTotal: round2Dec(zeroPurchTot),
    manualTaxAdjustments: round2Dec(manualTaxAdjustments),
    salesTaxableAmountDecimal: formatExactDec(salesTaxableTot),
    salesReturnsTaxableAmountDecimal: formatExactDec(salesRetTaxableTot),
    netSalesTaxableAmountDecimal: formatExactDec(netSalesTaxableAmount),
    taxCollectedGrossDecimal: formatExactDec(taxCollectedGross),
    salesReturnTaxReductionDecimal: formatExactDec(salesRetTaxReduction),
    netOutputTaxDecimal: formatExactDec(netOutputTax),
    purchaseTaxableAmountDecimal: formatExactDec(purchTaxableTot),
    purchaseReturnsTaxableAmountDecimal: formatExactDec(purchRetTaxableTot),
    expenseTaxableAmountDecimal: formatExactDec(expenseTaxableTot),
    netInputTaxableAmountDecimal: formatExactDec(netInputTaxableAmount),
    purchaseInputTaxGrossDecimal: formatExactDec(purchInputTaxGross),
    purchaseReturnTaxReductionDecimal: formatExactDec(purchRetTaxReduction),
    expenseInputTaxDecimal: formatExactDec(expenseInputTax),
    netRecoverableInputTaxDecimal: formatExactDec(netRecoverableInputTax),
    netTaxPayableDecimal: formatExactDec(netTaxPayable),
    exemptSalesTotalDecimal: formatExactDec(exemptSalesTot),
    zeroRatedSalesTotalDecimal: formatExactDec(zeroSalesTot),
    exemptPurchasesTotalDecimal: formatExactDec(exemptPurchTot),
    zeroRatedPurchasesTotalDecimal: formatExactDec(zeroPurchTot),
    manualTaxAdjustmentsDecimal: formatExactDec(manualTaxAdjustments),
    byRate: Array.from(byRate.values())
      .map((r) => {
        const netT = r.outputTax.sub(r.inputTax);
        return {
          taxCode: r.taxCode,
          taxName: r.taxName,
          taxType: r.taxType,
          taxRate: r.taxRate,
          documentCount: r.count,
          salesTaxableAmount: round2Dec(r.salesTaxable),
          outputTaxAmount: round2Dec(r.outputTax),
          purchaseTaxableAmount: round2Dec(r.purchTaxable),
          inputTaxAmount: round2Dec(r.inputTax),
          netTaxAmount: round2Dec(netT),
          salesTaxableAmountDecimal: formatExactDec(r.salesTaxable),
          outputTaxAmountDecimal: formatExactDec(r.outputTax),
          purchaseTaxableAmountDecimal: formatExactDec(r.purchTaxable),
          inputTaxAmountDecimal: formatExactDec(r.inputTax),
          netTaxAmountDecimal: formatExactDec(netT),
        };
      })
      .sort((a, b) => b.taxRate - a.taxRate),
    byPeriod: Array.from(byPeriod.values())
      .map((p) => {
        const netT = p.outputTax.sub(p.inputTax);
        return {
          periodLabel: p.periodLabel,
          salesTaxable: round2Dec(p.salesTaxable),
          outputTax: round2Dec(p.outputTax),
          purchaseTaxable: round2Dec(p.purchTaxable),
          inputTax: round2Dec(p.inputTax),
          netTaxPayable: round2Dec(netT),
          salesTaxableDecimal: formatExactDec(p.salesTaxable),
          outputTaxDecimal: formatExactDec(p.outputTax),
          purchaseTaxableDecimal: formatExactDec(p.purchTaxable),
          inputTaxDecimal: formatExactDec(p.inputTax),
          netTaxPayableDecimal: formatExactDec(netT),
        };
      })
      .sort((a, b) => a.periodLabel.localeCompare(b.periodLabel)),
    byAccount: Array.from(byAccount.values())
      .map((a) => {
        const netSub = a.grossTax.sub(a.returnReduction);
        const netAcc = netSub.add(a.manualAdj);
        return {
          accountId: a.accountId,
          accountCode: a.accountCode,
          accountName: a.accountName,
          isOutputSide: a.isOutputSide,
          grossTaxAmount: round2Dec(a.grossTax),
          returnTaxReduction: round2Dec(a.returnReduction),
          netSubledgerTax: round2Dec(netSub),
          manualAdjustments: round2Dec(a.manualAdj),
          netAccountTax: round2Dec(netAcc),
          grossTaxAmountDecimal: formatExactDec(a.grossTax),
          returnTaxReductionDecimal: formatExactDec(a.returnReduction),
          netSubledgerTaxDecimal: formatExactDec(netSub),
          manualAdjustmentsDecimal: formatExactDec(a.manualAdj),
          netAccountTaxDecimal: formatExactDec(netAcc),
        };
      })
      .sort((a, b) => a.accountCode.localeCompare(b.accountCode)),
    totalRows: filteredDocs.length,
    page: filter.page,
    pageSize: filter.pageSize,
    documents: paginate(filteredDocs, filter.page, filter.pageSize),
  };

  return {
    dto,
    netOutputTaxExact: netOutputTax,
    netRecoverableInputTaxExact: netRecoverableInputTax,
    netTaxPayableExact: netTaxPayable,
    manualTaxAdjExact: manualTaxAdjustments,
    netSubledgerTaxByAccount,
  };
}

export async function getTaxReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  return (await computeTaxReportInternal(filter)).dto;
}

export async function getTaxReconciliationReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById, resolver } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const taxInternal = await computeTaxReportInternal({ ...filter, page: 1, pageSize: 500 }, resolver);
  const taxReport = taxInternal.dto;

  const [taxConfigs, sysOutMap, sysInMap, allAccounts] = await Promise.all([
    prisma.taxConfig.findMany(),
    prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_OUTPUT } }),
    prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_INPUT } }),
    prisma.account.findMany(),
  ]);
  const accById = new Map(allAccounts.map((a) => [a.id, a]));
  const tcById = new Map(taxConfigs.map((t) => [t.id, t]));
  const discovered = discoverTaxAccountsTs(
    allAccounts as any[],
    taxConfigs,
    sysOutMap?.accountId ?? null,
    sysInMap?.accountId ?? null
  );
  const defaultOutId = discovered.defaultOutId;
  const defaultInId = discovered.defaultInId;
  const outAccIds = discovered.outTaxAccountIds;
  const inAccIds = discovered.inTaxAccountIds;
  const extraTaxAccountIds = discovered.extraTaxAccountIds;
  const allTaxAccIds = discovered.allTaxAccountIds;
  const allTaxIdSet = new Set(allTaxAccIds);

  const discrepancies: any[] = [];

  // Configuration health checks (active configs referencing missing/inactive/non-leaf accounts)
  for (const tc of taxConfigs) {
    if (!tc.isActive) continue;
    if (tc.salesAccountId != null) {
      const acc = accById.get(tc.salesAccountId);
      if (!acc || !acc.isActive || !acc.isLeaf) {
        discrepancies.push({
          severity: 'WARNING',
          sourceType: 'TAX_CONFIG',
          sourceId: tc.id,
          documentNo: null,
          date: '',
          description: `حساب ضريبة المخرجات (${tc.code}) غير صالح أو غير نشط/غير فرعي؛ تم استخدام الحساب الافتراضي`,
          expectedAmount: 0,
          recordedAmount: 0,
          difference: 0,
          expectedAmountDecimal: '0.00',
          recordedAmountDecimal: '0.00',
          differenceDecimal: '0.00',
        });
      }
    }
    if (tc.purchaseAccountId != null) {
      const acc = accById.get(tc.purchaseAccountId);
      if (!acc || !acc.isActive || !acc.isLeaf) {
        discrepancies.push({
          severity: 'WARNING',
          sourceType: 'TAX_CONFIG',
          sourceId: tc.id,
          documentNo: null,
          date: '',
          description: `حساب ضريبة المدخلات (${tc.code}) غير صالح أو غير نشط/غير فرعي؛ تم استخدام الحساب الافتراضي`,
          expectedAmount: 0,
          recordedAmount: 0,
          difference: 0,
          expectedAmountDecimal: '0.00',
          recordedAmountDecimal: '0.00',
          differenceDecimal: '0.00',
        });
      }
    }
  }
  for (const dualId of outAccIds) {
    if (inAccIds.has(dualId)) {
      const acc = accById.get(dualId);
      discrepancies.push({
        severity: 'WARNING',
        sourceType: 'TAX_ACCOUNT_DUAL',
        sourceId: dualId,
        documentNo: null,
        date: '',
        description: `الحساب الضريبي ${acc?.code ?? dualId} مربوط لكلٍ من المخرجات والمدخلات معاً`,
        expectedAmount: 0,
        recordedAmount: 0,
        difference: 0,
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: '0.00',
        differenceDecimal: '0.00',
      });
    }
  }

  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);

  const [sales, sRets, purchs, pRets, exps, allNonDraftJes] = await Promise.all([
    prisma.invoiceSales.findMany({
      where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) },
      include: { items: true },
    }),
    prisma.salesReturn.findMany({
      where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) },
      include: { items: true },
    }),
    prisma.invoicePurchase.findMany({
      where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) },
      include: { items: true },
    }),
    prisma.purchaseReturn.findMany({
      where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) },
      include: { items: true },
    }),
    prisma.expense.findMany({
      where: { status: 'posted', ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}) },
    }),
    prisma.journalEntry.findMany({
      where: { status: { in: ['posted', 'reversed'] } },
      include: { lines: true },
    }),
  ]);

  const snapByAcc = new Map<number, Prisma.Decimal>();
  const addSnap = (accId: number | null, amt: Prisma.Decimal) => {
    if (accId == null || isExactZeroDec(amt)) return;
    snapByAcc.set(accId, (snapByAcc.get(accId) ?? new Prisma.Decimal(0)).add(amt));
  };

  const allJesById = new Map(allNonDraftJes.map((j) => [j.id, j]));
  const jeBranchResAll = resolver.resolveJournalEntries(allNonDraftJes);
  const jeBySrc = new Map<string, Array<(typeof allNonDraftJes)[number]>>();
  for (const je of allNonDraftJes) {
    if (je.sourceType && je.sourceId != null) {
      const k = `${je.sourceType}:${je.sourceId}`;
      const list = jeBySrc.get(k);
      if (list) list.push(je);
      else jeBySrc.set(k, [je]);
    }
  }

  const flaggedUnresolvableJeIds = new Set<number>();

  const checkDocBranchAndDate = (
    sourceType: string,
    sourceId: number,
    docNo: number,
    docDate: string,
    docBranch: number | null,
    jes: Array<(typeof allNonDraftJes)[number]>
  ) => {
    if (docBranch == null && filter.branchId == null) {
      discrepancies.push({
        severity: 'WARNING',
        sourceType: 'UNRESOLVABLE_BRANCH',
        sourceId,
        documentNo: docNo,
        date: docDate,
        description: `تعذر تحديد فرع المستند (${sourceType} #${docNo}) لغياب بيانات الفرع والمستودع`,
        expectedAmount: 0,
        recordedAmount: 0,
        difference: 0,
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: '0.00',
        differenceDecimal: '0.00',
      });
    }
    if (jes.length > 1) {
      const expDec = new Prisma.Decimal(1);
      const recDec = new Prisma.Decimal(jes.length);
      const diffDec = recDec.sub(expDec);
      discrepancies.push({
        severity: 'ERROR',
        sourceType,
        sourceId,
        documentNo: docNo,
        date: docDate,
        description: `تعدد القيود المحاسبية (${sourceType} #${docNo}: ${jes.length} قيود)`,
        expectedAmount: 1,
        recordedAmount: jes.length,
        difference: jes.length - 1,
        expectedAmountDecimal: formatExactDec(expDec),
        recordedAmountDecimal: formatExactDec(recDec),
        differenceDecimal: formatExactDec(diffDec),
      });
    }
    for (const je of jes) {
      const jeDate = formatDateIso(je.date);
      if ((filter.fromDate && jeDate < filter.fromDate) || (filter.toDate && jeDate > filter.toDate)) {
        discrepancies.push({
          severity: 'ERROR',
          sourceType,
          sourceId,
          documentNo: docNo,
          date: jeDate,
          description: `تاريخ القيد (${jeDate}) خارج نطاق فلتر التقرير للمستند #${docNo} (${docDate})`,
          expectedAmount: 0,
          recordedAmount: 0,
          difference: 0,
          expectedAmountDecimal: '0.00',
          recordedAmountDecimal: '0.00',
          differenceDecimal: '0.00',
        });
      }
      const jeRes = jeBranchResAll.get(je.id) ?? resolver.resolveJournalEntry(je);
      const jeBr = jeRes.effectiveBranchId;
      if (jeRes.hasHeaderVsDocConflict || (docBranch != null && jeBr != null && jeBr !== docBranch)) {
        const expectedBr = docBranch ?? jeRes.docBranchId ?? 0;
        const recBr = jeRes.headerBranchId ?? jeBr ?? 0;
        const diffBr = expectedBr - recBr;
        discrepancies.push({
          severity: 'ERROR',
          sourceType,
          sourceId,
          documentNo: docNo,
          date: docDate,
          description: `فرع القيد (${recBr}) يختلف عن فرع المستند (${expectedBr}) للمستند #${docNo}`,
          expectedAmount: expectedBr,
          recordedAmount: recBr,
          difference: diffBr,
          expectedAmountDecimal: formatExactDec(expectedBr),
          recordedAmountDecimal: formatExactDec(recBr),
          differenceDecimal: formatExactDec(diffBr),
        });
      } else if (jeRes.isUnresolvable && filter.branchId == null) {
        flaggedUnresolvableJeIds.add(je.id);
        discrepancies.push({
          severity: 'WARNING',
          sourceType: 'UNRESOLVABLE_BRANCH',
          sourceId: je.id,
          documentNo: je.entryNo ?? je.id,
          date: jeDate,
          description: `تعذر تحديد فرع القيد #${je.entryNo ?? je.id} للمستند (${sourceType} #${docNo})`,
          expectedAmount: 0,
          recordedAmount: 0,
          difference: 0,
          expectedAmountDecimal: '0.00',
          recordedAmountDecimal: '0.00',
          differenceDecimal: '0.00',
        });
      }
    }
  };

  const postedSalesIdsInScope = new Set<number>();
  const postedSalesRetIdsInScope = new Set<number>();
  const postedPurchIdsInScope = new Set<number>();
  const postedPurchRetIdsInScope = new Set<number>();
  const postedExpIdsInScope = new Set<number>();

  // 1. Source document snapshots + doc-vs-JE validation
  for (const inv of sales) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById))
      continue;
    postedSalesIdsInScope.add(inv.id);
    const docBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
    const fx = inv.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(inv.taxAmount, fx);
    const headerAcc = resolveTaxAccountStrictTs(
      inv.taxConfigId,
      true,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = inv.items ?? [];
    if (items.some((i) => Number(i.taxAmount ?? 0) > 0)) {
      let sumLt = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumLt = sumLt.add(lt);
        const accId = resolveTaxAccountStrictTs(
          it.taxConfigId ?? inv.taxConfigId,
          true,
          tcById,
          accById,
          defaultOutId,
          defaultInId
        );
        addSnap(accId, lt);
      }
      const d = baseTax.sub(sumLt);
      if (!isExactZeroDec(d)) addSnap(headerAcc, d);
    } else {
      addSnap(headerAcc, baseTax);
    }

    const jes = [
      ...(jeBySrc.get(`INVOICE_SALES:${inv.id}`) ?? []),
      ...(jeBySrc.get(`SALES_INVOICE:${inv.id}`) ?? []),
    ].filter((j) => j.status === 'posted');
    checkDocBranchAndDate('SALES_INVOICE', inv.id, inv.no ?? inv.id, formatDateIso(inv.date), docBranch, jes);
    let jeTax = new Prisma.Decimal(0);
    for (const je of jes) {
      for (const l of je.lines) {
        if (outAccIds.has(l.accountId)) jeTax = jeTax.add(dec(l.credit).sub(dec(l.debit)));
      }
    }
    const diff = baseTax.sub(jeTax);
    if (!isZeroRounded2Dec(diff)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'SALES_INVOICE',
        sourceId: inv.id,
        documentNo: inv.no ?? inv.id,
        date: formatDateIso(inv.date),
        description: `اختلاف ضريبة المخرجات بين فاتورة المبيعات #${inv.no ?? inv.id} والقيد المحاسبي`,
        expectedAmount: round2Dec(baseTax),
        recordedAmount: round2Dec(jeTax),
        difference: round2Dec(diff),
        expectedAmountDecimal: formatExactDec(baseTax),
        recordedAmountDecimal: formatExactDec(jeTax),
        differenceDecimal: formatExactDec(diff),
      });
    }
  }

  for (const ret of sRets) {
    const docBranch =
      resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?? resolver.getSalesBranch(ret.saleId);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, docBranch, ret.warehouseId, whById))
      continue;
    postedSalesRetIdsInScope.add(ret.id);
    const fx = ret.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(ret.taxAmount, fx);
    const headerAcc = resolveTaxAccountStrictTs(
      ret.taxConfigId,
      true,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = ret.items ?? [];
    if (items.some((i) => Number(i.taxAmount ?? 0) > 0)) {
      let sumLt = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumLt = sumLt.add(lt);
        const accId = resolveTaxAccountStrictTs(
          it.taxConfigId ?? ret.taxConfigId,
          true,
          tcById,
          accById,
          defaultOutId,
          defaultInId
        );
        addSnap(accId, lt.neg());
      }
      const d = baseTax.sub(sumLt);
      if (!isExactZeroDec(d)) addSnap(headerAcc, d.neg());
    } else {
      addSnap(headerAcc, baseTax.neg());
    }

    const jes = (jeBySrc.get(`SALES_RETURN:${ret.id}`) ?? []).filter((j) => j.status === 'posted');
    checkDocBranchAndDate(
      'SALES_RETURN',
      ret.id,
      ret.invoiceNo ?? ret.id,
      formatDateIso(ret.date),
      docBranch,
      jes
    );
    let jeTax = new Prisma.Decimal(0);
    for (const je of jes) {
      for (const l of je.lines) {
        if (outAccIds.has(l.accountId)) jeTax = jeTax.add(dec(l.debit).sub(dec(l.credit)));
      }
    }
    const diff = baseTax.sub(jeTax);
    if (!isZeroRounded2Dec(diff)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'SALES_RETURN',
        sourceId: ret.id,
        documentNo: ret.invoiceNo ?? ret.id,
        date: formatDateIso(ret.date),
        description: `اختلاف ضريبة مردود المبيعات #${ret.invoiceNo ?? ret.id} مع القيد المحاسبي`,
        expectedAmount: round2Dec(baseTax),
        recordedAmount: round2Dec(jeTax),
        difference: round2Dec(diff),
        expectedAmountDecimal: formatExactDec(baseTax),
        recordedAmountDecimal: formatExactDec(jeTax),
        differenceDecimal: formatExactDec(diff),
      });
    }
  }

  for (const inv of purchs) {
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById))
      continue;
    postedPurchIdsInScope.add(inv.id);
    const docBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
    const fx = inv.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(inv.taxAmount, fx);
    const headerAcc = resolveTaxAccountStrictTs(
      inv.taxConfigId,
      false,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = inv.items ?? [];
    if (items.some((i) => Number(i.taxAmount ?? 0) > 0)) {
      let sumLt = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumLt = sumLt.add(lt);
        const accId = resolveTaxAccountStrictTs(
          it.taxConfigId ?? inv.taxConfigId,
          false,
          tcById,
          accById,
          defaultOutId,
          defaultInId
        );
        addSnap(accId, lt);
      }
      const d = baseTax.sub(sumLt);
      if (!isExactZeroDec(d)) addSnap(headerAcc, d);
    } else {
      addSnap(headerAcc, baseTax);
    }

    const jes = [
      ...(jeBySrc.get(`INVOICE_PURCHASE:${inv.id}`) ?? []),
      ...(jeBySrc.get(`PURCHASE_INVOICE:${inv.id}`) ?? []),
    ].filter((j) => j.status === 'posted');
    checkDocBranchAndDate(
      'PURCHASE_INVOICE',
      inv.id,
      inv.invoiceNo ?? inv.id,
      formatDateIso(inv.date),
      docBranch,
      jes
    );
    let jeTax = new Prisma.Decimal(0);
    for (const je of jes) {
      for (const l of je.lines) {
        if (inAccIds.has(l.accountId)) jeTax = jeTax.add(dec(l.debit).sub(dec(l.credit)));
      }
    }
    const diff = baseTax.sub(jeTax);
    if (!isZeroRounded2Dec(diff)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'PURCHASE_INVOICE',
        sourceId: inv.id,
        documentNo: inv.invoiceNo ?? inv.id,
        date: formatDateIso(inv.date),
        description: `اختلاف ضريبة المدخلات بين فاتورة المشتريات #${inv.invoiceNo ?? inv.id} والقيد المحاسبي`,
        expectedAmount: round2Dec(baseTax),
        recordedAmount: round2Dec(jeTax),
        difference: round2Dec(diff),
        expectedAmountDecimal: formatExactDec(baseTax),
        recordedAmountDecimal: formatExactDec(jeTax),
        differenceDecimal: formatExactDec(diff),
      });
    }
  }

  for (const ret of pRets) {
    const docBranch =
      resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?? resolver.getPurchaseBranch(ret.purchaseId);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, docBranch, ret.warehouseId, whById))
      continue;
    postedPurchRetIdsInScope.add(ret.id);
    const fx = ret.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(ret.taxAmount, fx);
    const headerAcc = resolveTaxAccountStrictTs(
      ret.taxConfigId,
      false,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = ret.items ?? [];
    if (items.some((i) => Number(i.taxAmount ?? 0) > 0)) {
      let sumLt = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumLt = sumLt.add(lt);
        const accId = resolveTaxAccountStrictTs(
          it.taxConfigId ?? ret.taxConfigId,
          false,
          tcById,
          accById,
          defaultOutId,
          defaultInId
        );
        addSnap(accId, lt.neg());
      }
      const d = baseTax.sub(sumLt);
      if (!isExactZeroDec(d)) addSnap(headerAcc, d.neg());
    } else {
      addSnap(headerAcc, baseTax.neg());
    }

    const jes = (jeBySrc.get(`PURCHASE_RETURN:${ret.id}`) ?? []).filter((j) => j.status === 'posted');
    checkDocBranchAndDate(
      'PURCHASE_RETURN',
      ret.id,
      ret.invoiceNo ?? ret.id,
      formatDateIso(ret.date),
      docBranch,
      jes
    );
    let jeTax = new Prisma.Decimal(0);
    for (const je of jes) {
      for (const l of je.lines) {
        if (inAccIds.has(l.accountId)) jeTax = jeTax.add(dec(l.credit).sub(dec(l.debit)));
      }
    }
    const diff = baseTax.sub(jeTax);
    if (!isZeroRounded2Dec(diff)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'PURCHASE_RETURN',
        sourceId: ret.id,
        documentNo: ret.invoiceNo ?? ret.id,
        date: formatDateIso(ret.date),
        description: `اختلاف ضريبة مردود المشتريات #${ret.invoiceNo ?? ret.id} مع القيد المحاسبي`,
        expectedAmount: round2Dec(baseTax),
        recordedAmount: round2Dec(jeTax),
        difference: round2Dec(diff),
        expectedAmountDecimal: formatExactDec(baseTax),
        recordedAmountDecimal: formatExactDec(jeTax),
        differenceDecimal: formatExactDec(diff),
      });
    }
  }

  for (const exp of exps) {
    if (!matchesBranchDoc(filter.branchId, null, exp.branchId, null, whById)) continue;
    postedExpIdsInScope.add(exp.id);
    const docBranch = exp.branchId ?? null;
    const baseTax = toBaseDecExact(exp.taxAmount, exp.exchangeRate ?? 1);
    const accId = resolveTaxAccountStrictTs(
      exp.taxConfigId,
      false,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    addSnap(accId, baseTax);

    const candidateJes = new Map<number, (typeof allNonDraftJes)[number]>();
    if (exp.journalEntryId != null) {
      const linked = allJesById.get(exp.journalEntryId);
      if (linked) candidateJes.set(linked.id, linked);
    }
    for (const j of jeBySrc.get(`EXPENSE:${exp.id}`) ?? []) candidateJes.set(j.id, j);
    const jes = Array.from(candidateJes.values()).filter((j) => j.status === 'posted');
    checkDocBranchAndDate('EXPENSE', exp.id, exp.no, formatDateIso(exp.date), docBranch, jes);
    let jeTax = new Prisma.Decimal(0);
    for (const je of jes) {
      for (const l of je.lines) {
        if (inAccIds.has(l.accountId)) jeTax = jeTax.add(dec(l.debit).sub(dec(l.credit)));
      }
    }
    const diff = baseTax.sub(jeTax);
    if (!isZeroRounded2Dec(diff)) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'EXPENSE',
        sourceId: exp.id,
        documentNo: exp.no,
        date: formatDateIso(exp.date),
        description: `اختلاف ضريبة المدخلات في المصروف #${exp.no} مع القيد المحاسبي`,
        expectedAmount: round2Dec(baseTax),
        recordedAmount: round2Dec(jeTax),
        difference: round2Dec(diff),
        expectedAmountDecimal: formatExactDec(baseTax),
        recordedAmountDecimal: formatExactDec(jeTax),
        differenceDecimal: formatExactDec(diff),
      });
    }
  }

  // 2. Period Tax Journal Lines & Manual/Reversal/Orphan/Branch Conflict Inspection
  const periodJes = allNonDraftJes.filter((je) => {
    const dt = formatDateIso(je.date);
    if (filter.fromDate && dt < filter.fromDate) return false;
    if (filter.toDate && dt > filter.toDate) return false;
    return true;
  });

  const subledgerTaxSources = new Set([
    'INVOICE_SALES',
    'SALES_INVOICE',
    'SALES_RETURN',
    'INVOICE_PURCHASE',
    'PURCHASE_INVOICE',
    'PURCHASE_RETURN',
    'EXPENSE',
  ]);
  const automatedTaxSources = new Set([...subledgerTaxSources, 'REVERSAL']);
  const manualAdjByAcc = new Map<number, Prisma.Decimal>();
  const jeDebitByAcc = new Map<number, Prisma.Decimal>();
  const jeCreditByAcc = new Map<number, Prisma.Decimal>();
  const flaggedConflictJeIds = new Set<number>();

  for (const je of periodJes) {
    const dt = formatDateIso(je.date);
    const jeRes = jeBranchResAll.get(je.id) ?? resolver.resolveJournalEntry(je);
    const scopedTaxLines: typeof je.lines = [];

    for (const l of je.lines) {
      if (!allTaxIdSet.has(l.accountId)) continue;
      const lineRes = resolver.resolveJournalLine(l, je);
      const relevantToFilter =
        filter.branchId == null ||
        lineRes.effectiveBranchId === filter.branchId ||
        l.branchId === filter.branchId ||
        jeRes.headerBranchId === filter.branchId ||
        jeRes.docBranchId === filter.branchId;

      if ((lineRes.hasHeaderVsLineConflict || lineRes.hasLineVsDocConflict) && relevantToFilter) {
        if (!flaggedConflictJeIds.has(je.id)) {
          flaggedConflictJeIds.add(je.id);
          const expectedBr = jeRes.headerBranchId ?? jeRes.docBranchId ?? 0;
          const recBr = l.branchId ?? 0;
          const diffBr = expectedBr - recBr;
          discrepancies.push({
            severity: 'ERROR',
            sourceType: 'BRANCH_CONFLICT',
            sourceId: je.id,
            documentNo: je.entryNo ?? je.id,
            date: dt,
            description: `تعارض فرع سطر القيد (${recBr}) مع فرع الرأس/المستند (${expectedBr}) في القيد #${je.entryNo ?? je.id}`,
            expectedAmount: expectedBr,
            recordedAmount: recBr,
            difference: diffBr,
            expectedAmountDecimal: formatExactDec(expectedBr),
            recordedAmountDecimal: formatExactDec(recBr),
            differenceDecimal: formatExactDec(diffBr),
          });
        }
      }

      if (filter.branchId != null && lineRes.effectiveBranchId !== filter.branchId) {
        continue;
      }
      scopedTaxLines.push(l);
    }

    if (scopedTaxLines.length === 0) continue;

    if (filter.branchId == null && jeRes.isUnresolvable && !flaggedUnresolvableJeIds.has(je.id)) {
      flaggedUnresolvableJeIds.add(je.id);
      let grossMove = new Prisma.Decimal(0);
      for (const l of scopedTaxLines) grossMove = grossMove.add(dec(l.debit)).add(dec(l.credit));
      discrepancies.push({
        severity: 'WARNING',
        sourceType: 'UNRESOLVABLE_BRANCH',
        sourceId: je.id,
        documentNo: je.entryNo ?? je.id,
        date: dt,
        description: `قيد ضريبي #${je.entryNo ?? je.id} بدون فرع محدد (غير قابل للتحديد)`,
        expectedAmount: 0,
        recordedAmount: round2Dec(grossMove),
        difference: round2Dec(grossMove),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(grossMove),
        differenceDecimal: formatExactDec(grossMove),
      });
    }

    for (const l of scopedTaxLines) {
      jeDebitByAcc.set(l.accountId, (jeDebitByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.debit)));
      jeCreditByAcc.set(l.accountId, (jeCreditByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.credit)));
    }

    const src = je.sourceType ?? 'MANUAL';
    if (!automatedTaxSources.has(src)) {
      let grossMove = new Prisma.Decimal(0);
      for (const l of scopedTaxLines) {
        grossMove = grossMove.add(dec(l.debit)).add(dec(l.credit));
        const acc = accById.get(l.accountId);
        if (!acc) continue;
        const signed =
          acc.normalBalance === 'CREDIT' ? dec(l.credit).sub(dec(l.debit)) : dec(l.debit).sub(dec(l.credit));
        manualAdjByAcc.set(l.accountId, (manualAdjByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(signed));
      }
      discrepancies.push({
        severity: 'WARNING',
        sourceType: src,
        sourceId: je.id,
        documentNo: je.entryNo ?? je.id,
        date: dt,
        description: `قيد يدوي/تسوية يؤثر على حساب الضريبة (${je.description ?? ''})`,
        expectedAmount: 0,
        recordedAmount: round2Dec(grossMove),
        difference: round2Dec(grossMove),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(grossMove),
        differenceDecimal: formatExactDec(grossMove),
      });
    } else if (src === 'REVERSAL') {
      let rootOrig = je.reversalOfId != null ? allJesById.get(je.reversalOfId) : undefined;
      const visitedRev = new Set<number>([je.id]);
      let hop = 0;
      while (rootOrig && rootOrig.sourceType === 'REVERSAL' && rootOrig.reversalOfId != null && hop < 5) {
        if (visitedRev.has(rootOrig.id)) break;
        visitedRev.add(rootOrig.id);
        rootOrig = allJesById.get(rootOrig.reversalOfId);
        hop++;
      }
      if (!rootOrig || !subledgerTaxSources.has(rootOrig.sourceType ?? '')) {
        let grossMove = new Prisma.Decimal(0);
        for (const l of scopedTaxLines) {
          grossMove = grossMove.add(dec(l.debit)).add(dec(l.credit));
          const acc = accById.get(l.accountId);
          if (!acc) continue;
          const signed =
            acc.normalBalance === 'CREDIT' ? dec(l.credit).sub(dec(l.debit)) : dec(l.debit).sub(dec(l.credit));
          manualAdjByAcc.set(l.accountId, (manualAdjByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(signed));
        }
        discrepancies.push({
          severity: 'WARNING',
          sourceType: 'REVERSAL',
          sourceId: je.id,
          documentNo: je.entryNo ?? je.id,
          date: dt,
          description: `قيد عكس يدوي يؤثر على حساب الضريبة (${je.description ?? ''})`,
          expectedAmount: 0,
          recordedAmount: round2Dec(grossMove),
          difference: round2Dec(grossMove),
          expectedAmountDecimal: '0.00',
          recordedAmountDecimal: formatExactDec(grossMove),
          differenceDecimal: formatExactDec(grossMove),
        });
      } else {
        const origDt = formatDateIso(rootOrig.date);
        if ((filter.fromDate && origDt < filter.fromDate) || (filter.toDate && origDt > filter.toDate)) {
          let grossMove = new Prisma.Decimal(0);
          for (const l of scopedTaxLines) grossMove = grossMove.add(dec(l.debit)).add(dec(l.credit));
          discrepancies.push({
            severity: 'WARNING',
            sourceType: 'REVERSAL_CROSS_PERIOD',
            sourceId: je.id,
            documentNo: je.entryNo ?? je.id,
            date: dt,
            description: `قيد عكس مستند ضريبي (${rootOrig.sourceType}) مرحّل في فترة سابقة (${origDt})`,
            expectedAmount: 0,
            recordedAmount: round2Dec(grossMove),
            difference: round2Dec(grossMove),
            expectedAmountDecimal: '0.00',
            recordedAmountDecimal: formatExactDec(grossMove),
            differenceDecimal: formatExactDec(grossMove),
          });
        }
      }
    } else if (je.status === 'posted') {
      let inScope = true;
      if (src === 'INVOICE_SALES' || src === 'SALES_INVOICE')
        inScope = je.sourceId != null && postedSalesIdsInScope.has(je.sourceId);
      else if (src === 'SALES_RETURN')
        inScope = je.sourceId != null && postedSalesRetIdsInScope.has(je.sourceId);
      else if (src === 'INVOICE_PURCHASE' || src === 'PURCHASE_INVOICE')
        inScope = je.sourceId != null && postedPurchIdsInScope.has(je.sourceId);
      else if (src === 'PURCHASE_RETURN')
        inScope = je.sourceId != null && postedPurchRetIdsInScope.has(je.sourceId);
      else if (src === 'EXPENSE') inScope = je.sourceId != null && postedExpIdsInScope.has(je.sourceId);
      if (!inScope) {
        let grossMove = new Prisma.Decimal(0);
        for (const l of scopedTaxLines) grossMove = grossMove.add(dec(l.debit)).add(dec(l.credit));
        discrepancies.push({
          severity: 'ERROR',
          sourceType: src,
          sourceId: je.id,
          documentNo: je.entryNo ?? je.id,
          date: dt,
          description: `قيد ضريبي لمستند (${src} #${je.sourceId ?? 0}) غير مرحّل أو خارج نطاق المستندات`,
          expectedAmount: 0,
          recordedAmount: round2Dec(grossMove),
          difference: round2Dec(grossMove),
          expectedAmountDecimal: '0.00',
          recordedAmountDecimal: formatExactDec(grossMove),
          differenceDecimal: formatExactDec(grossMove),
        });
      }
    }
  }

  // 3. Independent General Ledger Engine via exact Trial Balance internals + GlBalance cross-check
  const tbInternal = await computeTrialBalanceInternal(
    {
      ...filter,
      accountId: null,
      search: null,
      includeZeroBalances: true,
      page: 1,
      pageSize: 500,
    },
    resolver
  );
  const tbExactByAccId = tbInternal.exactByAccountId;

  const glBalanceByAcc = new Map<number, Prisma.Decimal>();
  const monthRanges = isFullMonthRange(filter.fromDate, filter.toDate);
  if (
    monthRanges &&
    monthRanges.length > 0 &&
    !filter.branchId &&
    !filter.warehouseId &&
    typeof (prisma as any).glBalance?.findMany === 'function'
  ) {
    const monthKeySet = new Set(monthRanges.map((m) => `${m.year}-${m.month}`));
    const glTableRows = await prisma.glBalance.findMany({
      where: {
        accountId: { in: allTaxAccIds },
        branchId: null,
      },
    });
    for (const row of glTableRows) {
      if (!monthKeySet.has(`${row.year}-${row.month}`)) continue;
      const acc = accById.get(row.accountId);
      if (!acc) continue;
      const mov =
        acc.normalBalance === 'CREDIT'
          ? dec(row.credit).sub(dec(row.debit))
          : dec(row.debit).sub(dec(row.credit));
      glBalanceByAcc.set(row.accountId, (glBalanceByAcc.get(row.accountId) ?? new Prisma.Decimal(0)).add(mov));
    }
  }

  // 4. Independent Tax Report exact per-account totals (no snapVal fallback!)
  const reportExactByAccId = taxInternal.netSubledgerTaxByAccount;

  const accountChecks: any[] = [];
  let outSnapTot = new Prisma.Decimal(0);
  let outJeTot = new Prisma.Decimal(0);
  let outGlTot = new Prisma.Decimal(0);
  let inSnapTot = new Prisma.Decimal(0);
  let inJeTot = new Prisma.Decimal(0);
  let inGlTot = new Prisma.Decimal(0);
  let glOpenPayable = new Prisma.Decimal(0);
  let glClosePayable = new Prisma.Decimal(0);

  for (const accId of allTaxAccIds) {
    const acc = accById.get(accId);
    if (!acc) continue;
    const isOutput =
      outAccIds.has(accId) && !inAccIds.has(accId)
        ? true
        : inAccIds.has(accId) && !outAccIds.has(accId)
        ? false
        : acc.normalBalance === 'CREDIT';

    const snapVal = snapByAcc.get(accId) ?? new Prisma.Decimal(0);

    const jeD = jeDebitByAcc.get(accId) ?? new Prisma.Decimal(0);
    const jeC = jeCreditByAcc.get(accId) ?? new Prisma.Decimal(0);
    const jeSigned = acc.normalBalance === 'CREDIT' ? jeC.sub(jeD) : jeD.sub(jeC);
    const jeGrossPeriod = jeD.add(jeC);

    const tbExact = tbExactByAccId.get(accId);
    const glOpen = tbExact
      ? acc.normalBalance === 'CREDIT'
        ? tbExact.openCredit.sub(tbExact.openDebit)
        : tbExact.openDebit.sub(tbExact.openCredit)
      : new Prisma.Decimal(0);
    const glSigned = tbExact
      ? acc.normalBalance === 'CREDIT'
        ? tbExact.periodCredit.sub(tbExact.periodDebit)
        : tbExact.periodDebit.sub(tbExact.periodCredit)
      : new Prisma.Decimal(0);
    const glClose = tbExact
      ? acc.normalBalance === 'CREDIT'
        ? tbExact.closeCredit.sub(tbExact.closeDebit)
        : tbExact.closeDebit.sub(tbExact.closeCredit)
      : new Prisma.Decimal(0);
    const glGrossPeriod = tbExact ? tbExact.periodDebit.add(tbExact.periodCredit) : new Prisma.Decimal(0);
    const glGrossOpen = tbExact ? tbExact.openDebit.add(tbExact.openCredit) : new Prisma.Decimal(0);

    const glTableVal = glBalanceByAcc.get(accId) ?? null;

    const isUntouchedExtra =
      isExactZeroDec(snapVal) &&
      isExactZeroDec(jeGrossPeriod) &&
      isExactZeroDec(glGrossPeriod) &&
      isExactZeroDec(glGrossOpen) &&
      isExactZeroDec(glOpen) &&
      isExactZeroDec(glClose);

    if (extraTaxAccountIds.has(accId) && isUntouchedExtra) {
      continue;
    }
    if (
      extraTaxAccountIds.has(accId) &&
      (!isExactZeroDec(jeGrossPeriod) ||
        !isExactZeroDec(glGrossPeriod) ||
        !isExactZeroDec(glOpen) ||
        !isExactZeroDec(glClose))
    ) {
      const recMovement = !isExactZeroDec(glSigned)
        ? glSigned
        : Prisma.Decimal.max(glGrossPeriod, jeGrossPeriod);
      discrepancies.push({
        severity: 'WARNING',
        sourceType: 'TAX_ACCOUNT_UNLINKED',
        sourceId: acc.id,
        documentNo: null,
        date: '',
        description: `حركة على حساب ضريبي (${acc.code} - ${acc.name}) غير مربوط بأي إعداد ضريبي`,
        expectedAmount: 0,
        recordedAmount: round2Dec(recMovement),
        difference: round2Dec(recMovement),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(recMovement),
        differenceDecimal: formatExactDec(recMovement),
      });
    }

    const isCompletelyUnusedInactive =
      !acc.isActive &&
      isExactZeroDec(snapVal) &&
      isExactZeroDec(jeGrossPeriod) &&
      isExactZeroDec(glGrossPeriod) &&
      isExactZeroDec(glOpen) &&
      isExactZeroDec(glClose);
    if (isCompletelyUnusedInactive) {
      continue;
    }

    if (glTableVal !== null && !isExactZeroDec(glSigned.sub(glTableVal))) {
      const drift = glSigned.sub(glTableVal);
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'GL_BALANCE_DRIFT',
        sourceId: acc.id,
        documentNo: null,
        date: '',
        description: `انحراف جدول الأرصدة الشهرية GlBalance عن قيود الأستاذ لحساب ${acc.code} - ${acc.name}`,
        expectedAmount: round2Dec(glSigned),
        recordedAmount: round2Dec(glTableVal),
        difference: round2Dec(drift),
        expectedAmountDecimal: formatExactDec(glSigned),
        recordedAmountDecimal: formatExactDec(glTableVal),
        differenceDecimal: formatExactDec(drift),
      });
    }

    const reportSide = reportExactByAccId.get(accId) ?? new Prisma.Decimal(0);
    const manualAdj = manualAdjByAcc.get(accId) ?? new Prisma.Decimal(0);

    if (isOutput) {
      outSnapTot = outSnapTot.add(snapVal);
      outJeTot = outJeTot.add(jeSigned);
      outGlTot = outGlTot.add(glSigned);
      glOpenPayable = glOpenPayable.add(glOpen);
      glClosePayable = glClosePayable.add(glClose);
    } else {
      inSnapTot = inSnapTot.add(snapVal);
      inJeTot = inJeTot.add(jeSigned);
      inGlTot = inGlTot.add(glSigned);
      glOpenPayable = glOpenPayable.sub(glOpen);
      glClosePayable = glClosePayable.sub(glClose);
    }

    const sVsJ = snapVal.sub(jeSigned);
    const jVsG = jeSigned.sub(glSigned);
    const gVsR = glSigned.sub(reportSide);
    const rowReconciled = isZeroRounded2Dec(sVsJ) && isExactZeroDec(jVsG) && isZeroRounded2Dec(gVsR);

    accountChecks.push({
      accountId: acc.id,
      accountCode: acc.code,
      accountName: acc.name,
      normalBalance: acc.normalBalance,
      invoiceSnapshotTotal: round2Dec(snapVal),
      journalTaxLinesTotal: round2Dec(jeSigned),
      glLedgerBalance: round2Dec(glSigned),
      reportTaxTotal: round2Dec(reportSide),
      invoiceVsJournalDiff: round2Dec(sVsJ),
      journalVsGlDiff: round2Dec(jVsG),
      glVsReportDiff: round2Dec(gVsR),
      isReconciled: rowReconciled,
      isOutputSide: isOutput,
      glOpeningBalance: round2Dec(glOpen),
      glClosingBalance: round2Dec(glClose),
      manualAdjustmentsTotal: round2Dec(manualAdj),
      glBalanceTableAmount: glTableVal !== null ? round2Dec(glTableVal) : null,
      invoiceSnapshotTotalDecimal: formatExactDec(snapVal),
      journalTaxLinesTotalDecimal: formatExactDec(jeSigned),
      glLedgerBalanceDecimal: formatExactDec(glSigned),
      reportTaxTotalDecimal: formatExactDec(reportSide),
      invoiceVsJournalDiffDecimal: formatExactDec(sVsJ),
      journalVsGlDiffDecimal: formatExactDec(jVsG),
      glVsReportDiffDecimal: formatExactDec(gVsR),
      glOpeningBalanceDecimal: formatExactDec(glOpen),
      glClosingBalanceDecimal: formatExactDec(glClose),
      manualAdjustmentsTotalDecimal: formatExactDec(manualAdj),
      glBalanceTableAmountDecimal: glTableVal !== null ? formatExactDec(glTableVal) : null,
    });
  }

  const netSnapPayable = outSnapTot.sub(inSnapTot);
  const netJePayable = outJeTot.sub(inJeTot);
  const netGlPayable = outGlTot.sub(inGlTot);
  const netRepPayable = taxInternal.netTaxPayableExact;

  const isFullyReconciled =
    discrepancies.every((d) => d.severity !== 'ERROR') &&
    accountChecks.every((c) => c.isReconciled) &&
    isZeroRounded2Dec(netSnapPayable.sub(netJePayable)) &&
    isExactZeroDec(netJePayable.sub(netGlPayable)) &&
    isZeroRounded2Dec(netGlPayable.sub(netRepPayable));

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    outputTaxSnapshotTotal: round2Dec(outSnapTot),
    outputTaxJournalTotal: round2Dec(outJeTot),
    outputTaxGlBalance: round2Dec(outGlTot),
    outputTaxReportTotal: taxReport.netOutputTax,
    inputTaxSnapshotTotal: round2Dec(inSnapTot),
    inputTaxJournalTotal: round2Dec(inJeTot),
    inputTaxGlBalance: round2Dec(inGlTot),
    inputTaxReportTotal: taxReport.netRecoverableInputTax,
    netSnapshotPayable: round2Dec(netSnapPayable),
    netJournalPayable: round2Dec(netJePayable),
    netGlPayable: round2Dec(netGlPayable),
    netReportPayable: taxReport.netTaxPayable,
    isFullyReconciled,
    accountChecks,
    discrepancies,
    manualTaxAdjustments: taxReport.manualTaxAdjustments,
    glOpeningNetPayable: round2Dec(glOpenPayable),
    glClosingNetPayable: round2Dec(glClosePayable),
    outputTaxSnapshotTotalDecimal: formatExactDec(outSnapTot),
    outputTaxJournalTotalDecimal: formatExactDec(outJeTot),
    outputTaxGlBalanceDecimal: formatExactDec(outGlTot),
    outputTaxReportTotalDecimal: taxReport.netOutputTaxDecimal,
    inputTaxSnapshotTotalDecimal: formatExactDec(inSnapTot),
    inputTaxJournalTotalDecimal: formatExactDec(inJeTot),
    inputTaxGlBalanceDecimal: formatExactDec(inGlTot),
    inputTaxReportTotalDecimal: taxReport.netRecoverableInputTaxDecimal,
    netSnapshotPayableDecimal: formatExactDec(netSnapPayable),
    netJournalPayableDecimal: formatExactDec(netJePayable),
    netGlPayableDecimal: formatExactDec(netGlPayable),
    netReportPayableDecimal: taxReport.netTaxPayableDecimal,
    manualTaxAdjustmentsDecimal: taxReport.manualTaxAdjustmentsDecimal,
    glOpeningNetPayableDecimal: formatExactDec(glOpenPayable),
    glClosingNetPayableDecimal: formatExactDec(glClosePayable),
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
