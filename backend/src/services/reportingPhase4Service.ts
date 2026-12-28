import { AccountType, Prisma, SystemAccountKey } from '@prisma/client';
import {
  DomainError,
  dec,
  formatDateIso,
  prisma,
  roundMoney,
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
import {
  BackendBranchResolver,
  formatExactDec,
  isExactZeroDec,
  isZeroRounded2Dec,
  round2Dec,
  toBaseDecExact,
} from './branchResolution';
import {
  computeInvoiceBalanceBaseDec,
  loadPostedPurchaseReturnCreditBaseMap,
  loadPostedSalesReturnCreditBaseMap,
  loadPurchasePaymentAllocationBaseMap,
  loadSalesReceiptAllocationBaseMap,
} from './invoiceBalanceService';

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
  currencyId?: number | null;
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
    currencyId: raw.currencyId ?? null,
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
  return effectiveTaxableForeignDec(totalAmount, discountTotal, taxableAmount, isTaxInclusive).toNumber();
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
          currencyId: true,
        },
      },
    },
  });

  const openD = new Map<number, Prisma.Decimal>();
  const openC = new Map<number, Prisma.Decimal>();
  const perD = new Map<number, Prisma.Decimal>();
  const perC = new Map<number, Prisma.Decimal>();

  for (const l of lines) {
    if (filter.currencyId != null && (l.currencyId ?? l.journalEntry.currencyId) !== filter.currencyId) {
      continue;
    }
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

function compareDecimalAmounts(curDec: Prisma.Decimal, prevDec: Prisma.Decimal) {
  const diff = curDec.sub(prevDec);
  const pct = prevDec.isZero()
    ? null
    : diff.div(prevDec.abs()).mul(100).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber();
  return {
    currentDec: curDec,
    previousDec: prevDec,
    differenceDec: diff,
    percentChange: pct,
  };
}

function fmtQtyDec(value: Prisma.Decimal): string {
  const rounded = value.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  if (rounded.isZero()) return '0';
  return rounded.toString();
}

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
      const creditNet = c.sub(d);
      const debitNet = d.sub(c);
      const nonZero = !isExactZeroDec(creditNet);
      if (sKey === SystemAccountKey.SALES_RETURN || acc.code === '3102') {
        salesReturns = salesReturns.add(debitNet);
        if (nonZero || includeZeroBalances) {
          const neg = debitNet.neg();
          revenueLines.push({
            code: acc.code,
            label: acc.name,
            amount: round2Dec(neg),
            section: 'REVENUE_CONTRA',
            amountDecimal: formatExactDec(neg),
          });
        }
      } else if (acc.code === '3103') {
        salesDiscounts = salesDiscounts.add(debitNet);
        if (nonZero || includeZeroBalances) {
          const neg = debitNet.neg();
          revenueLines.push({
            code: acc.code,
            label: acc.name,
            amount: round2Dec(neg),
            section: 'REVENUE_CONTRA',
            amountDecimal: formatExactDec(neg),
          });
        }
      } else if (sKey === SystemAccountKey.REVENUE || acc.code.startsWith('31')) {
        grossRevenue = grossRevenue.add(creditNet);
        if (nonZero || includeZeroBalances) {
          revenueLines.push({
            code: acc.code,
            label: acc.name,
            amount: round2Dec(creditNet),
            section: 'REVENUE',
            amountDecimal: formatExactDec(creditNet),
          });
        }
      } else {
        otherIncome = otherIncome.add(creditNet);
        if (nonZero || includeZeroBalances) {
          otherIncomeLines.push({
            code: acc.code,
            label: acc.name,
            amount: round2Dec(creditNet),
            section: 'OTHER_INCOME',
            amountDecimal: formatExactDec(creditNet),
          });
        }
      }
    } else {
      const debitNet = d.sub(c);
      const nonZero = !isExactZeroDec(debitNet);
      if (
        sKey === SystemAccountKey.COGS ||
        sKey === SystemAccountKey.PURCHASES ||
        sKey === SystemAccountKey.PURCHASE_RETURN ||
        ['4101', '4102', '4103', '4104'].includes(acc.code)
      ) {
        cogs = cogs.add(debitNet);
        if (nonZero || includeZeroBalances) {
          cogsLines.push({
            code: acc.code,
            label: acc.name,
            amount: round2Dec(debitNet),
            section: 'COGS',
            amountDecimal: formatExactDec(debitNet),
          });
        }
      } else if (sKey === SystemAccountKey.ADJUSTMENT || sKey === SystemAccountKey.FX_LOSS || sKey === SystemAccountKey.FX_GAIN) {
        if (sKey === SystemAccountKey.FX_GAIN || (debitNet.lt(0) && sKey !== SystemAccountKey.ADJUSTMENT)) {
          const neg = debitNet.neg();
          otherIncome = otherIncome.add(neg);
          if (nonZero || includeZeroBalances) {
            otherIncomeLines.push({
              code: acc.code,
              label: acc.name,
              amount: round2Dec(neg),
              section: 'OTHER_INCOME',
              amountDecimal: formatExactDec(neg),
            });
          }
        } else {
          otherExpenses = otherExpenses.add(debitNet);
          if (nonZero || includeZeroBalances) {
            otherExpenseLines.push({
              code: acc.code,
              label: acc.name,
              amount: round2Dec(debitNet),
              section: 'OTHER_EXPENSE',
              amountDecimal: formatExactDec(debitNet),
            });
          }
        }
      } else {
        operatingExpenses = operatingExpenses.add(debitNet);
        if (nonZero || includeZeroBalances) {
          operatingExpenseLines.push({
            code: acc.code,
            label: acc.name,
            amount: round2Dec(debitNet),
            section: 'OPERATING_EXPENSE',
            amountDecimal: formatExactDec(debitNet),
          });
        }
      }
    }
  }

  const netSales = grossRevenue.sub(salesReturns).sub(salesDiscounts);
  const grossProfit = netSales.sub(cogs);
  const netProfit = grossProfit.sub(operatingExpenses).add(otherIncome).sub(otherExpenses);

  return {
    grossRevenueDec: grossRevenue,
    salesReturnsDec: salesReturns,
    salesDiscountsDec: salesDiscounts,
    netSalesDec: netSales,
    cogsDec: cogs,
    grossProfitDec: grossProfit,
    operatingExpensesDec: operatingExpenses,
    otherIncomeDec: otherIncome,
    otherExpensesDec: otherExpenses,
    netProfitDec: netProfit,
    grossRevenue: round2Dec(grossRevenue),
    salesReturns: round2Dec(salesReturns),
    salesDiscounts: round2Dec(salesDiscounts),
    netSales: round2Dec(netSales),
    cogs: round2Dec(cogs),
    grossProfit: round2Dec(grossProfit),
    operatingExpenses: round2Dec(operatingExpenses),
    otherIncome: round2Dec(otherIncome),
    otherExpenses: round2Dec(otherExpenses),
    netProfit: round2Dec(netProfit),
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
    const pMap = new Map(prevLines.map((l) => [l.code, dec(l.amountDecimal ?? l.amount)]));
    return curLines.map((l) => {
      const cDec = dec(l.amountDecimal ?? l.amount);
      const pDec = pMap.get(l.code) ?? new Prisma.Decimal(0);
      const cmp = compareDecimalAmounts(cDec, pDec);
      return {
        ...l,
        comparisonAmount: round2Dec(cmp.previousDec),
        difference: round2Dec(cmp.differenceDec),
        percentChange: cmp.percentChange,
        comparisonAmountDecimal: formatExactDec(cmp.previousDec),
        differenceDecimal: formatExactDec(cmp.differenceDec),
      };
    });
  };

  const comparison = prev
    ? ([
        ['grossRevenue', 'إجمالي الإيرادات', cur.grossRevenueDec, prev.grossRevenueDec],
        ['netSales', 'صافي المبيعات', cur.netSalesDec, prev.netSalesDec],
        ['cogs', 'تكلفة البضاعة المباعة', cur.cogsDec, prev.cogsDec],
        ['grossProfit', 'مجمل الربح', cur.grossProfitDec, prev.grossProfitDec],
        ['operatingExpenses', 'المصاريف التشغيلية', cur.operatingExpensesDec, prev.operatingExpensesDec],
        ['netProfit', 'صافي الربح / الخسارة', cur.netProfitDec, prev.netProfitDec],
      ] as const).map(([key, label, cDec, pDec]) => {
        const cmp = compareDecimalAmounts(cDec, pDec);
        return {
          key,
          label,
          currentAmount: round2Dec(cmp.currentDec),
          previousAmount: round2Dec(cmp.previousDec),
          difference: round2Dec(cmp.differenceDec),
          percentChange: cmp.percentChange,
          currentAmountDecimal: formatExactDec(cmp.currentDec),
          previousAmountDecimal: formatExactDec(cmp.previousDec),
          differenceDecimal: formatExactDec(cmp.differenceDec),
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
    grossRevenueDecimal: formatExactDec(cur.grossRevenueDec),
    salesReturnsDecimal: formatExactDec(cur.salesReturnsDec),
    salesDiscountsDecimal: formatExactDec(cur.salesDiscountsDec),
    netSalesDecimal: formatExactDec(cur.netSalesDec),
    cogsDecimal: formatExactDec(cur.cogsDec),
    grossProfitDecimal: formatExactDec(cur.grossProfitDec),
    operatingExpensesDecimal: formatExactDec(cur.operatingExpensesDec),
    otherIncomeDecimal: formatExactDec(cur.otherIncomeDec),
    otherExpensesDecimal: formatExactDec(cur.otherExpensesDec),
    netProfitDecimal: formatExactDec(cur.netProfitDec),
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
      const bal = d.sub(c);
      const isNonCur = acc.code.startsWith('12') || acc.code.startsWith('13');
      if (!isExactZeroDec(bal) || filter.includeZeroBalances) {
        const item = {
          code: acc.code,
          label: acc.name,
          amount: round2Dec(bal),
          section: isNonCur ? 'NON_CURRENT_ASSET' : 'CURRENT_ASSET',
          amountDecimal: formatExactDec(bal),
        };
        if (isNonCur) nonCurrentAssets.push(item);
        else currentAssets.push(item);
      }
      if (isNonCur) totNonCurA = totNonCurA.add(bal);
      else totCurA = totCurA.add(bal);
    } else if (acc.type === AccountType.LIABILITY) {
      const bal = c.sub(d);
      const isNonCur = acc.code.startsWith('22') || acc.code.startsWith('23');
      if (!isExactZeroDec(bal) || filter.includeZeroBalances) {
        const item = {
          code: acc.code,
          label: acc.name,
          amount: round2Dec(bal),
          section: isNonCur ? 'NON_CURRENT_LIABILITY' : 'CURRENT_LIABILITY',
          amountDecimal: formatExactDec(bal),
        };
        if (isNonCur) nonCurrentLiabilities.push(item);
        else currentLiabilities.push(item);
      }
      if (isNonCur) totNonCurL = totNonCurL.add(bal);
      else totCurL = totCurL.add(bal);
    } else if (acc.type === AccountType.EQUITY) {
      const bal = c.sub(d);
      if (acc.code === '5102' || acc.systemAccountMap?.key === SystemAccountKey.RETAINED_EARNINGS) {
        retainedEarnings = retainedEarnings.add(bal);
      }
      if (!isExactZeroDec(bal) || filter.includeZeroBalances) {
        equityLines.push({
          code: acc.code,
          label: acc.name,
          amount: round2Dec(bal),
          section: 'EQUITY',
          amountDecimal: formatExactDec(bal),
        });
      }
      totEqAcc = totEqAcc.add(bal);
    } else if (acc.type === AccountType.REVENUE) {
      unclosedRev = unclosedRev.add(c.sub(d));
    } else if (acc.type === AccountType.EXPENSE) {
      unclosedExp = unclosedExp.add(d.sub(c));
    }
  }

  const unclosedNetProfit = unclosedRev.sub(unclosedExp);
  const totalAssets = totCurA.add(totNonCurA);
  const totalLiabilities = totCurL.add(totNonCurL);
  const totalEquity = totEqAcc.add(unclosedNetProfit);
  const totalLiabilitiesAndEquity = totalLiabilities.add(totalEquity);
  const eqDiff = totalAssets.sub(totalLiabilitiesAndEquity);

  return {
    asOfDate: asOf,
    branchId: filter.branchId,
    currentAssets,
    nonCurrentAssets,
    totalCurrentAssets: round2Dec(totCurA),
    totalNonCurrentAssets: round2Dec(totNonCurA),
    totalAssets: round2Dec(totalAssets),
    currentLiabilities,
    nonCurrentLiabilities,
    totalCurrentLiabilities: round2Dec(totCurL),
    totalNonCurrentLiabilities: round2Dec(totNonCurL),
    totalLiabilities: round2Dec(totalLiabilities),
    equityLines,
    retainedEarnings: round2Dec(retainedEarnings),
    unclosedNetProfit: round2Dec(unclosedNetProfit),
    totalEquity: round2Dec(totalEquity),
    totalLiabilitiesAndEquity: round2Dec(totalLiabilitiesAndEquity),
    equationDifference: round2Dec(eqDiff),
    isBalanced: isZeroRounded2Dec(eqDiff),
    totalCurrentAssetsDecimal: formatExactDec(totCurA),
    totalNonCurrentAssetsDecimal: formatExactDec(totNonCurA),
    totalAssetsDecimal: formatExactDec(totalAssets),
    totalCurrentLiabilitiesDecimal: formatExactDec(totCurL),
    totalNonCurrentLiabilitiesDecimal: formatExactDec(totNonCurL),
    totalLiabilitiesDecimal: formatExactDec(totalLiabilities),
    retainedEarningsDecimal: formatExactDec(retainedEarnings),
    unclosedNetProfitDecimal: formatExactDec(unclosedNetProfit),
    totalEquityDecimal: formatExactDec(totalEquity),
    totalLiabilitiesAndEquityDecimal: formatExactDec(totalLiabilitiesAndEquity),
    equationDifferenceDecimal: formatExactDec(eqDiff),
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
    if (isExactZeroDec(cashDelta)) continue;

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
      const opPart = absDelta.mul(opW).div(totW).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const invPart = absDelta.mul(invW).div(totW).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const finPart = absDelta.sub(opPart).sub(invPart);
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

  const totInflows = opIn.add(invIn).add(finIn);
  const totOutflows = opOut.add(invOut).add(finOut);
  const opNet = opIn.sub(opOut);
  const invNet = invIn.sub(invOut);
  const finNet = finIn.sub(finOut);
  const netChange = opNet.add(invNet).add(finNet);
  const closingCash = openingCash.add(netChange);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    branchId: filter.branchId,
    openingCashBalance: round2Dec(openingCash),
    totalInflows: round2Dec(totInflows),
    totalOutflows: round2Dec(totOutflows),
    operatingNet: round2Dec(opNet),
    investingNet: round2Dec(invNet),
    financingNet: round2Dec(finNet),
    netCashChange: round2Dec(netChange),
    closingCashBalance: round2Dec(closingCash),
    isReconciled: isZeroRounded2Dec(closingCash.sub(actualGlClosing)),
    accountingNote: hasMixedSplits
      ? 'القيود المركبة المصنفة ضمن أكثر من نشاط وزّعت نسبياً وفق أوزان الحسابات المقابلة لحسابات النقدية والبنك.'
      : 'التدفقات مشتقة بالكامل من قيود الأستاذ العام المرحلة المرتبطة بحسابات الصندوق والبنك.',
    rows: [
      {
        activityType: 'OPERATING',
        label: 'التدفقات النقدية من الأنشطة التشغيلية',
        inflow: round2Dec(opIn),
        outflow: round2Dec(opOut),
        netCash: round2Dec(opNet),
        inflowDecimal: formatExactDec(opIn),
        outflowDecimal: formatExactDec(opOut),
        netCashDecimal: formatExactDec(opNet),
      },
      {
        activityType: 'INVESTING',
        label: 'التدفقات النقدية من الأنشطة الاستثمارية',
        inflow: round2Dec(invIn),
        outflow: round2Dec(invOut),
        netCash: round2Dec(invNet),
        inflowDecimal: formatExactDec(invIn),
        outflowDecimal: formatExactDec(invOut),
        netCashDecimal: formatExactDec(invNet),
      },
      {
        activityType: 'FINANCING',
        label: 'التدفقات النقدية من الأنشطة التمويلية',
        inflow: round2Dec(finIn),
        outflow: round2Dec(finOut),
        netCash: round2Dec(finNet),
        inflowDecimal: formatExactDec(finIn),
        outflowDecimal: formatExactDec(finOut),
        netCashDecimal: formatExactDec(finNet),
      },
    ],
    openingCashBalanceDecimal: formatExactDec(openingCash),
    totalInflowsDecimal: formatExactDec(totInflows),
    totalOutflowsDecimal: formatExactDec(totOutflows),
    operatingNetDecimal: formatExactDec(opNet),
    investingNetDecimal: formatExactDec(invNet),
    financingNetDecimal: formatExactDec(finNet),
    netCashChangeDecimal: formatExactDec(netChange),
    closingCashBalanceDecimal: formatExactDec(closingCash),
  };
}

class MutableGroupAcc {
  count = 0;
  qty = new Prisma.Decimal(0);
  gross = new Prisma.Decimal(0);
  disc = new Prisma.Decimal(0);
  ret = new Prisma.Decimal(0);
  tax = new Prisma.Decimal(0);
  net = new Prisma.Decimal(0);
  paid = new Prisma.Decimal(0);
  outstanding = new Prisma.Decimal(0);
  constructor(public key: string, public label: string) {}
  add(
    c: number,
    q: Prisma.Decimal,
    g: Prisma.Decimal,
    d: Prisma.Decimal,
    r: Prisma.Decimal,
    t: Prisma.Decimal,
    n: Prisma.Decimal,
    p: Prisma.Decimal,
    o: Prisma.Decimal
  ) {
    this.count += c;
    this.qty = this.qty.add(q);
    this.gross = this.gross.add(g);
    this.disc = this.disc.add(d);
    this.ret = this.ret.add(r);
    this.tax = this.tax.add(t);
    this.net = this.net.add(n);
    this.paid = this.paid.add(p);
    this.outstanding = this.outstanding.add(o);
  }
  toDto() {
    return {
      key: this.key,
      label: this.label,
      count: this.count,
      quantity: this.qty.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
      grossAmount: round2Dec(this.gross),
      discountAmount: round2Dec(this.disc),
      returnsAmount: round2Dec(this.ret),
      taxAmount: round2Dec(this.tax),
      netAmount: round2Dec(this.net),
      paidAmount: round2Dec(this.paid),
      outstandingAmount: round2Dec(this.outstanding),
      quantityDecimal: fmtQtyDec(this.qty),
      grossAmountDecimal: formatExactDec(this.gross),
      discountAmountDecimal: formatExactDec(this.disc),
      returnsAmountDecimal: formatExactDec(this.ret),
      taxAmountDecimal: formatExactDec(this.tax),
      netAmountDecimal: formatExactDec(this.net),
      paidAmountDecimal: formatExactDec(this.paid),
      outstandingAmountDecimal: formatExactDec(this.outstanding),
    };
  }
}

// ==================== 6. SALES REPORT ====================

export async function getSalesReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById, resolver } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const branches = new Map((await prisma.branch.findMany()).map((b) => [b.id, b.name]));
  const defaultCurrency = await prisma.currency.findFirst({ where: { isDefault: true }, select: { code: true } });
  const baseCurrencyCode = defaultCurrency?.code ?? null;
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

  const matchesSalesReturnBranch = (r: {
    saleId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
  }) => {
    const effBranch =
      resolver.resolveDocumentBranch(r.branchId ?? null, r.warehouseId ?? null) ??
      (r.saleId != null ? resolver.getSalesBranch(r.saleId) : null);
    return matchesBranchDoc(
      filter.branchId,
      filter.warehouseId,
      effBranch,
      r.warehouseId ?? null,
      whById
    );
  };
  const filteredRets = returns.filter((r) => matchesSalesReturnBranch(r));
  const retsBySale = new Map<number, typeof filteredRets>();
  for (const r of filteredRets) {
    const arr = retsBySale.get(r.saleId) ?? [];
    arr.push(r);
    retsBySale.set(r.saleId, arr);
  }
  const creditRetBaseBySale = await loadPostedSalesReturnCreditBaseMap(
    invoices,
    prisma,
    filter.toDate,
    matchesSalesReturnBranch
  );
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

  const byDate = new Map<string, MutableGroupAcc>();
  const byCustomer = new Map<string, MutableGroupAcc>();
  const byBranch = new Map<string, MutableGroupAcc>();
  const byMethod = new Map<string, MutableGroupAcc>();
  const byProduct = new Map<string, MutableGroupAcc>();

  let totGross = new Prisma.Decimal(0);
  let totDisc = new Prisma.Decimal(0);
  let totRet = new Prisma.Decimal(0);
  let totTax = new Prisma.Decimal(0);
  let totNetInv = new Prisma.Decimal(0);
  let totPaid = new Prisma.Decimal(0);
  let totOut = new Prisma.Decimal(0);
  const rows: any[] = [];
  const ZERO = new Prisma.Decimal(0);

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
    const fx = inv.exchangeRate ?? 1;
    const grossB = toBaseDecExact(inv.totalAmount, fx);
    const discB = toBaseDecExact(inv.discountTotal, fx);
    const taxableB = toBaseDecExact(effectiveTaxableForeignDec(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive), fx);
    const taxB = toBaseDecExact(inv.taxAmount, fx);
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
    const netB = balBase.netBaseDec;
    const paidB = balBase.paidBaseDec;
    const outB = balBase.outstandingBaseDec;
    const creditBalB = balBase.creditBalanceBaseDec;

    const rets = retsBySale.get(inv.id) ?? [];
    const retB = rets.reduce(
      (s, r) => s.add(dec(r.baseNetAmount ?? 0).gt(0) ? dec(r.baseNetAmount) : toBaseDecExact(r.netAmount, r.exchangeRate ?? 1)),
      ZERO
    );
    const netAfterRet = netB.sub(retB);
    const brId = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
    const brName = brId != null ? (branches.get(brId) ?? 'غير محدد') : 'غير محدد';

    totGross = totGross.add(grossB);
    totDisc = totDisc.add(discB);
    totRet = totRet.add(retB);
    totTax = totTax.add(taxB);
    totNetInv = totNetInv.add(netB);
    totPaid = totPaid.add(paidB);
    totOut = totOut.add(outB);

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
      grossAmount: round2Dec(grossB),
      discountTotal: round2Dec(discB),
      taxableAmount: round2Dec(taxableB),
      taxAmount: round2Dec(taxB),
      returnsAmount: round2Dec(retB),
      netAmount: round2Dec(netAfterRet),
      paidAmount: round2Dec(paidB),
      outstandingAmount: round2Dec(outB),
      creditBalance: round2Dec(creditBalB),
      grossAmountDecimal: formatExactDec(grossB),
      discountTotalDecimal: formatExactDec(discB),
      taxableAmountDecimal: formatExactDec(taxableB),
      taxAmountDecimal: formatExactDec(taxB),
      returnsAmountDecimal: formatExactDec(retB),
      netAmountDecimal: formatExactDec(netAfterRet),
      paidAmountDecimal: formatExactDec(paidB),
      outstandingAmountDecimal: formatExactDec(outB),
      creditBalanceDecimal: formatExactDec(creditBalB),
    });

    const getAcc = (m: Map<string, MutableGroupAcc>, k: string, label: string) => {
      let a = m.get(k);
      if (!a) {
        a = new MutableGroupAcc(k, label);
        m.set(k, a);
      }
      return a;
    };
    getAcc(byDate, dt, dt).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    getAcc(byCustomer, String(inv.customerId ?? 0), custName).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    getAcc(byBranch, String(brId ?? 0), brName).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    const mLabel = inv.paymentType === 'cash' ? 'نقداً' : inv.paymentType === 'transfer' ? 'تحويل بنكي' : 'آجل';
    getAcc(byMethod, inv.paymentType, mLabel).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);

    for (const item of inv.items) {
      if (filter.productId && item.productStock.productId !== filter.productId) continue;
      const qtyDec = dec(item.quantity);
      const priceDec = dec(item.price);
      const discDec = dec(item.discount);
      const factorDec = dec(item.factor || 1);
      const iGross = toBaseDecExact(qtyDec.mul(priceDec), fx);
      const iDisc = toBaseDecExact(discDec, fx);
      const iTax = toBaseDecExact(item.taxAmount ?? 0, fx);
      const iTaxable = toBaseDecExact(
        dec(item.taxableAmount ?? 0).gt(0) || item.isTaxInclusive
          ? dec(item.taxableAmount)
          : Prisma.Decimal.max(ZERO, qtyDec.mul(priceDec).sub(discDec)),
        fx
      );
      const iNet = iTaxable.add(iTax);
      const baseQty = qtyDec.mul(factorDec);
      getAcc(byProduct, String(item.productStock.productId), item.productStock.product.name).add(
        1,
        baseQty,
        iGross,
        iDisc,
        ZERO,
        iTax,
        iNet,
        ZERO,
        ZERO
      );
    }
    for (const r of rets) {
      const rfx = r.exchangeRate ?? 1;
      for (const ri of r.items) {
        if (filter.productId && ri.productId !== filter.productId) continue;
        const rTaxable = toBaseDecExact(dec(ri.taxableAmount ?? 0).gt(0) ? dec(ri.taxableAmount) : dec(ri.total), rfx);
        const rTax = toBaseDecExact(ri.taxAmount ?? 0, rfx);
        const rNet = rTaxable.add(rTax);
        getAcc(byProduct, String(ri.productId), ri.product.name).add(
          0,
          dec(ri.quantity).neg(),
          ZERO,
          ZERO,
          rNet,
          rTax.neg(),
          rNet.neg(),
          ZERO,
          ZERO
        );
      }
    }
  }

  rows.sort((a, b) => {
    if (filter.sortBy === 'amount' || filter.sortBy === 'net') {
      const aDec = dec(a.netAmountDecimal);
      const bDec = dec(b.netAmountDecimal);
      return filter.sortDir === 'ASC' ? aDec.comparedTo(bDec) : bDec.comparedTo(aDec);
    }
    const cmp = a.date.localeCompare(b.date) || a.id - b.id;
    return filter.sortDir === 'ASC' ? cmp : -cmp;
  });

  const netSales = totNetInv.sub(totRet);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    baseCurrencyCode,
    totalInvoices: rows.length,
    grossSales: round2Dec(totGross),
    totalDiscounts: round2Dec(totDisc),
    totalReturns: round2Dec(totRet),
    totalTax: round2Dec(totTax),
    netSales: round2Dec(netSales),
    totalPaid: round2Dec(totPaid),
    outstandingReceivables: round2Dec(totOut),
    byDate: Array.from(byDate.values()).sort((a, b) => b.key.localeCompare(a.key)).map((g) => g.toDto()),
    byCustomer: Array.from(byCustomer.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byProduct: Array.from(byProduct.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byBranch: Array.from(byBranch.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byPaymentMethod: Array.from(byMethod.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    totalRows: rows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(rows, filter.page, filter.pageSize),
    grossSalesDecimal: formatExactDec(totGross),
    totalDiscountsDecimal: formatExactDec(totDisc),
    totalReturnsDecimal: formatExactDec(totRet),
    totalTaxDecimal: formatExactDec(totTax),
    netSalesDecimal: formatExactDec(netSales),
    totalPaidDecimal: formatExactDec(totPaid),
    outstandingReceivablesDecimal: formatExactDec(totOut),
  };
}

// ==================== 7. PURCHASE REPORT ====================

export async function getPurchaseReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById, resolver } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const branches = new Map((await prisma.branch.findMany()).map((b) => [b.id, b.name]));
  const defaultCurrency = await prisma.currency.findFirst({ where: { isDefault: true }, select: { code: true } });
  const baseCurrencyCode = defaultCurrency?.code ?? null;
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

  const matchesPurchaseReturnBranch = (r: {
    purchaseId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
  }) => {
    const effBranch =
      resolver.resolveDocumentBranch(r.branchId ?? null, r.warehouseId ?? null) ??
      (r.purchaseId != null ? resolver.getPurchaseBranch(r.purchaseId) : null);
    return matchesBranchDoc(
      filter.branchId,
      filter.warehouseId,
      effBranch,
      r.warehouseId ?? null,
      whById
    );
  };
  const filteredRets = returns.filter((r) => matchesPurchaseReturnBranch(r));
  const retsByPurch = new Map<number, typeof filteredRets>();
  for (const r of filteredRets) {
    const arr = retsByPurch.get(r.purchaseId) ?? [];
    arr.push(r);
    retsByPurch.set(r.purchaseId, arr);
  }
  const creditRetBaseByPurch = await loadPostedPurchaseReturnCreditBaseMap(
    invoices,
    prisma,
    filter.toDate,
    matchesPurchaseReturnBranch
  );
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

  const byDate = new Map<string, MutableGroupAcc>();
  const bySupplier = new Map<string, MutableGroupAcc>();
  const byMethod = new Map<string, MutableGroupAcc>();
  const byProduct = new Map<string, MutableGroupAcc>();

  let totGross = new Prisma.Decimal(0);
  let totDisc = new Prisma.Decimal(0);
  let totRet = new Prisma.Decimal(0);
  let totTax = new Prisma.Decimal(0);
  let totNetInv = new Prisma.Decimal(0);
  let totPaid = new Prisma.Decimal(0);
  let totOut = new Prisma.Decimal(0);
  const rows: any[] = [];
  const ZERO = new Prisma.Decimal(0);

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
    const fx = inv.exchangeRate ?? 1;
    const grossB = toBaseDecExact(inv.totalAmount, fx);
    const discB = toBaseDecExact(inv.discountTotal, fx);
    const taxableB = toBaseDecExact(effectiveTaxableForeignDec(inv.totalAmount, inv.discountTotal, inv.taxableAmount, inv.isTaxInclusive), fx);
    const taxB = toBaseDecExact(inv.taxAmount, fx);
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
    const netB = balBase.netBaseDec;
    const paidB = balBase.paidBaseDec;
    const outB = balBase.outstandingBaseDec;
    const creditBalB = balBase.creditBalanceBaseDec;

    const rets = retsByPurch.get(inv.id) ?? [];
    const retB = rets.reduce(
      (s, r) => s.add(dec(r.baseNetAmount ?? 0).gt(0) ? dec(r.baseNetAmount) : toBaseDecExact(r.netAmount, r.exchangeRate ?? 1)),
      ZERO
    );
    const netAfterRet = netB.sub(retB);
    const brId = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
    const brName = brId != null ? (branches.get(brId) ?? 'غير محدد') : 'غير محدد';

    totGross = totGross.add(grossB);
    totDisc = totDisc.add(discB);
    totRet = totRet.add(retB);
    totTax = totTax.add(taxB);
    totNetInv = totNetInv.add(netB);
    totPaid = totPaid.add(paidB);
    totOut = totOut.add(outB);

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
      grossAmount: round2Dec(grossB),
      discountTotal: round2Dec(discB),
      taxableAmount: round2Dec(taxableB),
      taxAmount: round2Dec(taxB),
      returnsAmount: round2Dec(retB),
      netAmount: round2Dec(netAfterRet),
      paidAmount: round2Dec(paidB),
      outstandingAmount: round2Dec(outB),
      creditBalance: round2Dec(creditBalB),
      grossAmountDecimal: formatExactDec(grossB),
      discountTotalDecimal: formatExactDec(discB),
      taxableAmountDecimal: formatExactDec(taxableB),
      taxAmountDecimal: formatExactDec(taxB),
      returnsAmountDecimal: formatExactDec(retB),
      netAmountDecimal: formatExactDec(netAfterRet),
      paidAmountDecimal: formatExactDec(paidB),
      outstandingAmountDecimal: formatExactDec(outB),
      creditBalanceDecimal: formatExactDec(creditBalB),
    });

    const getAcc = (m: Map<string, MutableGroupAcc>, k: string, label: string) => {
      let a = m.get(k);
      if (!a) {
        a = new MutableGroupAcc(k, label);
        m.set(k, a);
      }
      return a;
    };
    getAcc(byDate, dt, dt).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    getAcc(bySupplier, String(inv.supplierId), supName).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);
    const pt = inv.paymentType ?? 'cash';
    const mLabel = pt === 'cash' ? 'نقداً' : pt === 'transfer' ? 'تحويل بنكي' : 'آجل';
    getAcc(byMethod, pt, mLabel).add(1, ZERO, grossB, discB, retB, taxB, netAfterRet, paidB, outB);

    for (const item of inv.items) {
      if (filter.productId && item.productId !== filter.productId) continue;
      const qtyDec = dec(item.quantity);
      const priceDec = dec(item.price);
      const discDec = dec(item.discount);
      const iGross = toBaseDecExact(qtyDec.mul(priceDec), fx);
      const iDisc = toBaseDecExact(discDec, fx);
      const iTax = toBaseDecExact(item.taxAmount ?? 0, fx);
      const iTaxable = toBaseDecExact(
        dec(item.taxableAmount ?? 0).gt(0) || item.isTaxInclusive
          ? dec(item.taxableAmount)
          : Prisma.Decimal.max(ZERO, qtyDec.mul(priceDec).sub(discDec)),
        fx
      );
      const iNet = iTaxable.add(iTax);
      const factorDec = dec(item.productUnit?.factor ?? 1);
      getAcc(byProduct, String(item.productId), item.product.name).add(
        1,
        qtyDec.mul(factorDec),
        iGross,
        iDisc,
        ZERO,
        iTax,
        iNet,
        ZERO,
        ZERO
      );
    }
    for (const r of rets) {
      const rfx = r.exchangeRate ?? 1;
      for (const ri of r.items) {
        if (filter.productId && ri.productId !== filter.productId) continue;
        const rTaxable = toBaseDecExact(dec(ri.taxableAmount ?? 0).gt(0) ? dec(ri.taxableAmount) : dec(ri.total), rfx);
        const rTax = toBaseDecExact(ri.taxAmount ?? 0, rfx);
        const rNet = rTaxable.add(rTax);
        getAcc(byProduct, String(ri.productId), ri.product.name).add(
          0,
          dec(ri.quantity).neg(),
          ZERO,
          ZERO,
          rNet,
          rTax.neg(),
          rNet.neg(),
          ZERO,
          ZERO
        );
      }
    }
  }

  rows.sort((a, b) => {
    if (filter.sortBy === 'amount' || filter.sortBy === 'net') {
      const aDec = dec(a.netAmountDecimal);
      const bDec = dec(b.netAmountDecimal);
      return filter.sortDir === 'ASC' ? aDec.comparedTo(bDec) : bDec.comparedTo(aDec);
    }
    const cmp = a.date.localeCompare(b.date) || a.id - b.id;
    return filter.sortDir === 'ASC' ? cmp : -cmp;
  });

  const netPurchases = totNetInv.sub(totRet);

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    baseCurrencyCode,
    totalInvoices: rows.length,
    grossPurchases: round2Dec(totGross),
    totalDiscounts: round2Dec(totDisc),
    totalReturns: round2Dec(totRet),
    totalTax: round2Dec(totTax),
    netPurchases: round2Dec(netPurchases),
    totalPaid: round2Dec(totPaid),
    outstandingPayables: round2Dec(totOut),
    byDate: Array.from(byDate.values()).sort((a, b) => b.key.localeCompare(a.key)).map((g) => g.toDto()),
    bySupplier: Array.from(bySupplier.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byProduct: Array.from(byProduct.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byPaymentMethod: Array.from(byMethod.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    totalRows: rows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(rows, filter.page, filter.pageSize),
    grossPurchasesDecimal: formatExactDec(totGross),
    totalDiscountsDecimal: formatExactDec(totDisc),
    totalReturnsDecimal: formatExactDec(totRet),
    totalTaxDecimal: formatExactDec(totTax),
    netPurchasesDecimal: formatExactDec(netPurchases),
    totalPaidDecimal: formatExactDec(totPaid),
    outstandingPayablesDecimal: formatExactDec(totOut),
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
  const defaultCurrency = await prisma.currency.findFirst({ where: { isDefault: true }, select: { code: true } });
  const baseCurrencyCode = defaultCurrency?.code ?? null;

  interface RawLine {
    date: string;
    order: number;
    sourceType: string;
    sourceId: number;
    documentNo: number | null;
    referenceNo: string | null;
    description: string;
    debit: Prisma.Decimal;
    credit: Prisma.Decimal;
  }
  const allLines: RawLine[] = [];
  let partnerNo = 0;
  let partnerName = '';
  let isTaxExempt = false;
  let initialStaticOpening = new Prisma.Decimal(0);
  const ZERO = new Prisma.Decimal(0);

  if (kind === 'customer') {
    const cust = await prisma.customer.findUnique({ where: { id: partnerId } });
    if (!cust) throw new DomainError(404, 'العميل المحدد غير موجود');
    partnerNo = cust.no ?? cust.id;
    partnerName = cust.name;
    isTaxExempt = cust.isTaxExempt;

    const batchLines = await prisma.openingBalanceLine.findMany({
      where: { customerId: partnerId, batch: { status: 'posted' } },
    });
    const postedBatchNet = batchLines.reduce(
      (s, l) => s.add(dec(l.debitBase)).sub(dec(l.creditBase)),
      ZERO
    );
    const staticOpen = dec(cust.openingBalance ?? 0);
    const signedStatic = cust.balanceType === 'credit' ? staticOpen.neg() : staticOpen;
    initialStaticOpening = signedStatic.sub(postedBatchNet);

    const [sales, rets, receipts, manualJLines, arMap] = await Promise.all([
      prisma.invoiceSales.findMany({ where: { customerId: partnerId, status: 'posted' } }),
      prisma.salesReturn.findMany({ where: { customerId: partnerId, status: 'posted' } }),
      prisma.receiptVoucher.findMany({
        where: { customerId: partnerId, status: { in: ['posted', 'reversed'] } },
        include: { allocations: true },
      }),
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
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.AR } }),
    ]);
    const arId = arMap?.accountId ?? null;

    for (const inv of sales) {
      if (!matchesBranchDoc(filter.branchId, null, inv.branchId, inv.warehouseId, whById)) continue;
      const baseNet = dec(inv.baseNetAmount ?? 0).gt(0) ? dec(inv.baseNetAmount) : toBaseDecExact(inv.netAmount, inv.exchangeRate ?? 1);
      const dt = formatDateIso(inv.date);
      if (inv.paymentType === 'credit') {
        allLines.push({ date: dt, order: 1, sourceType: 'SALES_INVOICE', sourceId: inv.id, documentNo: inv.no ?? inv.id, referenceNo: null, description: `فاتورة مبيعات آجلة #${inv.no ?? inv.id}`, debit: baseNet, credit: ZERO });
      } else {
        allLines.push({ date: dt, order: 1, sourceType: 'SALES_INVOICE', sourceId: inv.id, documentNo: inv.no ?? inv.id, referenceNo: null, description: `فاتورة مبيعات (${inv.paymentType === 'transfer' ? 'تحويل' : 'نقدي'}) #${inv.no ?? inv.id}`, debit: baseNet, credit: baseNet });
      }
    }
    for (const ret of rets) {
      const effBranch = resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?? resolver.getSalesBranch(ret.saleId);
      if (!matchesBranchDoc(filter.branchId, null, effBranch, ret.warehouseId, whById)) continue;
      const baseNet = dec(ret.baseNetAmount ?? 0).gt(0) ? dec(ret.baseNetAmount) : toBaseDecExact(ret.netAmount, ret.exchangeRate ?? 1);
      const dt = formatDateIso(ret.date);
      if (ret.paymentType === 'credit') {
        allLines.push({ date: dt, order: 2, sourceType: 'SALES_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مبيعات آجل #${ret.invoiceNo ?? ret.id}`, debit: ZERO, credit: baseNet });
      } else {
        allLines.push({ date: dt, order: 2, sourceType: 'SALES_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مبيعات نقدي/تحويل #${ret.invoiceNo ?? ret.id}`, debit: baseNet, credit: baseNet });
      }
    }
    const salesById = new Map(sales.map((s) => [s.id, s]));
    const receiptJeIds = Array.from(
      new Set(
        receipts
          .flatMap((v) => [v.journalEntryId ?? 0, v.reversalJournalEntryId ?? 0])
          .filter((id) => id > 0)
      )
    );
    const receiptJes = receiptJeIds.length
      ? await prisma.journalEntry.findMany({
          where: { id: { in: receiptJeIds } },
          select: { id: true, date: true, status: true, reversedById: true },
        })
      : [];
    const receiptJeById = new Map(receiptJes.map((j) => [j.id, j]));
    const extraReceiptRevIds = Array.from(
      new Set(receiptJes.map((j) => j.reversedById ?? 0).filter((id) => id > 0 && !receiptJeById.has(id)))
    );
    if (extraReceiptRevIds.length > 0) {
      const extra = await prisma.journalEntry.findMany({
        where: { id: { in: extraReceiptRevIds } },
        select: { id: true, date: true, status: true, reversedById: true },
      });
      for (const j of extra) receiptJeById.set(j.id, j);
    }

    for (const v of receipts) {
      const origJe = v.journalEntryId ? receiptJeById.get(v.journalEntryId) : undefined;
      const revId = v.reversalJournalEntryId ?? origJe?.reversedById ?? null;
      const revJe = revId ? receiptJeById.get(revId) : undefined;
      if (v.status === 'reversed' && !revJe) continue;
      if (filter.branchId && v.branchId !== filter.branchId) continue;

      const postingDate = origJe ? formatDateIso(origJe.date) : formatDateIso(v.date);
      let totalAllocatedForeign = ZERO;
      for (const alloc of v.allocations) {
        totalAllocatedForeign = totalAllocatedForeign.add(dec(alloc.allocatedAmount));
        const inv = salesById.get(alloc.salesInvoiceId);
        if (!inv) continue;
        const invBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
        if (invBranch != null && v.branchId !== invBranch) continue;
        if (!matchesBranchDoc(filter.branchId, null, invBranch, inv.warehouseId, whById)) continue;
        const invFx = dec(inv.exchangeRate ?? 1).gt(0) ? dec(inv.exchangeRate ?? 1) : dec(1);
        const allocBase = dec(alloc.allocatedAmount)
          .mul(invFx)
          .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        allLines.push({
          date: postingDate,
          order: 3,
          sourceType: 'RECEIPT_VOUCHER',
          sourceId: v.id,
          documentNo: v.no,
          referenceNo: v.referenceNo ?? null,
          description: `سند قبض #${v.no} - تخصيص فاتورة #${inv.no ?? inv.id}${v.note ? ` - ${v.note}` : ''}`,
          debit: ZERO,
          credit: allocBase,
        });
      }

      const unallocatedForeign = Prisma.Decimal.max(ZERO, dec(v.amount).sub(totalAllocatedForeign));
      if (unallocatedForeign.gt(ZERO)) {
        const vFx = dec(v.exchangeRate ?? 1).gt(0) ? dec(v.exchangeRate ?? 1) : dec(1);
        const advBase = unallocatedForeign
          .mul(vFx)
          .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        allLines.push({
          date: postingDate,
          order: 3,
          sourceType: 'RECEIPT_VOUCHER',
          sourceId: v.id,
          documentNo: v.no,
          referenceNo: v.referenceNo ?? null,
          description: `سند قبض #${v.no} - دفعة مقدمة غير مخصصة${v.note ? ` - ${v.note}` : ''}`,
          debit: ZERO,
          credit: advBase,
        });
      }
    }
    for (const jl of manualJLines) {
      const je = jl.journalEntry;
      if (filter.branchId && resolver.resolveJournalLine(jl, je).effectiveBranchId !== filter.branchId) continue;
      if (arId != null && jl.accountId !== arId) continue;
      allLines.push({ date: formatDateIso(je.date), order: 4, sourceType: je.sourceType ?? 'MANUAL', sourceId: je.sourceId ?? je.id, documentNo: je.entryNo ?? je.id, referenceNo: je.referenceNo ?? null, description: je.description ?? '', debit: dec(jl.debit), credit: dec(jl.credit) });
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
    const postedBatchNet = batchLines.reduce(
      (s, l) => s.add(dec(l.creditBase)).sub(dec(l.debitBase)),
      ZERO
    );
    const staticOpen = dec(sup.openingBalance ?? 0);
    const signedStatic = sup.balanceType === 'debit' ? staticOpen.neg() : staticOpen;
    initialStaticOpening = signedStatic.sub(postedBatchNet);

    const [purchases, rets, payments, manualJLines, apMap] = await Promise.all([
      prisma.invoicePurchase.findMany({ where: { supplierId: partnerId, status: 'posted' } }),
      prisma.purchaseReturn.findMany({ where: { supplierId: partnerId, status: 'posted' } }),
      prisma.paymentVoucher.findMany({
        where: { supplierId: partnerId, status: { in: ['posted', 'reversed'] } },
        include: { allocations: true },
      }),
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
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.AP } }),
    ]);
    const apId = apMap?.accountId ?? null;

    for (const inv of purchases) {
      if (!matchesBranchDoc(filter.branchId, null, inv.branchId, inv.warehouseId, whById)) continue;
      const baseNet = dec(inv.baseNetAmount ?? 0).gt(0) ? dec(inv.baseNetAmount) : toBaseDecExact(inv.netAmount, inv.exchangeRate ?? 1);
      const dt = formatDateIso(inv.date);
      if ((inv.paymentType ?? 'cash') === 'credit') {
        allLines.push({ date: dt, order: 1, sourceType: 'PURCHASE_INVOICE', sourceId: inv.id, documentNo: inv.invoiceNo ?? inv.id, referenceNo: null, description: `فاتورة مشتريات آجلة #${inv.invoiceNo ?? inv.id}`, debit: ZERO, credit: baseNet });
      } else {
        allLines.push({ date: dt, order: 1, sourceType: 'PURCHASE_INVOICE', sourceId: inv.id, documentNo: inv.invoiceNo ?? inv.id, referenceNo: null, description: `فاتورة مشتريات (${inv.paymentType === 'transfer' ? 'تحويل' : 'نقدي'}) #${inv.invoiceNo ?? inv.id}`, debit: baseNet, credit: baseNet });
      }
    }
    for (const ret of rets) {
      const effBranch = resolver.resolveDocumentBranch(ret.branchId, ret.warehouseId) ?? resolver.getPurchaseBranch(ret.purchaseId);
      if (!matchesBranchDoc(filter.branchId, null, effBranch, ret.warehouseId, whById)) continue;
      const baseNet = dec(ret.baseNetAmount ?? 0).gt(0) ? dec(ret.baseNetAmount) : toBaseDecExact(ret.netAmount, ret.exchangeRate ?? 1);
      const dt = formatDateIso(ret.date);
      if (ret.paymentType === 'credit') {
        allLines.push({ date: dt, order: 2, sourceType: 'PURCHASE_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مشتريات آجل #${ret.invoiceNo ?? ret.id}`, debit: baseNet, credit: ZERO });
      } else {
        allLines.push({ date: dt, order: 2, sourceType: 'PURCHASE_RETURN', sourceId: ret.id, documentNo: ret.invoiceNo ?? ret.id, referenceNo: null, description: `مردود مشتريات نقدي/تحويل #${ret.invoiceNo ?? ret.id}`, debit: baseNet, credit: baseNet });
      }
    }
    const purchasesById = new Map(purchases.map((p) => [p.id, p]));
    const paymentJeIds = Array.from(
      new Set(
        payments
          .flatMap((v) => [v.journalEntryId ?? 0, v.reversalJournalEntryId ?? 0])
          .filter((id) => id > 0)
      )
    );
    const paymentJes = paymentJeIds.length
      ? await prisma.journalEntry.findMany({
          where: { id: { in: paymentJeIds } },
          select: { id: true, date: true, status: true, reversedById: true },
        })
      : [];
    const paymentJeById = new Map(paymentJes.map((j) => [j.id, j]));
    const extraPaymentRevIds = Array.from(
      new Set(paymentJes.map((j) => j.reversedById ?? 0).filter((id) => id > 0 && !paymentJeById.has(id)))
    );
    if (extraPaymentRevIds.length > 0) {
      const extra = await prisma.journalEntry.findMany({
        where: { id: { in: extraPaymentRevIds } },
        select: { id: true, date: true, status: true, reversedById: true },
      });
      for (const j of extra) paymentJeById.set(j.id, j);
    }

    for (const v of payments) {
      const origJe = v.journalEntryId ? paymentJeById.get(v.journalEntryId) : undefined;
      const revId = v.reversalJournalEntryId ?? origJe?.reversedById ?? null;
      const revJe = revId ? paymentJeById.get(revId) : undefined;
      if (v.status === 'reversed' && !revJe) continue;
      if (filter.branchId && v.branchId !== filter.branchId) continue;

      const postingDate = origJe ? formatDateIso(origJe.date) : formatDateIso(v.date);
      let totalAllocatedForeign = ZERO;
      for (const alloc of v.allocations) {
        totalAllocatedForeign = totalAllocatedForeign.add(dec(alloc.allocatedAmount));
        const inv = purchasesById.get(alloc.purchaseInvoiceId);
        if (!inv) continue;
        const invBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
        if (invBranch != null && v.branchId !== invBranch) continue;
        if (!matchesBranchDoc(filter.branchId, null, invBranch, inv.warehouseId, whById)) continue;
        const invFx = dec(inv.exchangeRate ?? 1).gt(0) ? dec(inv.exchangeRate ?? 1) : dec(1);
        const allocBase = dec(alloc.allocatedAmount)
          .mul(invFx)
          .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        allLines.push({
          date: postingDate,
          order: 3,
          sourceType: 'PAYMENT_VOUCHER',
          sourceId: v.id,
          documentNo: v.no,
          referenceNo: v.referenceNo ?? null,
          description: `سند صرف #${v.no} - تخصيص فاتورة #${inv.invoiceNo ?? inv.id}${v.note ? ` - ${v.note}` : ''}`,
          debit: allocBase,
          credit: ZERO,
        });
      }

      const unallocatedForeign = Prisma.Decimal.max(ZERO, dec(v.amount).sub(totalAllocatedForeign));
      if (unallocatedForeign.gt(ZERO)) {
        const vFx = dec(v.exchangeRate ?? 1).gt(0) ? dec(v.exchangeRate ?? 1) : dec(1);
        const advBase = unallocatedForeign
          .mul(vFx)
          .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        allLines.push({
          date: postingDate,
          order: 3,
          sourceType: 'PAYMENT_VOUCHER',
          sourceId: v.id,
          documentNo: v.no,
          referenceNo: v.referenceNo ?? null,
          description: `سند صرف #${v.no} - سداد مقدم غير مخصص${v.note ? ` - ${v.note}` : ''}`,
          debit: advBase,
          credit: ZERO,
        });
      }
    }
    for (const jl of manualJLines) {
      const je = jl.journalEntry;
      if (filter.branchId && resolver.resolveJournalLine(jl, je).effectiveBranchId !== filter.branchId) continue;
      if (apId != null && jl.accountId !== apId) continue;
      allLines.push({ date: formatDateIso(je.date), order: 4, sourceType: je.sourceType ?? 'MANUAL', sourceId: je.sourceId ?? je.id, documentNo: je.entryNo ?? je.id, referenceNo: je.referenceNo ?? null, description: je.description ?? '', debit: dec(jl.debit), credit: dec(jl.credit) });
    }
  }

  allLines.sort((a, b) => a.date.localeCompare(b.date) || a.order - b.order || a.sourceId - b.sourceId);

  let openingBalance = initialStaticOpening;
  for (const l of allLines) {
    if (filter.fromDate && l.date < filter.fromDate) {
      const delta = kind === 'customer' ? l.debit.sub(l.credit) : l.credit.sub(l.debit);
      openingBalance = openingBalance.add(delta);
    }
  }

  let running = openingBalance;
  let totalDebit = new Prisma.Decimal(0);
  let totalCredit = new Prisma.Decimal(0);
  let totalInvoices = new Prisma.Decimal(0);
  let totalReceiptsOrPayments = new Prisma.Decimal(0);
  let totalReturns = new Prisma.Decimal(0);
  let totalAdjustments = new Prisma.Decimal(0);
  const outLines: any[] = [];

  for (const l of allLines) {
    if (filter.fromDate && l.date < filter.fromDate) continue;
    if (filter.toDate && l.date > filter.toDate) continue;
    totalDebit = totalDebit.add(l.debit);
    totalCredit = totalCredit.add(l.credit);
    const delta = kind === 'customer' ? l.debit.sub(l.credit) : l.credit.sub(l.debit);
    running = running.add(delta);
    if (l.sourceType === 'SALES_INVOICE') totalInvoices = totalInvoices.add(l.debit);
    else if (l.sourceType === 'PURCHASE_INVOICE') totalInvoices = totalInvoices.add(l.credit);
    else if (l.sourceType === 'SALES_RETURN') totalReturns = totalReturns.add(l.credit);
    else if (l.sourceType === 'PURCHASE_RETURN') totalReturns = totalReturns.add(l.debit);
    else if (l.sourceType === 'RECEIPT_VOUCHER') totalReceiptsOrPayments = totalReceiptsOrPayments.add(l.credit);
    else if (l.sourceType === 'PAYMENT_VOUCHER') totalReceiptsOrPayments = totalReceiptsOrPayments.add(l.debit);
    else totalAdjustments = totalAdjustments.add(delta);

    outLines.push({
      date: l.date,
      sourceType: l.sourceType,
      sourceId: l.sourceId,
      documentNo: l.documentNo,
      referenceNo: l.referenceNo,
      description: l.description,
      debit: round2Dec(l.debit),
      credit: round2Dec(l.credit),
      runningBalance: round2Dec(running),
      debitDecimal: formatExactDec(l.debit),
      creditDecimal: formatExactDec(l.credit),
      runningBalanceDecimal: formatExactDec(running),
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
    baseCurrencyCode,
    openingBalance: round2Dec(openingBalance),
    totalInvoices: round2Dec(totalInvoices),
    totalReceiptsOrPayments: round2Dec(totalReceiptsOrPayments),
    totalReturns: round2Dec(totalReturns),
    totalAdjustments: round2Dec(totalAdjustments),
    totalDebit: round2Dec(totalDebit),
    totalCredit: round2Dec(totalCredit),
    closingBalance: round2Dec(running),
    lines: outLines,
    openingBalanceDecimal: formatExactDec(openingBalance),
    totalInvoicesDecimal: formatExactDec(totalInvoices),
    totalReceiptsOrPaymentsDecimal: formatExactDec(totalReceiptsOrPayments),
    totalReturnsDecimal: formatExactDec(totalReturns),
    totalAdjustmentsDecimal: formatExactDec(totalAdjustments),
    totalDebitDecimal: formatExactDec(totalDebit),
    totalCreditDecimal: formatExactDec(totalCredit),
    closingBalanceDecimal: formatExactDec(running),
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

  let totTaxable = new Prisma.Decimal(0);
  let totTax = new Prisma.Decimal(0);
  let totNet = new Prisma.Decimal(0);
  const rows: any[] = [];
  const ZERO = new Prisma.Decimal(0);

  for (const e of list) {
    const accName = e.expenseAccount.name;
    const cat = e.categoryName?.trim() || accName || 'مصروفات عامة';
    if (filter.search) {
      const q = filter.search.toLowerCase();
      if (!String(e.no).includes(q) && !cat.toLowerCase().includes(q) && !(e.payeeName ?? '').toLowerCase().includes(q) && !(e.note ?? '').toLowerCase().includes(q) && !accName.toLowerCase().includes(q)) continue;
    }

    const dt = formatDateIso(e.date);
    const fx = e.exchangeRate ?? 1;
    const taxableF = dec(e.taxableAmount ?? 0).gt(0) || e.isTaxInclusive ? dec(e.taxableAmount) : dec(e.amount);
    const taxableB = toBaseDecExact(taxableF, fx);
    const taxB = toBaseDecExact(e.taxAmount, fx);
    const netB = dec(e.baseNetAmount ?? 0).gt(0) ? dec(e.baseNetAmount) : toBaseDecExact(e.netAmount, fx);

    totTaxable = totTaxable.add(taxableB);
    totTax = totTax.add(taxB);
    totNet = totNet.add(netB);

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
      taxableAmount: round2Dec(taxableB),
      taxAmount: round2Dec(taxB),
      netAmount: round2Dec(netB),
      note: e.note ?? null,
      taxableAmountDecimal: formatExactDec(taxableB),
      taxAmountDecimal: formatExactDec(taxB),
      netAmountDecimal: formatExactDec(netB),
    });

    const getAcc = (m: Map<string, MutableGroupAcc>, k: string, label: string) => {
      let a = m.get(k);
      if (!a) {
        a = new MutableGroupAcc(k, label);
        m.set(k, a);
      }
      return a;
    };
    getAcc(byCat, cat, cat).add(1, ZERO, taxableB, ZERO, ZERO, taxB, netB, e.paymentMode === 'PAID' ? netB : ZERO, e.paymentMode === 'UNPAID' ? netB : ZERO);
    getAcc(byAcc, String(e.expenseAccountId), accName || cat).add(1, ZERO, taxableB, ZERO, ZERO, taxB, netB, ZERO, ZERO);
    getAcc(byDate, dt, dt).add(1, ZERO, taxableB, ZERO, ZERO, taxB, netB, ZERO, ZERO);
    getAcc(byMode, e.paymentMode, e.paymentMode === 'PAID' ? 'مدفوع مباشرة' : 'مستحق (غير مدفوع)').add(1, ZERO, taxableB, ZERO, ZERO, taxB, netB, ZERO, ZERO);
  }

  let comparisonTotalExpenses: number | null = null;
  let comparisonDifference: number | null = null;
  let comparisonPercentChange: number | null = null;
  let comparisonTotalExpensesDecimal: string | null = null;
  let comparisonDifferenceDecimal: string | null = null;
  if (filter.compareFromDate || filter.compareToDate) {
    const prevList = await fetchWindow(filter.compareFromDate, filter.compareToDate);
    const prevTot = prevList.reduce(
      (s, e) => s.add(dec(e.baseNetAmount ?? 0).gt(0) ? dec(e.baseNetAmount) : toBaseDecExact(e.netAmount, e.exchangeRate ?? 1)),
      ZERO
    );
    const cmp = compareDecimalAmounts(totNet, prevTot);
    comparisonTotalExpenses = round2Dec(cmp.previousDec);
    comparisonDifference = round2Dec(cmp.differenceDec);
    comparisonPercentChange = cmp.percentChange;
    comparisonTotalExpensesDecimal = formatExactDec(cmp.previousDec);
    comparisonDifferenceDecimal = formatExactDec(cmp.differenceDec);
  }

  rows.sort((a, b) => (filter.sortDir === 'ASC' ? a.date.localeCompare(b.date) || a.id - b.id : b.date.localeCompare(a.date) || b.id - a.id));

  return {
    fromDate: filter.fromDate,
    toDate: filter.toDate,
    compareFromDate: filter.compareFromDate,
    compareToDate: filter.compareToDate,
    totalCount: rows.length,
    totalAmountBeforeTax: round2Dec(totTaxable),
    totalTax: round2Dec(totTax),
    totalExpenses: round2Dec(totNet),
    comparisonTotalExpenses,
    comparisonDifference,
    comparisonPercentChange,
    byCategory: Array.from(byCat.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byAccount: Array.from(byAcc.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    byDate: Array.from(byDate.values()).sort((a, b) => b.key.localeCompare(a.key)).map((g) => g.toDto()),
    byPaymentMode: Array.from(byMode.values()).sort((a, b) => b.net.comparedTo(a.net)).map((g) => g.toDto()),
    totalRows: rows.length,
    page: filter.page,
    pageSize: filter.pageSize,
    rows: paginate(rows, filter.page, filter.pageSize),
    totalAmountBeforeTaxDecimal: formatExactDec(totTaxable),
    totalTaxDecimal: formatExactDec(totTax),
    totalExpensesDecimal: formatExactDec(totNet),
    comparisonTotalExpensesDecimal,
    comparisonDifferenceDecimal,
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

  const ZERO = new Prisma.Decimal(0);
  const lowStockItems = (
    await Promise.all(
      stocks
        .filter((st) => dec(st.quantity).lte(dec(st.product.minStockLevel ?? 5)))
        .map(async (st) => {
          const qtyDec = dec(st.quantity);
          const minDec = dec(st.product.minStockLevel ?? 5);
          const deficitDec = Prisma.Decimal.max(ZERO, minDec.sub(qtyDec)).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
          return {
            productId: st.productId,
            productNo: st.product.no ?? st.productId,
            productName: st.product.name,
            warehouseId: st.warehouseId,
            warehouseName: st.warehouse.name,
            currentQty: qtyDec.toNumber(),
            minStockLevel: minDec.toNumber(),
            deficitQty: deficitDec.toNumber(),
            avgCostBase: await effectiveAvgCostForStock(st),
          };
        })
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

  const totalValuation = round2Dec(
    stockBalances.reduce((s: Prisma.Decimal, r: any) => s.add(dec(r.totalValueDecimal ?? r.totalValue)), ZERO)
  );
  const totalQuantityBase = stockBalances
    .reduce((s: Prisma.Decimal, r: any) => s.add(dec(r.quantityBaseDecimal ?? r.quantityBase)), ZERO)
    .toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
    .toNumber();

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
    type?: string;
    normalBalance: string;
    isLeaf: boolean;
    isActive: boolean;
    parentId: number | null;
    systemTag?: string | null;
    systemKey?: string | null;
    systemAccountMap?: { key: string } | null;
  }>,
  allTaxConfigs: Array<{ salesAccountId: number | null; purchaseAccountId: number | null }>,
  sysOutAccountId: number | null,
  sysInAccountId: number | null
): DiscoveredTaxAccountsTs {
  const accountsById = new Map(allAccounts.map((a) => [a.id, a]));
  const getSysKey = (a: (typeof allAccounts)[number]): string | null =>
    a.systemAccountMap?.key ?? a.systemKey ?? null;
  const normTag = (a: (typeof allAccounts)[number]): string | null =>
    a.systemTag != null ? a.systemTag.trim().toUpperCase() : null;

  const defaultOutId =
    sysOutAccountId ??
    allAccounts.find((a) => getSysKey(a) === 'TAX_OUTPUT')?.id ??
    allAccounts.find((a) => normTag(a) === 'TAX_OUTPUT')?.id ??
    allAccounts.find((a) => a.code === '6101')?.id ??
    null;
  const defaultInId =
    sysInAccountId ??
    allAccounts.find((a) => getSysKey(a) === 'TAX_INPUT')?.id ??
    allAccounts.find((a) => normTag(a) === 'TAX_INPUT')?.id ??
    allAccounts.find((a) => a.code === '6102')?.id ??
    null;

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
    if (!acc.isLeaf) continue;
    const tag = normTag(acc);
    const sysKey = getSysKey(acc);
    const isTaggedTax = tag === 'TAX_OUTPUT' || tag === 'TAX_INPUT' || tag === 'TAX';
    const isTaxHierarchy =
      isTaggedTax ||
      taxTreeIds.has(acc.id) ||
      sysKey === 'TAX_OUTPUT' ||
      sysKey === 'TAX_INPUT';
    if (isTaxHierarchy) {
      const isOut =
        tag === 'TAX_OUTPUT' || sysKey === 'TAX_OUTPUT'
          ? true
          : tag === 'TAX_INPUT' || sysKey === 'TAX_INPUT'
          ? false
          : acc.normalBalance === 'CREDIT';
      if (isOut) outIds.add(acc.id);
      else inIds.add(acc.id);
      if (!linkedIds.has(acc.id)) {
        extraIds.add(acc.id);
      }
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

const APPROVED_TAX_JE_STATUSES = new Set(['posted', 'reversed']);
const OPENING_TAX_JE_SOURCES = new Set([
  'OPENING',
  'OPENING_BALANCE',
  'OPENING_BALANCE_BATCH',
]);
const SUBLEDGER_TAX_JE_SOURCES = new Set([
  'INVOICE_SALES',
  'SALES_INVOICE',
  'SALES_RETURN',
  'INVOICE_PURCHASE',
  'PURCHASE_INVOICE',
  'PURCHASE_RETURN',
  'EXPENSE',
]);
const BROKEN_REVERSAL_ISSUE_CODES = new Set([
  'DEPTH_EXCEEDED',
  'DIRECT_CYCLE',
  'INDIRECT_CYCLE',
  'DANGLING_TARGET',
  'DRAFT_IN_CHAIN',
]);

interface InScopeSubledgerDocSets {
  sales: Set<number>;
  salesRet: Set<number>;
  purch: Set<number>;
  purchRet: Set<number>;
  exp: Set<number>;
}

type TaxJeClassificationKind =
  | 'UNAPPROVED'
  | 'BROKEN_REVERSAL'
  | 'APPROVED_MANUAL'
  | 'APPROVED_OPENING'
  | 'SUBLEDGER_IN_SCOPE'
  | 'ORPHAN_TAX_JE'
  | 'IGNORED';

interface TaxJeClassification {
  kind: TaxJeClassificationKind;
  effectiveSource: string;
  rootOrig?: any;
}

function classifyTaxJournalEntry(
  je: any,
  jeRes: { issueCode?: string | null } | undefined,
  allJesById: Map<number, any>,
  inScopeDocs?: InScopeSubledgerDocSets
): TaxJeClassification {
  if (!APPROVED_TAX_JE_STATUSES.has(je?.status)) {
    return { kind: 'UNAPPROVED', effectiveSource: je?.sourceType ?? 'MANUAL' };
  }
  const src = je.sourceType ?? 'MANUAL';
  if (src === 'REVERSAL') {
    if (jeRes?.issueCode && BROKEN_REVERSAL_ISSUE_CODES.has(jeRes.issueCode)) {
      return { kind: 'BROKEN_REVERSAL', effectiveSource: 'REVERSAL' };
    }
    let rootOrig = je.reversalOfId != null ? allJesById.get(je.reversalOfId) : undefined;
    const visited = new Set<number>([je.id]);
    let hop = 0;
    while (rootOrig && rootOrig.sourceType === 'REVERSAL' && rootOrig.reversalOfId != null && hop < 5) {
      if (visited.has(rootOrig.id)) break;
      visited.add(rootOrig.id);
      rootOrig = allJesById.get(rootOrig.reversalOfId);
      hop++;
    }
    if (rootOrig && !APPROVED_TAX_JE_STATUSES.has(rootOrig.status)) {
      return { kind: 'UNAPPROVED', effectiveSource: rootOrig.sourceType ?? 'REVERSAL', rootOrig };
    }
    const rootSrc = rootOrig ? (rootOrig.sourceType ?? 'MANUAL') : '';
    if (!rootOrig || rootSrc === 'MANUAL') {
      return { kind: 'APPROVED_MANUAL', effectiveSource: 'REVERSAL', rootOrig };
    }
    if (OPENING_TAX_JE_SOURCES.has(rootSrc)) {
      return { kind: 'APPROVED_OPENING', effectiveSource: rootSrc, rootOrig };
    }
    if (SUBLEDGER_TAX_JE_SOURCES.has(rootSrc)) {
      return { kind: 'SUBLEDGER_IN_SCOPE', effectiveSource: rootSrc, rootOrig };
    }
    if (je.status === 'posted') {
      return { kind: 'ORPHAN_TAX_JE', effectiveSource: rootSrc || 'REVERSAL', rootOrig };
    }
    return { kind: 'IGNORED', effectiveSource: rootSrc || 'REVERSAL', rootOrig };
  }

  if (src === 'MANUAL') {
    return { kind: 'APPROVED_MANUAL', effectiveSource: 'MANUAL' };
  }
  if (OPENING_TAX_JE_SOURCES.has(src)) {
    return { kind: 'APPROVED_OPENING', effectiveSource: src };
  }

  if (!inScopeDocs) {
    return {
      kind: SUBLEDGER_TAX_JE_SOURCES.has(src) ? 'SUBLEDGER_IN_SCOPE' : 'IGNORED',
      effectiveSource: src,
    };
  }

  let inScope = false;
  if (src === 'INVOICE_SALES' || src === 'SALES_INVOICE') {
    inScope = je.sourceId != null && inScopeDocs.sales.has(je.sourceId);
  } else if (src === 'SALES_RETURN') {
    inScope = je.sourceId != null && inScopeDocs.salesRet.has(je.sourceId);
  } else if (src === 'INVOICE_PURCHASE' || src === 'PURCHASE_INVOICE') {
    inScope = je.sourceId != null && inScopeDocs.purch.has(je.sourceId);
  } else if (src === 'PURCHASE_RETURN') {
    inScope = je.sourceId != null && inScopeDocs.purchRet.has(je.sourceId);
  } else if (src === 'EXPENSE') {
    inScope = je.sourceId != null && inScopeDocs.exp.has(je.sourceId);
  }

  if (inScope) {
    return { kind: 'SUBLEDGER_IN_SCOPE', effectiveSource: src };
  }
  if (je.status === 'posted') {
    return { kind: 'ORPHAN_TAX_JE', effectiveSource: src };
  }
  return { kind: 'IGNORED', effectiveSource: src };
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

  const [taxConfigs, allAccounts, sysOutMap, sysInMap, sales, sRets, purchs, pRets, exps, allNonDraftJes] =
    await Promise.all([
      prisma.taxConfig.findMany(),
      prisma.account.findMany({ include: { systemAccountMap: true } }),
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_OUTPUT } }),
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_INPUT } }),
      prisma.invoiceSales.findMany({
        where: {
          status: 'posted',
          ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
          ...(filter.customerId ? { customerId: filter.customerId } : {}),
          ...(filter.currencyId ? { currencyId: filter.currencyId } : {}),
        },
        include: { customer: true, items: true },
      }),
      prisma.salesReturn.findMany({
        where: {
          status: 'posted',
          ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
          ...(filter.customerId ? { customerId: filter.customerId } : {}),
          ...(filter.currencyId ? { currencyId: filter.currencyId } : {}),
        },
        include: { customer: true, items: true },
      }),
      prisma.invoicePurchase.findMany({
        where: {
          status: 'posted',
          ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
          ...(filter.supplierId ? { supplierId: filter.supplierId } : {}),
          ...(filter.currencyId ? { currencyId: filter.currencyId } : {}),
        },
        include: { supplier: true, items: true },
      }),
      prisma.purchaseReturn.findMany({
        where: {
          status: 'posted',
          ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
          ...(filter.supplierId ? { supplierId: filter.supplierId } : {}),
          ...(filter.currencyId ? { currencyId: filter.currencyId } : {}),
        },
        include: { supplier: true, items: true },
      }),
      filter.customerId || filter.supplierId
        ? Promise.resolve([])
        : prisma.expense.findMany({
            where: {
              status: 'posted',
              ...(filter.fromDate || filter.toDate ? { date: dateFilter } : {}),
              ...(filter.currencyId ? { currencyId: filter.currencyId } : {}),
            },
          }),
      prisma.journalEntry.findMany({
        where: { status: { in: ['posted', 'reversed'] } },
        include: { lines: true },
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
      taxRate: Prisma.Decimal;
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
    rate: Prisma.Decimal,
    sTaxable: Prisma.Decimal,
    outTax: Prisma.Decimal,
    pTaxable: Prisma.Decimal,
    inTax: Prisma.Decimal,
    incDoc: boolean
  ) => {
    const rk = `${code}|${rate.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP).toString()}|${type}`;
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
    const netB = dec(inv.baseNetAmount ?? 0).gt(0) ? dec(inv.baseNetAmount) : toBaseDecExact(inv.netAmount, fx);
    const rate = dec(inv.taxRate ?? '0.15');
    const tCode = inv.taxCode || (inv.isTaxExempt ? 'EXEMPT' : rate.eq(0) ? 'ZERO' : 'VAT15');
    const tType = inv.taxType || (inv.isTaxExempt ? 'EXEMPT' : rate.eq(0) ? 'ZERO_RATED' : 'VAT');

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
      items.some((i) => dec(i.taxableAmount ?? 0).gt(0) || dec(i.taxAmount ?? 0).gt(0) || i.isTaxExempt)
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
        const lRate = it.taxRate != null ? dec(it.taxRate) : rate;
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? inv.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptSalesTot = exemptSalesTot.add(lt);
        else if (lType === 'ZERO_RATED' || lRate.eq(0)) zeroSalesTot = zeroSalesTot.add(lt);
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
      else if (tType === 'ZERO_RATED' || rate.eq(0)) zeroSalesTot = zeroSalesTot.add(taxableB);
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
      taxRate: rate.toNumber(),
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
      dec(ret.taxableAmount ?? 0).gt(0) || ret.isTaxInclusive ? ret.taxableAmount : ret.total,
      fx
    );
    const taxB = toBaseDecExact(ret.taxAmount, fx);
    const netB = dec(ret.baseNetAmount ?? 0).gt(0) ? dec(ret.baseNetAmount) : toBaseDecExact(ret.netAmount, fx);
    const rate = dec(ret.taxRate ?? '0.15');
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
    if (items.length > 0 && items.some((i) => dec(i.taxableAmount ?? 0).gt(0) || dec(i.taxAmount ?? 0).gt(0))) {
      const seen = new Set<string>();
      let sumItemTax = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(
          dec(it.taxableAmount ?? 0).gt(0) || it.isTaxInclusive ? it.taxableAmount : it.total,
          fx
        );
        const lTax = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumItemTax = sumItemTax.add(lTax);
        const lRate = it.taxRate != null ? dec(it.taxRate) : rate;
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? ret.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptSalesTot = exemptSalesTot.sub(lt);
        else if (lType === 'ZERO_RATED' || lRate.eq(0)) zeroSalesTot = zeroSalesTot.sub(lt);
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
      taxRate: rate.toNumber(),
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
    const netB = dec(inv.baseNetAmount ?? 0).gt(0) ? dec(inv.baseNetAmount) : toBaseDecExact(inv.netAmount, fx);
    const rate = dec(inv.taxRate ?? '0.15');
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
      items.some((i) => dec(i.taxableAmount ?? 0).gt(0) || dec(i.taxAmount ?? 0).gt(0) || i.isTaxExempt)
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
        const lRate = it.taxRate != null ? dec(it.taxRate) : rate;
        const lCode = it.taxCode || tCode;
        const lType = it.taxType || tType;
        const lName = (it.taxConfigId ? tcById.get(it.taxConfigId)?.name : null) ?? inv.taxName ?? lCode;
        if (it.isTaxExempt || lType === 'EXEMPT') exemptPurchTot = exemptPurchTot.add(lt);
        else if (lType === 'ZERO_RATED' || lRate.eq(0)) zeroPurchTot = zeroPurchTot.add(lt);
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
      else if (tType === 'ZERO_RATED' || rate.eq(0)) zeroPurchTot = zeroPurchTot.add(taxableB);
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
      taxRate: rate.toNumber(),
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
      dec(ret.taxableAmount ?? 0).gt(0) || ret.isTaxInclusive ? ret.taxableAmount : ret.total,
      fx
    );
    const taxB = toBaseDecExact(ret.taxAmount, fx);
    const netB = dec(ret.baseNetAmount ?? 0).gt(0) ? dec(ret.baseNetAmount) : toBaseDecExact(ret.netAmount, fx);
    const rate = dec(ret.taxRate ?? '0.15');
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
    if (items.length > 0 && items.some((i) => dec(i.taxableAmount ?? 0).gt(0) || dec(i.taxAmount ?? 0).gt(0))) {
      const seen = new Set<string>();
      let sumItemTax = new Prisma.Decimal(0);
      for (const it of items) {
        const lt = toBaseDecExact(
          dec(it.taxableAmount ?? 0).gt(0) || it.isTaxInclusive ? it.taxableAmount : it.total,
          fx
        );
        const lTax = toBaseDecExact(it.taxAmount ?? 0, fx);
        sumItemTax = sumItemTax.add(lTax);
        const lRate = it.taxRate != null ? dec(it.taxRate) : rate;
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
      taxRate: rate.toNumber(),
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
      dec(exp.taxableAmount ?? 0).gt(0) || exp.isTaxInclusive ? exp.taxableAmount : exp.amount,
      fx
    );
    const taxB = toBaseDecExact(exp.taxAmount, fx);
    const netB = dec(exp.baseNetAmount ?? 0).gt(0) ? dec(exp.baseNetAmount) : toBaseDecExact(exp.netAmount, fx);
    const rate = dec(exp.taxRate ?? 0);
    const tCode = exp.taxCode || (!isExactZeroDec(taxB) ? 'VAT15' : 'ZERO');
    const tType = exp.taxType || (!isExactZeroDec(taxB) ? 'VAT' : 'ZERO_RATED');

    expenseTaxableTot = expenseTaxableTot.add(taxableB);
    expenseInputTax = expenseInputTax.add(taxB);
    if (exp.isTaxExempt || tType === 'EXEMPT') exemptPurchTot = exemptPurchTot.add(taxableB);
    else if (tType === 'ZERO_RATED' || rate.eq(0)) zeroPurchTot = zeroPurchTot.add(taxableB);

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
      taxRate: rate.toNumber(),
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

  const allTaxSet = new Set(discovered.allTaxAccountIds);
  const allJesById = new Map(allNonDraftJes.map((j) => [j.id, j]));
  const jeResMap = resolver.resolveJournalEntries(allNonDraftJes);
  const periodJes = allNonDraftJes.filter((je) => {
    const dt = formatDateIso(je.date);
    if (filter.fromDate && dt < filter.fromDate) return false;
    if (filter.toDate && dt > filter.toDate) return false;
    return true;
  });

  let manualTaxAdjustments = new Prisma.Decimal(0);
  for (const je of periodJes) {
    const classification = classifyTaxJournalEntry(je, jeResMap.get(je.id), allJesById);
    if (classification.kind !== 'APPROVED_MANUAL') {
      continue;
    }
    for (const ml of je.lines ?? []) {
      if (!allTaxSet.has(ml.accountId)) continue;
      if (filter.currencyId != null && (ml.currencyId ?? je.currencyId) !== filter.currencyId) continue;
      if (filter.branchId != null) {
        const lineRes = resolver.resolveJournalLine(ml, je);
        if (lineRes.effectiveBranchId !== filter.branchId) continue;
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
  }

  const netSalesTaxableAmount = salesTaxableTot.sub(salesRetTaxableTot);
  const netOutputTax = taxCollectedGross.sub(salesRetTaxReduction);
  const netInputTaxableAmount = purchTaxableTot.sub(purchRetTaxableTot).add(expenseTaxableTot);
  const netRecoverableInputTax = purchInputTaxGross.sub(purchRetTaxReduction).add(expenseInputTax);
  const netTaxPayable = netOutputTax.sub(netRecoverableInputTax).add(manualTaxAdjustments);

  const netSubledgerTaxByAccount = new Map<number, Prisma.Decimal>();
  const netAccountTaxByAccount = new Map<number, Prisma.Decimal>();
  for (const [accId, accVal] of byAccount.entries()) {
    const netSub = accVal.grossTax.sub(accVal.returnReduction);
    netSubledgerTaxByAccount.set(accId, netSub);
    netAccountTaxByAccount.set(accId, netSub.add(accVal.manualAdj));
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
          taxRate: r.taxRate.toNumber(),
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
    netAccountTaxByAccount,
  };
}

export async function getTaxReport(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  return (await computeTaxReportInternal(filter)).dto;
}

export async function getTaxReconciliationReport(rawFilter: ReportFilterInput) {
  const normalizedFilter = await normalizeFilter(rawFilter);
  const filter = {
    ...normalizedFilter,
    customerId: null,
    supplierId: null,
    accountId: null,
    productId: null,
    paymentMethod: null,
    status: null,
    taxConfigId: null,
    search: null,
  };
  const { whById, resolver } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
  const taxInternal = await computeTaxReportInternal({ ...filter, page: 1, pageSize: 500 }, resolver);
  const taxReport = taxInternal.dto;

  const dateFilter: any = {};
  if (filter.fromDate) dateFilter.gte = toUtcDateOnly(filter.fromDate);
  if (filter.toDate) dateFilter.lte = toUtcDateOnly(filter.toDate);
  const hasDateFilter = Boolean(filter.fromDate || filter.toDate);
  const currencyWhere = filter.currencyId ? { currencyId: filter.currencyId } : {};

  const [taxConfigs, sysOutMap, sysInMap, allAccounts, sales, sRets, purchs, pRets, exps, allNonDraftJes, financialPeriods] =
    await Promise.all([
      prisma.taxConfig.findMany(),
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_OUTPUT } }),
      prisma.systemAccountMap.findUnique({ where: { key: SystemAccountKey.TAX_INPUT } }),
      prisma.account.findMany({ include: { systemAccountMap: true } }),
      prisma.invoiceSales.findMany({
        where: { status: 'posted', ...(hasDateFilter ? { date: dateFilter } : {}), ...currencyWhere },
        include: { items: true },
      }),
      prisma.salesReturn.findMany({
        where: { status: 'posted', ...(hasDateFilter ? { date: dateFilter } : {}), ...currencyWhere },
        include: { items: true },
      }),
      prisma.invoicePurchase.findMany({
        where: { status: 'posted', ...(hasDateFilter ? { date: dateFilter } : {}), ...currencyWhere },
        include: { items: true },
      }),
      prisma.purchaseReturn.findMany({
        where: { status: 'posted', ...(hasDateFilter ? { date: dateFilter } : {}), ...currencyWhere },
        include: { items: true },
      }),
      prisma.expense.findMany({
        where: { status: 'posted', ...(hasDateFilter ? { date: dateFilter } : {}), ...currencyWhere },
      }),
      prisma.journalEntry.findMany({
        where: { status: { in: ['posted', 'reversed'] } },
        include: { lines: true },
      }),
      typeof (prisma as any).financialPeriod?.findMany === 'function'
        ? (prisma as any).financialPeriod.findMany({ orderBy: { id: 'asc' } })
        : Promise.resolve([]),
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

  const periodJes = allNonDraftJes.filter((je) => {
    const dt = formatDateIso(je.date);
    if (filter.fromDate && dt < filter.fromDate) return false;
    if (filter.toDate && dt > filter.toDate) return false;
    return true;
  });

  const brokenIssueCodes = BROKEN_REVERSAL_ISSUE_CODES;
  const subledgerTaxSources = SUBLEDGER_TAX_JE_SOURCES;

  let unresolvableBranchCount = 0;
  let unresolvableTaxTotal = new Prisma.Decimal(0);
  let branchConflictCount = 0;
  let branchConflictTaxTotal = new Prisma.Decimal(0);
  let brokenReversalCount = 0;
  let brokenReversalTaxTotal = new Prisma.Decimal(0);

  const brokenByCodeCount = new Map<string, number>();
  const brokenByCodeTotal = new Map<string, Prisma.Decimal>();
  const countedBrokenJeIds = new Set<number>();
  const countedConflictJeIds = new Set<number>();
  const countedUnresolvableJeIds = new Set<number>();
  const flaggedUnresolvableDocKeys = new Set<string>();
  const flaggedConflictDocKeys = new Set<string>();
  const docsWithUnresolvableTaxJe = new Set<string>();
  const docsWithConflictTaxJe = new Set<string>();

  const canonicalSourceKey = (sourceType: string, sourceId: number): string => {
    if (sourceType === 'INVOICE_SALES') return `SALES_INVOICE:${sourceId}`;
    if (sourceType === 'INVOICE_PURCHASE') return `PURCHASE_INVOICE:${sourceId}`;
    return `${sourceType}:${sourceId}`;
  };

  const chainTouchesTax = (je: (typeof allNonDraftJes)[number]): boolean => {
    let cur: (typeof allNonDraftJes)[number] | undefined = je;
    const visited = new Set<number>();
    let hop = 0;
    while (cur && hop < 8 && !visited.has(cur.id)) {
      visited.add(cur.id);
      if ((cur.lines ?? []).some((l) => allTaxIdSet.has(l.accountId))) return true;
      cur = cur.reversalOfId != null ? allJesById.get(cur.reversalOfId) : undefined;
      hop++;
    }
    return false;
  };

  // Pre-filter period branch diagnostics (non-silent under branch filter)
  for (const je of periodJes) {
    const dt = formatDateIso(je.date);
    const lines = je.lines ?? [];
    const taxTouchLines = lines.filter(
      (l) =>
        allTaxIdSet.has(l.accountId) &&
        (filter.currencyId == null || (l.currencyId ?? je.currencyId) === filter.currencyId)
    );
    const jeRes = jeBranchResAll.get(je.id);
    const isBrokenTaxReversal =
      jeRes?.issueCode != null &&
      brokenIssueCodes.has(jeRes.issueCode) &&
      (taxTouchLines.length > 0 || (filter.currencyId == null && chainTouchesTax(je)));
    if (taxTouchLines.length === 0 && !isBrokenTaxReversal) continue;

    const lineResPairs = taxTouchLines.map((l) => ({
      line: l,
      res: resolver.resolveJournalLine(l, je),
    }));
    const jeTaxGrossMove = taxTouchLines.reduce(
      (a, l) => a.add(dec(l.debit)).add(dec(l.credit)),
      new Prisma.Decimal(0)
    );

    // 1. Broken reversal chain
    if (jeRes?.issueCode && brokenIssueCodes.has(jeRes.issueCode)) {
      const code = jeRes.issueCode;
      if (!countedBrokenJeIds.has(je.id)) {
        countedBrokenJeIds.add(je.id);
        brokenReversalCount++;
        brokenReversalTaxTotal = brokenReversalTaxTotal.add(jeTaxGrossMove);
        brokenByCodeCount.set(code, (brokenByCodeCount.get(code) ?? 0) + 1);
        brokenByCodeTotal.set(code, (brokenByCodeTotal.get(code) ?? new Prisma.Decimal(0)).add(jeTaxGrossMove));
        if (filter.branchId == null) {
          discrepancies.push({
            severity: 'ERROR',
            sourceType: code,
            sourceId: je.id,
            documentNo: je.entryNo ?? je.id,
            date: dt,
            description: `سلسلة عكس معطوبة (${code}) في القيد الضريبي #${je.entryNo ?? je.id}`,
            expectedAmount: 0,
            recordedAmount: round2Dec(jeTaxGrossMove),
            difference: round2Dec(jeTaxGrossMove),
            expectedAmountDecimal: '0.00',
            recordedAmountDecimal: formatExactDec(jeTaxGrossMove),
            differenceDecimal: formatExactDec(jeTaxGrossMove),
          });
        }
      }
      continue;
    }

    // 2. Header / Doc / Line Branch Conflict
    const hasLineConflict = lineResPairs.some(
      (p) => p.res.hasHeaderVsLineConflict || p.res.hasLineVsDocConflict
    );
    const hasJeConflict =
      jeRes?.hasHeaderVsDocConflict === true || jeRes?.issueCode === 'BRANCH_CONFLICT';
    if (hasJeConflict || hasLineConflict) {
      const involved = new Set<number>();
      if (je.branchId != null) involved.add(je.branchId);
      if (jeRes?.headerBranchId != null) involved.add(jeRes.headerBranchId);
      if (jeRes?.docBranchId != null) involved.add(jeRes.docBranchId);
      for (const p of lineResPairs) {
        if (p.line.branchId != null) involved.add(p.line.branchId);
      }
      const appliesToFilter =
        filter.branchId == null || involved.size === 0 || involved.has(filter.branchId);
      if (appliesToFilter && !countedConflictJeIds.has(je.id)) {
        countedConflictJeIds.add(je.id);
        const conflictMove = hasJeConflict
          ? jeTaxGrossMove
          : lineResPairs
              .filter((p) => p.res.hasHeaderVsLineConflict || p.res.hasLineVsDocConflict)
              .reduce((a, p) => a.add(dec(p.line.debit)).add(dec(p.line.credit)), new Prisma.Decimal(0));
        branchConflictCount++;
        branchConflictTaxTotal = branchConflictTaxTotal.add(conflictMove);
        if (je.sourceType && subledgerTaxSources.has(je.sourceType) && je.sourceId != null) {
          docsWithConflictTaxJe.add(canonicalSourceKey(je.sourceType, je.sourceId));
        }
        if (
          filter.branchId == null &&
          (hasLineConflict || !je.sourceType || !subledgerTaxSources.has(je.sourceType))
        ) {
          discrepancies.push({
            severity: 'ERROR',
            sourceType: 'BRANCH_CONFLICT',
            sourceId: je.id,
            documentNo: je.entryNo ?? je.id,
            date: dt,
            description: `تعارض فرع في القيد الضريبي #${je.entryNo ?? je.id}`,
            expectedAmount: 0,
            recordedAmount: round2Dec(conflictMove),
            difference: round2Dec(conflictMove),
            expectedAmountDecimal: '0.00',
            recordedAmountDecimal: formatExactDec(conflictMove),
            differenceDecimal: formatExactDec(conflictMove),
          });
        }
      }
      continue;
    }

    // 3. Unresolvable branch on tax lines / entry
    const unresLines = lineResPairs.filter((p) => p.res.isUnresolvable);
    if (unresLines.length > 0 || !jeRes || (lineResPairs.length === 0 && jeRes.isUnresolvable)) {
      const unresMove =
        unresLines.length > 0
          ? unresLines.reduce((a, p) => a.add(dec(p.line.debit)).add(dec(p.line.credit)), new Prisma.Decimal(0))
          : jeTaxGrossMove;
      if (!countedUnresolvableJeIds.has(je.id)) {
        countedUnresolvableJeIds.add(je.id);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(unresMove);
        if (je.sourceType && subledgerTaxSources.has(je.sourceType) && je.sourceId != null) {
          docsWithUnresolvableTaxJe.add(canonicalSourceKey(je.sourceType, je.sourceId));
        }
        if (filter.branchId == null) {
          discrepancies.push({
            severity: 'WARNING',
            sourceType: 'UNRESOLVABLE_BRANCH',
            sourceId: je.id,
            documentNo: je.entryNo ?? je.id,
            date: dt,
            description: `قيد ضريبي #${je.entryNo ?? je.id} بدون فرع محدد (غير قابل للتحديد)`,
            expectedAmount: 0,
            recordedAmount: round2Dec(unresMove),
            difference: round2Dec(unresMove),
            expectedAmountDecimal: '0.00',
            recordedAmountDecimal: formatExactDec(unresMove),
            differenceDecimal: formatExactDec(unresMove),
          });
        }
      }
    }
  }

  const snapByAcc = new Map<number, Prisma.Decimal>();
  const addSnap = (accId: number | null, amt: Prisma.Decimal) => {
    if (accId == null || isExactZeroDec(amt)) return;
    snapByAcc.set(accId, (snapByAcc.get(accId) ?? new Prisma.Decimal(0)).add(amt));
  };

  const checkDocBranchAndDate = (
    sourceType: string,
    sourceId: number,
    docNo: number,
    docDate: string,
    docBranch: number | null,
    docBaseTax: Prisma.Decimal,
    jes: Array<(typeof allNonDraftJes)[number]>
  ) => {
    const docKey = `${sourceType}:${sourceId}`;
    if (docBranch == null) {
      if (!docsWithUnresolvableTaxJe.has(docKey) && !flaggedUnresolvableDocKeys.has(docKey)) {
        flaggedUnresolvableDocKeys.add(docKey);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(docBaseTax.abs());
      }
      if (
        filter.branchId == null &&
        !discrepancies.some(
          (d) =>
            d.sourceType === 'UNRESOLVABLE_BRANCH' &&
            d.sourceId === sourceId &&
            d.documentNo === docNo
        )
      ) {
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
      if (jeRes.isUnresolvable) {
        if (!countedUnresolvableJeIds.has(je.id)) {
          countedUnresolvableJeIds.add(je.id);
          unresolvableBranchCount++;
          unresolvableTaxTotal = unresolvableTaxTotal.add(docBaseTax.abs());
        }
        if (filter.branchId == null) {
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
      } else if (jeRes.hasHeaderVsDocConflict || (docBranch != null && jeBr != null && jeBr !== docBranch)) {
        if (
          !docsWithConflictTaxJe.has(docKey) &&
          !countedConflictJeIds.has(je.id) &&
          !flaggedConflictDocKeys.has(docKey)
        ) {
          countedConflictJeIds.add(je.id);
          flaggedConflictDocKeys.add(docKey);
          branchConflictCount++;
          branchConflictTaxTotal = branchConflictTaxTotal.add(docBaseTax.abs());
        }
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
    const docBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
    const fx = inv.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(inv.taxAmount, fx);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) {
      const dk = `SALES_INVOICE:${inv.id}`;
      if (docBranch == null && !docsWithUnresolvableTaxJe.has(dk) && !flaggedUnresolvableDocKeys.has(dk)) {
        flaggedUnresolvableDocKeys.add(dk);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs());
      }
      continue;
    }
    postedSalesIdsInScope.add(inv.id);
    const headerAcc = resolveTaxAccountStrictTs(
      inv.taxConfigId,
      true,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = inv.items ?? [];
    if (items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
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
    checkDocBranchAndDate('SALES_INVOICE', inv.id, inv.no ?? inv.id, formatDateIso(inv.date), docBranch, baseTax, jes);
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
    const fx = ret.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(ret.taxAmount, fx);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, docBranch, ret.warehouseId, whById)) {
      const dk = `SALES_RETURN:${ret.id}`;
      if (docBranch == null && !docsWithUnresolvableTaxJe.has(dk) && !flaggedUnresolvableDocKeys.has(dk)) {
        flaggedUnresolvableDocKeys.add(dk);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs());
      }
      continue;
    }
    postedSalesRetIdsInScope.add(ret.id);
    const headerAcc = resolveTaxAccountStrictTs(
      ret.taxConfigId,
      true,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = ret.items ?? [];
    if (items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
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
      baseTax,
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
    const docBranch = resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId);
    const fx = inv.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(inv.taxAmount, fx);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, inv.branchId, inv.warehouseId, whById)) {
      const dk = `PURCHASE_INVOICE:${inv.id}`;
      if (docBranch == null && !docsWithUnresolvableTaxJe.has(dk) && !flaggedUnresolvableDocKeys.has(dk)) {
        flaggedUnresolvableDocKeys.add(dk);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs());
      }
      continue;
    }
    postedPurchIdsInScope.add(inv.id);
    const headerAcc = resolveTaxAccountStrictTs(
      inv.taxConfigId,
      false,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = inv.items ?? [];
    if (items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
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
      baseTax,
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
    const fx = ret.exchangeRate ?? 1;
    const baseTax = toBaseDecExact(ret.taxAmount, fx);
    if (!matchesBranchDoc(filter.branchId, filter.warehouseId, docBranch, ret.warehouseId, whById)) {
      const dk = `PURCHASE_RETURN:${ret.id}`;
      if (docBranch == null && !docsWithUnresolvableTaxJe.has(dk) && !flaggedUnresolvableDocKeys.has(dk)) {
        flaggedUnresolvableDocKeys.add(dk);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs());
      }
      continue;
    }
    postedPurchRetIdsInScope.add(ret.id);
    const headerAcc = resolveTaxAccountStrictTs(
      ret.taxConfigId,
      false,
      tcById,
      accById,
      defaultOutId,
      defaultInId
    );
    const items = ret.items ?? [];
    if (items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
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
      baseTax,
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
    const docBranch = exp.branchId ?? null;
    const baseTax = toBaseDecExact(exp.taxAmount, exp.exchangeRate ?? 1);
    if (!matchesBranchDoc(filter.branchId, null, exp.branchId, null, whById)) {
      const dk = `EXPENSE:${exp.id}`;
      if (docBranch == null && !docsWithUnresolvableTaxJe.has(dk) && !flaggedUnresolvableDocKeys.has(dk)) {
        flaggedUnresolvableDocKeys.add(dk);
        unresolvableBranchCount++;
        unresolvableTaxTotal = unresolvableTaxTotal.add(baseTax.abs());
      }
      continue;
    }
    postedExpIdsInScope.add(exp.id);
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
    checkDocBranchAndDate('EXPENSE', exp.id, exp.no, formatDateIso(exp.date), docBranch, baseTax, jes);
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

  // Emit safe aggregate ERROR diagnostics under filtered mode (never leaking cross-branch doc numbers or amounts!)
  if (filter.branchId != null) {
    if (unresolvableBranchCount > 0) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'UNRESOLVABLE_BRANCH',
        sourceId: 0,
        documentNo: null,
        date: '',
        description: `توجد سجلات ضريبية غير محددة الفرع (${unresolvableBranchCount}) قد تؤثر على دقة فلتر الفرع`,
        expectedAmount: 0,
        recordedAmount: round2Dec(unresolvableTaxTotal),
        difference: round2Dec(unresolvableTaxTotal),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(unresolvableTaxTotal),
        differenceDecimal: formatExactDec(unresolvableTaxTotal),
      });
    }
    if (
      branchConflictCount > 0 &&
      !discrepancies.some((d) => d.severity === 'ERROR' && d.sourceType === 'BRANCH_CONFLICT')
    ) {
      discrepancies.push({
        severity: 'ERROR',
        sourceType: 'BRANCH_CONFLICT',
        sourceId: 0,
        documentNo: null,
        date: '',
        description: `يوجد تعارض فرع في سجلات ضريبية (${branchConflictCount}) خلال الفترة`,
        expectedAmount: 0,
        recordedAmount: round2Dec(branchConflictTaxTotal),
        difference: round2Dec(branchConflictTaxTotal),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(branchConflictTaxTotal),
        differenceDecimal: formatExactDec(branchConflictTaxTotal),
      });
    }
    for (const [code, cnt] of brokenByCodeCount.entries()) {
      const tot = brokenByCodeTotal.get(code) ?? new Prisma.Decimal(0);
      discrepancies.push({
        severity: 'ERROR',
        sourceType: code,
        sourceId: 0,
        documentNo: null,
        date: '',
        description: `توجد سلاسل قيود عكسية معطوبة (${code}: ${cnt}) خلال الفترة`,
        expectedAmount: 0,
        recordedAmount: round2Dec(tot),
        difference: round2Dec(tot),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(tot),
        differenceDecimal: formatExactDec(tot),
      });
    }
  }

  // 2. Period Tax Journal Lines & Manual/Opening/Reversal/Orphan Inspection
  const resolveJePeriodKey = (entry: { date: Date | string; financialPeriodId?: number | null }) => {
    if (entry.financialPeriodId != null) return `PID:${entry.financialPeriodId}`;
    const dtStr = formatDateIso(entry.date);
    const matched = (financialPeriods as any[]).find((fp: any) => {
      const s = formatDateIso(fp.startDate);
      const e = formatDateIso(fp.endDate);
      return Boolean(s && e && dtStr >= s && dtStr <= e);
    });
    if (matched) return `PID:${matched.id}`;
    return `YM:${dtStr.slice(0, 7)}`;
  };
  const inScopeDocs: InScopeSubledgerDocSets = {
    sales: postedSalesIdsInScope,
    salesRet: postedSalesRetIdsInScope,
    purch: postedPurchIdsInScope,
    purchRet: postedPurchRetIdsInScope,
    exp: postedExpIdsInScope,
  };
  const manualAdjByAcc = new Map<number, Prisma.Decimal>();
  const jeDebitByAcc = new Map<number, Prisma.Decimal>();
  const jeCreditByAcc = new Map<number, Prisma.Decimal>();

  for (const je of periodJes) {
    const dt = formatDateIso(je.date);
    const jeRes = jeBranchResAll.get(je.id) ?? resolver.resolveJournalEntry(je);
    const scopedTaxLines = (je.lines ?? []).filter((l) => {
      if (!allTaxIdSet.has(l.accountId)) return false;
      if (filter.currencyId != null && (l.currencyId ?? je.currencyId) !== filter.currencyId) return false;
      if (filter.branchId != null) {
        const lineRes = resolver.resolveJournalLine(l, je);
        if (lineRes.effectiveBranchId !== filter.branchId) return false;
      }
      return true;
    });

    if (scopedTaxLines.length === 0) continue;

    for (const l of scopedTaxLines) {
      jeDebitByAcc.set(l.accountId, (jeDebitByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.debit)));
      jeCreditByAcc.set(l.accountId, (jeCreditByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(dec(l.credit)));
    }

    const classification = classifyTaxJournalEntry(je, jeRes, allJesById, inScopeDocs);
    if (classification.kind === 'UNAPPROVED' || classification.kind === 'BROKEN_REVERSAL' || classification.kind === 'IGNORED') {
      continue;
    }

    const sumGrossMove = () => {
      let gross = new Prisma.Decimal(0);
      for (const l of scopedTaxLines) gross = gross.add(dec(l.debit)).add(dec(l.credit));
      return gross;
    };

    if (classification.kind === 'APPROVED_MANUAL') {
      let grossMove = new Prisma.Decimal(0);
      for (const l of scopedTaxLines) {
        grossMove = grossMove.add(dec(l.debit)).add(dec(l.credit));
        const acc = accById.get(l.accountId);
        if (!acc) continue;
        const signed =
          acc.normalBalance === 'CREDIT' ? dec(l.credit).sub(dec(l.debit)) : dec(l.debit).sub(dec(l.credit));
        manualAdjByAcc.set(l.accountId, (manualAdjByAcc.get(l.accountId) ?? new Prisma.Decimal(0)).add(signed));
      }
      const isReversal = (je.sourceType ?? 'MANUAL') === 'REVERSAL';
      const origDt = classification.rootOrig ? formatDateIso(classification.rootOrig.date) : '';
      const isCrossPeriod = Boolean(
        isReversal &&
          classification.rootOrig &&
          resolveJePeriodKey(classification.rootOrig) !== resolveJePeriodKey(je)
      );
      discrepancies.push({
        severity: 'WARNING',
        sourceType: isReversal ? (isCrossPeriod ? 'REVERSAL_CROSS_PERIOD' : 'REVERSAL') : 'MANUAL',
        sourceId: je.id,
        documentNo: je.entryNo ?? je.id,
        date: dt,
        description: isReversal
          ? isCrossPeriod
            ? `قيد عكس يدوي عبر الفترة (${origDt}) يؤثر على حساب الضريبة (${je.description ?? ''})`
            : `قيد عكس يدوي يؤثر على حساب الضريبة (${je.description ?? ''})`
          : `قيد يدوي/تسوية يؤثر على حساب الضريبة (${je.description ?? ''})`,
        expectedAmount: 0,
        recordedAmount: round2Dec(grossMove),
        difference: round2Dec(grossMove),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(grossMove),
        differenceDecimal: formatExactDec(grossMove),
      });
    } else if (classification.kind === 'APPROVED_OPENING') {
      // Handled separately from normal manual adjustments (never added to manualAdjByAcc / never flagged as orphan)
      const grossMove = sumGrossMove();
      const isReversal = (je.sourceType ?? '') === 'REVERSAL';
      const origDt = classification.rootOrig ? formatDateIso(classification.rootOrig.date) : '';
      const isCrossPeriod = Boolean(
        isReversal &&
          classification.rootOrig &&
          resolveJePeriodKey(classification.rootOrig) !== resolveJePeriodKey(je)
      );
      discrepancies.push({
        severity: 'WARNING',
        sourceType: isReversal ? (isCrossPeriod ? 'REVERSAL_CROSS_PERIOD' : 'REVERSAL') : classification.effectiveSource,
        sourceId: je.id,
        documentNo: je.entryNo ?? je.id,
        date: dt,
        description: isReversal
          ? `قيد عكس رصيد افتتاحي (${origDt}) يؤثر على حساب الضريبة (${je.description ?? ''})`
          : `قيد رصيد افتتاحي يؤثر على حساب الضريبة (${je.description ?? ''})`,
        expectedAmount: 0,
        recordedAmount: round2Dec(grossMove),
        difference: round2Dec(grossMove),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(grossMove),
        differenceDecimal: formatExactDec(grossMove),
      });
    } else if (classification.kind === 'SUBLEDGER_IN_SCOPE') {
      if ((je.sourceType ?? '') === 'REVERSAL' && classification.rootOrig) {
        const origDt = formatDateIso(classification.rootOrig.date);
        const isCrossPeriod = resolveJePeriodKey(classification.rootOrig) !== resolveJePeriodKey(je);
        if (isCrossPeriod) {
          const grossMove = sumGrossMove();
          discrepancies.push({
            severity: 'WARNING',
            sourceType: 'REVERSAL_CROSS_PERIOD',
            sourceId: je.id,
            documentNo: je.entryNo ?? je.id,
            date: dt,
            description: `قيد عكس مستند ضريبي (${classification.effectiveSource}) مرحّل في فترة سابقة (${origDt})`,
            expectedAmount: 0,
            recordedAmount: round2Dec(grossMove),
            difference: round2Dec(grossMove),
            expectedAmountDecimal: '0.00',
            recordedAmountDecimal: formatExactDec(grossMove),
            differenceDecimal: formatExactDec(grossMove),
          });
        }
      }
    } else if (classification.kind === 'ORPHAN_TAX_JE') {
      const grossMove = sumGrossMove();
      const isReversal = (je.sourceType ?? '') === 'REVERSAL';
      discrepancies.push({
        severity: 'ERROR',
        sourceType: classification.effectiveSource,
        sourceId: je.id,
        documentNo: je.entryNo ?? je.id,
        date: dt,
        description: isReversal && classification.rootOrig
          ? `قيد عكس لمصدر ضريبي غير مرتبط بمستند (${classification.rootOrig.sourceType ?? 'UNKNOWN'} #${classification.rootOrig.sourceId ?? 0})`
          : `قيد ضريبي لمستند (${je.sourceType ?? 'MANUAL'} #${je.sourceId ?? 0}) غير مرحّل أو خارج نطاق المستندات`,
        expectedAmount: 0,
        recordedAmount: round2Dec(grossMove),
        difference: round2Dec(grossMove),
        expectedAmountDecimal: '0.00',
        recordedAmountDecimal: formatExactDec(grossMove),
        differenceDecimal: formatExactDec(grossMove),
      });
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
  const glBalanceCheckSupported = true;
  let branchGlBucketMismatch = false;
  if (
    filter.branchId != null &&
    monthRanges &&
    monthRanges.length > 0 &&
    !filter.warehouseId &&
    !filter.currencyId
  ) {
    const monthKeySetCheck = new Set(monthRanges.map((m) => `${m.year}-${m.month}`));
    for (const je of periodJes) {
      const jeDate = formatDateIso(je.date);
      const [jy, jm] = jeDate.split('-').map(Number);
      if (!jy || !jm || !monthKeySetCheck.has(`${jy}-${jm}`)) continue;
      for (const l of je.lines ?? []) {
        if (!allTaxIdSet.has(l.accountId)) continue;
        const rawBucketBranch = l.branchId ?? je.branchId ?? null;
        const lineRes = resolver.resolveJournalLine(l, je);
        const rawInBranch = rawBucketBranch === filter.branchId;
        const resolvedInBranch = lineRes.effectiveBranchId === filter.branchId;
        if (rawInBranch !== resolvedInBranch || lineRes.hasAnyConflict) {
          branchGlBucketMismatch = true;
          break;
        }
      }
      if (branchGlBucketMismatch) break;
    }
  }
  const glBalanceCheckApplied = Boolean(
    monthRanges &&
      monthRanges.length > 0 &&
      !filter.warehouseId &&
      !filter.currencyId &&
      !(filter.branchId != null && (branchGlBucketMismatch || branchConflictCount > 0 || brokenReversalCount > 0)) &&
      typeof (prisma as any).glBalance?.findMany === 'function'
  );
  const glBalanceCheckStatus: 'APPLIED' | 'SKIPPED_PARTIAL_OR_BRANCH_FILTER' = glBalanceCheckApplied
    ? 'APPLIED'
    : 'SKIPPED_PARTIAL_OR_BRANCH_FILTER';
  const glBalanceSkippedReason: string | null = glBalanceCheckApplied
    ? null
    : filter.currencyId != null
    ? 'جدول الأرصدة الشهرية GlBalance يخزن القيم بالعملة الأساسية فقط ولا يدعم التصفية بعملة محددة'
    : filter.warehouseId != null
    ? 'جدول الأرصدة الشهرية GlBalance غير مفعل عند التصفية بمستودع محدد'
    : !monthRanges || monthRanges.length === 0
    ? 'جدول الأرصدة الشهرية GlBalance ينطبق فقط على فترات الأشهر الميلادية الكاملة'
    : 'تعذر التحقق من جدول الأرصدة الشهرية GlBalance لهذا الفرع لوجود قيود ضريبية لا يطابق فرعها الخام فرعها المحلول أو تتضمن تعارضاً/سلسلة عكس معطوبة';
  if (glBalanceCheckApplied && monthRanges && allTaxAccIds.length > 0) {
    const monthKeySet = new Set(monthRanges.map((m) => `${m.year}-${m.month}`));
    const glTableRows = await prisma.glBalance.findMany({
      where: {
        accountId: { in: allTaxAccIds },
        ...(filter.branchId != null ? { branchId: filter.branchId } : {}),
        OR: monthRanges.map((m) => ({ year: m.year, month: m.month })),
      },
    });
    for (const row of glTableRows) {
      if (!monthKeySet.has(`${row.year}-${row.month}`)) continue;
      if (filter.branchId != null && row.branchId !== filter.branchId) continue;
      const acc = accById.get(row.accountId);
      if (!acc) continue;
      const mov =
        acc.normalBalance === 'CREDIT'
          ? dec(row.credit).sub(dec(row.debit))
          : dec(row.debit).sub(dec(row.credit));
      glBalanceByAcc.set(row.accountId, (glBalanceByAcc.get(row.accountId) ?? new Prisma.Decimal(0)).add(mov));
    }
  }

  // 4. Independent Tax Report exact per-account totals including approved manual adjustments (no snapVal fallback!)
  const reportExactByAccId = taxInternal.netAccountTaxByAccount;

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

    const glTableVal = glBalanceCheckApplied ? (glBalanceByAcc.get(accId) ?? new Prisma.Decimal(0)) : null;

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

  const hasBranchResolutionIssues =
    unresolvableBranchCount > 0 || branchConflictCount > 0 || brokenReversalCount > 0;

  const isFullyReconciled =
    discrepancies.every((d) => d.severity !== 'ERROR') &&
    !(filter.branchId != null && hasBranchResolutionIssues) &&
    branchConflictCount === 0 &&
    brokenReversalCount === 0 &&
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
    glBalanceCheckSupported,
    glBalanceCheckApplied,
    glBalanceCheckStatus,
    glBalanceSkippedReason,
    hasBranchResolutionIssues,
    unresolvableBranchCount,
    branchConflictCount,
    brokenReversalCount,
    unresolvableTaxTotal: round2Dec(unresolvableTaxTotal),
    branchConflictTaxTotal: round2Dec(branchConflictTaxTotal),
    brokenReversalTaxTotal: round2Dec(brokenReversalTaxTotal),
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
    unresolvableTaxTotalDecimal: formatExactDec(unresolvableTaxTotal),
    branchConflictTaxTotalDecimal: formatExactDec(branchConflictTaxTotal),
    brokenReversalTaxTotalDecimal: formatExactDec(brokenReversalTaxTotal),
  };
}

// ==================== 12. DASHBOARD SUMMARY ====================

export async function getDashboardSummary(rawFilter: ReportFilterInput) {
  const filter = await normalizeFilter(rawFilter);
  const { whById, resolver } = await resolveAllowedWarehouses(filter.branchId, filter.warehouseId);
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
  const sRets = sRetAll.filter((r) => {
    const br = resolver.resolveDocumentBranch(r.branchId, r.warehouseId) ?? resolver.getSalesBranch(r.saleId);
    return matchesBranchDoc(filter.branchId, filter.warehouseId, br, r.warehouseId, whById);
  });
  const pRets = pRetAll.filter((r) => {
    const br = resolver.resolveDocumentBranch(r.branchId, r.warehouseId) ?? resolver.getPurchaseBranch(r.purchaseId);
    return matchesBranchDoc(filter.branchId, filter.warehouseId, br, r.warehouseId, whById);
  });

  const docNetDec = (r: { netAmount: any; baseNetAmount: any; exchangeRate: any }) =>
    dec(r.baseNetAmount ?? 0).gt(0) ? dec(r.baseNetAmount) : toBaseDecExact(r.netAmount, r.exchangeRate ?? 1);
  const sumDocDec = (arr: Array<{ netAmount: any; baseNetAmount: any; exchangeRate: any }>) =>
    arr.reduce((s, r) => s.add(docNetDec(r)), new Prisma.Decimal(0));

  const totalSalesBd = sumDocDec(sales);
  const totalPurchasesBd = sumDocDec(purchs);
  const totalSRetBd = sumDocDec(sRets);
  const totalPRetBd = sumDocDec(pRets);
  const netSalesBd = totalSalesBd.sub(totalSRetBd);
  const netPurchasesBd = totalPurchasesBd.sub(totalPRetBd);

  const [pnl, tax, inv, expReport, cashSummary, salesReport] = await Promise.all([
    getProfitAndLossReport(filter),
    getTaxReport(filter),
    getInventoryReport(filter),
    getExpenseReport(filter),
    getCashBankSummary(filter.fromDate, filter.toDate, filter.branchId),
    getSalesReport({ ...filter, page: 1, pageSize: 500 }),
  ]);

  const cashBalanceBd = cashSummary.accounts
    .filter((a: any) => a.accountCode === '1101')
    .reduce((s: Prisma.Decimal, a: any) => s.add(dec(a.netBalanceDecimal ?? a.netBalance)), new Prisma.Decimal(0));
  const bankBalanceBd = cashSummary.accounts
    .filter((a: any) => a.accountCode === '1102')
    .reduce((s: Prisma.Decimal, a: any) => s.add(dec(a.netBalanceDecimal ?? a.netBalance)), new Prisma.Decimal(0));
  const customerReceivablesBd = customers.reduce(
    (s, c) => s.add(Prisma.Decimal.max(0, dec(c.currentBalance ?? 0))),
    new Prisma.Decimal(0)
  );
  const supplierPayablesBd = suppliers.reduce(
    (s, sp) => s.add(Prisma.Decimal.max(0, dec(sp.currentBalance ?? 0))),
    new Prisma.Decimal(0)
  );

  const dailyMap = new Map<string, { val: Prisma.Decimal; sec: number }>();
  for (const s of sales) {
    const dt = formatDateIso(s.date);
    const amt = docNetDec(s);
    const cur = dailyMap.get(dt) ?? { val: new Prisma.Decimal(0), sec: 0 };
    dailyMap.set(dt, { val: cur.val.add(amt), sec: cur.sec + 1 });
  }
  for (const r of sRets) {
    const dt = formatDateIso(r.date);
    const amt = docNetDec(r);
    const cur = dailyMap.get(dt) ?? { val: new Prisma.Decimal(0), sec: 0 };
    dailyMap.set(dt, { val: cur.val.sub(amt), sec: cur.sec });
  }
  const dailySalesChart = Array.from(dailyMap.entries())
    .sort((a, b) => a[0].localeCompare(b[0]))
    .slice(-14)
    .map(([dateStr, p]) => ({
      label: dateStr.slice(5, 10),
      date: dateStr,
      value: round2Dec(p.val),
      secondaryValue: p.sec,
      valueDecimal: formatExactDec(p.val),
      secondaryValueDecimal: String(p.sec),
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
        const mSales = sumDocDec(sales.filter((s) => formatDateIso(s.date).startsWith(ym)));
        const mSRet = sumDocDec(sRets.filter((r) => formatDateIso(r.date).startsWith(ym)));
        const mPurch = sumDocDec(purchs.filter((p) => formatDateIso(p.date).startsWith(ym)));
        const mPRet = sumDocDec(pRets.filter((r) => formatDateIso(r.date).startsWith(ym)));
        const mExp = expsAll
          .filter((e) => formatDateIso(e.date).startsWith(ym))
          .reduce((s, e) => s.add(docNetDec(e)), new Prisma.Decimal(0));
        const mPnl = await computePnLWindow(`${ym}-01`, `${ym}-31`, filter.branchId, false);
        const mNetSales = mSales.sub(mSRet);
        const mNetPurch = mPurch.sub(mPRet);
        const mNetProfitDec = dec((mPnl as any).netProfitDecimal ?? mPnl.netProfit);
        return {
          month: ym,
          sales: round2Dec(mNetSales),
          purchases: round2Dec(mNetPurch),
          expenses: round2Dec(mExp),
          netProfit: round2Dec(mNetProfitDec),
          salesDecimal: formatExactDec(mNetSales),
          purchasesDecimal: formatExactDec(mNetPurch),
          expensesDecimal: formatExactDec(mExp),
          netProfitDecimal: formatExactDec(mNetProfitDec),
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
      const qtyDec = dec(g.quantityDecimal ?? g.quantity);
      const netDec = dec(g.netAmountDecimal ?? g.netAmount);
      return {
        productId: pid,
        productNo: prodNoMap.get(pid) ?? 0,
        productName: g.label,
        quantitySold: g.quantity,
        salesTotal: g.netAmount,
        quantitySoldDecimal: fmtQtyDec(qtyDec),
        salesTotalDecimal: formatExactDec(netDec),
      };
    });

  const topCustomers = salesReport.byCustomer
    .filter((g) => (Number(g.key) || 0) > 0)
    .slice(0, 5)
    .map((g) => {
      const cid = Number(g.key) || 0;
      const c = custMap.get(cid);
      const netDec = dec(g.netAmountDecimal ?? g.netAmount);
      const outDec = c != null ? dec(c.currentBalance ?? 0) : dec(g.outstandingAmountDecimal ?? g.outstandingAmount);
      return {
        partnerId: cid,
        partnerNo: c?.no ?? 0,
        partnerName: g.label,
        invoiceCount: g.count,
        netTotal: g.netAmount,
        outstandingBalance: round2Dec(outDec),
        netTotalDecimal: formatExactDec(netDec),
        outstandingBalanceDecimal: formatExactDec(outDec),
      };
    });

  const alerts: string[] = [];
  if (inv.lowStockCount > 0) alerts.push(`يوجد ${inv.lowStockCount} صنف/مستودع عند حد إعادة الطلب أو أقل`);
  if (inv.expiredBatchesCount > 0) alerts.push(`يوجد ${inv.expiredBatchesCount} دفعة منتهية الصلاحية تحتوي على رصيد`);
  if (inv.expiringSoonBatchesCount > 0) alerts.push(`يوجد ${inv.expiringSoonBatchesCount} دفعة تقترب صلاحيتها من الانتهاء`);
  if (!inv.isGlReconciled) alerts.push(`تنبيه: تقييم المخزون الفعلي يختلف عن حساب المخزون بالأستاذ العام بمقدار ${inv.glVariance}`);
  if (tax.netTaxPayable > 0) alerts.push(`صافي ضريبة مستحقة للسداد: ${tax.netTaxPayableDecimal ?? tax.netTaxPayable} ر.س`);

  const invValBd = dec(inv.totalValuation);
  const grossProfitBd = dec(pnl.grossProfitDecimal ?? pnl.grossProfit);
  const netProfitBd = dec(pnl.netProfitDecimal ?? pnl.netProfit);
  const totExpBd = dec(expReport.totalExpensesDecimal ?? expReport.totalExpenses);
  const cashAndBankBd = dec(cashSummary.totalNetBalanceDecimal ?? cashSummary.totalNetBalance);
  const outTaxBd = dec(tax.netOutputTaxDecimal ?? tax.netOutputTax);
  const inTaxBd = dec(tax.netRecoverableInputTaxDecimal ?? tax.netRecoverableInputTax);
  const netTaxBd = dec(tax.netTaxPayableDecimal ?? tax.netTaxPayable);

  return {
    totalSales: round2Dec(totalSalesBd),
    postedSalesCount: sales.length,
    totalPurchases: round2Dec(totalPurchasesBd),
    postedPurchasesCount: purchs.length,
    totalSalesReturns: round2Dec(totalSRetBd),
    totalPurchaseReturns: round2Dec(totalPRetBd),
    inventoryValue: inv.totalValuation,
    cashBalance: round2Dec(cashBalanceBd),
    productsCount,
    customersCount: customers.length,
    suppliersCount: suppliers.length,
    lowStockCount: inv.lowStockCount,
    netSales: round2Dec(netSalesBd),
    netPurchases: round2Dec(netPurchasesBd),
    grossProfit: pnl.grossProfit,
    netProfit: pnl.netProfit,
    totalExpenses: expReport.totalExpenses,
    customerReceivables: round2Dec(customerReceivablesBd),
    supplierPayables: round2Dec(supplierPayablesBd),
    bankBalance: round2Dec(bankBalanceBd),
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
    totalSalesDecimal: formatExactDec(totalSalesBd),
    totalPurchasesDecimal: formatExactDec(totalPurchasesBd),
    totalSalesReturnsDecimal: formatExactDec(totalSRetBd),
    totalPurchaseReturnsDecimal: formatExactDec(totalPRetBd),
    inventoryValueDecimal: formatExactDec(invValBd),
    cashBalanceDecimal: formatExactDec(cashBalanceBd),
    netSalesDecimal: formatExactDec(netSalesBd),
    netPurchasesDecimal: formatExactDec(netPurchasesBd),
    grossProfitDecimal: formatExactDec(grossProfitBd),
    netProfitDecimal: formatExactDec(netProfitBd),
    totalExpensesDecimal: formatExactDec(totExpBd),
    customerReceivablesDecimal: formatExactDec(customerReceivablesBd),
    supplierPayablesDecimal: formatExactDec(supplierPayablesBd),
    bankBalanceDecimal: formatExactDec(bankBalanceBd),
    cashAndBankBalanceDecimal: formatExactDec(cashAndBankBd),
    outputTaxTotalDecimal: formatExactDec(outTaxBd),
    inputTaxTotalDecimal: formatExactDec(inTaxBd),
    netTaxPayableDecimal: formatExactDec(netTaxBd),
  };
}
