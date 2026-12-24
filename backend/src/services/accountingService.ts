import { PrismaClient, SystemAccountKey, Prisma } from '@prisma/client';
import { resolveRequiredBranchId } from './branchResolution';

export const prisma = new PrismaClient();

export type DbClient = Prisma.TransactionClient | PrismaClient;

export class DomainError extends Error {
  statusCode: number;
  constructor(statusCode: number, message: string) {
    super(message);
    this.name = 'DomainError';
    this.statusCode = statusCode;
  }
}

export function dec(v: number | string | Prisma.Decimal | null | undefined): Prisma.Decimal {
  if (v === null || v === undefined) return new Prisma.Decimal(0);
  if (v instanceof Prisma.Decimal) return v;
  const num = typeof v === 'number' && !Number.isFinite(v) ? 0 : v;
  return new Prisma.Decimal(num);
}

export function resolveDecInput(
  primary: number | string | Prisma.Decimal | null | undefined,
  decimalOverride?: string | null,
  fallback: number | string | Prisma.Decimal = 0
): Prisma.Decimal {
  if (typeof decimalOverride === 'string') {
    const trimmed = decimalOverride.trim();
    if (trimmed && /^-?(?:\d+\.?\d*|\.\d+)$/.test(trimmed)) {
      return new Prisma.Decimal(trimmed);
    }
  }
  if (primary !== null && primary !== undefined) return dec(primary);
  return dec(fallback);
}

export function roundMoneyDec(
  v: number | string | Prisma.Decimal | null | undefined,
  decimals = 2
): Prisma.Decimal {
  const scale = Math.max(0, Math.min(6, decimals));
  return dec(v).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
}

export function roundMoney(
  v: number | string | Prisma.Decimal | null | undefined,
  decimals = 2
): number {
  return roundMoneyDec(v, decimals).toNumber();
}

export function roundFx(v: number | string | Prisma.Decimal | null | undefined): number {
  return roundMoneyDec(v, 6).toNumber();
}

export function toBaseDec(
  foreignAmount: number | string | Prisma.Decimal,
  exchangeRate: number | string | Prisma.Decimal,
  decimals = 2
): Prisma.Decimal {
  const rate = dec(exchangeRate);
  const effRate = rate.gt(0) ? rate : new Prisma.Decimal(1);
  const scale = Math.max(0, Math.min(6, decimals));
  return dec(foreignAmount)
    .mul(effRate)
    .toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
}

export function toBaseAmount(
  foreignAmount: number | string | Prisma.Decimal,
  exchangeRate: number | string | Prisma.Decimal,
  decimals = 2
): number {
  return toBaseDec(foreignAmount, exchangeRate, decimals).toNumber();
}

export function areBalanced(
  debitTotal: number | Prisma.Decimal,
  creditTotal: number | Prisma.Decimal,
  decimals = 2
): boolean {
  const d = dec(debitTotal).toDecimalPlaces(decimals, Prisma.Decimal.ROUND_HALF_UP);
  const c = dec(creditTotal).toDecimalPlaces(decimals, Prisma.Decimal.ROUND_HALF_UP);
  return d.eq(c);
}

export function computeTaxAndNetDec(
  taxableAmount: number | string | Prisma.Decimal,
  taxRate: number | string | Prisma.Decimal = '0.15',
  decimals = 2
): { taxAmountDec: Prisma.Decimal; netAmountDec: Prisma.Decimal } {
  const taxable = dec(taxableAmount).toDecimalPlaces(decimals, Prisma.Decimal.ROUND_HALF_UP);
  const clamped = taxable.lt(0) ? new Prisma.Decimal(0) : taxable;
  const tax = clamped.mul(dec(taxRate)).toDecimalPlaces(decimals, Prisma.Decimal.ROUND_HALF_UP);
  const net = clamped.add(tax).toDecimalPlaces(decimals, Prisma.Decimal.ROUND_HALF_UP);
  return { taxAmountDec: tax, netAmountDec: net };
}

export function computeTaxAndNet(
  taxableAmount: number | string | Prisma.Decimal,
  taxRate: number | string | Prisma.Decimal = '0.15',
  decimals = 2
): { taxAmount: number; netAmount: number } {
  const { taxAmountDec, netAmountDec } = computeTaxAndNetDec(taxableAmount, taxRate, decimals);
  return { taxAmount: taxAmountDec.toNumber(), netAmount: netAmountDec.toNumber() };
}

export function toUtcDateOnly(input: Date | string): Date {
  if (input instanceof Date) {
    return new Date(Date.UTC(input.getUTCFullYear(), input.getUTCMonth(), input.getUTCDate()));
  }
  const s = String(input).trim().slice(0, 10);
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
  if (!match) {
    throw new DomainError(400, 'صيغة التاريخ غير صالحة (المطلوب YYYY-MM-DD)');
  }
  const yr = Number(match[1]);
  const mo = Number(match[2]);
  const dy = Number(match[3]);
  return new Date(Date.UTC(yr, mo - 1, dy));
}

export function formatDateIso(input: Date | string | null | undefined): string {
  if (!input) return '';
  if (typeof input === 'string') return input.slice(0, 10);
  return input.toISOString().slice(0, 10);
}

export async function nextSequence(name: string, db: DbClient = prisma): Promise<number> {
  const seq = await db.sequence.upsert({
    where: { name },
    update: { currentNo: { increment: 1 } },
    create: { name, currentNo: 1 },
  });
  return seq.currentNo;
}

export async function getSystemAccountId(
  key: SystemAccountKey,
  db: DbClient = prisma
): Promise<number> {
  const mapped = await db.systemAccountMap.findUnique({ where: { key } });
  if (!mapped) {
    throw new DomainError(400, `ربط الحساب النظامي غير متوفر للمفتاح: ${key}`);
  }
  return mapped.accountId;
}

export async function findFinancialPeriodForDate(
  dateInput: Date | string,
  db: DbClient = prisma
) {
  const dt = toUtcDateOnly(dateInput);
  return db.financialPeriod.findFirst({
    where: {
      startDate: { lte: dt },
      endDate: { gte: dt },
    },
    include: { fiscalYear: true },
    orderBy: { id: 'asc' },
  });
}

export async function requireOpenPeriod(
  dateInput: Date | string,
  db: DbClient = prisma
) {
  const dt = toUtcDateOnly(dateInput);
  const period = await findFinancialPeriodForDate(dt, db);
  if (!period) {
    throw new DomainError(
      400,
      `لا توجد فترة مالية تغطي التاريخ ${formatDateIso(dt)}؛ يرجى إنشاء سنة/فترة مالية مفتوحة أولاً`
    );
  }
  if (period.status !== 'open') {
    throw new DomainError(
      400,
      `الفترة المالية (${period.name}) مقفلة؛ لا يمكن ترحيل أو تعديل قيود في هذا التاريخ`
    );
  }
  if (period.fiscalYear && period.fiscalYear.status !== 'open') {
    throw new DomainError(
      400,
      `السنة المالية (${period.fiscalYear.name}) مقفلة نهائياً`
    );
  }
  return period;
}

export async function resolveCurrencyAndRate(
  currencyId: number,
  requestedRate?: number | string | Prisma.Decimal | null,
  db: DbClient = prisma
) {
  const curr =
    (await db.currency.findUnique({ where: { id: currencyId } })) ??
    (await db.currency.findFirst({ where: { isDefault: true } })) ??
    (await db.currency.findFirst({ orderBy: { id: 'asc' } }));

  if (!curr) {
    throw new DomainError(400, 'لا توجد عملة معرفة في النظام');
  }

  let rateDec: Prisma.Decimal;
  if (requestedRate !== undefined && requestedRate !== null && String(requestedRate).trim() !== '') {
    const parsed = dec(requestedRate);
    if (!parsed.gt(0) || !parsed.isFinite()) {
      throw new DomainError(400, 'سعر الصرف يجب أن يكون أكبر من صفر');
    }
    rateDec = parsed.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
  } else if (curr.isDefault) {
    rateDec = new Prisma.Decimal(1);
  } else {
    const fallbackDec = dec(curr.exchangeRate);
    rateDec = (fallbackDec.gt(0) ? fallbackDec : new Prisma.Decimal(1)).toDecimalPlaces(
      6,
      Prisma.Decimal.ROUND_HALF_UP
    );
  }

  if (curr.isDefault && rateDec.sub(1).abs().gt(new Prisma.Decimal('0.0001'))) {
    throw new DomainError(400, 'سعر صرف العملة الأساسية يجب أن يساوي 1.0');
  }

  return { currency: curr, exchangeRate: rateDec.toNumber(), exchangeRateDec: rateDec };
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
  if (value instanceof Prisma.Decimal) return value.toNumber();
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
  newData?: unknown,
  db: DbClient = prisma
) {
  const safeOld =
    oldData !== undefined && oldData !== null ? redactAuditValue(oldData) : null;
  const safeNew =
    newData !== undefined && newData !== null ? redactAuditValue(newData) : null;
  await db.auditLog.create({
    data: {
      tableName: sanitizeAuditString(tableName).slice(0, 80) || 'System',
      action: sanitizeAuditString(action).slice(0, 80) || 'EVENT',
      userId: userId ?? null,
      oldData:
        safeOld !== null ? (safeOld as Prisma.InputJsonValue) : Prisma.JsonNull,
      newData:
        safeNew !== null ? (safeNew as Prisma.InputJsonValue) : Prisma.JsonNull,
    },
  });
}

export interface JournalLineSpec {
  accountId: number;
  debit: number | string | Prisma.Decimal;
  credit: number | string | Prisma.Decimal;
  currencyId?: number | null;
  exchangeRate?: number | string | Prisma.Decimal;
  foreignDebit?: number | string | Prisma.Decimal;
  foreignCredit?: number | string | Prisma.Decimal;
  customerId?: number | null;
  supplierId?: number | null;
  invoiceNo?: number | null;
  branchId?: number | null;
  note?: string | null;
}

interface GlBalanceBucket {
  accountId: number;
  branchId: number | null;
  debit: Prisma.Decimal;
  credit: Prisma.Decimal;
}

function aggregateSortedGlBalanceBuckets(
  defaultBranchId: number | null | undefined,
  lines: Array<{
    accountId: number;
    debit: number | string | Prisma.Decimal;
    credit: number | string | Prisma.Decimal;
    branchId?: number | null;
  }>
): GlBalanceBucket[] {
  const buckets = new Map<string, GlBalanceBucket>();
  for (const line of lines) {
    const lineBranchId = line.branchId ?? defaultBranchId ?? null;
    const d4 = dec(line.debit).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    const c4 = dec(line.credit).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    if (d4.eq(0) && c4.eq(0)) continue;
    const key = `${line.accountId}:${lineBranchId ?? 'NULL'}`;
    const existing = buckets.get(key);
    if (existing) {
      existing.debit = existing.debit.add(d4);
      existing.credit = existing.credit.add(c4);
    } else {
      buckets.set(key, {
        accountId: line.accountId,
        branchId: lineBranchId,
        debit: d4,
        credit: c4,
      });
    }
  }
  return Array.from(buckets.values()).sort((a, b) => {
    if (a.accountId !== b.accountId) return a.accountId - b.accountId;
    return (a.branchId ?? -1) - (b.branchId ?? -1);
  });
}

async function accumulateGlBalanceRow(
  db: DbClient,
  accountId: number,
  year: number,
  month: number,
  branchId: number | null,
  d4: number | string | Prisma.Decimal,
  c4: number | string | Prisma.Decimal
) {
  const debitDec = dec(d4).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  const creditDec = dec(c4).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  if (debitDec.eq(0) && creditDec.eq(0)) return;
  const isUnitMock = Boolean((db as unknown as { __isUnitMock?: boolean }).__isUnitMock);
  const rawFn = (db as unknown as { $executeRaw?: Function }).$executeRaw;
  if (
    Boolean(process.env.DATABASE_URL?.trim()) &&
    !isUnitMock &&
    typeof rawFn === 'function'
  ) {
    const debitStr = debitDec.toFixed(4);
    const creditStr = creditDec.toFixed(4);
    if (branchId !== null) {
      await (db as any).$executeRaw`
        INSERT INTO "GlBalance" ("accountId", "year", "month", "branchId", "debit", "credit", "opening")
        VALUES (${accountId}, ${year}, ${month}, ${branchId}, CAST(${debitStr} AS DECIMAL(18,4)), CAST(${creditStr} AS DECIMAL(18,4)), 0)
        ON CONFLICT ("accountId", "year", "month", "branchId")
        DO UPDATE SET
          "debit" = "GlBalance"."debit" + EXCLUDED."debit",
          "credit" = "GlBalance"."credit" + EXCLUDED."credit"
      `;
    } else {
      await (db as any).$queryRaw`SELECT pg_advisory_xact_lock(${accountId}, ${year * 100 + month})`;
      const updatedCount: number = await (db as any).$executeRaw`
        UPDATE "GlBalance"
        SET "debit" = "GlBalance"."debit" + CAST(${debitStr} AS DECIMAL(18,4)),
            "credit" = "GlBalance"."credit" + CAST(${creditStr} AS DECIMAL(18,4))
        WHERE "accountId" = ${accountId}
          AND "year" = ${year}
          AND "month" = ${month}
          AND "branchId" IS NULL
      `;
      if (updatedCount === 0) {
        await (db as any).$executeRaw`
          INSERT INTO "GlBalance" ("accountId", "year", "month", "branchId", "debit", "credit", "opening")
          VALUES (${accountId}, ${year}, ${month}, NULL, CAST(${debitStr} AS DECIMAL(18,4)), CAST(${creditStr} AS DECIMAL(18,4)), 0)
        `;
      }
    }
    return;
  }

  if (!isUnitMock) {
    if (branchId !== null && typeof db.glBalance?.upsert === 'function') {
      await db.glBalance.upsert({
        where: { accountId_year_month_branchId: { accountId, year, month, branchId } },
        update: {
          debit: { increment: debitDec },
          credit: { increment: creditDec },
        },
        create: {
          accountId,
          year,
          month,
          branchId,
          debit: debitDec,
          credit: creditDec,
        },
      });
      return;
    }
    if (typeof db.glBalance?.updateMany === 'function') {
      const updated = await db.glBalance.updateMany({
        where: { accountId, year, month, branchId },
        data: {
          debit: { increment: debitDec },
          credit: { increment: creditDec },
        },
      });
      if (updated.count === 0) {
        try {
          await db.glBalance.create({
            data: {
              accountId,
              year,
              month,
              branchId,
              debit: debitDec,
              credit: creditDec,
            },
          });
        } catch (err: any) {
          if (err?.code !== 'P2002') throw err;
          await db.glBalance.updateMany({
            where: { accountId, year, month, branchId },
            data: {
              debit: { increment: debitDec },
              credit: { increment: creditDec },
            },
          });
        }
      }
      return;
    }
  }

  const existing = await db.glBalance.findFirst({
    where: {
      accountId,
      year,
      month,
      branchId,
    },
  });
  if (existing) {
    await db.glBalance.update({
      where: { id: existing.id },
      data: {
        debit: { increment: debitDec },
        credit: { increment: creditDec },
      },
    });
  } else {
    await db.glBalance.create({
      data: {
        accountId,
        year,
        month,
        branchId,
        debit: debitDec,
        credit: creditDec,
      },
    });
  }
}

export async function createBalancedJournalEntry(
  params: {
    date?: Date | string;
    description: string;
    referenceNo?: string | null;
    sourceType: string;
    sourceId: number;
    branchId?: number | null;
    userId?: number | null;
    createdBy?: string | null;
    currencyId?: number | null;
    exchangeRate?: number | string | Prisma.Decimal;
    financialPeriodId?: number | null;
    reversalOfId?: number | null;
    skipPeriodCheck?: boolean;
    lines: JournalLineSpec[];
  },
  db: DbClient = prisma
) {
  if (params.lines.length < 2) {
    throw new DomainError(400, 'يجب أن يحتوي القيد المحاسبي على سطرين على الأقل');
  }

  const execute = async (tx: DbClient) => {
    let totalDebit = new Prisma.Decimal(0);
    let totalCredit = new Prisma.Decimal(0);

    for (const [idx, l] of params.lines.entries()) {
      const acc = await tx.account.findUnique({ where: { id: l.accountId } });
      if (!acc) {
        throw new DomainError(400, `الحساب في السطر ${idx + 1} غير موجود`);
      }
      if (!acc.isLeaf || !acc.isActive) {
        throw new DomainError(
          400,
          `الحساب (${acc.code} - ${acc.name}) غير نشط أو غير قابل للترحيل المباشر`
        );
      }
      const d = dec(l.debit).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
      const c = dec(l.credit).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
      if (d.lt(0) || c.lt(0)) {
        throw new DomainError(400, `المبالغ السالبة غير مسموحة في السطر ${idx + 1}`);
      }
      if (d.gt(0) && c.gt(0)) {
        throw new DomainError(400, `لا يمكن إدخال مدين ودائن معاً في السطر ${idx + 1}`);
      }
      if (d.eq(0) && c.eq(0)) {
        throw new DomainError(400, `السطر ${idx + 1} صفري القيمة`);
      }
      totalDebit = totalDebit.add(d);
      totalCredit = totalCredit.add(c);
    }

    if (!areBalanced(totalDebit, totalCredit, 2) || totalDebit.lte(0)) {
      throw new DomainError(
        400,
        `القيد غير متوازن (المدين: ${totalDebit.toFixed(2)}، الدائن: ${totalCredit.toFixed(2)})`
      );
    }

    const entryDate = params.date ? toUtcDateOnly(params.date) : toUtcDateOnly(new Date());
    let periodId = params.financialPeriodId ?? null;
    if (!params.skipPeriodCheck) {
      const period = await requireOpenPeriod(entryDate, tx);
      periodId = period.id;
    }

    const year = entryDate.getUTCFullYear();
    const month = entryDate.getUTCMonth() + 1;
    const entryNo = await nextSequence('journal_entry', tx);
    const headerFxDec = dec(params.exchangeRate ?? 1).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

    const entry = await tx.journalEntry.create({
      data: {
        entryNo,
        date: entryDate,
        description: params.description,
        referenceNo: params.referenceNo ?? null,
        sourceType: params.sourceType,
        sourceId: params.sourceId,
        branchId: params.branchId ?? null,
        userId: params.userId ?? null,
        createdBy: params.createdBy ?? null,
        financialPeriodId: periodId,
        currencyId: params.currencyId ?? null,
        exchangeRate: headerFxDec,
        reversalOfId: params.reversalOfId ?? null,
        status: 'posted',
        postedAt: new Date(),
        lines: {
          create: params.lines.map((l) => ({
            accountId: l.accountId,
            debit: dec(l.debit).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP),
            credit: dec(l.credit).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP),
            currencyId: l.currencyId ?? params.currencyId ?? null,
            exchangeRate: dec(l.exchangeRate ?? headerFxDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP),
            foreignDebit: dec(l.foreignDebit ?? 0).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP),
            foreignCredit: dec(l.foreignCredit ?? 0).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP),
            customerId: l.customerId ?? null,
            supplierId: l.supplierId ?? null,
            invoiceNo: l.invoiceNo ?? null,
            branchId: l.branchId ?? params.branchId ?? null,
            note: l.note ?? null,
          })),
        },
      },
      include: { lines: { include: { account: true } } },
    });

    const buckets = aggregateSortedGlBalanceBuckets(params.branchId ?? null, params.lines);
    for (const bucket of buckets) {
      await accumulateGlBalanceRow(
        tx,
        bucket.accountId,
        year,
        month,
        bucket.branchId,
        bucket.debit,
        bucket.credit
      );
    }

    return entry;
  };

  if (
    typeof (db as unknown as { $transaction?: Function }).$transaction === 'function' &&
    !(db as unknown as { __isUnitMock?: boolean }).__isUnitMock
  ) {
    return (db as unknown as { $transaction: <T>(fn: (tx: DbClient) => Promise<T>) => Promise<T> }).$transaction(
      execute
    );
  }
  return execute(db);
}

export async function updateGlBalanceForEntry(
  entryDate: Date,
  branchId: number | null,
  lines: Array<{
    accountId: number;
    debit: number | string | Prisma.Decimal;
    credit: number | string | Prisma.Decimal;
    branchId?: number | null;
  }>,
  db: DbClient = prisma
) {
  const year = entryDate.getUTCFullYear();
  const month = entryDate.getUTCMonth() + 1;
  const buckets = aggregateSortedGlBalanceBuckets(branchId, lines);
  const execute = async (tx: DbClient) => {
    for (const bucket of buckets) {
      await accumulateGlBalanceRow(
        tx,
        bucket.accountId,
        year,
        month,
        bucket.branchId,
        bucket.debit,
        bucket.credit
      );
    }
  };
  if (
    typeof (db as unknown as { $transaction?: Function }).$transaction === 'function' &&
    !(db as unknown as { __isUnitMock?: boolean }).__isUnitMock
  ) {
    return (db as unknown as { $transaction: <T>(fn: (tx: DbClient) => Promise<T>) => Promise<T> }).$transaction(
      execute
    );
  }
  return execute(db);
}

async function ensureBackendInventoryPolicy(db: DbClient = prisma) {
  const existing = await db.inventoryPolicy.findUnique({ where: { id: 1 } });
  if (existing) return existing;
  return db.inventoryPolicy.create({
    data: {
      id: 1,
      allowNegativeStock: false,
      costingMethod: 'WAC',
      expiryWarningDays: 30,
      blockExpiredIssue: true,
      allocationPolicy: 'FEFO',
      enforceBatchOnTracked: true,
      updatedBy: 'النظام',
    },
  });
}

function classifyExpiryIso(expiryDate: Date | null | undefined, warningDays = 30): { level: string } {
  if (!expiryDate) return { level: 'NONE' };
  const expIso = formatDateIso(expiryDate);
  const todayIso = formatDateIso(new Date());
  const days = Math.round((Date.parse(`${expIso}T00:00:00Z`) - Date.parse(`${todayIso}T00:00:00Z`)) / 86_400_000);
  if (days < 0) return { level: 'EXPIRED' };
  if (days <= warningDays) return { level: 'EXPIRING_SOON' };
  return { level: 'VALID' };
}

export async function postSalesInvoice(
  invoiceId: number,
  userId?: number | null,
  actorName?: string | null
) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.invoiceSales.updateMany({
      where: { id: invoiceId, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.invoiceSales.findUnique({
        where: { id: invoiceId },
        select: { id: true, status: true },
      });
      if (!exists) throw new DomainError(404, 'فاتورة المبيعات غير موجودة');
      throw new DomainError(409, 'الفاتورة مرحلة أو قيد المعالجة مسبقاً');
    }
    const invoice = await tx.invoiceSales.findUnique({
      where: { id: invoiceId },
      include: { items: { include: { productStock: { include: { product: true, warehouse: true } } } }, customer: true },
    });
    if (!invoice) throw new DomainError(404, 'فاتورة المبيعات غير موجودة');

    if (invoice.warehouseId == null) {
      throw new DomainError(400, 'تعذر تحديد المستودع المرتبط بالفاتورة');
    }
    const wh = await tx.warehouse.findUnique({ where: { id: invoice.warehouseId } });
    if (!wh) throw new DomainError(404, 'المستودع غير موجود');
    if (!wh.isActive) throw new DomainError(400, `المستودع (${wh.name}) معطّل؛ لا يمكن الترحيل عليه`);
    const effectiveSalesBranchId = resolveRequiredBranchId([invoice.branchId, wh.branchId]);

    const policy = await ensureBackendInventoryPolicy(tx);
    const invDate = invoice.date ?? new Date();
    const period = await requireOpenPeriod(invDate, tx);
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(
      invoice.currencyId ?? 1,
      dec(invoice.exchangeRate).gt(0) ? invoice.exchangeRate : null,
      tx
    );

    const cashId = await getSystemAccountId(SystemAccountKey.CASH, tx);
    const bankId = await getSystemAccountId(SystemAccountKey.BANK, tx);
    const arId = await getSystemAccountId(SystemAccountKey.AR, tx);
    const revenueId = await getSystemAccountId(SystemAccountKey.REVENUE, tx);
    const taxOutputId = await getSystemAccountId(SystemAccountKey.TAX_OUTPUT, tx);
    const inventoryId = await getSystemAccountId(SystemAccountKey.INVENTORY, tx);
    const cogsId = await getSystemAccountId(SystemAccountKey.COGS, tx);

    let totalCostDec = new Prisma.Decimal(0);

    for (const item of invoice.items) {
      const stock = item.productStock;
      const product = stock.product;
      const qtyDec = dec(item.quantity);
      const scale = Math.max(0, Math.min(6, product.unitPrecision));
      if (qtyDec.sub(qtyDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP)).abs().gt(new Prisma.Decimal('0.000001'))) {
        throw new DomainError(400, `الكمية (${item.quantity}) تتجاوز الدقة المسموحة للصنف (${product.name})`);
      }

      const factorDec = dec(item.factor || 1);
      const baseQtyDec = qtyDec.mul(factorDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const stockQtyDec = dec(stock.quantity);
      const allowNeg = product.allowNegativeStock !== null && product.allowNegativeStock !== undefined
        ? product.allowNegativeStock
        : policy.allowNegativeStock;

      if (!allowNeg && baseQtyDec.gt(stockQtyDec.add(new Prisma.Decimal('0.000001')))) {
        throw new DomainError(
          400,
          `الرصيد غير كافٍ للصنف (${product.name}) في مستودع (${wh.name}): المتاح ${roundMoneyDec(stock.quantity, 4).toString()} والمطلوب ${roundMoneyDec(baseQtyDec, 4).toString()}`
        );
      }

      const baseUnit = await tx.productUnit.findFirst({
        where: { productStockId: stock.id, isBaseUnit: true },
      });
      const unitCostDec = dec(stock.avgCostBase).gt(0)
        ? dec(stock.avgCostBase)
        : dec(baseUnit?.costPrice ?? 0);

      // Batch & Expiry FEFO/FIFO deduction when tracked
      const chunks: Array<{ batchId: number | null; batchNo: string | null; qtyBase: Prisma.Decimal }> = [];
      if (product.trackBatch || product.trackExpiry || item.batchId || item.batchNo) {
        const batches = await tx.productBatch.findMany({
          where: { productId: stock.productId, warehouseId: stock.warehouseId },
        });
        if (batches.length === 0 && (product.trackBatch || product.trackExpiry) && policy.enforceBatchOnTracked) {
          throw new DomainError(400, `الصنف (${product.name}) يتتبع التشغيلات ولا توجد تشغيلات متاحة`);
        }
        if (batches.length > 0) {
          const valid = batches.filter((b) => {
            if (b.status === 'BLOCKED' || dec(b.remainingQtyBase).lte(new Prisma.Decimal('0.000001'))) return false;
            if (policy.blockExpiredIssue && classifyExpiryIso(b.expiryDate, policy.expiryWarningDays).level === 'EXPIRED') {
              return false;
            }
            return true;
          }).sort((a, b) => {
            const aPref = (item.batchId && a.id === item.batchId) || (item.batchNo && a.batchNo.toLowerCase() === item.batchNo.trim().toLowerCase());
            const bPref = (item.batchId && b.id === item.batchId) || (item.batchNo && b.batchNo.toLowerCase() === item.batchNo.trim().toLowerCase());
            if (aPref !== bPref) return aPref ? -1 : 1;
            if (policy.allocationPolicy === 'FIFO') return a.id - b.id;
            const ae = a.expiryDate ? a.expiryDate.getTime() : Number.MAX_SAFE_INTEGER;
            const be = b.expiryDate ? b.expiryDate.getTime() : Number.MAX_SAFE_INTEGER;
            return ae !== be ? ae - be : a.id - b.id;
          });

          let needed = baseQtyDec;
          for (const b of valid) {
            if (needed.lte(new Prisma.Decimal('0.000001'))) break;
            const avail = dec(b.remainingQtyBase);
            const take = avail.gte(needed) ? needed : avail;
            const nextRemDec = avail.sub(take).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
            await tx.productBatch.update({
              where: { id: b.id },
              data: { remainingQtyBase: nextRemDec, status: nextRemDec.lte(new Prisma.Decimal('0.000001')) ? 'DEPLETED' : 'ACTIVE' },
            });
            chunks.push({ batchId: b.id, batchNo: b.batchNo, qtyBase: take });
            needed = needed.sub(take);
          }
          if (needed.gt(new Prisma.Decimal('0.000001'))) {
            if ((product.trackBatch || product.trackExpiry) && policy.enforceBatchOnTracked) {
              throw new DomainError(400, `الكمية المطلوبة من (${product.name}) تتجاوز التشغيلات الصالحة المتاحة`);
            }
            chunks.push({ batchId: null, batchNo: null, qtyBase: needed });
          }
        } else {
          chunks.push({ batchId: null, batchNo: null, qtyBase: baseQtyDec });
        }
      } else {
        chunks.push({ batchId: null, batchNo: null, qtyBase: baseQtyDec });
      }

      let runningQtyDec = stockQtyDec;
      for (const ch of chunks) {
        const beforeQtyDec = runningQtyDec;
        runningQtyDec = runningQtyDec.sub(ch.qtyBase).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
        const lineCostDec = unitCostDec.mul(ch.qtyBase).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        totalCostDec = totalCostDec.add(lineCostDec);

        await tx.stockMovement.create({
          data: {
            productId: stock.productId,
            warehouseId: stock.warehouseId,
            movementType: 'SALE_OUT',
            referenceType: 'INVOICE_SALES',
            referenceId: invoice.id,
            userId: userId ?? null,
            branchId: effectiveSalesBranchId,
            quantity: ch.qtyBase,
            quantityBaseOut: ch.qtyBase,
            beforeQtyBase: beforeQtyDec,
            afterQtyBase: runningQtyDec,
            unitCostBase: unitCostDec,
            totalCost: lineCostDec,
            unitName: item.unitName,
            factor: factorDec,
            batchId: ch.batchId,
            batchNo: ch.batchNo,
            createdBy: actorName ?? null,
            note: `ترحيل فاتورة مبيعات رقم ${invoice.no}`,
          },
        });
      }

      await tx.productStock.update({
        where: { id: stock.id },
        data: { quantity: runningQtyDec },
      });
    }

    const totalCostRoundedDec = totalCostDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const debitAccountId =
      invoice.paymentType === 'cash'
        ? cashId
        : invoice.paymentType === 'transfer'
        ? bankId
        : arId;

    const foreignScale = Math.max(0, Math.min(6, currency.decimal ?? 2));
    const isForeign = !currency.isDefault;

    let effTaxableForeignDec =
      dec(invoice.taxableAmount ?? 0).gt(0) || invoice.isTaxInclusive
        ? Prisma.Decimal.max(0, dec(invoice.taxableAmount ?? 0).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP))
        : Prisma.Decimal.max(
            0,
            dec(invoice.totalAmount)
              .sub(dec(invoice.discountTotal))
              .toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP)
          );
    let effTaxForeignDec = dec(invoice.taxAmount ?? 0).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
    let effNetForeignDec = dec(invoice.netAmount ?? 0).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
    const itemRecoveredTax = new Map<number, Prisma.Decimal>();
    if (foreignScale > 2 && invoice.items.length > 0) {
      const tol2 = new Prisma.Decimal('0.0051');
      let sumTa = new Prisma.Decimal(0);
      let sumTx = new Prisma.Decimal(0);
      let sumNet = new Prisma.Decimal(0);
      let allMatch = true;
      for (const it of invoice.items) {
        const netAfterDisc = Prisma.Decimal.max(0, dec(it.quantity).mul(dec(it.price)).sub(dec(it.discount ?? 0)));
        const tr = it.taxRate !== undefined && it.taxRate !== null ? dec(it.taxRate) : dec('0.15');
        const tt = String(it.taxType ?? 'VAT').toUpperCase();
        const effRate = it.isTaxExempt || tt === 'EXEMPT' || tt === 'ZERO_RATED' ? new Prisma.Decimal(0) : tr;
        let cTa: Prisma.Decimal;
        let cTx: Prisma.Decimal;
        let cNet: Prisma.Decimal;
        if (effRate.lte(0)) {
          cTa = netAfterDisc.toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
          cTx = new Prisma.Decimal(0);
          cNet = cTa;
        } else if (it.isTaxInclusive) {
          cNet = netAfterDisc.toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
          cTa = cNet.div(new Prisma.Decimal(1).add(effRate)).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
          cTx = cNet.sub(cTa).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
        } else {
          cTa = netAfterDisc.toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
          cTx = cTa.mul(effRate).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
          cNet = cTa.add(cTx).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
        }
        const mTa = dec(it.taxableAmount ?? 0).sub(cTa.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(tol2);
        const mTx = dec(it.taxAmount ?? 0).sub(cTx.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(tol2);
        if (!mTa || !mTx) {
          allMatch = false;
          break;
        }
        itemRecoveredTax.set(it.id, cTx);
        sumTa = sumTa.add(cTa).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
        sumTx = sumTx.add(cTx).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
        sumNet = sumNet.add(cNet).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
      }
      const hdrTol = tol2.mul(invoice.items.length).add(new Prisma.Decimal('0.005'));
      if (
        allMatch &&
        dec(invoice.taxableAmount ?? 0).sub(sumTa.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(hdrTol) &&
        dec(invoice.taxAmount ?? 0).sub(sumTx.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(hdrTol) &&
        dec(invoice.netAmount ?? 0).sub(sumNet.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(hdrTol)
      ) {
        effTaxableForeignDec = sumTa;
        effTaxForeignDec = sumTx;
        effNetForeignDec = sumNet;
      }
    }

    const baseNetDec = toBaseDec(effNetForeignDec, fxRateDec, 2);
    const baseTaxDec = toBaseDec(effTaxForeignDec, fxRateDec, 2);
    let baseSubtotalDec = toBaseDec(effTaxableForeignDec, fxRateDec, 2);
    const diffDec = baseNetDec
      .sub(baseSubtotalDec.add(baseTaxDec))
      .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (!diffDec.isZero()) {
      baseSubtotalDec = baseSubtotalDec.add(diffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    }

    if (invoice.paymentType === 'credit' && invoice.customerId) {
      await tx.customer.update({
        where: { id: invoice.customerId },
        data: { currentBalance: { increment: baseNetDec } },
      });
    }

    const lines: JournalLineSpec[] = [
      {
        accountId: debitAccountId,
        debit: baseNetDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: isForeign ? effNetForeignDec : 0,
        foreignCredit: 0,
        customerId: invoice.customerId,
        invoiceNo: invoice.no,
        note: `فاتورة مبيعات #${invoice.no}`,
      },
      {
        accountId: revenueId,
        debit: 0,
        credit: baseSubtotalDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: 0,
        foreignCredit: isForeign ? effTaxableForeignDec : 0,
        invoiceNo: invoice.no,
        note: `إيراد مبيعات #${invoice.no}`,
      },
    ];
    if (baseTaxDec.gt(0)) {
      const groupedTax = new Map<number, { baseAmt: Prisma.Decimal; foreignAmt: Prisma.Decimal }>();
      const resolveOutAcc = async (tcId: number | null | undefined) => {
        if (tcId) {
          const tc = await tx.taxConfig.findUnique({ where: { id: tcId } });
          if (tc?.salesAccountId) {
            const acc = await tx.account.findUnique({ where: { id: tc.salesAccountId } });
            if (acc && acc.isActive && acc.isLeaf) return acc.id;
          }
        }
        return taxOutputId;
      };
      if (invoice.items.some((i) => (itemRecoveredTax.get(i.id) ?? dec(i.taxAmount ?? 0)).gt(0))) {
        for (const it of invoice.items) {
          const itemTaxForeign = itemRecoveredTax.get(it.id) ?? dec(it.taxAmount ?? 0);
          if (itemTaxForeign.lte(0)) continue;
          const accId = await resolveOutAcc(it.taxConfigId ?? invoice.taxConfigId);
          const cur = groupedTax.get(accId) ?? {
            baseAmt: new Prisma.Decimal(0),
            foreignAmt: new Prisma.Decimal(0),
          };
          groupedTax.set(accId, {
            baseAmt: cur.baseAmt.add(itemTaxForeign.mul(fxRateDec)),
            foreignAmt: cur.foreignAmt.add(itemTaxForeign),
          });
        }
      }
      const roundedGroupedTax = new Map<number, { baseAmt: Prisma.Decimal; foreignAmt: Prisma.Decimal }>();
      if (groupedTax.size === 0) {
        const accId = await resolveOutAcc(invoice.taxConfigId);
        roundedGroupedTax.set(accId, {
          baseAmt: baseTaxDec,
          foreignAmt: effTaxForeignDec,
        });
      } else {
        let sumBaseDec = new Prisma.Decimal(0);
        for (const [accId, amt] of groupedTax.entries()) {
          const b = amt.baseAmt.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
          sumBaseDec = sumBaseDec.add(b);
          roundedGroupedTax.set(accId, {
            baseAmt: b,
            foreignAmt: amt.foreignAmt.toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP),
          });
        }
        const taxDiffDec = baseTaxDec.sub(sumBaseDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        if (!taxDiffDec.isZero()) {
          const firstKey = roundedGroupedTax.keys().next().value as number;
          const firstVal = roundedGroupedTax.get(firstKey)!;
          roundedGroupedTax.set(firstKey, {
            baseAmt: firstVal.baseAmt.add(taxDiffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
            foreignAmt: firstVal.foreignAmt,
          });
        }
      }
      for (const [accId, amt] of roundedGroupedTax.entries()) {
        if (amt.baseAmt.lte(0)) continue;
        lines.push({
          accountId: accId,
          debit: 0,
          credit: amt.baseAmt,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          foreignDebit: 0,
          foreignCredit: isForeign ? amt.foreignAmt : 0,
          invoiceNo: invoice.no,
          note: `${invoice.taxName || 'ضريبة مخرجات'} #${invoice.no}`,
        });
      }
    }
    if (totalCostRoundedDec.gt(0)) {
      lines.push(
        {
          accountId: cogsId,
          debit: totalCostRoundedDec,
          credit: 0,
          invoiceNo: invoice.no,
          note: 'تكلفة بضاعة مباعة',
        },
        {
          accountId: inventoryId,
          debit: 0,
          credit: totalCostRoundedDec,
          invoiceNo: invoice.no,
          note: 'صرف مخزني',
        }
      );
    }

    await createBalancedJournalEntry(
      {
        date: invDate,
        description: `ترحيل فاتورة مبيعات رقم ${invoice.no}`,
        sourceType: 'INVOICE_SALES',
        sourceId: invoice.id,
        branchId: effectiveSalesBranchId,
        userId,
        createdBy: actorName ?? undefined,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines,
      },
      tx
    );

    const netAmtDec = effNetForeignDec;
    const existingPaidDec = Prisma.Decimal.max(
      0,
      Prisma.Decimal.min(netAmtDec, dec(invoice.paidAmount ?? 0))
    ).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
    const paidAmt = invoice.paymentType === 'credit' ? existingPaidDec : netAmtDec;
    const updated = await tx.invoiceSales.update({
      where: { id: invoice.id },
      data: {
        status: 'posted',
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        baseNetAmount: baseNetDec,
        paidAmount: paidAmt,
        financialPeriodId: period.id,
      },
      include: { items: true, customer: true, currency: true },
    });

    await recordAuditLog('InvoiceSales', 'POST', userId, invoice, updated, tx);
    return updated;
  });
}

export async function postPurchaseInvoice(
  invoiceId: number,
  userId?: number | null,
  actorName?: string | null
) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.invoicePurchase.updateMany({
      where: { id: invoiceId, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.invoicePurchase.findUnique({
        where: { id: invoiceId },
        select: { id: true, status: true },
      });
      if (!exists) throw new DomainError(404, 'فاتورة المشتريات غير موجودة');
      throw new DomainError(409, 'الفاتورة مرحلة أو قيد المعالجة مسبقاً');
    }
    const invoice = await tx.invoicePurchase.findUnique({
      where: { id: invoiceId },
      include: { items: { include: { product: true } }, supplier: true },
    });
    if (!invoice) throw new DomainError(404, 'فاتورة المشتريات غير موجودة');

    const wh = await tx.warehouse.findUnique({ where: { id: invoice.warehouseId } });
    if (!wh) throw new DomainError(404, 'المستودع غير موجود');
    if (!wh.isActive) throw new DomainError(400, `المستودع (${wh.name}) معطّل؛ لا يمكن الترحيل عليه`);
    const effectivePurchaseBranchId = resolveRequiredBranchId([invoice.branchId, wh.branchId]);

    const policy = await ensureBackendInventoryPolicy(tx);
    const invDate = invoice.date ?? new Date();
    const period = await requireOpenPeriod(invDate, tx);
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(
      invoice.currencyId ?? 1,
      dec(invoice.exchangeRate).gt(0) ? invoice.exchangeRate : null,
      tx
    );

    const cashId = await getSystemAccountId(SystemAccountKey.CASH, tx);
    const bankId = await getSystemAccountId(SystemAccountKey.BANK, tx);
    const apId = await getSystemAccountId(SystemAccountKey.AP, tx);
    const inventoryId = await getSystemAccountId(SystemAccountKey.INVENTORY, tx);
    const taxInputId = await getSystemAccountId(SystemAccountKey.TAX_INPUT, tx);

    for (const item of invoice.items) {
      const product = item.product;
      const qtyDec = dec(item.quantity);
      const scale = Math.max(0, Math.min(6, product.unitPrecision));
      if (qtyDec.sub(qtyDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP)).abs().gt(new Prisma.Decimal('0.000001'))) {
        throw new DomainError(400, `الكمية (${item.quantity}) تتجاوز الدقة المسموحة للصنف (${product.name})`);
      }

      if (policy.enforceBatchOnTracked) {
        if (product.trackBatch && (!item.batchNo || !item.batchNo.trim())) {
          throw new DomainError(400, `الصنف (${product.name}) يتتبع التشغيلات؛ يرجى إدخال رقم التشغيلة`);
        }
        if (product.trackExpiry && !item.expiryDate) {
          throw new DomainError(400, `الصنف (${product.name}) يتتبع الصلاحية؛ يرجى إدخال تاريخ الانتهاء`);
        }
      }

      let factorDec = new Prisma.Decimal(1);
      let unitName = 'حبة';
      if (item.productUnitId) {
        const pu = await tx.productUnit.findUnique({ where: { id: item.productUnitId }, include: { unit: true } });
        if (pu) {
          factorDec = dec(pu.factor);
          unitName = pu.unit?.name ?? 'حبة';
        }
      }
      const baseQtyDec = qtyDec.mul(factorDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

      let stock = await tx.productStock.findFirst({
        where: { productId: item.productId, warehouseId: invoice.warehouseId },
        include: { productUnits: true },
      });
      if (!stock) {
        const template = await tx.productStock.findFirst({
          where: { productId: item.productId },
          include: { productUnits: true },
          orderBy: { id: 'asc' },
        });
        const createdStock = await tx.productStock.create({
          data: { productId: item.productId, warehouseId: invoice.warehouseId, quantity: 0, avgCostBase: template?.avgCostBase ?? 0 },
        });
        if (template) {
          for (const u of template.productUnits) {
            await tx.productUnit.create({
              data: {
                productStockId: createdStock.id,
                unitId: u.unitId,
                isBaseUnit: u.isBaseUnit,
                factor: u.factor,
                salePrice: u.salePrice,
                purchasePrice: u.purchasePrice,
                costPrice: u.costPrice,
              },
            });
          }
        }
        stock = await tx.productStock.findUniqueOrThrow({
          where: { id: createdStock.id },
          include: { productUnits: true },
        });
      }

      const beforeQtyDec = dec(stock.quantity);
      const baseUnit = stock.productUnits.find((u) => u.isBaseUnit) ?? stock.productUnits[0];
      const curAvgDec = dec(stock.avgCostBase).gt(0) ? dec(stock.avgCostBase) : dec(baseUnit?.costPrice ?? 0);
      const itemTaxableForeignDec =
        dec(item.taxableAmount ?? 0).gt(0) || item.isTaxInclusive
          ? dec(item.taxableAmount ?? 0)
          : dec(item.total);
      const lineCostBaseDec = toBaseDec(itemTaxableForeignDec, fxRateDec, 2);
      const unitCostBaseDec = baseQtyDec.gt(0)
        ? lineCostBaseDec.div(baseQtyDec).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
        : new Prisma.Decimal(0);

      const newAvgDec = beforeQtyDec.lte(0)
        ? unitCostBaseDec
        : beforeQtyDec.mul(curAvgDec).add(lineCostBaseDec).div(beforeQtyDec.add(baseQtyDec)).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
      const afterQtyDec = beforeQtyDec.add(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

      await tx.productStock.update({
        where: { id: stock.id },
        data: { quantity: afterQtyDec, avgCostBase: newAvgDec },
      });
      for (const u of stock.productUnits) {
        await tx.productUnit.update({
          where: { id: u.id },
          data: { costPrice: newAvgDec.mul(dec(u.factor || 1)).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP) },
        });
      }

      let batchId: number | null = null;
      if (item.batchNo?.trim()) {
        const cleanBatch = item.batchNo.trim();
        const existingBatch = await tx.productBatch.findUnique({
          where: {
            productId_warehouseId_batchNo: {
              productId: item.productId,
              warehouseId: invoice.warehouseId,
              batchNo: cleanBatch,
            },
          },
        });
        if (existingBatch) {
          const updatedBatch = await tx.productBatch.update({
            where: { id: existingBatch.id },
            data: {
              receivedQtyBase: dec(existingBatch.receivedQtyBase).add(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP),
              remainingQtyBase: dec(existingBatch.remainingQtyBase).add(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP),
              unitCostBase: newAvgDec,
              manufacturingDate: item.manufacturingDate ?? existingBatch.manufacturingDate,
              expiryDate: item.expiryDate ?? existingBatch.expiryDate,
              status: 'ACTIVE',
            },
          });
          batchId = updatedBatch.id;
        } else {
          const createdBatch = await tx.productBatch.create({
            data: {
              productId: item.productId,
              warehouseId: invoice.warehouseId,
              batchNo: cleanBatch,
              manufacturingDate: item.manufacturingDate ?? null,
              expiryDate: item.expiryDate ?? null,
              receivedQtyBase: baseQtyDec,
              remainingQtyBase: baseQtyDec,
              unitCostBase: unitCostBaseDec,
              sourceType: 'INVOICE_PURCHASE',
              sourceId: invoice.id,
              status: 'ACTIVE',
            },
          });
          batchId = createdBatch.id;
        }
      }

      await tx.stockMovement.create({
        data: {
          productId: item.productId,
          warehouseId: invoice.warehouseId,
          productUnitId: item.productUnitId,
          movementType: 'PURCHASE_IN',
          referenceType: 'INVOICE_PURCHASE',
          referenceId: invoice.id,
          userId: userId ?? null,
          branchId: effectivePurchaseBranchId,
          quantity: baseQtyDec,
          quantityBaseIn: baseQtyDec,
          beforeQtyBase: beforeQtyDec,
          afterQtyBase: afterQtyDec,
          unitCostBase: unitCostBaseDec,
          totalCost: lineCostBaseDec,
          unitName,
          factor: factorDec,
          batchId,
          batchNo: item.batchNo ?? null,
          createdBy: actorName ?? null,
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

    const foreignScale = Math.max(0, Math.min(6, currency.decimal ?? 2));
    const invTaxableDec = dec(invoice.taxableAmount ?? 0);
    const subtotalForeignDec =
      invTaxableDec.gt(0) || invoice.isTaxInclusive
        ? Prisma.Decimal.max(0, invTaxableDec.toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP))
        : Prisma.Decimal.max(
            0,
            dec(invoice.totalAmount)
              .sub(dec(invoice.discountTotal))
              .toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP)
          );
    const netForeignDec = dec(invoice.netAmount ?? 0).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
    const taxForeignDec = dec(invoice.taxAmount ?? 0).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
    const baseNetDec = toBaseDec(netForeignDec, fxRateDec, 2);
    const baseTaxDec = toBaseDec(taxForeignDec, fxRateDec, 2);
    let baseSubtotalDec = toBaseDec(subtotalForeignDec, fxRateDec, 2);
    const diffDec = baseNetDec
      .sub(baseSubtotalDec.add(baseTaxDec))
      .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (!diffDec.isZero()) {
      baseSubtotalDec = baseSubtotalDec.add(diffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    }

    if (invoice.paymentType === 'credit') {
      await tx.supplier.update({
        where: { id: invoice.supplierId },
        data: { currentBalance: { increment: baseNetDec } },
      });
    }

    const isForeign = !currency.isDefault;
    const lines: JournalLineSpec[] = [
      {
        accountId: inventoryId,
        debit: baseSubtotalDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: isForeign ? subtotalForeignDec : 0,
        foreignCredit: 0,
        invoiceNo: invoice.invoiceNo,
        note: `توريد مخزني فاتورة مشتريات #${invoice.invoiceNo}`,
      },
      {
        accountId: creditAccountId,
        debit: 0,
        credit: baseNetDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: 0,
        foreignCredit: isForeign ? netForeignDec : 0,
        supplierId: invoice.supplierId,
        invoiceNo: invoice.invoiceNo,
        note: `مستحقات فاتورة مشتريات #${invoice.invoiceNo}`,
      },
    ];
    if (baseTaxDec.gt(0)) {
      const groupedTax = new Map<number, { baseAmt: Prisma.Decimal; foreignAmt: Prisma.Decimal }>();
      const resolveInAcc = async (tcId: number | null | undefined) => {
        if (tcId) {
          const tc = await tx.taxConfig.findUnique({ where: { id: tcId } });
          if (tc?.purchaseAccountId) {
            const acc = await tx.account.findUnique({ where: { id: tc.purchaseAccountId } });
            if (acc && acc.isActive && acc.isLeaf) return acc.id;
          }
        }
        return taxInputId;
      };
      if (invoice.items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
        for (const it of invoice.items) {
          const itemTaxForeign = dec(it.taxAmount ?? 0);
          if (itemTaxForeign.lte(0)) continue;
          const accId = await resolveInAcc(it.taxConfigId ?? invoice.taxConfigId);
          const cur = groupedTax.get(accId) ?? {
            baseAmt: new Prisma.Decimal(0),
            foreignAmt: new Prisma.Decimal(0),
          };
          groupedTax.set(accId, {
            baseAmt: cur.baseAmt.add(itemTaxForeign.mul(fxRateDec)),
            foreignAmt: cur.foreignAmt.add(itemTaxForeign),
          });
        }
      }
      const roundedGroupedTax = new Map<number, { baseAmt: Prisma.Decimal; foreignAmt: Prisma.Decimal }>();
      if (groupedTax.size === 0) {
        const accId = await resolveInAcc(invoice.taxConfigId);
        roundedGroupedTax.set(accId, {
          baseAmt: baseTaxDec,
          foreignAmt: taxForeignDec,
        });
      } else {
        let sumBaseDec = new Prisma.Decimal(0);
        for (const [accId, amt] of groupedTax.entries()) {
          const b = amt.baseAmt.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
          sumBaseDec = sumBaseDec.add(b);
          roundedGroupedTax.set(accId, {
            baseAmt: b,
            foreignAmt: amt.foreignAmt.toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP),
          });
        }
        const taxDiffDec = baseTaxDec.sub(sumBaseDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        if (!taxDiffDec.isZero()) {
          const firstKey = roundedGroupedTax.keys().next().value as number;
          const firstVal = roundedGroupedTax.get(firstKey)!;
          roundedGroupedTax.set(firstKey, {
            baseAmt: firstVal.baseAmt.add(taxDiffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
            foreignAmt: firstVal.foreignAmt,
          });
        }
      }
      for (const [accId, amt] of roundedGroupedTax.entries()) {
        if (amt.baseAmt.lte(0)) continue;
        lines.push({
          accountId: accId,
          debit: amt.baseAmt,
          credit: 0,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          foreignDebit: isForeign ? amt.foreignAmt : 0,
          foreignCredit: 0,
          invoiceNo: invoice.invoiceNo,
          note: `${invoice.taxName || 'ضريبة مدخلات'} #${invoice.invoiceNo}`,
        });
      }
    }

    await createBalancedJournalEntry(
      {
        date: invDate,
        description: `ترحيل فاتورة مشتريات رقم ${invoice.invoiceNo}`,
        sourceType: 'INVOICE_PURCHASE',
        sourceId: invoice.id,
        branchId: effectivePurchaseBranchId,
        userId,
        createdBy: actorName ?? undefined,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines,
      },
      tx
    );

    const netAmtDec = netForeignDec;
    const existingPaidDec = Prisma.Decimal.max(
      0,
      Prisma.Decimal.min(netAmtDec, dec(invoice.paidAmount ?? 0))
    ).toDecimalPlaces(foreignScale, Prisma.Decimal.ROUND_HALF_UP);
    const paidAmt = invoice.paymentType === 'credit' ? existingPaidDec : netAmtDec;
    const updated = await tx.invoicePurchase.update({
      where: { id: invoice.id },
      data: {
        status: 'posted',
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        baseNetAmount: baseNetDec,
        paidAmount: paidAmt,
        financialPeriodId: period.id,
      },
      include: { items: true, supplier: true, currency: true },
    });

    await recordAuditLog('InvoicePurchase', 'POST', userId, invoice, updated, tx);
    return updated;
  });
}
