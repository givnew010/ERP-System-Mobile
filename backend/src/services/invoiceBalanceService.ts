import { Prisma } from '@prisma/client';
import {
  DbClient,
  dec,
  formatDateIso,
  prisma,
  toUtcDateOnly,
} from './accountingService';
import {
  resolveConsistentOptionalBranchId,
  toBaseDecExact,
} from './branchResolution';

const ZERO = new Prisma.Decimal(0);
const ONE = new Prisma.Decimal(1);

export type DecimalLike = Prisma.Decimal | number | string | null | undefined;

export interface InvoiceBalanceReturnLike {
  id?: number;
  saleId?: number | null;
  purchaseId?: number | null;
  customerId?: number | null;
  supplierId?: number | null;
  date?: Date | string | null;
  status?: string | null;
  paymentType?: string | null;
  currencyId?: number | null;
  branchId?: number | null;
  warehouseId?: number | null;
  warehouse?: { branchId?: number | null } | null;
  exchangeRate?: DecimalLike;
  netAmount?: DecimalLike;
  baseNetAmount?: DecimalLike;
}

export interface InvoiceBalanceInput {
  invoiceId?: number | null;
  partnerId?: number | null;
  expectedBranchId?: number | null;
  status?: string | null;
  paymentType?: string | null;
  currencyId?: number | null;
  exchangeRate?: DecimalLike;
  netAmount?: DecimalLike;
  paidAmount?: DecimalLike;
  baseNetAmount?: DecimalLike;
  scale?: number;
  postedReturnCredit?: DecimalLike;
  returns?: ReadonlyArray<InvoiceBalanceReturnLike> | null;
  asOf?: Date | string | null;
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null;
}

export interface InvoiceBalanceResult {
  netDec: Prisma.Decimal;
  paidDec: Prisma.Decimal;
  returnCreditDec: Prisma.Decimal;
  rawBalanceDec: Prisma.Decimal;
  outstandingDec: Prisma.Decimal;
  creditBalanceDec: Prisma.Decimal;
  paymentCreditDec: Prisma.Decimal;
  returnCreditBalanceDec: Prisma.Decimal;
}

export interface InvoiceBalanceBaseResult {
  netBaseDec: Prisma.Decimal;
  paidBaseDec: Prisma.Decimal;
  returnCreditBaseDec: Prisma.Decimal;
  rawBalanceBaseDec: Prisma.Decimal;
  outstandingBaseDec: Prisma.Decimal;
  creditBalanceBaseDec: Prisma.Decimal;
  paymentCreditBaseDec: Prisma.Decimal;
  returnCreditBalanceBaseDec: Prisma.Decimal;
}

function clampScale(raw: number | undefined, fallback = 2): number {
  if (raw === undefined || !Number.isFinite(raw)) return fallback;
  return Math.max(0, Math.min(6, Math.trunc(raw)));
}

function safeFxDec(raw: DecimalLike): Prisma.Decimal {
  const rate = dec(raw ?? 1);
  return rate.gt(ZERO) ? rate : ONE;
}

function normalizeStatus(raw: string | null | undefined): string {
  return String(raw ?? '').trim().toLowerCase();
}

function normalizePaymentType(raw: string | null | undefined): string {
  return String(raw ?? '').trim().toLowerCase();
}

function normalizeDateIso(raw: Date | string | null | undefined): string | null {
  if (!raw) return null;
  if (raw instanceof Date) return formatDateIso(raw);
  const s = String(raw).trim();
  if (!s) return null;
  return s.length >= 10 ? s.slice(0, 10) : s;
}

function hasBranchConflict(candidates: Array<number | null | undefined>): boolean {
  const unique = new Set<number>();
  for (const id of candidates) {
    if (typeof id === 'number' && Number.isInteger(id) && id > 0) {
      unique.add(id);
    }
  }
  return unique.size > 1;
}

async function loadMissingWarehouseBranches(
  invoices: ReadonlyArray<{
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
  }>,
  db: DbClient
): Promise<Map<number, number | null>> {
  const missingIds = Array.from(
    new Set(
      invoices
        .filter((i) => i.warehouse?.branchId === undefined && typeof i.warehouseId === 'number' && i.warehouseId > 0)
        .map((i) => i.warehouseId as number)
    )
  );
  const map = new Map<number, number | null>();
  if (missingIds.length === 0) return map;
  const rows = await db.warehouse.findMany({
    where: { id: { in: missingIds } },
    select: { id: true, branchId: true },
  });
  for (const row of rows) {
    map.set(row.id, row.branchId ?? null);
  }
  return map;
}

type HistoricalAllocationInvoice = {
  id: number;
  customerId?: number | null;
  supplierId?: number | null;
  branchId?: number | null;
  warehouseId?: number | null;
  warehouse?: { branchId?: number | null } | null;
  exchangeRate?: DecimalLike;
  status?: string | null;
  paymentType?: string | null;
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

  // Also load any reversal JEs linked via reversedById on original entries
  const extraReversalIds = Array.from(journalById.values())
    .map((j) => j.reversedById ?? 0)
    .filter((id) => id > 0 && !journalById.has(id));
  if (extraReversalIds.length > 0) {
    const extraRows = await loadVoucherJournalEntries(extraReversalIds, db);
    for (const [k, v] of extraRows.entries()) journalById.set(k, v);
  }

  const missingWhBranches = await loadMissingWarehouseBranches(invoices, db);

  for (const voucher of vouchers) {
    if (!isVoucherEffectiveAt(voucher, journalById, asOfIso)) continue;

    for (const allocation of voucher.allocations) {
      const invoice = invoiceById.get(allocation.salesInvoiceId);
      if (!invoice) continue;
      if (invoice.status != null && normalizeStatus(invoice.status) !== 'posted') continue;
      if (invoice.paymentType != null && normalizePaymentType(invoice.paymentType) !== 'credit') continue;
      if (invoice.customerId != null && invoice.customerId !== voucher.customerId) continue;

      const invWhBranch =
        invoice.warehouse?.branchId !== undefined
          ? invoice.warehouse.branchId
          : invoice.warehouseId != null
            ? missingWhBranches.get(invoice.warehouseId) ?? null
            : null;
      if (hasBranchConflict([invoice.branchId, invWhBranch])) continue;
      const invoiceBranch = resolveConsistentOptionalBranchId([invoice.branchId, invWhBranch]);
      if (invoiceBranch != null && voucher.branchId !== invoiceBranch) continue;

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

  const extraReversalIds = Array.from(journalById.values())
    .map((j) => j.reversedById ?? 0)
    .filter((id) => id > 0 && !journalById.has(id));
  if (extraReversalIds.length > 0) {
    const extraRows = await loadVoucherJournalEntries(extraReversalIds, db);
    for (const [k, v] of extraRows.entries()) journalById.set(k, v);
  }

  const missingWhBranches = await loadMissingWarehouseBranches(invoices, db);

  for (const voucher of vouchers) {
    if (!isVoucherEffectiveAt(voucher, journalById, asOfIso)) continue;

    for (const allocation of voucher.allocations) {
      const invoice = invoiceById.get(allocation.purchaseInvoiceId);
      if (!invoice) continue;
      if (invoice.status != null && normalizeStatus(invoice.status) !== 'posted') continue;
      if (invoice.paymentType != null && normalizePaymentType(invoice.paymentType) !== 'credit') continue;
      if (invoice.supplierId != null && invoice.supplierId !== voucher.supplierId) continue;

      const invWhBranch =
        invoice.warehouse?.branchId !== undefined
          ? invoice.warehouse.branchId
          : invoice.warehouseId != null
            ? missingWhBranches.get(invoice.warehouseId) ?? null
            : null;
      if (hasBranchConflict([invoice.branchId, invWhBranch])) continue;
      const invoiceBranch = resolveConsistentOptionalBranchId([invoice.branchId, invWhBranch]);
      if (invoiceBranch != null && voucher.branchId !== invoiceBranch) continue;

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

/**
 * Evaluates reversed returns strictly for As-Of reconstruction (Section 14.1).
 * Keeps a reversed return only when its original JE exists and the reversal JE date is > asOfIso.
 * Returns with status 'reversed' and no verifiable reversal JE date are excluded and returned in unverifiableIds.
 */
async function resolveEffectiveReturnsAtAsOf<
  T extends InvoiceBalanceReturnLike & { id: number; status: string }
>(
  returns: ReadonlyArray<T>,
  sourceType: 'SALES_RETURN' | 'PURCHASE_RETURN',
  asOfIso: string | null,
  db: DbClient
): Promise<{ effective: T[]; unverifiableIds: number[] }> {
  const reversed = returns.filter((r) => normalizeStatus(r.status) === 'reversed');
  if (reversed.length === 0) {
    return { effective: returns.filter((r) => normalizeStatus(r.status) === 'posted'), unverifiableIds: [] };
  }

  const revIds = Array.from(new Set(reversed.map((r) => r.id)));
  const origJes = await db.journalEntry.findMany({
    where: {
      sourceType,
      sourceId: { in: revIds },
      reversalOfId: null,
    },
    select: {
      id: true,
      sourceId: true,
      date: true,
      reversedById: true,
    },
  });

  const origByReturnId = new Map<number, (typeof origJes)[number]>();
  for (const je of origJes) {
    if (je.sourceId != null && !origByReturnId.has(je.sourceId)) {
      origByReturnId.set(je.sourceId, je);
    }
  }

  const origJeIds = origJes.map((j) => j.id);
  const directReversalIds = origJes.map((j) => j.reversedById ?? 0).filter((id) => id > 0);
  const reversalJes =
    origJeIds.length > 0 || directReversalIds.length > 0
      ? await db.journalEntry.findMany({
          where: {
            OR: [
              ...(directReversalIds.length > 0 ? [{ id: { in: directReversalIds } }] : []),
              ...(origJeIds.length > 0 ? [{ reversalOfId: { in: origJeIds } }] : []),
            ],
          },
          select: {
            id: true,
            date: true,
            reversalOfId: true,
          },
        })
      : [];

  const revById = new Map(reversalJes.map((j) => [j.id, j]));
  const revByOrigId = new Map<number, (typeof reversalJes)[number]>();
  for (const rj of reversalJes) {
    if (rj.reversalOfId != null && !revByOrigId.has(rj.reversalOfId)) {
      revByOrigId.set(rj.reversalOfId, rj);
    }
  }

  const effective: T[] = [];
  const unverifiableIds: number[] = [];
  for (const ret of returns) {
    const st = normalizeStatus(ret.status);
    if (st === 'posted') {
      effective.push(ret);
      continue;
    }
    if (st !== 'reversed') continue;

    const orig = origByReturnId.get(ret.id);
    const revJe = orig
      ? (orig.reversedById ? revById.get(orig.reversedById) : undefined) ?? revByOrigId.get(orig.id)
      : undefined;

    if (!orig || !revJe) {
      unverifiableIds.push(ret.id);
      continue;
    }

    if (!asOfIso) continue;

    const origDateIso = formatDateIso(orig.date);
    const revDateIso = formatDateIso(revJe.date);
    if (origDateIso <= asOfIso && revDateIso > asOfIso) {
      effective.push({ ...ret, status: 'posted' });
    }
  }

  if (unverifiableIds.length > 0) {
    console.warn(
      `[invoiceBalanceService] Unverifiable reversed ${sourceType} entries without reversal JE date: ${unverifiableIds.join(', ')}`
    );
  }

  return { effective, unverifiableIds };
}


/**
 * Only posted returns with paymentType === 'credit' reduce AR/AP balances.
 * Cash/transfer returns settle directly via Cash/Bank and must not be deducted from invoice receivables/payables.
 * Draft, posting, cancelled, and reversed returns are excluded.
 */
function isEligibleCreditReturn(
  ret: InvoiceBalanceReturnLike,
  expectedInvoiceId: number | null | undefined,
  expectedPartnerId: number | null | undefined,
  asOfIso: string | null,
  expectedBranchId?: number | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): boolean {
  if (normalizeStatus(ret.status) !== 'posted') return false;
  if (normalizePaymentType(ret.paymentType) !== 'credit') return false;

  // يجب فحص تعارض فرع المردود ومستودعه دائماً،
  // حتى لو كان فرع الفاتورة المتوقع null.
  if (
    ret.branchId != null &&
    ret.warehouse?.branchId != null &&
    ret.branchId !== ret.warehouse.branchId
  ) {
    return false;
  }

  if (expectedInvoiceId != null && expectedInvoiceId > 0) {
    const retInvId = ret.saleId ?? ret.purchaseId ?? null;
    if (retInvId !== expectedInvoiceId) return false;
  }

  if (expectedPartnerId != null) {
    const retPartnerId = ret.customerId ?? ret.supplierId ?? null;
    if (retPartnerId != null && retPartnerId !== expectedPartnerId) {
      return false;
    }
  }

  // إذا كانت الفاتورة مرتبطة بفرع معروف،
  // يجب أن يكون المردود تابعاً للفرع نفسه.
  if (expectedBranchId != null) {
    const retBranchId = resolveConsistentOptionalBranchId([
      ret.branchId,
      ret.warehouse?.branchId,
    ]);

    if (retBranchId == null || retBranchId !== expectedBranchId) {
      return false;
    }
  }

  if (allowReturn && !allowReturn(ret)) return false;

  if (asOfIso) {
    const retDateIso = normalizeDateIso(ret.date);
    if (!retDateIso || retDateIso > asOfIso) return false;
  }

  return true;
}

function returnAmountInBaseDec(ret: InvoiceBalanceReturnLike): Prisma.Decimal {
  const baseNet = dec(ret.baseNetAmount ?? 0);
  if (baseNet.gt(ZERO)) return baseNet;
  return toBaseDecExact(ret.netAmount ?? 0, safeFxDec(ret.exchangeRate));
}

function returnAmountInInvoiceCurrencyDec(
  ret: InvoiceBalanceReturnLike,
  invoiceCurrencyId: number | null | undefined,
  invoiceExchangeRate: DecimalLike
): Prisma.Decimal {
  const retNet = dec(ret.netAmount ?? 0);
  if (retNet.lte(ZERO) && dec(ret.baseNetAmount ?? 0).lte(ZERO)) return ZERO;

  if (
    ret.currencyId != null &&
    invoiceCurrencyId != null &&
    ret.currencyId === invoiceCurrencyId
  ) {
    return Prisma.Decimal.max(ZERO, retNet);
  }

  const retBase = returnAmountInBaseDec(ret);
  const invFx = safeFxDec(invoiceExchangeRate);
  return Prisma.Decimal.max(ZERO, retBase.div(invFx));
}

export function sumEligibleReturnCreditInInvoiceCurrencyDec(
  returns: ReadonlyArray<InvoiceBalanceReturnLike> | null | undefined,
  params: {
    invoiceId?: number | null;
    partnerId?: number | null;
    expectedBranchId?: number | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
    asOf?: Date | string | null;
    allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null;
  }
): Prisma.Decimal {
  if (!returns || returns.length === 0) return ZERO;
  const asOfIso = normalizeDateIso(params.asOf);
  let total = ZERO;
  for (const ret of returns) {
    if (
      !isEligibleCreditReturn(
        ret,
        params.invoiceId,
        params.partnerId,
        asOfIso,
        params.expectedBranchId,
        params.allowReturn
      )
    ) {
      continue;
    }
    total = total.add(
      returnAmountInInvoiceCurrencyDec(ret, params.currencyId, params.exchangeRate)
    );
  }
  return total;
}

export function sumEligibleReturnCreditInBaseDec(
  returns: ReadonlyArray<InvoiceBalanceReturnLike> | null | undefined,
  params: {
    invoiceId?: number | null;
    partnerId?: number | null;
    expectedBranchId?: number | null;
    asOf?: Date | string | null;
    allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null;
  }
): Prisma.Decimal {
  if (!returns || returns.length === 0) return ZERO;
  const asOfIso = normalizeDateIso(params.asOf);
  let total = ZERO;
  for (const ret of returns) {
    if (
      !isEligibleCreditReturn(
        ret,
        params.invoiceId,
        params.partnerId,
        asOfIso,
        params.expectedBranchId,
        params.allowReturn
      )
    ) {
      continue;
    }
    total = total.add(Prisma.Decimal.max(ZERO, returnAmountInBaseDec(ret)));
  }
  return total;
}

/**
 * Unified invoice outstanding balance calculation in invoice currency using Prisma.Decimal.
 * Never mutates or folds return credits into paidAmount.
 */
export function computeInvoiceBalanceDec(input: InvoiceBalanceInput): InvoiceBalanceResult {
  const scale = clampScale(input.scale, 2);
  const netDec = Prisma.Decimal.max(ZERO, dec(input.netAmount ?? 0)).toDecimalPlaces(
    scale,
    Prisma.Decimal.ROUND_HALF_UP
  );
  const paidDec = Prisma.Decimal.max(ZERO, dec(input.paidAmount ?? 0)).toDecimalPlaces(
    scale,
    Prisma.Decimal.ROUND_HALF_UP
  );

  const rawReturnCredit =
    input.postedReturnCredit !== undefined && input.postedReturnCredit !== null
      ? Prisma.Decimal.max(ZERO, dec(input.postedReturnCredit))
      : sumEligibleReturnCreditInInvoiceCurrencyDec(input.returns, {
          invoiceId: input.invoiceId,
          partnerId: input.partnerId,
          expectedBranchId: input.expectedBranchId,
          currencyId: input.currencyId,
          exchangeRate: input.exchangeRate,
          asOf: input.asOf,
          allowReturn: input.allowReturn,
        });

  const returnCreditDec = rawReturnCredit.toDecimalPlaces(
    scale,
    Prisma.Decimal.ROUND_HALF_UP
  );

  const isCreditPosted =
    normalizeStatus(input.status) === 'posted' &&
    normalizePaymentType(input.paymentType) === 'credit';

  if (!isCreditPosted) {
    return {
      netDec,
      paidDec,
      returnCreditDec,
      rawBalanceDec: ZERO,
      outstandingDec: ZERO,
      creditBalanceDec: ZERO,
      paymentCreditDec: ZERO,
      returnCreditBalanceDec: ZERO,
    };
  }

  const rawBalanceDec = netDec
    .sub(paidDec)
    .sub(returnCreditDec)
    .toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const outstandingDec = Prisma.Decimal.max(ZERO, rawBalanceDec);
  const creditBalanceDec = Prisma.Decimal.max(ZERO, rawBalanceDec.neg());
  const paymentCreditDec = Prisma.Decimal.max(ZERO, paidDec.sub(netDec)).toDecimalPlaces(
    scale,
    Prisma.Decimal.ROUND_HALF_UP
  );
  const returnCreditBalanceDec = Prisma.Decimal.max(
    ZERO,
    creditBalanceDec.sub(paymentCreditDec)
  ).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

  return {
    netDec,
    paidDec,
    returnCreditDec,
    rawBalanceDec,
    outstandingDec,
    creditBalanceDec,
    paymentCreditDec,
    returnCreditBalanceDec,
  };
}

/**
 * Unified invoice outstanding balance calculation in base currency using Prisma.Decimal.
 * Used by reporting endpoints where all monetary totals are expressed in base currency.
 */
export function computeInvoiceBalanceBaseDec(input: {
  invoiceId?: number | null;
  partnerId?: number | null;
  expectedBranchId?: number | null;
  status?: string | null;
  paymentType?: string | null;
  exchangeRate?: DecimalLike;
  netAmount?: DecimalLike;
  baseNetAmount?: DecimalLike;
  paidAmount?: DecimalLike;
  postedReturnCreditBase?: DecimalLike;
  returns?: ReadonlyArray<InvoiceBalanceReturnLike> | null;
  asOf?: Date | string | null;
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null;
}): InvoiceBalanceBaseResult {
  const fxDec = safeFxDec(input.exchangeRate);
  const baseNetRaw = dec(input.baseNetAmount ?? 0);
  const netBaseDec = baseNetRaw.gt(ZERO)
    ? baseNetRaw
    : toBaseDecExact(input.netAmount ?? 0, fxDec);
  const isPosted = normalizeStatus(input.status) === 'posted';
  const paidBaseDec = isPosted
    ? Prisma.Decimal.max(ZERO, toBaseDecExact(input.paidAmount ?? 0, fxDec))
    : ZERO;

  const returnCreditBaseDec =
    input.postedReturnCreditBase !== undefined && input.postedReturnCreditBase !== null
      ? Prisma.Decimal.max(ZERO, dec(input.postedReturnCreditBase))
      : sumEligibleReturnCreditInBaseDec(input.returns, {
          invoiceId: input.invoiceId,
          partnerId: input.partnerId,
          expectedBranchId: input.expectedBranchId,
          asOf: input.asOf,
          allowReturn: input.allowReturn,
        });

  if (!isPosted || normalizePaymentType(input.paymentType) !== 'credit') {
    return {
      netBaseDec,
      paidBaseDec,
      returnCreditBaseDec,
      rawBalanceBaseDec: ZERO,
      outstandingBaseDec: ZERO,
      creditBalanceBaseDec: ZERO,
      paymentCreditBaseDec: ZERO,
      returnCreditBalanceBaseDec: ZERO,
    };
  }

  const rawBalanceBaseDec = netBaseDec.sub(paidBaseDec).sub(returnCreditBaseDec);
  const outstandingBaseDec = Prisma.Decimal.max(ZERO, rawBalanceBaseDec);
  const creditBalanceBaseDec = Prisma.Decimal.max(ZERO, rawBalanceBaseDec.neg());
  const paymentCreditBaseDec = Prisma.Decimal.max(ZERO, paidBaseDec.sub(netBaseDec));
  const returnCreditBalanceBaseDec = Prisma.Decimal.max(
    ZERO,
    creditBalanceBaseDec.sub(paymentCreditBaseDec)
  );

  return {
    netBaseDec,
    paidBaseDec,
    returnCreditBaseDec,
    rawBalanceBaseDec,
    outstandingBaseDec,
    creditBalanceBaseDec,
    paymentCreditBaseDec,
    returnCreditBalanceBaseDec,
  };
}

export async function loadPostedSalesReturnCreditMap(
  invoices: ReadonlyArray<{
    id: number;
    customerId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  }>,
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returnsRaw = await db.salesReturn.findMany({
    where: {
      saleId: { in: ids },
      status: { in: ['posted', 'reversed'] },
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      saleId: true,
      customerId: true,
      branchId: true,
      warehouseId: true,
      warehouse: { select: { branchId: true } },
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const { effective: returns } = await resolveEffectiveReturnsAtAsOf(
    returnsRaw,
    'SALES_RETURN',
    asOfIso,
    db
  );

  const bySaleId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = bySaleId.get(r.saleId) ?? [];
    arr.push(r);
    bySaleId.set(r.saleId, arr);
  }

  const missingWhBranches = await loadMissingWarehouseBranches(invoices, db);
  for (const inv of invoices) {
    const invRets = bySaleId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    const invWhBranch =
      inv.warehouse?.branchId !== undefined
        ? inv.warehouse.branchId
        : inv.warehouseId != null
          ? missingWhBranches.get(inv.warehouseId) ?? null
          : null;
    if (hasBranchConflict([inv.branchId, invWhBranch])) {
      map.set(inv.id, ZERO);
      continue;
    }
    const expectedBranchId = resolveConsistentOptionalBranchId([inv.branchId, invWhBranch]);
    map.set(
      inv.id,
      sumEligibleReturnCreditInInvoiceCurrencyDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.customerId,
        expectedBranchId,
        currencyId: inv.currencyId,
        exchangeRate: inv.exchangeRate,
        asOf: asOfIso,
        allowReturn,
      })
    );
  }
  return map;
}

export async function loadPostedPurchaseReturnCreditMap(
  invoices: ReadonlyArray<{
    id: number;
    supplierId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  }>,
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returnsRaw = await db.purchaseReturn.findMany({
    where: {
      purchaseId: { in: ids },
      status: { in: ['posted', 'reversed'] },
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      purchaseId: true,
      supplierId: true,
      branchId: true,
      warehouseId: true,
      warehouse: { select: { branchId: true } },
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const { effective: returns } = await resolveEffectiveReturnsAtAsOf(
    returnsRaw,
    'PURCHASE_RETURN',
    asOfIso,
    db
  );

  const byPurchaseId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = byPurchaseId.get(r.purchaseId) ?? [];
    arr.push(r);
    byPurchaseId.set(r.purchaseId, arr);
  }

  const missingWhBranches = await loadMissingWarehouseBranches(invoices, db);
  for (const inv of invoices) {
    const invRets = byPurchaseId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    const invWhBranch =
      inv.warehouse?.branchId !== undefined
        ? inv.warehouse.branchId
        : inv.warehouseId != null
          ? missingWhBranches.get(inv.warehouseId) ?? null
          : null;
    if (hasBranchConflict([inv.branchId, invWhBranch])) {
      map.set(inv.id, ZERO);
      continue;
    }
    const expectedBranchId = resolveConsistentOptionalBranchId([inv.branchId, invWhBranch]);
    map.set(
      inv.id,
      sumEligibleReturnCreditInInvoiceCurrencyDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.supplierId,
        expectedBranchId,
        currencyId: inv.currencyId,
        exchangeRate: inv.exchangeRate,
        asOf: asOfIso,
        allowReturn,
      })
    );
  }
  return map;
}

export async function loadPostedSalesReturnCreditBaseMap(
  invoices: ReadonlyArray<{
    id: number;
    customerId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
  }>,
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returnsRaw = await db.salesReturn.findMany({
    where: {
      saleId: { in: ids },
      status: { in: ['posted', 'reversed'] },
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      saleId: true,
      customerId: true,
      branchId: true,
      warehouseId: true,
      warehouse: { select: { branchId: true } },
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const { effective: returns } = await resolveEffectiveReturnsAtAsOf(
    returnsRaw,
    'SALES_RETURN',
    asOfIso,
    db
  );

  const bySaleId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = bySaleId.get(r.saleId) ?? [];
    arr.push(r);
    bySaleId.set(r.saleId, arr);
  }

  const missingWhBranches = await loadMissingWarehouseBranches(invoices, db);
  for (const inv of invoices) {
    const invRets = bySaleId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    const invWhBranch =
      inv.warehouse?.branchId !== undefined
        ? inv.warehouse.branchId
        : inv.warehouseId != null
          ? missingWhBranches.get(inv.warehouseId) ?? null
          : null;
    if (hasBranchConflict([inv.branchId, invWhBranch])) {
      map.set(inv.id, ZERO);
      continue;
    }
    const expectedBranchId = resolveConsistentOptionalBranchId([inv.branchId, invWhBranch]);
    map.set(
      inv.id,
      sumEligibleReturnCreditInBaseDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.customerId,
        expectedBranchId,
        asOf: asOfIso,
        allowReturn,
      })
    );
  }
  return map;
}

export async function loadPostedPurchaseReturnCreditBaseMap(
  invoices: ReadonlyArray<{
    id: number;
    supplierId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
  }>,
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returnsRaw = await db.purchaseReturn.findMany({
    where: {
      purchaseId: { in: ids },
      status: { in: ['posted', 'reversed'] },
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      purchaseId: true,
      supplierId: true,
      branchId: true,
      warehouseId: true,
      warehouse: { select: { branchId: true } },
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const { effective: returns } = await resolveEffectiveReturnsAtAsOf(
    returnsRaw,
    'PURCHASE_RETURN',
    asOfIso,
    db
  );

  const byPurchaseId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = byPurchaseId.get(r.purchaseId) ?? [];
    arr.push(r);
    byPurchaseId.set(r.purchaseId, arr);
  }

  const missingWhBranches = await loadMissingWarehouseBranches(invoices, db);
  for (const inv of invoices) {
    const invRets = byPurchaseId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    const invWhBranch =
      inv.warehouse?.branchId !== undefined
        ? inv.warehouse.branchId
        : inv.warehouseId != null
          ? missingWhBranches.get(inv.warehouseId) ?? null
          : null;
    if (hasBranchConflict([inv.branchId, invWhBranch])) {
      map.set(inv.id, ZERO);
      continue;
    }
    const expectedBranchId = resolveConsistentOptionalBranchId([inv.branchId, invWhBranch]);
    map.set(
      inv.id,
      sumEligibleReturnCreditInBaseDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.supplierId,
        expectedBranchId,
        asOf: asOfIso,
        allowReturn,
      })
    );
  }
  return map;
}

export async function getPostedSalesReturnCreditForInvoice(
  inv: {
    id: number;
    customerId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  },
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): Promise<Prisma.Decimal> {
  const map = await loadPostedSalesReturnCreditMap([inv], db, asOf, allowReturn);
  return map.get(inv.id) ?? ZERO;
}

export async function getPostedPurchaseReturnCreditForInvoice(
  inv: {
    id: number;
    supplierId?: number | null;
    branchId?: number | null;
    warehouseId?: number | null;
    warehouse?: { branchId?: number | null } | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  },
  db: DbClient = prisma,
  asOf?: Date | string | null,
  allowReturn?: ((ret: InvoiceBalanceReturnLike) => boolean) | null
): Promise<Prisma.Decimal> {
  const map = await loadPostedPurchaseReturnCreditMap([inv], db, asOf, allowReturn);
  return map.get(inv.id) ?? ZERO;
}
