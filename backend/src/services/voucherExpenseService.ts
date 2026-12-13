import { AccountType, Prisma, SystemAccountKey } from '@prisma/client';
import {
  createBalancedJournalEntry,
  DbClient,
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
  roundMoney,
  toBaseAmount,
  toUtcDateOnly,
} from './accountingService';

async function requireCashOrBankAccount(accountId: number, db: DbClient) {
  const acc = await db.account.findUnique({ where: { id: accountId } });
  if (!acc) throw new DomainError(404, 'حساب الصندوق أو البنك غير موجود');
  if (!acc.isLeaf || !acc.isActive || acc.type !== AccountType.ASSET) {
    throw new DomainError(400, `الحساب (${acc.code} - ${acc.name}) غير صالح كحساب نقدي أو بنكي نشط`);
  }
  return acc;
}

// ==================== CUSTOMER RECEIPT VOUCHERS ====================

function mapReceiptDto(v: any) {
  return {
    id: v.id,
    no: v.no,
    date: formatDateIso(v.date),
    customerId: v.customerId,
    customerName: v.customer?.name ?? '',
    cashAccountId: v.cashAccountId,
    cashAccountName: v.cashAccount?.name ?? '',
    paymentMethod: v.paymentMethod,
    currencyId: v.currencyId,
    currencyCode: v.currency?.code ?? 'SAR',
    exchangeRate: Number(v.exchangeRate ?? 1),
    amount: roundMoney(v.amount),
    baseAmount: roundMoney(v.baseAmount),
    isAdvance: v.isAdvance,
    referenceNo: v.referenceNo ?? null,
    note: v.note ?? null,
    status: v.status,
    branchId: v.branchId ?? 1,
    financialPeriodId: v.financialPeriodId ?? null,
    journalEntryId: v.journalEntryId ?? null,
    reversalJournalEntryId: v.reversalJournalEntryId ?? null,
    createdBy: v.createdBy ?? null,
    postedAt: v.postedAt ? v.postedAt.toISOString() : null,
    allocations: (v.allocations ?? []).map((a: any) => {
      const inv = a.salesInvoice;
      const net = inv ? roundMoney(inv.netAmount) : 0;
      const paid = inv ? roundMoney(inv.paidAmount) : 0;
      return {
        invoiceId: a.salesInvoiceId,
        invoiceNo: inv?.no ?? 0,
        invoiceDate: inv?.date ? formatDateIso(inv.date) : '',
        invoiceNetAmount: net,
        invoicePaidAmount: paid,
        invoiceRemainingAmount: Math.max(0, roundMoney(net - paid)),
        allocatedAmount: roundMoney(a.allocatedAmount),
        allocatedBaseAmount: roundMoney(a.allocatedBaseAmount),
      };
    }),
  };
}

export async function getReceiptVouchers(branchId?: number | null) {
  const list = await prisma.receiptVoucher.findMany({
    where: branchId ? { branchId } : {},
    include: {
      customer: true,
      cashAccount: true,
      currency: true,
      allocations: { include: { salesInvoice: true } },
    },
    orderBy: { id: 'desc' },
  });
  return list.map(mapReceiptDto);
}

export async function saveReceiptVoucher(
  id: number | null,
  input: any,
  userId?: number | null,
  actorName?: string | null
) {
  const savedId = await prisma.$transaction(async (tx) => {
    if (id && id > 0) {
      const existing = await tx.receiptVoucher.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'سند القبض غير موجود');
      if (existing.status !== 'draft') {
        throw new DomainError(400, 'لا يمكن تعديل سند قبض مرحل أو معكوس');
      }
    }

    const dt = toUtcDateOnly(input.date);
    const cust = await tx.customer.findUnique({ where: { id: input.customerId } });
    if (!cust) throw new DomainError(404, 'العميل غير موجود');
    await requireCashOrBankAccount(input.cashAccountId, tx);

    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(
      input.currencyId,
      input.exchangeRate,
      tx
    );
    const amount = roundMoney(input.amount, currency.decimal);
    const baseAmount = toBaseAmount(amount, fxRate);

    const allocTotal = roundMoney(
      (input.allocations ?? []).reduce((s: number, a: any) => s + Number(a.allocatedAmount), 0)
    );
    if (allocTotal - amount > 0.01) {
      throw new DomainError(400, `مجموع التخصيص على الفواتير (${allocTotal}) يتجاوز قيمة السند (${amount})`);
    }
    for (const a of input.allocations ?? []) {
      const inv = await tx.invoiceSales.findUnique({ where: { id: a.invoiceId } });
      if (!inv || inv.customerId !== cust.id || inv.status !== 'posted' || inv.paymentType !== 'credit') {
        throw new DomainError(400, `الفاتورة #${inv?.no ?? a.invoiceId} غير مؤهلة للتحصيل لهذا العميل`);
      }
      const rem = roundMoney(Number(inv.netAmount) - Number(inv.paidAmount));
      if (a.allocatedAmount - rem > 0.01) {
        throw new DomainError(400, `المبلغ المخصص للفاتورة #${inv.no} يتجاوز المتبقي (${rem})`);
      }
    }

    const period = await findFinancialPeriodForDate(dt, tx);
    const no =
      id && id > 0
        ? (await tx.receiptVoucher.findUnique({ where: { id } }))?.no ??
          (await nextSequence('receipt_voucher', tx))
        : input.no > 0
        ? input.no
        : await nextSequence('receipt_voucher', tx);

    const allocRows = (input.allocations ?? []).map((a: any) => ({
      salesInvoiceId: a.invoiceId,
      allocatedAmount: roundMoney(a.allocatedAmount),
      allocatedBaseAmount: toBaseAmount(a.allocatedAmount, fxRate),
    }));

    if (id && id > 0) {
      await tx.receiptVoucherAllocation.deleteMany({ where: { voucherId: id } });
      await tx.receiptVoucher.update({
        where: { id },
        data: {
          no,
          date: dt,
          customerId: cust.id,
          cashAccountId: input.cashAccountId,
          paymentMethod: input.paymentMethod,
          currencyId: currency.id,
          exchangeRate: fxRate,
          amount,
          baseAmount,
          isAdvance: Boolean(input.isAdvance) || allocRows.length === 0,
          referenceNo: input.referenceNo ?? null,
          note: input.note ?? null,
          financialPeriodId: period?.id ?? null,
          allocations: { create: allocRows },
        },
      });
      await recordAuditLog('ReceiptVoucher', 'UPDATE', userId, null, { id, no }, tx);
      return id;
    } else {
      const created = await tx.receiptVoucher.create({
        data: {
          no,
          date: dt,
          customerId: cust.id,
          cashAccountId: input.cashAccountId,
          paymentMethod: input.paymentMethod,
          currencyId: currency.id,
          exchangeRate: fxRate,
          amount,
          baseAmount,
          isAdvance: Boolean(input.isAdvance) || allocRows.length === 0,
          referenceNo: input.referenceNo ?? null,
          note: input.note ?? null,
          status: 'draft',
          branchId: input.branchId ?? 1,
          financialPeriodId: period?.id ?? null,
          createdBy: actorName ?? null,
          allocations: { create: allocRows },
        },
      });
      await recordAuditLog('ReceiptVoucher', 'CREATE', userId, null, { id: created.id, no }, tx);
      return created.id;
    }
  });

  const full = await prisma.receiptVoucher.findUniqueOrThrow({
    where: { id: savedId },
    include: {
      customer: true,
      cashAccount: true,
      currency: true,
      allocations: { include: { salesInvoice: true } },
    },
  });
  return mapReceiptDto(full);
}

export async function deleteReceiptVoucher(id: number, userId?: number | null) {
  await prisma.$transaction(async (tx) => {
    const v = await tx.receiptVoucher.findUnique({ where: { id } });
    if (!v) throw new DomainError(404, 'سند القبض غير موجود');
    if (v.status !== 'draft') throw new DomainError(400, 'لا يمكن حذف سند قبض مرحل أو معكوس');
    await tx.receiptVoucher.delete({ where: { id } });
    await recordAuditLog('ReceiptVoucher', 'DELETE', userId, v, null, tx);
  });
}

export async function postReceiptVoucher(
  id: number,
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.receiptVoucher.updateMany({
      where: { id, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.receiptVoucher.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'سند القبض غير موجود');
      throw new DomainError(409, 'سند القبض مرحل أو معكوس أو قيد المعالجة مسبقاً');
    }
    const v = await tx.receiptVoucher.findUnique({
      where: { id },
      include: { customer: true, cashAccount: true, currency: true, allocations: true },
    });
    if (!v) throw new DomainError(404, 'سند القبض غير موجود');

    const period = await requireOpenPeriod(v.date, tx);
    await requireCashOrBankAccount(v.cashAccountId, tx);
    const arAccId = await getSystemAccountId(SystemAccountKey.AR, tx);
    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(
      v.currencyId,
      Number(v.exchangeRate),
      tx
    );
    const isForeign = !currency.isDefault;
    const voucherAmt = roundMoney(v.amount);

    let allocatedForeignDec = new Prisma.Decimal(0);
    let arCreditBaseDec = new Prisma.Decimal(0);

    for (const a of v.allocations) {
      const inv = await tx.invoiceSales.findUnique({ where: { id: a.salesInvoiceId } });
      if (!inv || inv.status !== 'posted' || inv.paymentType !== 'credit' || inv.customerId !== v.customerId) {
        throw new DomainError(400, `الفاتورة #${inv?.no ?? a.salesInvoiceId} غير صالحة للسداد`);
      }
      const allocAmt = roundMoney(a.allocatedAmount);
      const rem = roundMoney(Number(inv.netAmount) - Number(inv.paidAmount));
      if (allocAmt - rem > 0.01) {
        throw new DomainError(400, `المبلغ المخصص للفاتورة #${inv.no} يتجاوز المتبقي (${rem})`);
      }
      const newPaid = Math.min(Number(inv.netAmount), roundMoney(Number(inv.paidAmount) + allocAmt));
      await tx.invoiceSales.update({
        where: { id: inv.id },
        data: { paidAmount: newPaid },
      });
      const allocDec = dec(allocAmt);
      allocatedForeignDec = allocatedForeignDec.add(allocDec);
      const invRate = Number(inv.exchangeRate) > 0 ? Number(inv.exchangeRate) : 1;
      arCreditBaseDec = arCreditBaseDec.add(allocDec.mul(dec(invRate)));
    }

    const allocatedForeign = allocatedForeignDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber();
    if (allocatedForeign - voucherAmt > 0.01) {
      throw new DomainError(400, 'مجموع التخصيصات يتجاوز قيمة السند');
    }
    const unallocatedForeignDec = dec(voucherAmt).sub(allocatedForeignDec);
    if (unallocatedForeignDec.gt(0)) {
      arCreditBaseDec = arCreditBaseDec.add(unallocatedForeignDec.mul(dec(fxRate)));
    }
    const arCreditBase = arCreditBaseDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber();

    const baseCash = toBaseAmount(voucherAmt, fxRate);
    const fxDiff = roundMoney(baseCash - arCreditBase);

    const jeLines: any[] = [
      {
        accountId: v.cashAccountId,
        debit: baseCash,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRate,
        foreignDebit: isForeign ? voucherAmt : 0,
        foreignCredit: 0,
        customerId: v.customerId,
        note: `تحصيل سند قبض #${v.no}`,
      },
      {
        accountId: arAccId,
        debit: 0,
        credit: arCreditBase,
        currencyId: currency.id,
        exchangeRate: fxRate,
        foreignDebit: 0,
        foreignCredit: isForeign ? voucherAmt : 0,
        customerId: v.customerId,
        note: `تسوية ذمم العميل - سند #${v.no}`,
      },
    ];

    if (fxDiff > 0.005) {
      const fxGainId = await getSystemAccountId(SystemAccountKey.FX_GAIN, tx);
      jeLines.push({
        accountId: fxGainId,
        debit: 0,
        credit: fxDiff,
        customerId: v.customerId,
        note: `ربح فرق عملة - سند قبض #${v.no}`,
      });
    } else if (fxDiff < -0.005) {
      const fxLossId = await getSystemAccountId(SystemAccountKey.FX_LOSS, tx);
      jeLines.push({
        accountId: fxLossId,
        debit: Math.abs(fxDiff),
        credit: 0,
        customerId: v.customerId,
        note: `خسارة فرق عملة - سند قبض #${v.no}`,
      });
    }

    const je = await createBalancedJournalEntry(
      {
        date: v.date,
        description: `قيد سند قبض #${v.no} - ${v.customer.name}`,
        referenceNo: v.referenceNo,
        sourceType: 'RECEIPT_VOUCHER',
        sourceId: v.id,
        branchId: v.branchId,
        userId,
        createdBy: actorName,
        currencyId: currency.id,
        exchangeRate: fxRate,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    await tx.customer.update({
      where: { id: v.customerId },
      data: { currentBalance: { decrement: arCreditBase } },
    });

    await tx.receiptVoucher.update({
      where: { id: v.id },
      data: {
        status: 'posted',
        baseAmount: baseCash,
        financialPeriodId: period.id,
        journalEntryId: je.id,
        postedAt: new Date(),
      },
    });
    await recordAuditLog('ReceiptVoucher', 'POST', userId, { id: v.id }, { status: 'posted', jeId: je.id }, tx);
  });

  const full = await prisma.receiptVoucher.findUniqueOrThrow({
    where: { id },
    include: {
      customer: true,
      cashAccount: true,
      currency: true,
      allocations: { include: { salesInvoice: true } },
    },
  });
  return mapReceiptDto(full);
}

export async function reverseReceiptVoucher(
  id: number,
  input: { date?: string | null; reason?: string | null },
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.receiptVoucher.updateMany({
      where: { id, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.receiptVoucher.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'سند القبض غير موجود');
      throw new DomainError(409, 'يمكن عكس سندات القبض المرحلة فقط');
    }
    const v = await tx.receiptVoucher.findUnique({
      where: { id },
      include: { allocations: true },
    });
    if (!v) throw new DomainError(404, 'سند القبض غير موجود');
    if (!v.journalEntryId) throw new DomainError(400, 'القيد المحاسبي المرتبط غير موجود');

    const origJe = await tx.journalEntry.findUnique({
      where: { id: v.journalEntryId },
      include: { lines: { include: { account: true } } },
    });
    if (!origJe) throw new DomainError(404, 'القيد المحاسبي المرتبط غير موجود');

    const revJe = await createBalancedJournalEntry(
      {
        date: input.date?.trim() || new Date(),
        description: `عكس سند قبض #${v.no}${input.reason ? ` (${input.reason})` : ''}`,
        referenceNo: v.referenceNo,
        sourceType: 'REVERSAL',
        sourceId: origJe.id,
        branchId: v.branchId,
        userId,
        createdBy: actorName,
        currencyId: v.currencyId,
        exchangeRate: Number(v.exchangeRate),
        reversalOfId: origJe.id,
        lines: origJe.lines.map((l) => ({
          accountId: l.accountId,
          debit: Number(l.credit),
          credit: Number(l.debit),
          currencyId: l.currencyId,
          exchangeRate: Number(l.exchangeRate ?? 1),
          foreignDebit: Number(l.foreignCredit ?? 0),
          foreignCredit: Number(l.foreignDebit ?? 0),
          customerId: l.customerId,
          supplierId: l.supplierId,
          branchId: l.branchId ?? v.branchId,
          note: `عكس: ${l.note ?? ''}`.trim(),
        })),
      },
      tx
    );

    await tx.journalEntry.update({
      where: { id: origJe.id },
      data: { status: 'reversed', reversedById: revJe.id },
    });

    for (const a of v.allocations) {
      const inv = await tx.invoiceSales.findUnique({ where: { id: a.salesInvoiceId } });
      if (inv) {
        const reverted = Math.max(0, roundMoney(Number(inv.paidAmount) - Number(a.allocatedAmount)));
        await tx.invoiceSales.update({
          where: { id: inv.id },
          data: { paidAmount: reverted },
        });
      }
    }

    const arCreditSum = roundMoney(
      origJe.lines
        .filter((l) => l.account.code === '1103')
        .reduce((s, l) => s + Number(l.credit), 0)
    );
    const revertBal = arCreditSum > 0 ? arCreditSum : roundMoney(v.baseAmount);
    await tx.customer.update({
      where: { id: v.customerId },
      data: { currentBalance: { increment: revertBal } },
    });

    await tx.receiptVoucher.update({
      where: { id: v.id },
      data: { status: 'reversed', reversalJournalEntryId: revJe.id },
    });
    await recordAuditLog('ReceiptVoucher', 'REVERSE', userId, { id: v.id }, { status: 'reversed', revJeId: revJe.id }, tx);
  });

  const full = await prisma.receiptVoucher.findUniqueOrThrow({
    where: { id },
    include: {
      customer: true,
      cashAccount: true,
      currency: true,
      allocations: { include: { salesInvoice: true } },
    },
  });
  return mapReceiptDto(full);
}

// ==================== PAYMENT VOUCHERS ====================

function mapPaymentDto(v: any) {
  return {
    id: v.id,
    no: v.no,
    date: formatDateIso(v.date),
    voucherType: v.voucherType,
    supplierId: v.supplierId ?? null,
    supplierName: v.supplier?.name ?? '',
    payeeName: v.payeeName ?? null,
    cashAccountId: v.cashAccountId,
    cashAccountName: v.cashAccount?.name ?? '',
    targetAccountId: v.targetAccountId ?? null,
    targetAccountName: v.targetAccount?.name ?? '',
    expenseId: v.expenseId ?? null,
    paymentMethod: v.paymentMethod,
    currencyId: v.currencyId,
    currencyCode: v.currency?.code ?? 'SAR',
    exchangeRate: Number(v.exchangeRate ?? 1),
    amount: roundMoney(v.amount),
    baseAmount: roundMoney(v.baseAmount),
    isAdvance: v.isAdvance,
    referenceNo: v.referenceNo ?? null,
    note: v.note ?? null,
    status: v.status,
    branchId: v.branchId ?? 1,
    financialPeriodId: v.financialPeriodId ?? null,
    journalEntryId: v.journalEntryId ?? null,
    reversalJournalEntryId: v.reversalJournalEntryId ?? null,
    createdBy: v.createdBy ?? null,
    postedAt: v.postedAt ? v.postedAt.toISOString() : null,
    allocations: (v.allocations ?? []).map((a: any) => {
      const inv = a.purchaseInvoice;
      const net = inv ? roundMoney(inv.netAmount) : 0;
      const paid = inv ? roundMoney(inv.paidAmount) : 0;
      return {
        invoiceId: a.purchaseInvoiceId,
        invoiceNo: inv?.invoiceNo ?? 0,
        invoiceDate: inv?.date ? formatDateIso(inv.date) : '',
        invoiceNetAmount: net,
        invoicePaidAmount: paid,
        invoiceRemainingAmount: Math.max(0, roundMoney(net - paid)),
        allocatedAmount: roundMoney(a.allocatedAmount),
        allocatedBaseAmount: roundMoney(a.allocatedBaseAmount),
      };
    }),
  };
}

export async function getPaymentVouchers(branchId?: number | null) {
  const list = await prisma.paymentVoucher.findMany({
    where: branchId ? { branchId } : {},
    include: {
      supplier: true,
      cashAccount: true,
      targetAccount: true,
      currency: true,
      allocations: { include: { purchaseInvoice: true } },
    },
    orderBy: { id: 'desc' },
  });
  return list.map(mapPaymentDto);
}

export async function savePaymentVoucher(
  id: number | null,
  input: any,
  userId?: number | null,
  actorName?: string | null
) {
  const savedId = await prisma.$transaction(async (tx) => {
    if (id && id > 0) {
      const existing = await tx.paymentVoucher.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'سند الصرف غير موجود');
      if (existing.status !== 'draft') throw new DomainError(400, 'لا يمكن تعديل سند صرف مرحل أو معكوس');
    }

    const dt = toUtcDateOnly(input.date);
    await requireCashOrBankAccount(input.cashAccountId, tx);
    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(
      input.currencyId,
      input.exchangeRate,
      tx
    );
    const amount = roundMoney(input.amount, currency.decimal);
    const baseAmount = toBaseAmount(amount, fxRate);

    let resolvedTargetAccountId: number | null = null;
    if (input.voucherType === 'SUPPLIER') {
      if (!input.supplierId) throw new DomainError(400, 'يجب اختيار المورد');
      const sup = await tx.supplier.findUnique({ where: { id: input.supplierId } });
      if (!sup) throw new DomainError(404, 'المورد غير موجود');
      resolvedTargetAccountId = await getSystemAccountId(SystemAccountKey.AP, tx);

      const allocTotal = roundMoney(
        (input.allocations ?? []).reduce((s: number, a: any) => s + Number(a.allocatedAmount), 0)
      );
      if (allocTotal - amount > 0.01) {
        throw new DomainError(400, 'مجموع التخصيص يتجاوز قيمة سند الصرف');
      }
      for (const a of input.allocations ?? []) {
        const inv = await tx.invoicePurchase.findUnique({ where: { id: a.invoiceId } });
        if (!inv || inv.supplierId !== sup.id || inv.status !== 'posted' || inv.paymentType !== 'credit') {
          throw new DomainError(400, `فاتورة المشتريات #${inv?.invoiceNo ?? a.invoiceId} غير مؤهلة للسداد`);
        }
        const rem = roundMoney(Number(inv.netAmount) - Number(inv.paidAmount));
        if (a.allocatedAmount - rem > 0.01) {
          throw new DomainError(400, `المبلغ المخصص يتجاوز المتبقي على الفاتورة #${inv.invoiceNo}`);
        }
      }
    } else if (input.expenseId) {
      const exp = await tx.expense.findUnique({ where: { id: input.expenseId } });
      if (!exp || exp.status !== 'posted' || exp.paymentMode !== 'UNPAID') {
        throw new DomainError(400, 'يمكن ربط السند فقط بمصروف آجل مرحل غير مسدد');
      }
      const alreadyPaid = await tx.paymentVoucher.findFirst({
        where: { expenseId: exp.id, status: 'posted', ...(id ? { id: { not: id } } : {}) },
      });
      if (alreadyPaid) {
        throw new DomainError(400, 'تم سداد هذا المصروف مسبقاً ولا يمكن تكرار صرفه');
      }
      resolvedTargetAccountId = await getSystemAccountId(SystemAccountKey.ACCRUED_EXPENSES, tx);
    } else {
      if (!input.targetAccountId) {
        throw new DomainError(400, 'يجب اختيار الحساب المقابل (حساب المصروف أو الحساب المدين)');
      }
      const tAcc = await tx.account.findUnique({ where: { id: input.targetAccountId } });
      if (!tAcc || !tAcc.isLeaf || !tAcc.isActive) {
        throw new DomainError(400, 'الحساب المقابل غير موجود أو غير نشط');
      }
      if (input.voucherType === 'EXPENSE' && tAcc.type !== AccountType.EXPENSE) {
        throw new DomainError(400, 'يجب اختيار حساب من فئة المصاريف');
      }
      resolvedTargetAccountId = tAcc.id;
    }

    const period = await findFinancialPeriodForDate(dt, tx);
    const no =
      id && id > 0
        ? (await tx.paymentVoucher.findUnique({ where: { id } }))?.no ??
          (await nextSequence('payment_voucher', tx))
        : input.no > 0
        ? input.no
        : await nextSequence('payment_voucher', tx);

    const allocRows =
      input.voucherType === 'SUPPLIER'
        ? (input.allocations ?? []).map((a: any) => ({
            purchaseInvoiceId: a.invoiceId,
            allocatedAmount: roundMoney(a.allocatedAmount),
            allocatedBaseAmount: toBaseAmount(a.allocatedAmount, fxRate),
          }))
        : [];

    if (id && id > 0) {
      await tx.paymentVoucherAllocation.deleteMany({ where: { voucherId: id } });
      await tx.paymentVoucher.update({
        where: { id },
        data: {
          no,
          date: dt,
          voucherType: input.voucherType,
          supplierId: input.voucherType === 'SUPPLIER' ? input.supplierId : null,
          payeeName: input.payeeName ?? null,
          cashAccountId: input.cashAccountId,
          targetAccountId: resolvedTargetAccountId,
          expenseId: input.voucherType !== 'SUPPLIER' ? input.expenseId ?? null : null,
          paymentMethod: input.paymentMethod,
          currencyId: currency.id,
          exchangeRate: fxRate,
          amount,
          baseAmount,
          isAdvance:
            Boolean(input.isAdvance) || (input.voucherType === 'SUPPLIER' && allocRows.length === 0),
          referenceNo: input.referenceNo ?? null,
          note: input.note ?? null,
          financialPeriodId: period?.id ?? null,
          allocations: { create: allocRows },
        },
      });
      await recordAuditLog('PaymentVoucher', 'UPDATE', userId, null, { id, no }, tx);
      return id;
    } else {
      const created = await tx.paymentVoucher.create({
        data: {
          no,
          date: dt,
          voucherType: input.voucherType,
          supplierId: input.voucherType === 'SUPPLIER' ? input.supplierId : null,
          payeeName: input.payeeName ?? null,
          cashAccountId: input.cashAccountId,
          targetAccountId: resolvedTargetAccountId,
          expenseId: input.voucherType !== 'SUPPLIER' ? input.expenseId ?? null : null,
          paymentMethod: input.paymentMethod,
          currencyId: currency.id,
          exchangeRate: fxRate,
          amount,
          baseAmount,
          isAdvance:
            Boolean(input.isAdvance) || (input.voucherType === 'SUPPLIER' && allocRows.length === 0),
          referenceNo: input.referenceNo ?? null,
          note: input.note ?? null,
          status: 'draft',
          branchId: input.branchId ?? 1,
          financialPeriodId: period?.id ?? null,
          createdBy: actorName ?? null,
          allocations: { create: allocRows },
        },
      });
      await recordAuditLog('PaymentVoucher', 'CREATE', userId, null, { id: created.id, no }, tx);
      return created.id;
    }
  });

  const full = await prisma.paymentVoucher.findUniqueOrThrow({
    where: { id: savedId },
    include: {
      supplier: true,
      cashAccount: true,
      targetAccount: true,
      currency: true,
      allocations: { include: { purchaseInvoice: true } },
    },
  });
  return mapPaymentDto(full);
}

export async function deletePaymentVoucher(id: number, userId?: number | null) {
  await prisma.$transaction(async (tx) => {
    const v = await tx.paymentVoucher.findUnique({ where: { id } });
    if (!v) throw new DomainError(404, 'سند الصرف غير موجود');
    if (v.status !== 'draft') throw new DomainError(400, 'لا يمكن حذف سند صرف مرحل أو معكوس');
    await tx.paymentVoucher.delete({ where: { id } });
    await recordAuditLog('PaymentVoucher', 'DELETE', userId, v, null, tx);
  });
}

export async function postPaymentVoucher(
  id: number,
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.paymentVoucher.updateMany({
      where: { id, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.paymentVoucher.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'سند الصرف غير موجود');
      throw new DomainError(409, 'سند الصرف مرحل أو معكوس أو قيد المعالجة مسبقاً');
    }
    const v = await tx.paymentVoucher.findUnique({
      where: { id },
      include: { supplier: true, targetAccount: true, currency: true, allocations: true },
    });
    if (!v) throw new DomainError(404, 'سند الصرف غير موجود');

    const period = await requireOpenPeriod(v.date, tx);
    await requireCashOrBankAccount(v.cashAccountId, tx);
    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(
      v.currencyId,
      Number(v.exchangeRate),
      tx
    );
    const isForeign = !currency.isDefault;
    const voucherAmt = roundMoney(v.amount);
    const baseCash = toBaseAmount(voucherAmt, fxRate);

    const jeLines: any[] = [];

    if (v.voucherType === 'SUPPLIER') {
      if (!v.supplierId) throw new DomainError(400, 'المورد غير محدد');
      const apAccId = await getSystemAccountId(SystemAccountKey.AP, tx);
      let allocForeignDec = new Prisma.Decimal(0);
      let apDebitBaseDec = new Prisma.Decimal(0);

      for (const a of v.allocations) {
        const inv = await tx.invoicePurchase.findUnique({ where: { id: a.purchaseInvoiceId } });
        if (!inv || inv.status !== 'posted' || inv.paymentType !== 'credit' || inv.supplierId !== v.supplierId) {
          throw new DomainError(400, `فاتورة المشتريات غير مؤهلة للسداد`);
        }
        const allocAmt = roundMoney(a.allocatedAmount);
        const rem = roundMoney(Number(inv.netAmount) - Number(inv.paidAmount));
        if (allocAmt - rem > 0.01) {
          throw new DomainError(400, `المبلغ المخصص يتجاوز المتبقي على الفاتورة #${inv.invoiceNo}`);
        }
        const newPaid = Math.min(Number(inv.netAmount), roundMoney(Number(inv.paidAmount) + allocAmt));
        await tx.invoicePurchase.update({
          where: { id: inv.id },
          data: { paidAmount: newPaid },
        });
        const allocDec = dec(allocAmt);
        allocForeignDec = allocForeignDec.add(allocDec);
        const invRate = Number(inv.exchangeRate) > 0 ? Number(inv.exchangeRate) : 1;
        apDebitBaseDec = apDebitBaseDec.add(allocDec.mul(dec(invRate)));
      }

      const allocForeign = allocForeignDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber();
      if (allocForeign - voucherAmt > 0.01) {
        throw new DomainError(400, 'مجموع التخصيصات يتجاوز قيمة السند');
      }
      const unallocatedDec = dec(voucherAmt).sub(allocForeignDec);
      if (unallocatedDec.gt(0)) {
        apDebitBaseDec = apDebitBaseDec.add(unallocatedDec.mul(dec(fxRate)));
      }
      const apDebitBase = apDebitBaseDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber();

      jeLines.push(
        {
          accountId: apAccId,
          debit: apDebitBase,
          credit: 0,
          currencyId: currency.id,
          exchangeRate: fxRate,
          foreignDebit: isForeign ? voucherAmt : 0,
          foreignCredit: 0,
          supplierId: v.supplierId,
          note: `سداد ذمم المورد - سند #${v.no}`,
        },
        {
          accountId: v.cashAccountId,
          debit: 0,
          credit: baseCash,
          currencyId: currency.id,
          exchangeRate: fxRate,
          foreignDebit: 0,
          foreignCredit: isForeign ? voucherAmt : 0,
          supplierId: v.supplierId,
          note: `صرف نقدي/بنكي - سند #${v.no}`,
        }
      );

      const fxDiff = roundMoney(apDebitBase - baseCash);
      if (fxDiff > 0.005) {
        const fxGainId = await getSystemAccountId(SystemAccountKey.FX_GAIN, tx);
        jeLines.push({
          accountId: fxGainId,
          debit: 0,
          credit: fxDiff,
          supplierId: v.supplierId,
          note: `ربح فرق عملة - سند صرف #${v.no}`,
        });
      } else if (fxDiff < -0.005) {
        const fxLossId = await getSystemAccountId(SystemAccountKey.FX_LOSS, tx);
        jeLines.push({
          accountId: fxLossId,
          debit: Math.abs(fxDiff),
          credit: 0,
          supplierId: v.supplierId,
          note: `خسارة فرق عملة - سند صرف #${v.no}`,
        });
      }

      await tx.supplier.update({
        where: { id: v.supplierId },
        data: { currentBalance: { decrement: apDebitBase } },
      });
    } else {
      if (v.expenseId) {
        const alreadyPaid = await tx.paymentVoucher.findFirst({
          where: { expenseId: v.expenseId, status: 'posted', id: { not: v.id } },
        });
        if (alreadyPaid) throw new DomainError(400, 'المصروف مسدد مسبقاً بسند صرف آخر');
      }
      if (!v.targetAccountId) throw new DomainError(400, 'الحساب المقابل غير موجود');
      jeLines.push(
        {
          accountId: v.targetAccountId,
          debit: baseCash,
          credit: 0,
          currencyId: currency.id,
          exchangeRate: fxRate,
          foreignDebit: isForeign ? voucherAmt : 0,
          foreignCredit: 0,
          note: v.note ?? `سند صرف #${v.no}`,
        },
        {
          accountId: v.cashAccountId,
          debit: 0,
          credit: baseCash,
          currencyId: currency.id,
          exchangeRate: fxRate,
          foreignDebit: 0,
          foreignCredit: isForeign ? voucherAmt : 0,
          note: `صرف نقدي/بنكي - سند #${v.no}`,
        }
      );
    }

    const je = await createBalancedJournalEntry(
      {
        date: v.date,
        description: `قيد سند صرف #${v.no} (${v.voucherType})`,
        referenceNo: v.referenceNo,
        sourceType: 'PAYMENT_VOUCHER',
        sourceId: v.id,
        branchId: v.branchId,
        userId,
        createdBy: actorName,
        currencyId: currency.id,
        exchangeRate: fxRate,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    await tx.paymentVoucher.update({
      where: { id: v.id },
      data: {
        status: 'posted',
        baseAmount: baseCash,
        financialPeriodId: period.id,
        journalEntryId: je.id,
        postedAt: new Date(),
      },
    });
    await recordAuditLog('PaymentVoucher', 'POST', userId, { id: v.id }, { status: 'posted', jeId: je.id }, tx);
  });

  const full = await prisma.paymentVoucher.findUniqueOrThrow({
    where: { id },
    include: {
      supplier: true,
      cashAccount: true,
      targetAccount: true,
      currency: true,
      allocations: { include: { purchaseInvoice: true } },
    },
  });
  return mapPaymentDto(full);
}

export async function reversePaymentVoucher(
  id: number,
  input: { date?: string | null; reason?: string | null },
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.paymentVoucher.updateMany({
      where: { id, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.paymentVoucher.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'سند الصرف غير موجود');
      throw new DomainError(409, 'يمكن عكس سندات الصرف المرحلة فقط');
    }
    const v = await tx.paymentVoucher.findUnique({
      where: { id },
      include: { allocations: true },
    });
    if (!v) throw new DomainError(404, 'سند الصرف غير موجود');
    if (!v.journalEntryId) throw new DomainError(400, 'القيد المحاسبي المرتبط غير موجود');

    const origJe = await tx.journalEntry.findUnique({
      where: { id: v.journalEntryId },
      include: { lines: { include: { account: true } } },
    });
    if (!origJe) throw new DomainError(404, 'القيد المحاسبي المرتبط غير موجود');

    const revJe = await createBalancedJournalEntry(
      {
        date: input.date?.trim() || new Date(),
        description: `عكس سند صرف #${v.no}${input.reason ? ` (${input.reason})` : ''}`,
        referenceNo: v.referenceNo,
        sourceType: 'REVERSAL',
        sourceId: origJe.id,
        branchId: v.branchId,
        userId,
        createdBy: actorName,
        currencyId: v.currencyId,
        exchangeRate: Number(v.exchangeRate),
        reversalOfId: origJe.id,
        lines: origJe.lines.map((l) => ({
          accountId: l.accountId,
          debit: Number(l.credit),
          credit: Number(l.debit),
          currencyId: l.currencyId,
          exchangeRate: Number(l.exchangeRate ?? 1),
          foreignDebit: Number(l.foreignCredit ?? 0),
          foreignCredit: Number(l.foreignDebit ?? 0),
          customerId: l.customerId,
          supplierId: l.supplierId,
          branchId: l.branchId ?? v.branchId,
          note: `عكس: ${l.note ?? ''}`.trim(),
        })),
      },
      tx
    );

    await tx.journalEntry.update({
      where: { id: origJe.id },
      data: { status: 'reversed', reversedById: revJe.id },
    });

    if (v.voucherType === 'SUPPLIER' && v.supplierId) {
      for (const a of v.allocations) {
        const inv = await tx.invoicePurchase.findUnique({ where: { id: a.purchaseInvoiceId } });
        if (inv) {
          const reverted = Math.max(0, roundMoney(Number(inv.paidAmount) - Number(a.allocatedAmount)));
          await tx.invoicePurchase.update({
            where: { id: inv.id },
            data: { paidAmount: reverted },
          });
        }
      }
      const apDebitSum = roundMoney(
        origJe.lines
          .filter((l) => l.account.code === '2101')
          .reduce((s, l) => s + Number(l.debit), 0)
      );
      const revertBal = apDebitSum > 0 ? apDebitSum : roundMoney(v.baseAmount);
      await tx.supplier.update({
        where: { id: v.supplierId },
        data: { currentBalance: { increment: revertBal } },
      });
    }

    await tx.paymentVoucher.update({
      where: { id: v.id },
      data: { status: 'reversed', reversalJournalEntryId: revJe.id },
    });
    await recordAuditLog('PaymentVoucher', 'REVERSE', userId, { id: v.id }, { status: 'reversed', revJeId: revJe.id }, tx);
  });

  const full = await prisma.paymentVoucher.findUniqueOrThrow({
    where: { id },
    include: {
      supplier: true,
      cashAccount: true,
      targetAccount: true,
      currency: true,
      allocations: { include: { purchaseInvoice: true } },
    },
  });
  return mapPaymentDto(full);
}

// ==================== EXPENSES ====================

function mapExpenseDto(e: any) {
  return {
    id: e.id,
    no: e.no,
    date: formatDateIso(e.date),
    expenseAccountId: e.expenseAccountId,
    expenseAccountName: e.expenseAccount?.name ?? '',
    categoryName: e.categoryName || e.expenseAccount?.name || '',
    payeeName: e.payeeName ?? null,
    paymentMode: e.paymentMode,
    cashAccountId: e.cashAccountId ?? null,
    cashAccountName: e.cashAccount?.name ?? '',
    currencyId: e.currencyId,
    currencyCode: e.currency?.code ?? 'SAR',
    exchangeRate: Number(e.exchangeRate ?? 1),
    amount: roundMoney(e.amount),
    taxConfigId: e.taxConfigId ?? null,
    taxCode: e.taxCode ?? 'ZERO',
    taxRate: Number(e.taxRate ?? 0),
    isTaxInclusive: Boolean(e.isTaxInclusive),
    isTaxExempt: Boolean(e.isTaxExempt),
    taxAmount: roundMoney(e.taxAmount),
    netAmount: roundMoney(e.netAmount),
    baseNetAmount: roundMoney(e.baseNetAmount),
    referenceNo: e.referenceNo ?? null,
    note: e.note ?? null,
    status: e.status,
    branchId: e.branchId ?? 1,
    financialPeriodId: e.financialPeriodId ?? null,
    journalEntryId: e.journalEntryId ?? null,
    reversalJournalEntryId: e.reversalJournalEntryId ?? null,
    createdBy: e.createdBy ?? null,
    postedAt: e.postedAt ? e.postedAt.toISOString() : null,
  };
}

export async function getExpenses(branchId?: number | null) {
  const list = await prisma.expense.findMany({
    where: branchId ? { branchId } : {},
    include: { expenseAccount: true, cashAccount: true, currency: true },
    orderBy: { id: 'desc' },
  });
  return list.map(mapExpenseDto);
}

export async function saveExpense(
  id: number | null,
  input: any,
  userId?: number | null,
  actorName?: string | null
) {
  const { computeAmountTax, resolveHeaderTaxProfile } = await import('./taxPhase4Service');
  const savedId = await prisma.$transaction(async (tx) => {
    if (id && id > 0) {
      const existing = await tx.expense.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'المصروف غير موجود');
      if (existing.status !== 'draft') throw new DomainError(400, 'لا يمكن تعديل مصروف مرحل أو معكوس');
    }

    const dt = toUtcDateOnly(input.date);
    const dateStr = formatDateIso(dt);
    const expAcc = await tx.account.findUnique({ where: { id: input.expenseAccountId } });
    if (!expAcc || !expAcc.isLeaf || !expAcc.isActive || expAcc.type !== AccountType.EXPENSE) {
      throw new DomainError(400, 'حساب المصروف غير نشط أو غير صالح');
    }
    if (input.paymentMode === 'PAID') {
      if (!input.cashAccountId) throw new DomainError(400, 'يجب اختيار حساب الصندوق أو البنك');
      await requireCashOrBankAccount(input.cashAccountId, tx);
    }

    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(
      input.currencyId,
      input.exchangeRate,
      tx
    );

    const hasConfigOrRate =
      Boolean(input.taxConfigId) ||
      (input.taxRate !== undefined && input.taxRate !== null) ||
      Boolean(input.isTaxExempt);

    let taxConfigId: number | null = null;
    let taxCode = 'ZERO';
    let taxRate = 0;
    let isTaxInclusive = Boolean(input.isTaxInclusive);
    let isTaxExempt = Boolean(input.isTaxExempt);
    let amt = roundMoney(input.amount, currency.decimal);
    let tax = roundMoney(input.taxAmount ?? 0, currency.decimal);
    let net = roundMoney(amt + tax, currency.decimal);

    if (hasConfigOrRate) {
      const profile = await resolveHeaderTaxProfile(
        {
          documentDate: dateStr,
          taxConfigId: input.taxConfigId ?? null,
          taxRate: input.taxRate ?? null,
          isTaxInclusive: input.isTaxInclusive ?? false,
          isTaxExempt: input.isTaxExempt ?? false,
          defaultZeroIfUnconfigured: true,
        },
        tx
      );
      taxConfigId = profile.taxConfigId;
      taxCode = profile.code;
      taxRate = profile.rate;
      isTaxInclusive = profile.isInclusive;
      isTaxExempt = profile.isExempt;
      const calc = computeAmountTax(
        Number(input.amount),
        profile.rate,
        profile.isInclusive,
        profile.isExempt,
        profile.taxType,
        currency.decimal
      );
      amt = calc.taxableAmount;
      tax = calc.taxAmount;
      net = calc.netAmount;
    } else if (tax > 0 && amt > 0) {
      taxRate = Math.min(1, roundMoney(tax / amt, 6));
      taxCode = 'CUSTOM';
    }

    const baseNet = toBaseAmount(net, fxRate);
    const period = await findFinancialPeriodForDate(dt, tx);
    const no =
      id && id > 0
        ? (await tx.expense.findUnique({ where: { id } }))?.no ?? (await nextSequence('expense', tx))
        : input.no > 0
        ? input.no
        : await nextSequence('expense', tx);

    const commonData = {
      no,
      date: dt,
      expenseAccountId: expAcc.id,
      categoryName: (input.categoryName ?? '').trim() || expAcc.name,
      payeeName: input.payeeName ?? null,
      paymentMode: input.paymentMode,
      cashAccountId: input.paymentMode === 'PAID' ? input.cashAccountId : null,
      currencyId: currency.id,
      exchangeRate: fxRate,
      amount: amt,
      taxConfigId,
      taxCode,
      taxRate,
      isTaxInclusive,
      isTaxExempt,
      taxAmount: tax,
      netAmount: net,
      baseNetAmount: baseNet,
      referenceNo: input.referenceNo ?? null,
      note: input.note ?? null,
      financialPeriodId: period?.id ?? null,
    };

    if (id && id > 0) {
      await tx.expense.update({
        where: { id },
        data: commonData,
      });
      await recordAuditLog('Expense', 'UPDATE', userId, null, { id, no }, tx);
      return id;
    } else {
      const created = await tx.expense.create({
        data: {
          ...commonData,
          status: 'draft',
          branchId: input.branchId ?? 1,
          createdBy: actorName ?? null,
        },
      });
      await recordAuditLog('Expense', 'CREATE', userId, null, { id: created.id, no }, tx);
      return created.id;
    }
  });

  const full = await prisma.expense.findUniqueOrThrow({
    where: { id: savedId },
    include: { expenseAccount: true, cashAccount: true, currency: true },
  });
  return mapExpenseDto(full);
}

export async function deleteExpense(id: number, userId?: number | null) {
  await prisma.$transaction(async (tx) => {
    const e = await tx.expense.findUnique({ where: { id } });
    if (!e) throw new DomainError(404, 'المصروف غير موجود');
    if (e.status !== 'draft') throw new DomainError(400, 'لا يمكن حذف مصروف مرحل أو معكوس');
    await tx.expense.delete({ where: { id } });
    await recordAuditLog('Expense', 'DELETE', userId, e, null, tx);
  });
}

export async function postExpense(
  id: number,
  userId?: number | null,
  actorName?: string | null
) {
  const { resolveTaxAccountId } = await import('./taxPhase4Service');
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.expense.updateMany({
      where: { id, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.expense.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'المصروف غير موجود');
      throw new DomainError(409, 'تم ترحيل هذا المصروف أو هو قيد المعالجة مسبقاً');
    }
    const e = await tx.expense.findUnique({
      where: { id },
      include: { expenseAccount: true, currency: true },
    });
    if (!e) throw new DomainError(404, 'المصروف غير موجود');
    if (e.journalEntryId) {
      throw new DomainError(409, 'تم ترحيل هذا المصروف مسبقاً ولا يمكن تكرار الترحيل');
    }
    const period = await requireOpenPeriod(e.date, tx);
    if (!e.expenseAccount.isLeaf || !e.expenseAccount.isActive || e.expenseAccount.type !== AccountType.EXPENSE) {
      throw new DomainError(400, 'حساب المصروف غير نشط أو غير صالح');
    }

    const creditAccountId =
      e.paymentMode === 'PAID'
        ? (await requireCashOrBankAccount(e.cashAccountId!, tx)).id
        : await getSystemAccountId(SystemAccountKey.ACCRUED_EXPENSES, tx);

    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(
      e.currencyId,
      Number(e.exchangeRate),
      tx
    );
    const isForeign = !currency.isDefault;

    const baseNet = toBaseAmount(e.netAmount, fxRate);
    const baseTax = toBaseAmount(e.taxAmount, fxRate);
    let baseExp = toBaseAmount(e.amount, fxRate);
    const diff = roundMoney(baseNet - (baseExp + baseTax));
    if (diff !== 0) baseExp = roundMoney(baseExp + diff);

    const jeLines: any[] = [
      {
        accountId: e.expenseAccountId,
        debit: baseExp,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRate,
        foreignDebit: isForeign ? roundMoney(e.amount) : 0,
        foreignCredit: 0,
        note: e.note ?? e.expenseAccount.name,
      },
      {
        accountId: creditAccountId,
        debit: 0,
        credit: baseNet,
        currencyId: currency.id,
        exchangeRate: fxRate,
        foreignDebit: 0,
        foreignCredit: isForeign ? roundMoney(e.netAmount) : 0,
        note: e.paymentMode === 'PAID' ? `دفع مصروف #${e.no}` : `مصروف مستحق #${e.no}`,
      },
    ];
    if (baseTax > 0) {
      const taxInId = await resolveTaxAccountId(e.taxConfigId, false, tx);
      jeLines.push({
        accountId: taxInId,
        debit: baseTax,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRate,
        foreignDebit: isForeign ? roundMoney(e.taxAmount) : 0,
        foreignCredit: 0,
        note: `ضريبة مدخلات مصروف #${e.no} (${e.taxCode || ''})`.trim(),
      });
    }

    const je = await createBalancedJournalEntry(
      {
        date: e.date,
        description: `قيد مصروف #${e.no}: ${e.expenseAccount.name}${e.payeeName ? ` - ${e.payeeName}` : ''}`,
        referenceNo: e.referenceNo,
        sourceType: 'EXPENSE',
        sourceId: e.id,
        branchId: e.branchId,
        userId,
        createdBy: actorName,
        currencyId: currency.id,
        exchangeRate: fxRate,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    await tx.expense.update({
      where: { id: e.id },
      data: {
        status: 'posted',
        baseNetAmount: baseNet,
        financialPeriodId: period.id,
        journalEntryId: je.id,
        postedAt: new Date(),
      },
    });
    await recordAuditLog('Expense', 'POST', userId, { id: e.id }, { status: 'posted', jeId: je.id }, tx);
  });

  const full = await prisma.expense.findUniqueOrThrow({
    where: { id },
    include: { expenseAccount: true, cashAccount: true, currency: true },
  });
  return mapExpenseDto(full);
}

export async function reverseExpense(
  id: number,
  input: { date?: string | null; reason?: string | null },
  userId?: number | null,
  actorName?: string | null
) {
  await prisma.$transaction(async (tx) => {
    const claimed = await tx.expense.updateMany({
      where: { id, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.expense.findUnique({ where: { id }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'المصروف غير موجود');
      throw new DomainError(409, 'يمكن عكس المصاريف المرحلة فقط');
    }
    const e = await tx.expense.findUnique({ where: { id } });
    if (!e) throw new DomainError(404, 'المصروف غير موجود');

    const settledVoucher = await tx.paymentVoucher.findFirst({
      where: { expenseId: e.id, status: 'posted' },
    });
    if (settledVoucher) {
      throw new DomainError(400, 'يوجد سند صرف مرحل مرتبط بهذا المصروف؛ يرجى عكس سند الصرف أولاً');
    }
    if (!e.journalEntryId) throw new DomainError(400, 'القيد المحاسبي المرتبط غير موجود');

    const origJe = await tx.journalEntry.findUnique({
      where: { id: e.journalEntryId },
      include: { lines: true },
    });
    if (!origJe) throw new DomainError(404, 'القيد المحاسبي المرتبط غير موجود');

    const revJe = await createBalancedJournalEntry(
      {
        date: input.date?.trim() || new Date(),
        description: `عكس مصروف #${e.no}${input.reason ? ` (${input.reason})` : ''}`,
        referenceNo: e.referenceNo,
        sourceType: 'REVERSAL',
        sourceId: origJe.id,
        branchId: e.branchId,
        userId,
        createdBy: actorName,
        currencyId: e.currencyId,
        exchangeRate: Number(e.exchangeRate),
        reversalOfId: origJe.id,
        lines: origJe.lines.map((l) => ({
          accountId: l.accountId,
          debit: Number(l.credit),
          credit: Number(l.debit),
          currencyId: l.currencyId,
          exchangeRate: Number(l.exchangeRate ?? 1),
          foreignDebit: Number(l.foreignCredit ?? 0),
          foreignCredit: Number(l.foreignDebit ?? 0),
          branchId: l.branchId ?? e.branchId,
          note: `عكس: ${l.note ?? ''}`.trim(),
        })),
      },
      tx
    );

    await tx.journalEntry.update({
      where: { id: origJe.id },
      data: { status: 'reversed', reversedById: revJe.id },
    });
    await tx.expense.update({
      where: { id: e.id },
      data: { status: 'reversed', reversalJournalEntryId: revJe.id },
    });
    await recordAuditLog('Expense', 'REVERSE', userId, { id: e.id }, { status: 'reversed', revJeId: revJe.id }, tx);
  });

  const full = await prisma.expense.findUniqueOrThrow({
    where: { id },
    include: { expenseAccount: true, cashAccount: true, currency: true },
  });
  return mapExpenseDto(full);
}
