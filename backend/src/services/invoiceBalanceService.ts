import { Prisma } from '@prisma/client';
import {
  DbClient,
  dec,
  formatDateIso,
  prisma,
  toUtcDateOnly,
} from './accountingService';
import { toBaseDecExact } from './branchResolution';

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
  exchangeRate?: DecimalLike;
  netAmount?: DecimalLike;
  baseNetAmount?: DecimalLike;
}

export interface InvoiceBalanceInput {
  invoiceId?: number | null;
  partnerId?: number | null;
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
}

export interface InvoiceBalanceResult {
  netDec: Prisma.Decimal;
  paidDec: Prisma.Decimal;
  returnCreditDec: Prisma.Decimal;
  rawBalanceDec: Prisma.Decimal;
  outstandingDec: Prisma.Decimal;
  creditBalanceDec: Prisma.Decimal;
}

export interface InvoiceBalanceBaseResult {
  netBaseDec: Prisma.Decimal;
  paidBaseDec: Prisma.Decimal;
  returnCreditBaseDec: Prisma.Decimal;
  rawBalanceBaseDec: Prisma.Decimal;
  outstandingBaseDec: Prisma.Decimal;
  creditBalanceBaseDec: Prisma.Decimal;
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

/**
 * Only posted returns with paymentType === 'credit' reduce AR/AP balances.
 * Cash/transfer returns settle directly via Cash/Bank and must not be deducted from invoice receivables/payables.
 * Draft, posting, cancelled, and reversed returns are excluded.
 */
function isEligibleCreditReturn(
  ret: InvoiceBalanceReturnLike,
  expectedInvoiceId: number | null | undefined,
  expectedPartnerId: number | null | undefined,
  asOfIso: string | null
): boolean {
  if (normalizeStatus(ret.status) !== 'posted') return false;
  if (normalizePaymentType(ret.paymentType) !== 'credit') return false;

  if (expectedInvoiceId != null && expectedInvoiceId > 0) {
    const retInvId = ret.saleId ?? ret.purchaseId ?? null;
    if (retInvId !== expectedInvoiceId) return false;
  }

  if (expectedPartnerId != null) {
    const retPartnerId = ret.customerId ?? ret.supplierId ?? null;
    if (retPartnerId != null && retPartnerId !== expectedPartnerId) return false;
  }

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
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
    asOf?: Date | string | null;
  }
): Prisma.Decimal {
  if (!returns || returns.length === 0) return ZERO;
  const asOfIso = normalizeDateIso(params.asOf);
  let total = ZERO;
  for (const ret of returns) {
    if (!isEligibleCreditReturn(ret, params.invoiceId, params.partnerId, asOfIso)) continue;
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
    asOf?: Date | string | null;
  }
): Prisma.Decimal {
  if (!returns || returns.length === 0) return ZERO;
  const asOfIso = normalizeDateIso(params.asOf);
  let total = ZERO;
  for (const ret of returns) {
    if (!isEligibleCreditReturn(ret, params.invoiceId, params.partnerId, asOfIso)) continue;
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
          currencyId: input.currencyId,
          exchangeRate: input.exchangeRate,
          asOf: input.asOf,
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
    };
  }

  const rawBalanceDec = netDec
    .sub(paidDec)
    .sub(returnCreditDec)
    .toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const outstandingDec = Prisma.Decimal.max(ZERO, rawBalanceDec);
  const creditBalanceDec = Prisma.Decimal.max(ZERO, rawBalanceDec.neg());

  return {
    netDec,
    paidDec,
    returnCreditDec,
    rawBalanceDec,
    outstandingDec,
    creditBalanceDec,
  };
}

/**
 * Unified invoice outstanding balance calculation in base currency using Prisma.Decimal.
 * Used by reporting endpoints where all monetary totals are expressed in base currency.
 */
export function computeInvoiceBalanceBaseDec(input: {
  invoiceId?: number | null;
  partnerId?: number | null;
  status?: string | null;
  paymentType?: string | null;
  exchangeRate?: DecimalLike;
  netAmount?: DecimalLike;
  baseNetAmount?: DecimalLike;
  paidAmount?: DecimalLike;
  postedReturnCreditBase?: DecimalLike;
  returns?: ReadonlyArray<InvoiceBalanceReturnLike> | null;
  asOf?: Date | string | null;
}): InvoiceBalanceBaseResult {
  const fxDec = safeFxDec(input.exchangeRate);
  const baseNetRaw = dec(input.baseNetAmount ?? 0);
  const netBaseDec = baseNetRaw.gt(ZERO)
    ? baseNetRaw
    : toBaseDecExact(input.netAmount ?? 0, fxDec);
  const isPosted = normalizeStatus(input.status) === 'posted';
  const paidBaseDec = isPosted
    ? Prisma.Decimal.min(netBaseDec, Prisma.Decimal.max(ZERO, toBaseDecExact(input.paidAmount ?? 0, fxDec)))
    : ZERO;

  const returnCreditBaseDec =
    input.postedReturnCreditBase !== undefined && input.postedReturnCreditBase !== null
      ? Prisma.Decimal.max(ZERO, dec(input.postedReturnCreditBase))
      : sumEligibleReturnCreditInBaseDec(input.returns, {
          invoiceId: input.invoiceId,
          partnerId: input.partnerId,
          asOf: input.asOf,
        });

  if (!isPosted || normalizePaymentType(input.paymentType) !== 'credit') {
    return {
      netBaseDec,
      paidBaseDec,
      returnCreditBaseDec,
      rawBalanceBaseDec: ZERO,
      outstandingBaseDec: ZERO,
      creditBalanceBaseDec: ZERO,
    };
  }

  const rawBalanceBaseDec = netBaseDec.sub(paidBaseDec).sub(returnCreditBaseDec);
  const outstandingBaseDec = Prisma.Decimal.max(ZERO, rawBalanceBaseDec);
  const creditBalanceBaseDec = Prisma.Decimal.max(ZERO, rawBalanceBaseDec.neg());

  return {
    netBaseDec,
    paidBaseDec,
    returnCreditBaseDec,
    rawBalanceBaseDec,
    outstandingBaseDec,
    creditBalanceBaseDec,
  };
}

export async function loadPostedSalesReturnCreditMap(
  invoices: ReadonlyArray<{
    id: number;
    customerId?: number | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  }>,
  db: DbClient = prisma,
  asOf?: Date | string | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returns = await db.salesReturn.findMany({
    where: {
      saleId: { in: ids },
      status: 'posted',
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      saleId: true,
      customerId: true,
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const bySaleId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = bySaleId.get(r.saleId) ?? [];
    arr.push(r);
    bySaleId.set(r.saleId, arr);
  }

  for (const inv of invoices) {
    const invRets = bySaleId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    map.set(
      inv.id,
      sumEligibleReturnCreditInInvoiceCurrencyDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.customerId,
        currencyId: inv.currencyId,
        exchangeRate: inv.exchangeRate,
        asOf: asOfIso,
      })
    );
  }
  return map;
}

export async function loadPostedPurchaseReturnCreditMap(
  invoices: ReadonlyArray<{
    id: number;
    supplierId?: number | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  }>,
  db: DbClient = prisma,
  asOf?: Date | string | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returns = await db.purchaseReturn.findMany({
    where: {
      purchaseId: { in: ids },
      status: 'posted',
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      purchaseId: true,
      supplierId: true,
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const byPurchaseId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = byPurchaseId.get(r.purchaseId) ?? [];
    arr.push(r);
    byPurchaseId.set(r.purchaseId, arr);
  }

  for (const inv of invoices) {
    const invRets = byPurchaseId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    map.set(
      inv.id,
      sumEligibleReturnCreditInInvoiceCurrencyDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.supplierId,
        currencyId: inv.currencyId,
        exchangeRate: inv.exchangeRate,
        asOf: asOfIso,
      })
    );
  }
  return map;
}

export async function loadPostedSalesReturnCreditBaseMap(
  invoices: ReadonlyArray<{ id: number; customerId?: number | null }>,
  db: DbClient = prisma,
  asOf?: Date | string | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returns = await db.salesReturn.findMany({
    where: {
      saleId: { in: ids },
      status: 'posted',
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      saleId: true,
      customerId: true,
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const bySaleId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = bySaleId.get(r.saleId) ?? [];
    arr.push(r);
    bySaleId.set(r.saleId, arr);
  }

  for (const inv of invoices) {
    const invRets = bySaleId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    map.set(
      inv.id,
      sumEligibleReturnCreditInBaseDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.customerId,
        asOf: asOfIso,
      })
    );
  }
  return map;
}

export async function loadPostedPurchaseReturnCreditBaseMap(
  invoices: ReadonlyArray<{ id: number; supplierId?: number | null }>,
  db: DbClient = prisma,
  asOf?: Date | string | null
): Promise<Map<number, Prisma.Decimal>> {
  const map = new Map<number, Prisma.Decimal>();
  const ids = Array.from(new Set(invoices.map((i) => i.id).filter((id) => id > 0)));
  if (ids.length === 0) return map;

  const asOfIso = normalizeDateIso(asOf);
  const returns = await db.purchaseReturn.findMany({
    where: {
      purchaseId: { in: ids },
      status: 'posted',
      paymentType: 'credit',
      ...(asOfIso ? { date: { lte: toUtcDateOnly(asOfIso) } } : {}),
    },
    select: {
      id: true,
      purchaseId: true,
      supplierId: true,
      date: true,
      status: true,
      paymentType: true,
      currencyId: true,
      exchangeRate: true,
      netAmount: true,
      baseNetAmount: true,
    },
  });

  const byPurchaseId = new Map<number, typeof returns>();
  for (const r of returns) {
    const arr = byPurchaseId.get(r.purchaseId) ?? [];
    arr.push(r);
    byPurchaseId.set(r.purchaseId, arr);
  }

  for (const inv of invoices) {
    const invRets = byPurchaseId.get(inv.id);
    if (!invRets || invRets.length === 0) {
      map.set(inv.id, ZERO);
      continue;
    }
    map.set(
      inv.id,
      sumEligibleReturnCreditInBaseDec(invRets, {
        invoiceId: inv.id,
        partnerId: inv.supplierId,
        asOf: asOfIso,
      })
    );
  }
  return map;
}

export async function getPostedSalesReturnCreditForInvoice(
  inv: {
    id: number;
    customerId?: number | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  },
  db: DbClient = prisma,
  asOf?: Date | string | null
): Promise<Prisma.Decimal> {
  const map = await loadPostedSalesReturnCreditMap([inv], db, asOf);
  return map.get(inv.id) ?? ZERO;
}

export async function getPostedPurchaseReturnCreditForInvoice(
  inv: {
    id: number;
    supplierId?: number | null;
    currencyId?: number | null;
    exchangeRate?: DecimalLike;
  },
  db: DbClient = prisma,
  asOf?: Date | string | null
): Promise<Prisma.Decimal> {
  const map = await loadPostedPurchaseReturnCreditMap([inv], db, asOf);
  return map.get(inv.id) ?? ZERO;
}
