import { Account, AccountType, NormalBalance, Prisma, SystemAccountKey } from '@prisma/client';
import {
  areBalanced,
  createBalancedJournalEntry,
  dec,
  DomainError,
  findFinancialPeriodForDate,
  formatDateIso,
  getSystemAccountId,
  nextSequence,
  prisma,
  recordAuditLog,
  requireOpenPeriod,
  resolveCurrencyAndRate,
  resolveDecInput,
  roundMoney,
  toBaseAmount,
  toBaseDec,
  toUtcDateOnly,
  updateGlBalanceForEntry,
} from './accountingService';
import {
  BackendBranchResolver,
  formatExactDec,
  resolveRequiredBranchId,
  round2Dec,
} from './branchResolution';
import {
  computeInvoiceBalanceBaseDec,
  InvoiceBalanceReturnLike,
  loadPostedPurchaseReturnCreditBaseMap,
  loadPostedSalesReturnCreditBaseMap,
  loadPurchasePaymentAllocationBaseMap,
  loadSalesReceiptAllocationBaseMap,
} from './invoiceBalanceService';

function computeDepth(acc: Account, byId: Map<number, Account>): number {
  let depth = 0;
  let cur = acc.parentId;
  const seen = new Set<number>([acc.id]);
  while (cur && !seen.has(cur) && depth < 12) {
    seen.add(cur);
    depth++;
    cur = byId.get(cur)?.parentId ?? null;
  }
  return depth;
}

function sortAccountsHierarchically(accounts: Account[]): Account[] {
  const byParent = new Map<number | null, Account[]>();
  for (const a of accounts) {
    const key = a.parentId ?? null;
    const arr = byParent.get(key) ?? [];
    arr.push(a);
    byParent.set(key, arr);
  }
  for (const list of byParent.values()) {
    list.sort((a, b) => a.code.localeCompare(b.code));
  }
  const result: Account[] = [];
  const visited = new Set<number>();
  const visit = (parentId: number | null) => {
    for (const child of byParent.get(parentId) ?? []) {
      if (!visited.has(child.id)) {
        visited.add(child.id);
        result.push(child);
        visit(child.id);
      }
    }
  };
  visit(null);
  for (const a of [...accounts].sort((x, y) => x.code.localeCompare(y.code))) {
    if (!visited.has(a.id)) result.push(a);
  }
  return result;
}

export async function getAccountsTree(branchId?: number | null) {
  const accounts = await prisma.account.findMany({
    include: { systemAccountMap: true },
    orderBy: { code: 'asc' },
  });
  const byId = new Map(accounts.map((a) => [a.id, a]));
  const postedLines = await prisma.journalLine.findMany({
    where: {
      journalEntry: { status: { in: ['posted', 'reversed'] } },
    },
    include: {
      journalEntry: {
        select: { id: true, sourceType: true, sourceId: true, branchId: true, reversalOfId: true, status: true },
      },
    },
  });

  const resolver = branchId ? await BackendBranchResolver.load(prisma) : null;
  const totals = new Map<number, { debit: Prisma.Decimal; credit: Prisma.Decimal }>();
  for (const l of postedLines) {
    if (branchId && resolver) {
      const lineRes = resolver.resolveJournalLine(l, l.journalEntry);
      if (lineRes.effectiveBranchId !== branchId) continue;
    }
    const cur = totals.get(l.accountId) ?? {
      debit: new Prisma.Decimal(0),
      credit: new Prisma.Decimal(0),
    };
    cur.debit = cur.debit.add(dec(l.debit));
    cur.credit = cur.credit.add(dec(l.credit));
    totals.set(l.accountId, cur);
  }

  const ordered = sortAccountsHierarchically(accounts);
  return ordered.map((acc) => {
    const t = totals.get(acc.id);
    const debitBd = t?.debit ?? new Prisma.Decimal(0);
    const creditBd = t?.credit ?? new Prisma.Decimal(0);
    const balBd =
      acc.normalBalance === NormalBalance.DEBIT
        ? debitBd.sub(creditBd)
        : creditBd.sub(debitBd);
    const sysMap = (acc as Account & { systemAccountMap?: { key: SystemAccountKey } | null }).systemAccountMap;
    return {
      id: acc.id,
      code: acc.code,
      name: acc.name,
      type: acc.type,
      normalBalance: acc.normalBalance,
      systemKey: sysMap?.key ?? null,
      parentId: acc.parentId,
      parentName: acc.parentId ? byId.get(acc.parentId)?.name ?? null : null,
      isSystem: acc.isSystem,
      isLeaf: acc.isLeaf,
      isActive: acc.isActive,
      level: computeDepth(acc, byId),
      debitTotal: round2Dec(debitBd),
      creditTotal: round2Dec(creditBd),
      balance: round2Dec(balBd),
      debitTotalDecimal: formatExactDec(debitBd),
      creditTotalDecimal: formatExactDec(creditBd),
      balanceDecimal: formatExactDec(balBd),
    };
  });
}

export async function saveAccount(
  id: number | null,
  input: {
    code: string;
    name: string;
    type: AccountType;
    normalBalance: NormalBalance;
    parentId?: number | null;
    isLeaf: boolean;
    isActive: boolean;
  },
  userId?: number | null
) {
  const code = input.code.trim();
  const name = input.name.trim();
  const dup = await prisma.account.findUnique({ where: { code } });
  if (dup && dup.id !== id) {
    throw new DomainError(400, `رقم الحساب (${code}) مسجل مسبقاً لحساب آخر`);
  }

  const savedId = await prisma.$transaction(async (tx) => {
    if (id && id > 0) {
      const existing = await tx.account.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'الحساب غير موجود');
      if (existing.isSystem) {
        if (
          existing.code !== code ||
          existing.type !== input.type ||
          existing.normalBalance !== input.normalBalance
        ) {
          throw new DomainError(400, 'لا يمكن تغيير رقم أو نوع الحسابات النظامية الأساسية');
        }
        if (!input.isActive) {
          throw new DomainError(400, 'لا يمكن تعطيل حساب نظامي أساسي');
        }
      }
      if (input.parentId === id) {
        throw new DomainError(400, 'لا يمكن أن يكون الحساب أباً لنفسه');
      }
      if (input.parentId) {
        const all = await tx.account.findMany();
        const byId = new Map(all.map((a) => [a.id, a]));
        const parent = byId.get(input.parentId);
        if (!parent) throw new DomainError(404, 'الحساب الأب غير موجود');
        let cursor: number | null = parent.id;
        const seen = new Set<number>();
        while (cursor && !seen.has(cursor)) {
          if (cursor === id) {
            throw new DomainError(400, 'تداخل دائري في شجرة الحسابات');
          }
          seen.add(cursor);
          cursor = byId.get(cursor)?.parentId ?? null;
        }
        if (parent.isLeaf) {
          const lineCount = await tx.journalLine.count({ where: { accountId: parent.id } });
          if (lineCount > 0) {
            throw new DomainError(400, 'لا يمكن جعل حساب له قيود مالية أباً لحساب فرعي');
          }
          await tx.account.update({ where: { id: parent.id }, data: { isLeaf: false } });
        }
      }
      const childCount = await tx.account.count({ where: { parentId: id } });
      if (input.isLeaf && childCount > 0) {
        throw new DomainError(400, 'لا يمكن تحويل حساب يحتوي على فروع إلى حساب فرعي مباشر');
      }
      if (!input.isLeaf) {
        const lineCount = await tx.journalLine.count({ where: { accountId: id } });
        if (lineCount > 0) {
          throw new DomainError(400, 'لا يمكن تحويل حساب مرتبط بقيود مالية إلى حساب تجميعي');
        }
      }

      const updated = await tx.account.update({
        where: { id },
        data: {
          code,
          name,
          type: input.type,
          normalBalance: input.normalBalance,
          parentId: input.parentId ?? null,
          isLeaf: input.isLeaf,
          isActive: existing.isSystem ? true : input.isActive,
        },
      });
      await recordAuditLog('Account', 'UPDATE', userId, existing, updated, tx);
      return updated.id;
    } else {
      if (input.parentId) {
        const parent = await tx.account.findUnique({ where: { id: input.parentId } });
        if (!parent) throw new DomainError(404, 'الحساب الأب غير موجود');
        if (parent.isLeaf) {
          const lineCount = await tx.journalLine.count({ where: { accountId: parent.id } });
          if (lineCount > 0) {
            throw new DomainError(400, 'لا يمكن إضافة حساب فرعي تحت حساب مستخدم في القيود المالية');
          }
          await tx.account.update({ where: { id: parent.id }, data: { isLeaf: false } });
        }
      }
      const created = await tx.account.create({
        data: {
          code,
          name,
          type: input.type,
          normalBalance: input.normalBalance,
          parentId: input.parentId ?? null,
          isSystem: false,
          isLeaf: input.isLeaf,
          isActive: input.isActive,
        },
      });
      await recordAuditLog('Account', 'CREATE', userId, null, created, tx);
      return created.id;
    }
  });

  const list = await getAccountsTree();
  return list.find((a) => a.id === savedId)!;
}

export async function toggleAccountActive(id: number, userId?: number | null) {
  const acc = await prisma.account.findUnique({ where: { id } });
  if (!acc) throw new DomainError(404, 'الحساب غير موجود');
  if (acc.isSystem && acc.isActive) {
    throw new DomainError(400, 'لا يمكن تعطيل حساب نظامي أساسي');
  }
  const updated = await prisma.account.update({
    where: { id },
    data: { isActive: !acc.isActive },
  });
  await recordAuditLog('Account', 'TOGGLE_ACTIVE', userId, acc, updated);
  const list = await getAccountsTree();
  return list.find((a) => a.id === id)!;
}

export async function deleteAccount(id: number, userId?: number | null) {
  const acc = await prisma.account.findUnique({ where: { id } });
  if (!acc) throw new DomainError(404, 'الحساب غير موجود');
  if (acc.isSystem) throw new DomainError(400, 'لا يمكن حذف حساب نظامي أساسي');
  const childCount = await prisma.account.count({ where: { parentId: id } });
  if (childCount > 0) throw new DomainError(400, 'لا يمكن حذف حساب يحتوي على حسابات فرعية');
  const lineCount = await prisma.journalLine.count({ where: { accountId: id } });
  if (lineCount > 0) {
    throw new DomainError(400, 'لا يمكن حذف حساب مرتبط بحركات أو قيود محاسبية');
  }
  await prisma.account.delete({ where: { id } });
  await recordAuditLog('Account', 'DELETE', userId, acc, null);
}

export async function getAccountLedger(
  accountId: number,
  fromDate?: string | null,
  toDate?: string | null,
  branchId?: number | null
) {
  const accounts = await getAccountsTree(branchId);
  const accDto = accounts.find((a) => a.id === accountId);
  if (!accDto) throw new DomainError(404, 'الحساب غير موجود');

  const rawLines = await prisma.journalLine.findMany({
    where: {
      accountId,
      journalEntry: { status: { in: ['posted', 'reversed'] } },
    },
    include: { journalEntry: true },
    orderBy: [{ journalEntry: { date: 'asc' } }, { journalEntryId: 'asc' }, { id: 'asc' }],
  });

  const resolver = branchId ? await BackendBranchResolver.load(prisma) : null;
  const fromStr = fromDate?.trim() || null;
  const toStr = toDate?.trim() || null;

  let opening = new Prisma.Decimal(0);
  let running = new Prisma.Decimal(0);
  let totalDebit = new Prisma.Decimal(0);
  let totalCredit = new Prisma.Decimal(0);
  const lines: Array<Record<string, unknown>> = [];

  for (const l of rawLines) {
    const je = l.journalEntry;
    if (branchId && resolver) {
      const lineRes = resolver.resolveJournalLine(l, je);
      if (lineRes.effectiveBranchId !== branchId) continue;
    }
    const dStr = formatDateIso(je.date);
    const debitBd = dec(l.debit);
    const creditBd = dec(l.credit);
    const delta =
      accDto.normalBalance === 'DEBIT'
        ? debitBd.sub(creditBd)
        : creditBd.sub(debitBd);

    if (fromStr && dStr < fromStr) {
      opening = opening.add(delta);
      running = opening;
      continue;
    }
    if (toStr && dStr > toStr) continue;

    running = running.add(delta);
    totalDebit = totalDebit.add(debitBd);
    totalCredit = totalCredit.add(creditBd);

    lines.push({
      lineId: l.id,
      journalEntryId: je.id,
      entryNo: je.entryNo ?? je.id,
      date: dStr,
      description: je.description ?? '',
      sourceType: je.sourceType ?? 'MANUAL',
      status: je.status,
      debit: round2Dec(debitBd),
      credit: round2Dec(creditBd),
      runningBalance: round2Dec(running),
      currencyId: l.currencyId ?? 1,
      exchangeRate: Number(l.exchangeRate ?? 1),
      foreignDebit: round2Dec(dec(l.foreignDebit)),
      foreignCredit: round2Dec(dec(l.foreignCredit)),
      note: l.note,
      debitDecimal: formatExactDec(debitBd),
      creditDecimal: formatExactDec(creditBd),
      runningBalanceDecimal: formatExactDec(running),
    });
  }

  return {
    account: accDto,
    openingBalance: round2Dec(opening),
    totalDebit: round2Dec(totalDebit),
    totalCredit: round2Dec(totalCredit),
    closingBalance: round2Dec(running),
    lines,
    openingBalanceDecimal: formatExactDec(opening),
    totalDebitDecimal: formatExactDec(totalDebit),
    totalCreditDecimal: formatExactDec(totalCredit),
    closingBalanceDecimal: formatExactDec(running),
  };
}

// ==================== MANUAL JOURNAL ENTRIES ====================

export function mapJournalEntryDto(je: any) {
  let totalDebitDec = new Prisma.Decimal(0);
  let totalCreditDec = new Prisma.Decimal(0);
  const lines = (je.lines ?? []).map((l: any) => {
    const dDec = dec(l.debit);
    const cDec = dec(l.credit);
    const fxDec = dec(l.exchangeRate ?? 1);
    const fdDec = dec(l.foreignDebit ?? 0);
    const fcDec = dec(l.foreignCredit ?? 0);
    totalDebitDec = totalDebitDec.add(dDec);
    totalCreditDec = totalCreditDec.add(cDec);
    return {
      id: l.id,
      accountId: l.accountId,
      accountCode: l.account?.code ?? '',
      accountName: l.account?.name ?? '',
      debit: roundMoney(dDec),
      debitDecimal: formatExactDec(dDec),
      credit: roundMoney(cDec),
      creditDecimal: formatExactDec(cDec),
      currencyId: l.currencyId ?? 1,
      exchangeRate: fxDec.toNumber(),
      exchangeRateDecimal: formatExactDec(fxDec),
      foreignDebit: roundMoney(fdDec, 6),
      foreignDebitDecimal: formatExactDec(fdDec),
      foreignCredit: roundMoney(fcDec, 6),
      foreignCreditDecimal: formatExactDec(fcDec),
      customerId: l.customerId ?? null,
      supplierId: l.supplierId ?? null,
      invoiceNo: l.invoiceNo ?? null,
      branchId: l.branchId ?? null,
      note: l.note ?? null,
    };
  });
  const jeFxDec = dec(je.exchangeRate ?? 1);
  return {
    id: je.id,
    entryNo: je.entryNo ?? je.id,
    date: formatDateIso(je.date),
    description: je.description ?? '',
    referenceNo: je.referenceNo ?? null,
    sourceType: je.sourceType ?? 'MANUAL',
    sourceId: je.sourceId ?? 0,
    status: je.status,
    financialPeriodId: je.financialPeriodId ?? null,
    currencyId: je.currencyId ?? 1,
    exchangeRate: jeFxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(jeFxDec),
    createdBy: je.createdBy ?? null,
    branchId: je.branchId ?? null,
    reversalOfId: je.reversalOfId ?? null,
    reversedById: je.reversedById ?? null,
    postedAt: je.postedAt ? je.postedAt.toISOString() : null,
    totalDebit: roundMoney(totalDebitDec),
    totalDebitDecimal: formatExactDec(totalDebitDec),
    totalCredit: roundMoney(totalCreditDec),
    totalCreditDecimal: formatExactDec(totalCreditDec),
    lines,
  };
}

export async function getJournalEntries(branchId?: number | null) {
  const list = await prisma.journalEntry.findMany({
    where: branchId
      ? {
          OR: [{ branchId }, { lines: { some: { branchId } } }],
        }
      : {},
    include: { lines: { include: { account: true } } },
    orderBy: { id: 'desc' },
  });
  return list.map(mapJournalEntryDto);
}

export async function saveManualJournalEntry(
  id: number | null,
  input: {
    date: string;
    description: string;
    referenceNo?: string | null;
    currencyId: number;
    exchangeRate: number | string;
    exchangeRateDecimal?: string | null;
    branchId?: number | null;
    lines: Array<{
      accountId: number;
      debit: number | string;
      debitDecimal?: string | null;
      credit: number | string;
      creditDecimal?: string | null;
      foreignDebit?: number | string;
      foreignDebitDecimal?: string | null;
      foreignCredit?: number | string;
      foreignCreditDecimal?: string | null;
      customerId?: number | null;
      supplierId?: number | null;
      invoiceNo?: number | null;
      branchId?: number | null;
      note?: string | null;
    }>;
  },
  userId?: number | null,
  actorName?: string | null
) {
  const savedId = await prisma.$transaction(async (tx) => {
    const dt = toUtcDateOnly(input.date);
    const period = await findFinancialPeriodForDate(dt, tx);
    const fxInputDec = resolveDecInput(input.exchangeRate, input.exchangeRateDecimal, 1);
    const { currency, exchangeRateDec: resolvedFxDec } = await resolveCurrencyAndRate(
      input.currencyId,
      fxInputDec,
      tx
    );
    const fxRateDec = fxInputDec.gt(0) && !currency.isDefault ? fxInputDec : resolvedFxDec;
    const fxRateStoredDec = fxRateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
    const curScale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const isForeign = !currency.isDefault;

    const distinctLineBranches = Array.from(
      new Set(
        input.lines
          .map((l) => l.branchId)
          .filter((b): b is number => b !== null && b !== undefined)
      )
    );
    const isMultiBranch = distinctLineBranches.length > 1;
    let existingForUpdate: any = null;
    if (id && id > 0) {
      existingForUpdate = await tx.journalEntry.findUnique({ where: { id } });
      if (!existingForUpdate) throw new DomainError(404, 'القيد المحاسبي غير موجود');
      if (existingForUpdate.status !== 'draft') {
        throw new DomainError(400, 'لا يمكن تعديل قيد مرحل أو معكوس');
      }
      if ((existingForUpdate.sourceType ?? 'MANUAL') !== 'MANUAL') {
        throw new DomainError(400, 'لا يمكن تعديل القيود التلقائية يدوياً');
      }
    }
    const headerBranch: number | null = isMultiBranch
      ? null
      : resolveRequiredBranchId([
          input.branchId !== undefined ? input.branchId : existingForUpdate?.branchId ?? null,
          ...distinctLineBranches,
        ]);

    const preparedLines = [];
    for (const [idx, l] of input.lines.entries()) {
      const acc = await tx.account.findUnique({ where: { id: l.accountId } });
      if (!acc) throw new DomainError(404, `الحساب في السطر ${idx + 1} غير موجود`);
      if (!acc.isLeaf || !acc.isActive) {
        throw new DomainError(
          400,
          `الحساب (${acc.code} - ${acc.name}) غير نشط أو غير قابل للترحيل المباشر`
        );
      }
      const inDebit = resolveDecInput(l.debit, l.debitDecimal, 0);
      const inCredit = resolveDecInput(l.credit, l.creditDecimal, 0);
      const inForeignDebit = resolveDecInput(l.foreignDebit ?? 0, l.foreignDebitDecimal, 0);
      const inForeignCredit = resolveDecInput(l.foreignCredit ?? 0, l.foreignCreditDecimal, 0);

      const dDec =
        isForeign && inForeignDebit.gt(0) && inDebit.eq(0)
          ? toBaseDec(inForeignDebit, fxRateDec, 2)
          : inDebit.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const cDec =
        isForeign && inForeignCredit.gt(0) && inCredit.eq(0)
          ? toBaseDec(inForeignCredit, fxRateDec, 2)
          : inCredit.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      if (dDec.lt(0) || cDec.lt(0) || (dDec.gt(0) && cDec.gt(0)) || (dDec.eq(0) && cDec.eq(0))) {
        throw new DomainError(400, `قيم السطر ${idx + 1} غير صالحة`);
      }
      const fDebitDec = isForeign
        ? (inForeignDebit.gt(0) ? inForeignDebit : dDec.div(fxRateDec)).toDecimalPlaces(curScale, Prisma.Decimal.ROUND_HALF_UP)
        : new Prisma.Decimal(0);
      const fCreditDec = isForeign
        ? (inForeignCredit.gt(0) ? inForeignCredit : cDec.div(fxRateDec)).toDecimalPlaces(curScale, Prisma.Decimal.ROUND_HALF_UP)
        : new Prisma.Decimal(0);

      preparedLines.push({
        accountId: acc.id,
        debit: dDec,
        credit: cDec,
        currencyId: currency.id,
        exchangeRate: fxRateStoredDec,
        foreignDebit: fDebitDec,
        foreignCredit: fCreditDec,
        customerId: l.customerId ?? null,
        supplierId: l.supplierId ?? null,
        invoiceNo: l.invoiceNo ?? null,
        branchId: l.branchId ?? headerBranch,
        note: l.note ?? null,
      });
    }

    if (id && id > 0 && existingForUpdate) {
      const existing = existingForUpdate;
      const entryNo = existing.entryNo ?? (await nextSequence('journal_entry', tx));
      await tx.journalLine.deleteMany({ where: { journalEntryId: id } });
      await tx.journalEntry.update({
        where: { id },
        data: {
          entryNo,
          date: dt,
          description: input.description,
          referenceNo: input.referenceNo ?? null,
          financialPeriodId: period?.id ?? null,
          currencyId: currency.id,
          exchangeRate: fxRateStoredDec,
          branchId: headerBranch,
          lines: { create: preparedLines },
        },
      });
      await recordAuditLog('JournalEntry', 'UPDATE_DRAFT', userId, existing, { id, entryNo }, tx);
      return id;
    } else {
      const entryNo = await nextSequence('journal_entry', tx);
      const created = await tx.journalEntry.create({
        data: {
          entryNo,
          date: dt,
          description: input.description,
          referenceNo: input.referenceNo ?? null,
          sourceType: 'MANUAL',
          sourceId: 0,
          status: 'draft',
          financialPeriodId: period?.id ?? null,
          currencyId: currency.id,
          exchangeRate: fxRateStoredDec,
          userId: userId ?? null,
          createdBy: actorName ?? null,
          branchId: headerBranch,
          postedAt: null,
          lines: { create: preparedLines },
        },
      });
      await recordAuditLog('JournalEntry', 'CREATE_DRAFT', userId, null, { id: created.id, entryNo }, tx);
      return created.id;
    }
  });

  const full = await prisma.journalEntry.findUniqueOrThrow({
    where: { id: savedId },
    include: { lines: { include: { account: true } } },
  });
  return mapJournalEntryDto(full);
}

export async function deleteDraftJournalEntry(id: number, userId?: number | null) {
  await prisma.$transaction(async (tx) => {
    const je = await tx.journalEntry.findUnique({ where: { id } });
    if (!je) throw new DomainError(404, 'القيد المحاسبي غير موجود');
    if (je.status !== 'draft') throw new DomainError(400, 'لا يمكن حذف قيد مرحل أو معكوس');
    if ((je.sourceType ?? 'MANUAL') !== 'MANUAL') {
      throw new DomainError(400, 'لا يمكن حذف قيد تلقائي من هذه الشاشة');
    }
    await tx.journalEntry.delete({ where: { id } });
    await recordAuditLog('JournalEntry', 'DELETE_DRAFT', userId, je, null, tx);
  });
}

export async function postManualJournalEntry(id: number, userId?: number | null) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.journalEntry.updateMany({
      where: { id, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.journalEntry.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'القيد المحاسبي غير موجود');
      throw new DomainError(409, 'القيد مرحل أو معكوس أو قيد المعالجة مسبقاً');
    }
    const je = await tx.journalEntry.findUnique({
      where: { id },
      include: { lines: { include: { account: true } } },
    });
    if (!je) throw new DomainError(404, 'القيد المحاسبي غير موجود');
    const period = await requireOpenPeriod(je.date, tx);
    if (je.lines.length < 2) {
      throw new DomainError(400, 'يجب أن يحتوي القيد على سطرين على الأقل قبل الترحيل');
    }
    let totalD = new Prisma.Decimal(0);
    let totalC = new Prisma.Decimal(0);
    for (const [idx, l] of je.lines.entries()) {
      if (!l.account.isLeaf || !l.account.isActive) {
        throw new DomainError(400, `الحساب (${l.account.code}) غير نشط أو غير قابل للترحيل`);
      }
      const d = dec(l.debit);
      const c = dec(l.credit);
      if (d.lt(0) || c.lt(0) || (d.gt(0) && c.gt(0)) || (d.eq(0) && c.eq(0))) {
        throw new DomainError(400, `قيم السطر ${idx + 1} غير صالحة`);
      }
      totalD = totalD.add(d);
      totalC = totalC.add(c);
    }
    if (!areBalanced(totalD, totalC) || totalD.lte(0)) {
      throw new DomainError(400, `القيد غير متوازن (المدين: ${totalD.toFixed(2)}، الدائن: ${totalC.toFixed(2)})`);
    }
    const entryNo = je.entryNo ?? (await nextSequence('journal_entry', tx));
    await tx.journalEntry.update({
      where: { id: je.id },
      data: {
        entryNo,
        status: 'posted',
        financialPeriodId: period.id,
        postedAt: new Date(),
      },
    });
    await updateGlBalanceForEntry(je.date, je.branchId, je.lines, tx);
    await recordAuditLog('JournalEntry', 'POST', userId, { id: je.id }, { status: 'posted', entryNo }, tx);
  });

  const full = await prisma.journalEntry.findUniqueOrThrow({
    where: { id },
    include: { lines: { include: { account: true } } },
  });
  return mapJournalEntryDto(full);
}

export async function reverseJournalEntry(
  id: number,
  input: { date?: string | null; reason?: string | null },
  userId?: number | null,
  actorName?: string | null
) {
  const revId = await prisma.$transaction(async (tx) => {
    const claimed = await tx.journalEntry.updateMany({
      where: { id, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.journalEntry.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'القيد المحاسبي غير موجود');
      throw new DomainError(409, 'يمكن عكس القيود المرحلة فقط أو القيد قيد المعالجة');
    }
    const je = await tx.journalEntry.findUnique({
      where: { id },
      include: { lines: true },
    });
    if (!je) throw new DomainError(404, 'القيد المحاسبي غير موجود');
    if (
      [
        'RECEIPT_VOUCHER',
        'PAYMENT_VOUCHER',
        'EXPENSE',
        'OPENING_BALANCE',
        'SALES_RETURN',
        'PURCHASE_RETURN',
      ].includes(je.sourceType ?? '')
    ) {
      throw new DomainError(
        400,
        'لا يمكن عكس قيد المردود أو السند أو المصروف أو الرصيد الافتتاحي مباشرة من دفتر الأستاذ لضمان سلامة المخزون والأرصدة'
      );
    }
    const revDate = input.date?.trim() ? input.date.trim() : new Date();
    const reasonSuffix = input.reason?.trim() ? ` (${input.reason.trim()})` : '';
    const revEntry = await createBalancedJournalEntry(
      {
        date: revDate,
        description: `عكس القيد #${je.entryNo ?? je.id}: ${je.description ?? ''}${reasonSuffix}`,
        referenceNo: je.referenceNo,
        sourceType: 'REVERSAL',
        sourceId: je.id,
        branchId: je.branchId,
        userId,
        createdBy: actorName,
        currencyId: je.currencyId,
        exchangeRate: dec(je.exchangeRate ?? 1),
        reversalOfId: je.id,
        lines: je.lines.map((l) => ({
          accountId: l.accountId,
          debit: dec(l.credit),
          credit: dec(l.debit),
          currencyId: l.currencyId,
          exchangeRate: dec(l.exchangeRate ?? 1),
          foreignDebit: dec(l.foreignCredit ?? 0),
          foreignCredit: dec(l.foreignDebit ?? 0),
          customerId: l.customerId,
          supplierId: l.supplierId,
          invoiceNo: l.invoiceNo,
          branchId: l.branchId ?? je.branchId,
          note: `عكس: ${l.note ?? ''}`.trim(),
        })),
      },
      tx
    );
    await tx.journalEntry.update({
      where: { id: je.id },
      data: { status: 'reversed', reversedById: revEntry.id },
    });
    await recordAuditLog('JournalEntry', 'REVERSE', userId, { id: je.id }, { reversedById: revEntry.id }, tx);
    return revEntry.id;
  });

  const full = await prisma.journalEntry.findUniqueOrThrow({
    where: { id: revId },
    include: { lines: { include: { account: true } } },
  });
  return mapJournalEntryDto(full);
}

// ==================== OPENING BALANCES ====================

function mapOpeningBatchDto(batch: any) {
  let totalDebitBaseDec = new Prisma.Decimal(0);
  let totalCreditBaseDec = new Prisma.Decimal(0);
  const lines = (batch.lines ?? []).map((l: any) => {
    const scale = Math.max(0, Math.min(6, Number(l.currency?.decimal ?? 2)));
    const fxDec = dec(l.exchangeRate ?? 1);
    const dfDec = dec(l.debitForeign).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const cfDec = dec(l.creditForeign).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const dbDec = dec(l.debitBase).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const cbDec = dec(l.creditBase).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    totalDebitBaseDec = totalDebitBaseDec.add(dbDec);
    totalCreditBaseDec = totalCreditBaseDec.add(cbDec);
    return {
      id: l.id,
      targetType: l.targetType,
      accountId: l.accountId,
      accountCode: l.account?.code ?? '',
      accountName: l.account?.name ?? '',
      customerId: l.customerId ?? null,
      customerName: l.customer?.name ?? null,
      supplierId: l.supplierId ?? null,
      supplierName: l.supplier?.name ?? null,
      currencyId: l.currencyId,
      currencyCode: l.currency?.code ?? 'SAR',
      exchangeRate: fxDec.toNumber(),
      exchangeRateDecimal: formatExactDec(fxDec),
      debitForeign: dfDec.toNumber(),
      debitForeignDecimal: dfDec.toFixed(scale),
      creditForeign: cfDec.toNumber(),
      creditForeignDecimal: cfDec.toFixed(scale),
      debitBase: dbDec.toNumber(),
      debitBaseDecimal: dbDec.toFixed(2),
      creditBase: cbDec.toNumber(),
      creditBaseDecimal: cbDec.toFixed(2),
      note: l.note ?? null,
    };
  });
  return {
    id: batch.id,
    no: batch.no,
    effectiveDate: formatDateIso(batch.effectiveDate),
    fiscalYearId: batch.fiscalYearId ?? null,
    financialPeriodId: batch.financialPeriodId ?? null,
    autoOffsetEquity: batch.autoOffsetEquity,
    note: batch.note ?? null,
    status: batch.status,
    journalEntryId: batch.journalEntryId ?? null,
    reversalJournalEntryId: batch.reversalJournalEntryId ?? null,
    createdBy: batch.createdBy ?? null,
    postedAt: batch.postedAt ? batch.postedAt.toISOString() : null,
    totalDebitBase: roundMoney(totalDebitBaseDec),
    totalDebitBaseDecimal: formatExactDec(totalDebitBaseDec),
    totalCreditBase: roundMoney(totalCreditBaseDec),
    totalCreditBaseDecimal: formatExactDec(totalCreditBaseDec),
    lines,
  };
}

export async function getOpeningBalances() {
  const list = await prisma.openingBalanceBatch.findMany({
    include: {
      lines: {
        include: { account: true, customer: true, supplier: true, currency: true },
      },
    },
    orderBy: { id: 'desc' },
  });
  return list.map(mapOpeningBatchDto);
}

export async function saveOpeningBalance(
  id: number | null,
  input: any,
  userId?: number | null,
  actorName?: string | null
) {
  const savedId = await prisma.$transaction(async (tx) => {
    const dt = toUtcDateOnly(input.effectiveDate);
    const period = await findFinancialPeriodForDate(dt, tx);
    const fyId = input.fiscalYearId ?? period?.fiscalYearId ?? null;
    const arAccId = await getSystemAccountId(SystemAccountKey.AR, tx);
    const apAccId = await getSystemAccountId(SystemAccountKey.AP, tx);

    const normalizedLines = [];
    for (const [idx, line] of input.lines.entries()) {
      let resolvedAccId = line.accountId;
      if (line.targetType === 'CUSTOMER') {
        if (!line.customerId) throw new DomainError(400, `يجب اختيار العميل في السطر ${idx + 1}`);
        const c = await tx.customer.findUnique({ where: { id: line.customerId } });
        if (!c) throw new DomainError(404, 'العميل غير موجود');
        resolvedAccId = arAccId;
      } else if (line.targetType === 'SUPPLIER') {
        if (!line.supplierId) throw new DomainError(400, `يجب اختيار المورد في السطر ${idx + 1}`);
        const s = await tx.supplier.findUnique({ where: { id: line.supplierId } });
        if (!s) throw new DomainError(404, 'المورد غير موجود');
        resolvedAccId = apAccId;
      } else {
        const acc = await tx.account.findUnique({ where: { id: line.accountId } });
        if (!acc || !acc.isLeaf || !acc.isActive) {
          throw new DomainError(400, `الحساب في السطر ${idx + 1} غير موجود أو غير نشط`);
        }
        resolvedAccId = acc.id;
      }

      const fxInDec = resolveDecInput(line.exchangeRate, line.exchangeRateDecimal, 1);
      const { currency, exchangeRateDec: resolvedFxDec } = await resolveCurrencyAndRate(
        line.currencyId,
        fxInDec,
        tx
      );
      const fxRateDec = fxInDec.gt(0) && !currency.isDefault ? fxInDec : resolvedFxDec;
      const curScale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
      const inDF = resolveDecInput(line.debitForeign ?? 0, line.debitForeignDecimal, 0);
      const inCF = resolveDecInput(line.creditForeign ?? 0, line.creditForeignDecimal, 0);
      const inDB = resolveDecInput(line.debitBase ?? 0, line.debitBaseDecimal, 0);
      const inCB = resolveDecInput(line.creditBase ?? 0, line.creditBaseDecimal, 0);
      const dFDec = (inDF.gt(0) ? inDF : inDB).toDecimalPlaces(curScale, Prisma.Decimal.ROUND_HALF_UP);
      const cFDec = (inCF.gt(0) ? inCF : inCB).toDecimalPlaces(curScale, Prisma.Decimal.ROUND_HALF_UP);
      if (dFDec.lt(0) || cFDec.lt(0) || (dFDec.gt(0) && cFDec.gt(0)) || (dFDec.eq(0) && cFDec.eq(0))) {
        throw new DomainError(400, `مبالغ السطر ${idx + 1} غير صالحة`);
      }
      const dBaseDec = currency.isDefault
        ? dFDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)
        : toBaseDec(dFDec, fxRateDec, 2);
      const cBaseDec = currency.isDefault
        ? cFDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)
        : toBaseDec(cFDec, fxRateDec, 2);
      normalizedLines.push({
        targetType: line.targetType,
        accountId: resolvedAccId,
        customerId: line.customerId ?? null,
        supplierId: line.supplierId ?? null,
        currencyId: currency.id,
        exchangeRate: fxRateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP),
        debitForeign: dFDec,
        creditForeign: cFDec,
        debitBase: dBaseDec,
        creditBase: cBaseDec,
        note: line.note ?? null,
      });
    }

    if (id && id > 0) {
      const existing = await tx.openingBalanceBatch.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'دفعة الأرصدة غير موجودة');
      if (existing.status !== 'draft') throw new DomainError(400, 'لا يمكن تعديل دفعة مرحلة');
      await tx.openingBalanceLine.deleteMany({ where: { batchId: id } });
      await tx.openingBalanceBatch.update({
        where: { id },
        data: {
          effectiveDate: dt,
          fiscalYearId: fyId,
          financialPeriodId: period?.id ?? null,
          autoOffsetEquity: input.autoOffsetEquity,
          note: input.note ?? null,
          lines: { create: normalizedLines },
        },
      });
      await recordAuditLog('OpeningBalanceBatch', 'UPDATE', userId, existing, { id }, tx);
      return id;
    } else {
      const no = input.no > 0 ? input.no : await nextSequence('opening_batch', tx);
      const created = await tx.openingBalanceBatch.create({
        data: {
          no,
          effectiveDate: dt,
          fiscalYearId: fyId,
          financialPeriodId: period?.id ?? null,
          autoOffsetEquity: input.autoOffsetEquity,
          note: input.note ?? null,
          status: 'draft',
          createdBy: actorName ?? null,
          lines: { create: normalizedLines },
        },
      });
      await recordAuditLog('OpeningBalanceBatch', 'CREATE', userId, null, { id: created.id, no }, tx);
      return created.id;
    }
  });

  const full = await prisma.openingBalanceBatch.findUniqueOrThrow({
    where: { id: savedId },
    include: { lines: { include: { account: true, customer: true, supplier: true, currency: true } } },
  });
  return mapOpeningBatchDto(full);
}

export async function deleteOpeningBalance(id: number, userId?: number | null) {
  await prisma.$transaction(async (tx) => {
    const batch = await tx.openingBalanceBatch.findUnique({ where: { id } });
    if (!batch) throw new DomainError(404, 'الدفعة غير موجودة');
    if (batch.status !== 'draft') throw new DomainError(400, 'لا يمكن حذف دفعة مرحلة');
    await tx.openingBalanceBatch.delete({ where: { id } });
    await recordAuditLog('OpeningBalanceBatch', 'DELETE', userId, batch, null, tx);
  });
}

export async function postOpeningBalance(
  id: number,
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.openingBalanceBatch.updateMany({
      where: { id, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.openingBalanceBatch.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'الدفعة غير موجودة');
      throw new DomainError(409, 'الأرصدة الافتتاحية مرحلة أو قيد المعالجة مسبقاً');
    }
    const batch = await tx.openingBalanceBatch.findUnique({
      where: { id },
      include: { lines: { include: { currency: true } } },
    });
    if (!batch) throw new DomainError(404, 'الدفعة غير موجودة');
    const period = await requireOpenPeriod(batch.effectiveDate, tx);
    if (batch.lines.length === 0) throw new DomainError(400, 'لا توجد بنود للترحيل');

    const targetFyId = batch.fiscalYearId ?? period.fiscalYearId;
    const postedOther = await tx.openingBalanceBatch.findMany({
      where: { id: { not: batch.id }, status: 'posted', fiscalYearId: targetFyId },
      include: { lines: true },
    });
    const existingKeys = new Set<string>();
    for (const pb of postedOther) {
      for (const pl of pb.lines) {
        existingKeys.add(`${pl.targetType}:${pl.accountId}:${pl.customerId ?? 0}:${pl.supplierId ?? 0}`);
      }
    }
    const batchKeys = new Set<string>();
    for (const l of batch.lines) {
      const key = `${l.targetType}:${l.accountId}:${l.customerId ?? 0}:${l.supplierId ?? 0}`;
      if (!batchKeys.has(key)) {
        batchKeys.add(key);
      } else {
        throw new DomainError(400, 'يوجد تكرار لنفس الحساب أو الشريك داخل نفس الدفعة');
      }
      if (existingKeys.has(key)) {
        throw new DomainError(
          400,
          'تم ترحيل رصيد افتتاحي مسبقاً لهذا الحساب/الشريك في نفس السنة المالية؛ قم بعكس الدفعة السابقة أولاً'
        );
      }
    }

    let totalD = new Prisma.Decimal(0);
    let totalC = new Prisma.Decimal(0);
    const jeLines: any[] = batch.lines.map((l) => {
      const dbDec = dec(l.debitBase).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const cbDec = dec(l.creditBase).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      totalD = totalD.add(dbDec);
      totalC = totalC.add(cbDec);
      const curScale = Math.max(0, Math.min(6, Number(l.currency?.decimal ?? 2)));
      const isForeign = !l.currency.isDefault;
      return {
        accountId: l.accountId,
        debit: dbDec,
        credit: cbDec,
        currencyId: l.currencyId,
        exchangeRate: dec(l.exchangeRate),
        foreignDebit: isForeign ? dec(l.debitForeign).toDecimalPlaces(curScale, Prisma.Decimal.ROUND_HALF_UP) : 0,
        foreignCredit: isForeign ? dec(l.creditForeign).toDecimalPlaces(curScale, Prisma.Decimal.ROUND_HALF_UP) : 0,
        customerId: l.customerId,
        supplierId: l.supplierId,
        note: l.note ?? `رصيد افتتاحي #${batch.no}`,
      };
    });

    const diff = totalD.sub(totalC).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (!diff.eq(0)) {
      if (!batch.autoOffsetEquity) {
        throw new DomainError(400, 'الأرصدة الافتتاحية غير متوازنة');
      }
      const offsetAccId = await getSystemAccountId(SystemAccountKey.OPENING_EQUITY, tx);
      jeLines.push({
        accountId: offsetAccId,
        debit: diff.lt(0) ? diff.abs() : 0,
        credit: diff.gt(0) ? diff : 0,
        currencyId: 1,
        exchangeRate: 1,
        foreignDebit: 0,
        foreignCredit: 0,
        customerId: null,
        supplierId: null,
        note: `مقابل تسوية الأرصدة الافتتاحية #${batch.no}`,
      });
    }

    const je = await createBalancedJournalEntry(
      {
        date: batch.effectiveDate,
        description: `قيد أرصدة افتتاحية #${batch.no}`,
        sourceType: 'OPENING_BALANCE',
        sourceId: batch.id,
        userId,
        createdBy: actorName,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    for (const l of batch.lines) {
      if (l.targetType === 'CUSTOMER' && l.customerId) {
        const deltaDec = dec(l.debitBase).sub(dec(l.creditBase)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        await tx.customer.update({
          where: { id: l.customerId },
          data: {
            currentBalance: { increment: deltaDec },
            openingBalance: { increment: deltaDec },
          },
        });
      } else if (l.targetType === 'SUPPLIER' && l.supplierId) {
        const deltaDec = dec(l.creditBase).sub(dec(l.debitBase)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        await tx.supplier.update({
          where: { id: l.supplierId },
          data: {
            currentBalance: { increment: deltaDec },
            openingBalance: { increment: deltaDec },
          },
        });
      }
    }

    await tx.openingBalanceBatch.update({
      where: { id: batch.id },
      data: {
        status: 'posted',
        fiscalYearId: targetFyId,
        financialPeriodId: period.id,
        journalEntryId: je.id,
        postedAt: new Date(),
      },
    });
    await recordAuditLog('OpeningBalanceBatch', 'POST', userId, { id: batch.id }, { status: 'posted', jeId: je.id }, tx);
  });

  const full = await prisma.openingBalanceBatch.findUniqueOrThrow({
    where: { id },
    include: { lines: { include: { account: true, customer: true, supplier: true, currency: true } } },
  });
  return mapOpeningBatchDto(full);
}

export async function reverseOpeningBalance(
  id: number,
  input: { date?: string | null; reason?: string | null },
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.openingBalanceBatch.updateMany({
      where: { id, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.openingBalanceBatch.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'الدفعة غير موجودة');
      throw new DomainError(409, 'يمكن عكس الدفعات المرحلة فقط');
    }
    const batch = await tx.openingBalanceBatch.findUnique({
      where: { id },
      include: { lines: true },
    });
    if (!batch) throw new DomainError(404, 'الدفعة غير موجودة');
    if (!batch.journalEntryId) throw new DomainError(400, 'القيد المرتبط غير موجود');

    const origJe = await tx.journalEntry.findUnique({
      where: { id: batch.journalEntryId },
      include: { lines: true },
    });
    if (!origJe) throw new DomainError(404, 'القيد المحاسبي المرتبط غير موجود');

    const revDate = input.date?.trim() || new Date();
    const revJe = await createBalancedJournalEntry(
      {
        date: revDate,
        description: `عكس أرصدة افتتاحية #${batch.no}${input.reason ? ` (${input.reason})` : ''}`,
        sourceType: 'REVERSAL',
        sourceId: origJe.id,
        branchId: origJe.branchId,
        userId,
        createdBy: actorName,
        reversalOfId: origJe.id,
        lines: origJe.lines.map((l) => ({
          accountId: l.accountId,
          debit: dec(l.credit),
          credit: dec(l.debit),
          currencyId: l.currencyId,
          exchangeRate: dec(l.exchangeRate ?? 1),
          foreignDebit: dec(l.foreignCredit ?? 0),
          foreignCredit: dec(l.foreignDebit ?? 0),
          customerId: l.customerId,
          supplierId: l.supplierId,
          branchId: l.branchId ?? origJe.branchId,
          note: `عكس رصيد افتتاحي #${batch.no}`,
        })),
      },
      tx
    );

    await tx.journalEntry.update({
      where: { id: origJe.id },
      data: { status: 'reversed', reversedById: revJe.id },
    });

    for (const l of batch.lines) {
      if (l.targetType === 'CUSTOMER' && l.customerId) {
        const deltaDec = dec(l.debitBase).sub(dec(l.creditBase)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        await tx.customer.update({
          where: { id: l.customerId },
          data: {
            currentBalance: { decrement: deltaDec },
            openingBalance: { decrement: deltaDec },
          },
        });
      } else if (l.targetType === 'SUPPLIER' && l.supplierId) {
        const deltaDec = dec(l.creditBase).sub(dec(l.debitBase)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        await tx.supplier.update({
          where: { id: l.supplierId },
          data: {
            currentBalance: { decrement: deltaDec },
            openingBalance: { decrement: deltaDec },
          },
        });
      }
    }

    await tx.openingBalanceBatch.update({
      where: { id: batch.id },
      data: { status: 'reversed', reversalJournalEntryId: revJe.id },
    });
    await recordAuditLog('OpeningBalanceBatch', 'REVERSE', userId, { id: batch.id }, { status: 'reversed', revJeId: revJe.id }, tx);
  });

  const full = await prisma.openingBalanceBatch.findUniqueOrThrow({
    where: { id },
    include: { lines: { include: { account: true, customer: true, supplier: true, currency: true } } },
  });
  return mapOpeningBatchDto(full);
}

// ==================== FISCAL YEARS & FINANCIAL PERIODS ====================

function mapPeriodDto(p: any) {
  return {
    id: p.id,
    fiscalYearId: p.fiscalYearId,
    periodNumber: p.periodNumber,
    name: p.name,
    periodType: p.periodType,
    startDate: formatDateIso(p.startDate),
    endDate: formatDateIso(p.endDate),
    status: p.status,
    closedAt: p.closedAt ? p.closedAt.toISOString() : null,
    closedBy: p.closedBy ?? null,
    reopenedAt: p.reopenedAt ? p.reopenedAt.toISOString() : null,
    reopenedBy: p.reopenedBy ?? null,
    reopenReason: p.reopenReason ?? null,
  };
}

function mapFiscalYearDto(fy: any) {
  return {
    id: fy.id,
    code: fy.code,
    name: fy.name,
    startDate: formatDateIso(fy.startDate),
    endDate: formatDateIso(fy.endDate),
    status: fy.status,
    isDefault: fy.isDefault,
    closedAt: fy.closedAt ? fy.closedAt.toISOString() : null,
    closedBy: fy.closedBy ?? null,
    closingJournalEntryId: fy.closingJournalEntryId ?? null,
    periods: (fy.periods ?? [])
      .sort((a: any, b: any) => a.periodNumber - b.periodNumber)
      .map(mapPeriodDto),
  };
}

export async function getFiscalYears() {
  const years = await prisma.fiscalYear.findMany({
    include: { periods: { orderBy: { periodNumber: 'asc' } } },
    orderBy: { startDate: 'desc' },
  });
  return years.map(mapFiscalYearDto);
}

export async function createFiscalYear(
  input: {
    code: string;
    name: string;
    startDate: string;
    endDate: string;
    periodType: 'MONTHLY' | 'QUARTERLY' | 'NONE';
    isDefault: boolean;
  },
  userId?: number | null
) {
  const startDt = toUtcDateOnly(input.startDate);
  const endDt = toUtcDateOnly(input.endDate);
  if (startDt > endDt) {
    throw new DomainError(400, 'تاريخ بداية السنة المالية يجب أن يكون قبل تاريخ النهاية');
  }
  const overlapping = await prisma.fiscalYear.findFirst({
    where: {
      OR: [
        { code: input.code },
        { AND: [{ startDate: { lte: endDt } }, { endDate: { gte: startDt } }] },
      ],
    },
  });
  if (overlapping) {
    throw new DomainError(400, 'رمز السنة المالية أو نطاق التواريخ يتعارض مع سنة مالية موجودة');
  }

  const fyId = await prisma.$transaction(async (tx) => {
    const fy = await tx.fiscalYear.create({
      data: {
        code: input.code,
        name: input.name,
        startDate: startDt,
        endDate: endDt,
        status: 'open',
        isDefault: input.isDefault,
      },
    });

    const monthNames = [
      'يناير', 'فبراير', 'مارس', 'أبريل', 'مايو', 'يونيو',
      'يوليو', 'أغسطس', 'سبتمبر', 'أكتوبر', 'نوفمبر', 'ديسمبر',
    ];

    if (input.periodType === 'NONE') {
      await tx.financialPeriod.create({
        data: {
          fiscalYearId: fy.id,
          periodNumber: 1,
          name: input.name,
          periodType: 'CUSTOM',
          startDate: startDt,
          endDate: endDt,
          status: 'open',
        },
      });
    } else if (input.periodType === 'QUARTERLY') {
      let cur = new Date(startDt);
      let num = 1;
      while (cur <= endDt) {
        const pEnd = new Date(Date.UTC(cur.getUTCFullYear(), cur.getUTCMonth() + 3, 0));
        const clampedEnd = pEnd > endDt ? endDt : pEnd;
        await tx.financialPeriod.create({
          data: {
            fiscalYearId: fy.id,
            periodNumber: num,
            name: `الربع ${num} - ${input.code}`,
            periodType: 'QUARTERLY',
            startDate: new Date(cur),
            endDate: clampedEnd,
            status: 'open',
          },
        });
        num++;
        cur = new Date(Date.UTC(cur.getUTCFullYear(), cur.getUTCMonth() + 3, 1));
      }
    } else {
      let cur = new Date(startDt);
      let num = 1;
      while (cur <= endDt) {
        const pEnd = new Date(Date.UTC(cur.getUTCFullYear(), cur.getUTCMonth() + 1, 0));
        const clampedEnd = pEnd > endDt ? endDt : pEnd;
        await tx.financialPeriod.create({
          data: {
            fiscalYearId: fy.id,
            periodNumber: num,
            name: `${monthNames[cur.getUTCMonth()]} ${cur.getUTCFullYear()}`,
            periodType: 'MONTHLY',
            startDate: new Date(cur),
            endDate: clampedEnd,
            status: 'open',
          },
        });
        num++;
        cur = new Date(Date.UTC(cur.getUTCFullYear(), cur.getUTCMonth() + 1, 1));
      }
    }

    await recordAuditLog('FiscalYear', 'CREATE', userId, null, { id: fy.id, code: fy.code }, tx);
    return fy.id;
  });

  const full = await prisma.fiscalYear.findUniqueOrThrow({
    where: { id: fyId },
    include: { periods: { orderBy: { periodNumber: 'asc' } } },
  });
  return mapFiscalYearDto(full);
}

export async function previewClosePeriod(periodId: number) {
  const period = await prisma.financialPeriod.findUnique({ where: { id: periodId } });
  if (!period) throw new DomainError(404, 'الفترة المالية غير موجودة');

  const periodPosted = await prisma.journalEntry.findMany({
    where: {
      status: { in: ['posted', 'reversed'] },
      date: { gte: period.startDate, lte: period.endDate },
    },
    include: { lines: true },
  });

  const unbalancedJournalEntryIds: number[] = [];
  for (const je of periodPosted) {
    const d = je.lines.reduce((s, l) => s.add(dec(l.debit)), new Prisma.Decimal(0));
    const c = je.lines.reduce((s, l) => s.add(dec(l.credit)), new Prisma.Decimal(0));
    if (!areBalanced(d, c)) unbalancedJournalEntryIds.push(je.id);
  }

  const allPostedLines = await prisma.journalLine.findMany({
    where: { journalEntry: { status: { in: ['posted', 'reversed'] } } },
    select: { debit: true, credit: true },
  });
  const tbD = allPostedLines.reduce((s, l) => s.add(dec(l.debit)), new Prisma.Decimal(0));
  const tbC = allPostedLines.reduce((s, l) => s.add(dec(l.credit)), new Prisma.Decimal(0));
  const tbDiffDec = tbD.sub(tbC).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const tbDiff = tbDiffDec.toNumber();
  const isTrialBalanceBalanced = tbDiffDec.abs().lte(new Prisma.Decimal('0.005'));

  const dateRange = { gte: period.startDate, lte: period.endDate };
  const [
    pendingDraftSalesCount,
    pendingDraftPurchasesCount,
    pendingDraftJournalsCount,
    pendingDraftReceiptsCount,
    pendingDraftPaymentsCount,
    pendingDraftExpensesCount,
    pendingDraftOpeningCount,
  ] = await Promise.all([
    prisma.invoiceSales.count({ where: { status: 'draft', date: dateRange } }),
    prisma.invoicePurchase.count({ where: { status: 'draft', date: dateRange } }),
    prisma.journalEntry.count({ where: { status: 'draft', date: dateRange } }),
    prisma.receiptVoucher.count({ where: { status: 'draft', date: dateRange } }),
    prisma.paymentVoucher.count({ where: { status: 'draft', date: dateRange } }),
    prisma.expense.count({ where: { status: 'draft', date: dateRange } }),
    prisma.openingBalanceBatch.count({ where: { status: 'draft', effectiveDate: dateRange } }),
  ]);

  const blockingReasons: string[] = [];
  if (period.status !== 'open') blockingReasons.push('الفترة المالية مقفلة بالفعل');
  if (unbalancedJournalEntryIds.length > 0) {
    blockingReasons.push(`يوجد ${unbalancedJournalEntryIds.length} قيود غير متوازنة داخل الفترة`);
  }
  if (!isTrialBalanceBalanced) {
    blockingReasons.push(`ميزان المراجعة العام غير متوازن بفارق ${tbDiff}`);
  }

  const warnings: string[] = [];
  const totalDrafts =
    pendingDraftSalesCount +
    pendingDraftPurchasesCount +
    pendingDraftJournalsCount +
    pendingDraftReceiptsCount +
    pendingDraftPaymentsCount +
    pendingDraftExpensesCount +
    pendingDraftOpeningCount;
  if (totalDrafts > 0) {
    warnings.push(`يوجد ${totalDrafts} معاملات بحالة مسودة ضمن نطاق هذه الفترة لم يتم ترحيلها بعد`);
  }

  return {
    periodId: period.id,
    periodName: period.name,
    canClose: blockingReasons.length === 0,
    isTrialBalanceBalanced,
    trialBalanceDifference: tbDiff,
    unbalancedJournalEntryIds,
    pendingDraftSalesCount,
    pendingDraftPurchasesCount,
    pendingDraftJournalsCount,
    pendingDraftReceiptsCount,
    pendingDraftPaymentsCount,
    pendingDraftExpensesCount,
    pendingDraftOpeningCount,
    blockingReasons,
    warnings,
  };
}

export async function closePeriod(
  periodId: number,
  userId?: number | null,
  actorName?: string | null
) {
  const preview = await previewClosePeriod(periodId);
  if (!preview.canClose) {
    throw new DomainError(400, preview.blockingReasons.join('؛ '));
  }
  const updated = await prisma.financialPeriod.update({
    where: { id: periodId },
    data: {
      status: 'closed',
      closedAt: new Date(),
      closedBy: actorName ?? null,
    },
  });
  await recordAuditLog('FinancialPeriod', 'CLOSE', userId, null, { id: updated.id, name: updated.name });
  return mapPeriodDto(updated);
}

export async function reopenPeriod(
  periodId: number,
  reason: string,
  userId?: number | null,
  actorName?: string | null
) {
  const cleanReason = reason.trim();
  if (cleanReason.length < 3) {
    throw new DomainError(400, 'يجب إدخال سبب واضح لإعادة فتح الفترة المالية');
  }
  const period = await prisma.financialPeriod.findUnique({
    where: { id: periodId },
    include: { fiscalYear: true },
  });
  if (!period) throw new DomainError(404, 'الفترة المالية غير موجودة');
  if (period.status === 'open') throw new DomainError(400, 'الفترة المالية مفتوحة بالفعل');
  if (period.fiscalYear.status !== 'open') {
    throw new DomainError(400, 'لا يمكن إعادة فتح فترة ضمن سنة مالية مقفلة نهائياً');
  }
  const updated = await prisma.financialPeriod.update({
    where: { id: periodId },
    data: {
      status: 'open',
      reopenedAt: new Date(),
      reopenedBy: actorName ?? null,
      reopenReason: cleanReason,
    },
  });
  await recordAuditLog('FinancialPeriod', 'REOPEN', userId, { id: periodId, status: 'closed' }, { status: 'open', reason: cleanReason });
  return mapPeriodDto(updated);
}

export async function closeFiscalYear(
  fiscalYearId: number,
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.fiscalYear.updateMany({
      where: { id: fiscalYearId, status: 'open' },
      data: { status: 'closing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.fiscalYear.findUnique({ where: { id: fiscalYearId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'السنة المالية غير موجودة');
      throw new DomainError(409, 'السنة المالية مقفلة مسبقاً');
    }
    const fy = await tx.fiscalYear.findUnique({
      where: { id: fiscalYearId },
      include: { periods: { orderBy: { periodNumber: 'asc' } } },
    });
    if (!fy) throw new DomainError(404, 'السنة المالية غير موجودة');

    const allLines = await tx.journalLine.findMany({
      where: { journalEntry: { status: { in: ['posted', 'reversed'] } } },
      include: { journalEntry: true, account: true },
    });
    const tbD = allLines.reduce((s, l) => s.add(dec(l.debit)), new Prisma.Decimal(0));
    const tbC = allLines.reduce((s, l) => s.add(dec(l.credit)), new Prisma.Decimal(0));
    if (!areBalanced(tbD, tbC)) {
      throw new DomainError(400, 'لا يمكن إقفال السنة المالية وميزان المراجعة غير متوازن');
    }

    const retainedAcc =
      (await tx.account.findUnique({ where: { code: '5102' } })) ??
      (await tx.account.findFirst({ where: { type: AccountType.EQUITY, isLeaf: true } }));
    if (!retainedAcc) throw new DomainError(400, 'حساب الأرباح والخسائر (5102) غير موجود');

    const fyLines = allLines.filter(
      (l) => l.journalEntry.date >= fy.startDate && l.journalEntry.date <= fy.endDate
    );
    const nomAccounts = await tx.account.findMany({
      where: { isLeaf: true, type: { in: [AccountType.REVENUE, AccountType.EXPENSE] } },
    });

    const closingLines: any[] = [];
    let netProfitDec = new Prisma.Decimal(0);

    for (const acc of nomAccounts) {
      const accLines = fyLines.filter((l) => l.accountId === acc.id);
      const d = accLines.reduce((s, l) => s.add(dec(l.debit)), new Prisma.Decimal(0));
      const c = accLines.reduce((s, l) => s.add(dec(l.credit)), new Prisma.Decimal(0));
      const creditNet = c.sub(d).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      if (creditNet.eq(0)) continue;
      netProfitDec = netProfitDec.add(creditNet);
      if (creditNet.gt(0)) {
        closingLines.push({
          accountId: acc.id,
          debit: creditNet,
          credit: 0,
          note: `إقفال حساب ${acc.name} بنهاية ${fy.code}`,
        });
      } else {
        closingLines.push({
          accountId: acc.id,
          debit: 0,
          credit: creditNet.abs(),
          note: `إقفال حساب ${acc.name} بنهاية ${fy.code}`,
        });
      }
    }

    let closingJournalEntryId: number | null = null;
    if (closingLines.length > 0) {
      const netProfitRoundedDec = netProfitDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      if (!netProfitRoundedDec.isZero()) {
        closingLines.push({
          accountId: retainedAcc.id,
          debit: netProfitRoundedDec.lt(0) ? netProfitRoundedDec.abs() : 0,
          credit: netProfitRoundedDec.gt(0) ? netProfitRoundedDec : 0,
          note: netProfitRoundedDec.gte(0) ? `ترحيل صافي ربح ${fy.code}` : `ترحيل صافي خسارة ${fy.code}`,
        });
      }
      const lastPeriodId = fy.periods.length > 0 ? fy.periods[fy.periods.length - 1].id : null;
      const closingJe = await createBalancedJournalEntry(
        {
          date: fy.endDate,
          description: `قيد إقفال السنة المالية ${fy.name}`,
          sourceType: 'YEAR_CLOSING',
          sourceId: fy.id,
          userId,
          createdBy: actorName,
          financialPeriodId: lastPeriodId,
          skipPeriodCheck: true,
          lines: closingLines,
        },
        tx
      );
      closingJournalEntryId = closingJe.id;
    }

    const now = new Date();
    await tx.financialPeriod.updateMany({
      where: { fiscalYearId: fy.id, status: 'open' },
      data: { status: 'closed', closedAt: now, closedBy: actorName ?? null },
    });
    await tx.fiscalYear.update({
      where: { id: fy.id },
      data: {
        status: 'closed',
        closedAt: now,
        closedBy: actorName ?? null,
        closingJournalEntryId,
      },
    });
    await recordAuditLog('FiscalYear', 'CLOSE_YEAR', userId, { id: fy.id }, { status: 'closed', closingJournalEntryId }, tx);
  });

  const full = await prisma.fiscalYear.findUniqueOrThrow({
    where: { id: fiscalYearId },
    include: { periods: { orderBy: { periodNumber: 'asc' } } },
  });
  return mapFiscalYearDto(full);
}

// ==================== AGING & CASH/BANK SUMMARY REPORTS ====================

export async function getAgingReport(
  type: 'customer' | 'supplier',
  asOfDate?: string | null,
  branchId?: number | null
) {
  const asOfDt = asOfDate?.trim() ? toUtcDateOnly(asOfDate.trim()) : toUtcDateOnly(new Date());
  const asOfStr = formatDateIso(asOfDt);
  const asOfMs = asOfDt.getTime();
  const resolver = branchId ? await BackendBranchResolver.load(prisma) : null;
  const defaultCurrency = await prisma.currency.findFirst({
    where: { isDefault: true },
    select: { code: true },
  });
  const baseCurrencyCode = defaultCurrency?.code ?? null;
  const ZERO = new Prisma.Decimal(0);

  const buckets = new Map<
    number,
    { id: number; name: string; b0: Prisma.Decimal; b31: Prisma.Decimal; b61: Prisma.Decimal; b90: Prisma.Decimal; credit: Prisma.Decimal }
  >();
  const ensureBucket = (id: number, name: string) => {
    const existing = buckets.get(id);
    if (existing) return existing;
    const created = {
      id,
      name,
      b0: new Prisma.Decimal(0),
      b31: new Prisma.Decimal(0),
      b61: new Prisma.Decimal(0),
      b90: new Prisma.Decimal(0),
      credit: new Prisma.Decimal(0),
    };
    buckets.set(id, created);
    return created;
  };
  const addBucket = (id: number, name: string, dueDate: Date | null, amt: Prisma.Decimal) => {
    const entry = ensureBucket(id, name);
    const t = dueDate ? dueDate.getTime() : asOfMs;
    const days = Math.max(0, Math.floor((asOfMs - t) / 86_400_000));
    if (days <= 30) entry.b0 = entry.b0.add(amt);
    else if (days <= 60) entry.b31 = entry.b31.add(amt);
    else if (days <= 90) entry.b61 = entry.b61.add(amt);
    else entry.b90 = entry.b90.add(amt);
  };
  const addCredit = (id: number, name: string, creditAmt: Prisma.Decimal) => {
    if (creditAmt.lte(0)) return;
    const entry = ensureBucket(id, name);
    entry.credit = entry.credit.add(creditAmt);
  };

  const allowReturn =
    branchId && resolver
      ? (ret: InvoiceBalanceReturnLike) =>
          resolver.resolveDocumentBranch(ret.branchId ?? null, ret.warehouseId ?? null) === branchId
      : null;

  if (type === 'customer') {
    const invoices = await prisma.invoiceSales.findMany({
      where: {
        status: 'posted',
        paymentType: 'credit',
        customerId: { not: null },
        date: { lte: asOfDt },
      },
      include: { customer: true, warehouse: { select: { branchId: true } } },
    });
    const scopedInvoices = invoices.filter(
      (inv) =>
        !branchId ||
        !resolver ||
        resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId) === branchId
    );
    const resolvedBranchInvoices = scopedInvoices.map((inv) => ({
      ...inv,
      branchId: resolver
        ? resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId)
        : inv.branchId ?? inv.warehouse?.branchId ?? null,
    }));
    const retCreditBaseMap = await loadPostedSalesReturnCreditBaseMap(
      scopedInvoices,
      prisma,
      asOfStr,
      allowReturn
    );
    const paidBaseMap = await loadSalesReceiptAllocationBaseMap(
      resolvedBranchInvoices,
      prisma,
      asOfStr,
      (voucher, invoice) =>
        !branchId ||
        (voucher.branchId === branchId && invoice.branchId === branchId)
    );
    for (const inv of resolvedBranchInvoices) {
      const invoiceBaseNet = dec(inv.baseNetAmount).gt(0)
        ? dec(inv.baseNetAmount)
        : dec(inv.netAmount)
            .mul(dec(inv.exchangeRate ?? 1))
            .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const bal = computeInvoiceBalanceBaseDec({
        invoiceId: inv.id,
        partnerId: inv.customerId,
        expectedBranchId: inv.branchId,
        status: inv.status,
        paymentType: inv.paymentType,
        exchangeRate: 1,
        netAmount: invoiceBaseNet,
        baseNetAmount: invoiceBaseNet,
        paidAmount: paidBaseMap.get(inv.id) ?? ZERO,
        postedReturnCreditBase: retCreditBaseMap.get(inv.id) ?? ZERO,
      });
      const partnerName = inv.customer?.name ?? `عميل #${inv.customerId}`;
      if (bal.creditBalanceBaseDec.gt(0)) {
        addCredit(inv.customerId!, partnerName, bal.creditBalanceBaseDec);
      }
      if (bal.outstandingBaseDec.lte(0)) continue;
      const effectiveDueDate =
        String(inv.paymentType ?? '').trim().toLowerCase() === 'credit'
          ? inv.dueDate ?? inv.date
          : inv.date;
      addBucket(inv.customerId!, partnerName, effectiveDueDate, bal.outstandingBaseDec);
    }
  } else {
    const invoices = await prisma.invoicePurchase.findMany({
      where: {
        status: 'posted',
        paymentType: 'credit',
        date: { lte: asOfDt },
      },
      include: { supplier: true, warehouse: { select: { branchId: true } } },
    });
    const scopedInvoices = invoices.filter(
      (inv) =>
        !branchId ||
        !resolver ||
        resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId) === branchId
    );
    const resolvedBranchInvoices = scopedInvoices.map((inv) => ({
      ...inv,
      branchId: resolver
        ? resolver.resolveDocumentBranch(inv.branchId, inv.warehouseId)
        : inv.branchId ?? inv.warehouse?.branchId ?? null,
    }));
    const retCreditBaseMap = await loadPostedPurchaseReturnCreditBaseMap(
      scopedInvoices,
      prisma,
      asOfStr,
      allowReturn
    );
    const paidBaseMap = await loadPurchasePaymentAllocationBaseMap(
      resolvedBranchInvoices,
      prisma,
      asOfStr,
      (voucher, invoice) =>
        !branchId ||
        (voucher.branchId === branchId && invoice.branchId === branchId)
    );
    for (const inv of resolvedBranchInvoices) {
      const invoiceBaseNet = dec(inv.baseNetAmount).gt(0)
        ? dec(inv.baseNetAmount)
        : dec(inv.netAmount)
            .mul(dec(inv.exchangeRate ?? 1))
            .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const bal = computeInvoiceBalanceBaseDec({
        invoiceId: inv.id,
        partnerId: inv.supplierId,
        expectedBranchId: inv.branchId,
        status: inv.status,
        paymentType: inv.paymentType,
        exchangeRate: 1,
        netAmount: invoiceBaseNet,
        baseNetAmount: invoiceBaseNet,
        paidAmount: paidBaseMap.get(inv.id) ?? ZERO,
        postedReturnCreditBase: retCreditBaseMap.get(inv.id) ?? ZERO,
      });
      const partnerName = inv.supplier?.name ?? `مورد #${inv.supplierId}`;
      if (bal.creditBalanceBaseDec.gt(0)) {
        addCredit(inv.supplierId, partnerName, bal.creditBalanceBaseDec);
      }
      if (bal.outstandingBaseDec.lte(0)) continue;
      const effectiveDueDate =
        String(inv.paymentType ?? '').trim().toLowerCase() === 'credit'
          ? inv.dueDate ?? inv.date
          : inv.date;
      addBucket(inv.supplierId, partnerName, effectiveDueDate, bal.outstandingBaseDec);
    }
  }

  let tot0Dec = new Prisma.Decimal(0);
  let tot31Dec = new Prisma.Decimal(0);
  let tot61Dec = new Prisma.Decimal(0);
  let tot90Dec = new Prisma.Decimal(0);
  let grandTotDec = new Prisma.Decimal(0);
  let totCreditDec = new Prisma.Decimal(0);

  const rowEntries = Array.from(buckets.values()).map((b) => {
    const totalDec = b.b0.add(b.b31).add(b.b61).add(b.b90);
    tot0Dec = tot0Dec.add(b.b0);
    tot31Dec = tot31Dec.add(b.b31);
    tot61Dec = tot61Dec.add(b.b61);
    tot90Dec = tot90Dec.add(b.b90);
    grandTotDec = grandTotDec.add(totalDec);
    totCreditDec = totCreditDec.add(b.credit);
    return {
      totalDec,
      dto: {
        entityId: b.id,
        entityName: b.name,
        current0To30: round2Dec(b.b0),
        days31To60: round2Dec(b.b31),
        days61To90: round2Dec(b.b61),
        over90Days: round2Dec(b.b90),
        totalOutstanding: round2Dec(totalDec),
        creditBalance: round2Dec(b.credit),
        current0To30Decimal: formatExactDec(b.b0),
        days31To60Decimal: formatExactDec(b.b31),
        days61To90Decimal: formatExactDec(b.b61),
        over90DaysDecimal: formatExactDec(b.b90),
        totalOutstandingDecimal: formatExactDec(totalDec),
        creditBalanceDecimal: formatExactDec(b.credit),
      },
    };
  });

  rowEntries.sort((a, b) => b.totalDec.comparedTo(a.totalDec));
  const rows = rowEntries.map((r) => r.dto);

  return {
    type,
    asOfDate: asOfStr,
    branchId: branchId ?? null,
    baseCurrencyCode,
    rows,
    total0To30: round2Dec(tot0Dec),
    total31To60: round2Dec(tot31Dec),
    total61To90: round2Dec(tot61Dec),
    totalOver90: round2Dec(tot90Dec),
    grandTotal: round2Dec(grandTotDec),
    totalCreditBalance: round2Dec(totCreditDec),
    total0To30Decimal: formatExactDec(tot0Dec),
    total31To60Decimal: formatExactDec(tot31Dec),
    total61To90Decimal: formatExactDec(tot61Dec),
    totalOver90Decimal: formatExactDec(tot90Dec),
    grandTotalDecimal: formatExactDec(grandTotDec),
    totalCreditBalanceDecimal: formatExactDec(totCreditDec),
  };
}

export async function getCashBankSummary(
  fromDate?: string | null,
  toDate?: string | null,
  branchId?: number | null
) {
  const fromDt = fromDate?.trim() ? toUtcDateOnly(fromDate.trim()) : null;
  const toDt = toDate?.trim() ? toUtcDateOnly(toDate.trim()) : null;

  const cashBankAccounts = await prisma.account.findMany({
    where: {
      isLeaf: true,
      type: AccountType.ASSET,
      OR: [
        { systemAccountMap: { key: { in: [SystemAccountKey.CASH, SystemAccountKey.BANK] } } },
        { code: { startsWith: '1101' } },
        { code: { startsWith: '1102' } },
      ],
    },
    orderBy: { code: 'asc' },
  });

  const dateFilter: any = {};
  if (fromDt) dateFilter.gte = fromDt;
  if (toDt) dateFilter.lte = toDt;

  const resolver = branchId ? await BackendBranchResolver.load(prisma) : null;
  let totInDec = new Prisma.Decimal(0);
  let totOutDec = new Prisma.Decimal(0);
  const accounts = await Promise.all(
    cashBankAccounts.map(async (acc) => {
      const lines = await prisma.journalLine.findMany({
        where: {
          accountId: acc.id,
          journalEntry: {
            status: { in: ['posted', 'reversed'] },
            ...(fromDt || toDt ? { date: dateFilter } : {}),
          },
        },
        include: {
          journalEntry: {
            select: { id: true, sourceType: true, sourceId: true, branchId: true, reversalOfId: true, status: true },
          },
        },
      });
      let inDec = new Prisma.Decimal(0);
      let outDec = new Prisma.Decimal(0);
      for (const l of lines) {
        if (branchId && resolver) {
          const lineRes = resolver.resolveJournalLine(l, l.journalEntry);
          if (lineRes.effectiveBranchId !== branchId) continue;
        }
        inDec = inDec.add(dec(l.debit));
        outDec = outDec.add(dec(l.credit));
      }
      totInDec = totInDec.add(inDec);
      totOutDec = totOutDec.add(outDec);
      const netDec = inDec.sub(outDec);
      return {
        accountId: acc.id,
        accountCode: acc.code,
        accountName: acc.name,
        inflowTotal: round2Dec(inDec),
        outflowTotal: round2Dec(outDec),
        netBalance: round2Dec(netDec),
        inflowTotalDecimal: formatExactDec(inDec),
        outflowTotalDecimal: formatExactDec(outDec),
        netBalanceDecimal: formatExactDec(netDec),
      };
    })
  );

  const totNetDec = totInDec.sub(totOutDec);
  return {
    fromDate: fromDt ? formatDateIso(fromDt) : null,
    toDate: toDt ? formatDateIso(toDt) : null,
    branchId: branchId ?? null,
    accounts,
    totalInflow: round2Dec(totInDec),
    totalOutflow: round2Dec(totOutDec),
    totalNetBalance: round2Dec(totNetDec),
    totalInflowDecimal: formatExactDec(totInDec),
    totalOutflowDecimal: formatExactDec(totOutDec),
    totalNetBalanceDecimal: formatExactDec(totNetDec),
  };
}
