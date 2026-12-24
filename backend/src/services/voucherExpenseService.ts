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
  resolveDecInput,
  roundMoney,
  toBaseAmount,
  toBaseDec,
  toUtcDateOnly,
} from './accountingService';
import { formatExactDec, resolveRequiredBranchId } from './branchResolution';
import {
  computeInvoiceBalanceDec,
  getPostedPurchaseReturnCreditForInvoice,
  getPostedSalesReturnCreditForInvoice,
  loadPostedPurchaseReturnCreditMap,
  loadPostedSalesReturnCreditMap,
} from './invoiceBalanceService';

async function requireCashOrBankAccount(accountId: number, db: DbClient) {
  const acc = await db.account.findUnique({ where: { id: accountId } });
  if (!acc) throw new DomainError(404, 'حساب الصندوق أو البنك غير موجود');
  if (!acc.isLeaf || !acc.isActive || acc.type !== AccountType.ASSET) {
    throw new DomainError(400, `الحساب (${acc.code} - ${acc.name}) غير صالح كحساب نقدي أو بنكي نشط`);
  }
  return acc;
}

// ==================== CUSTOMER RECEIPT VOUCHERS ====================

function mapReceiptDto(
  v: any,
  salesReturnCreditMap?: Map<number, Prisma.Decimal>
) {
  const scale = Math.max(0, Math.min(6, Number(v.currency?.decimal ?? 2)));
  const fxDec = dec(v.exchangeRate ?? 1);
  const amtDec = dec(v.amount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseDec = dec(v.baseAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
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
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    amount: amtDec.toNumber(),
    amountDecimal: amtDec.toFixed(scale),
    baseAmount: baseDec.toNumber(),
    baseAmountDecimal: baseDec.toFixed(2),
    isAdvance: v.isAdvance,
    referenceNo: v.referenceNo ?? null,
    note: v.note ?? null,
    status: v.status,
    branchId: v.branchId ?? null,
    financialPeriodId: v.financialPeriodId ?? null,
    journalEntryId: v.journalEntryId ?? null,
    reversalJournalEntryId: v.reversalJournalEntryId ?? null,
    createdBy: v.createdBy ?? null,
    postedAt: v.postedAt ? v.postedAt.toISOString() : null,
    allocations: (v.allocations ?? []).map((a: any) => {
      const inv = a.salesInvoice;
      const invScale =
        inv?.currency?.decimal !== undefined && inv?.currency?.decimal !== null
          ? Math.max(0, Math.min(6, Number(inv.currency.decimal)))
          : scale;
      const netDec = inv ? dec(inv.netAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP) : new Prisma.Decimal(0);
      const paidDec = inv ? dec(inv.paidAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP) : new Prisma.Decimal(0);
      const remDec = inv
        ? computeInvoiceBalanceDec({
            invoiceId: inv.id,
            partnerId: inv.customerId ?? null,
            expectedBranchId: inv.branchId ?? null,
            status: inv.status,
            paymentType: inv.paymentType,
            currencyId: inv.currencyId ?? null,
            exchangeRate: inv.exchangeRate ?? 1,
            netAmount: netDec,
            paidAmount: paidDec,
            scale: invScale,
            postedReturnCredit: salesReturnCreditMap?.get(inv.id) ?? 0,
          }).outstandingDec
        : new Prisma.Decimal(0);
      const allocDec = dec(a.allocatedAmount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const allocBaseDec = dec(a.allocatedBaseAmount).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      return {
        invoiceId: a.salesInvoiceId,
        invoiceNo: inv?.no ?? 0,
        invoiceDate: inv?.date ? formatDateIso(inv.date) : '',
        invoiceNetAmount: netDec.toNumber(),
        invoiceNetAmountDecimal: netDec.toFixed(invScale),
        invoicePaidAmount: paidDec.toNumber(),
        invoicePaidAmountDecimal: paidDec.toFixed(invScale),
        invoiceRemainingAmount: remDec.toNumber(),
        invoiceRemainingAmountDecimal: remDec.toFixed(invScale),
        allocatedAmount: allocDec.toNumber(),
        allocatedAmountDecimal: allocDec.toFixed(scale),
        allocatedBaseAmount: allocBaseDec.toNumber(),
        allocatedBaseAmountDecimal: allocBaseDec.toFixed(2),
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
      allocations: { include: { salesInvoice: { include: { currency: true } } } },
    },
    orderBy: { id: 'desc' },
  });
  const invoices = list.flatMap((v) =>
    (v.allocations ?? []).map((a) => a.salesInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  const creditMap = await loadPostedSalesReturnCreditMap(invoices);
  return list.map((v) => mapReceiptDto(v, creditMap));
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

    const fxInDec = resolveDecInput(input.exchangeRate, input.exchangeRateDecimal, 1);
    const { currency, exchangeRateDec: resolvedFxDec } = await resolveCurrencyAndRate(
      input.currencyId,
      fxInDec,
      tx
    );
    const fxRateDec = fxInDec.gt(0) && !currency.isDefault ? fxInDec : resolvedFxDec;
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const amountDec = resolveDecInput(input.amount, input.amountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    if (amountDec.lte(0)) {
      throw new DomainError(400, 'مبلغ سند القبض يجب أن يكون أكبر من صفر');
    }
    const baseAmountDec = toBaseDec(amountDec, fxRateDec, 2);

    const seenInvoiceIds = new Set<number>();
    const allocatedByInvoice = new Map<number, Prisma.Decimal>();
    let allocTotalDec = new Prisma.Decimal(0);
    for (const a of input.allocations ?? []) {
      const allocA = resolveDecInput(a.allocatedAmount, a.allocatedAmountDecimal, 0);
      if (allocA.lte(0)) {
        throw new DomainError(400, 'يجب أن يكون مبلغ التخصيص أكبر من صفر');
      }
      if (seenInvoiceIds.has(a.invoiceId)) {
        throw new DomainError(400, `لا يمكن تكرار نفس الفاتورة (#${a.invoiceId}) أكثر من مرة في نفس السند`);
      }
      seenInvoiceIds.add(a.invoiceId);
      const inv = await tx.invoiceSales.findUnique({
        where: { id: a.invoiceId },
        include: { currency: true },
      });
      if (!inv || inv.customerId !== cust.id || inv.status !== 'posted' || inv.paymentType !== 'credit') {
        throw new DomainError(400, `الفاتورة #${inv?.no ?? a.invoiceId} غير مؤهلة للتحصيل لهذا العميل`);
      }
      if (inv.currencyId !== currency.id) {
        throw new DomainError(
          400,
          `عملة سند القبض لا تطابق عملة الفاتورة #${inv.no}؛ التخصيص بعملة مختلفة غير مدعوم`
        );
      }
      const invScale = Math.max(0, Math.min(6, Number(inv.currency?.decimal ?? scale)));
      const scaledAlloc = allocA.toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
      if (scaledAlloc.lte(0)) {
        throw new DomainError(400, `يجب أن يكون مبلغ التخصيص للفاتورة #${inv.no} أكبر من صفر`);
      }
      const cumulativeAlloc = (allocatedByInvoice.get(inv.id) ?? new Prisma.Decimal(0)).add(scaledAlloc);
      const retCreditDec = await getPostedSalesReturnCreditForInvoice(inv, tx);
      const remDec = computeInvoiceBalanceDec({
        invoiceId: inv.id,
        partnerId: inv.customerId ?? null,
        expectedBranchId: inv.branchId ?? null,
        status: inv.status,
        paymentType: inv.paymentType,
        currencyId: inv.currencyId ?? null,
        exchangeRate: inv.exchangeRate ?? 1,
        netAmount: inv.netAmount,
        paidAmount: inv.paidAmount,
        scale: invScale,
        postedReturnCredit: retCreditDec,
      }).outstandingDec;
      if (cumulativeAlloc.gt(remDec)) {
        throw new DomainError(400, `المبلغ المخصص للفاتورة #${inv.no} يتجاوز المتبقي (${remDec.toFixed(invScale)})`);
      }
      allocatedByInvoice.set(inv.id, cumulativeAlloc);
      allocTotalDec = allocTotalDec.add(scaledAlloc);
    }
    if (allocTotalDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).gt(amountDec)) {
      throw new DomainError(400, `مجموع التخصيص على الفواتير (${allocTotalDec.toFixed(scale)}) يتجاوز قيمة السند (${amountDec.toFixed(scale)})`);
    }

    const period = await findFinancialPeriodForDate(dt, tx);
    const no =
      id && id > 0
        ? (await tx.receiptVoucher.findUnique({ where: { id } }))?.no ??
          (await nextSequence('receipt_voucher', tx))
        : input.no > 0
        ? input.no
        : await nextSequence('receipt_voucher', tx);

    const allocRows = (input.allocations ?? []).map((a: any) => {
      const aDec = resolveDecInput(a.allocatedAmount, a.allocatedAmountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      return {
        salesInvoiceId: a.invoiceId,
        allocatedAmount: aDec,
        allocatedBaseAmount: toBaseDec(aDec, fxRateDec, 2),
      };
    });

    const amount = amountDec;
    const baseAmount = baseAmountDec;
    const effRate = fxRateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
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
          exchangeRate: effRate,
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
          exchangeRate: effRate,
          amount,
          baseAmount,
          isAdvance: Boolean(input.isAdvance) || allocRows.length === 0,
          referenceNo: input.referenceNo ?? null,
          note: input.note ?? null,
          status: 'draft',
          branchId: resolveRequiredBranchId([input.branchId]),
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
      allocations: { include: { salesInvoice: { include: { currency: true } } } },
    },
  });
  const creditMap = await loadPostedSalesReturnCreditMap(
    (full.allocations ?? []).map((a) => a.salesInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  return mapReceiptDto(full, creditMap);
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

    const effBranchId = resolveRequiredBranchId([v.branchId]);
    const period = await requireOpenPeriod(v.date, tx);
    await requireCashOrBankAccount(v.cashAccountId, tx);
    const arAccId = await getSystemAccountId(SystemAccountKey.AR, tx);
    const { currency, exchangeRate: fxRate, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(
      v.currencyId,
      v.exchangeRate,
      tx
    );
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const isForeign = !currency.isDefault;
    const voucherAmtDec = dec(v.amount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const voucherAmt = voucherAmtDec.toNumber();

    let allocatedForeignDec = new Prisma.Decimal(0);
    let arCreditBaseDec = new Prisma.Decimal(0);

    const seenInvoiceIds = new Set<number>();
    const allocatedByInvoice = new Map<number, Prisma.Decimal>();
    for (const a of v.allocations) {
      if (seenInvoiceIds.has(a.salesInvoiceId)) {
        throw new DomainError(400, `لا يمكن تكرار نفس الفاتورة (#${a.salesInvoiceId}) أكثر من مرة في نفس السند`);
      }
      seenInvoiceIds.add(a.salesInvoiceId);
      const inv = await tx.invoiceSales.findUnique({
        where: { id: a.salesInvoiceId },
        include: { currency: true },
      });
      if (!inv || inv.status !== 'posted' || inv.paymentType !== 'credit' || inv.customerId !== v.customerId) {
        throw new DomainError(400, `الفاتورة #${inv?.no ?? a.salesInvoiceId} غير صالحة للسداد`);
      }
      if (inv.currencyId !== currency.id) {
        throw new DomainError(
          400,
          `عملة سند القبض لا تطابق عملة الفاتورة #${inv.no}؛ التخصيص بعملة مختلفة غير مدعوم`
        );
      }
      const invScale = Math.max(0, Math.min(6, Number(inv.currency?.decimal ?? scale)));
      const allocDec = dec(a.allocatedAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
      if (allocDec.lte(0)) {
        throw new DomainError(400, `يجب أن يكون مبلغ التخصيص للفاتورة #${inv.no} أكبر من صفر`);
      }
      const cumulativeAlloc = (allocatedByInvoice.get(inv.id) ?? new Prisma.Decimal(0)).add(allocDec);
      const retCreditDec = await getPostedSalesReturnCreditForInvoice(inv, tx);
      const remDec = computeInvoiceBalanceDec({
        invoiceId: inv.id,
        partnerId: inv.customerId ?? null,
        expectedBranchId: inv.branchId ?? null,
        status: inv.status,
        paymentType: inv.paymentType,
        currencyId: inv.currencyId ?? null,
        exchangeRate: inv.exchangeRate ?? 1,
        netAmount: inv.netAmount,
        paidAmount: inv.paidAmount,
        scale: invScale,
        postedReturnCredit: retCreditDec,
      }).outstandingDec;
      if (cumulativeAlloc.gt(remDec)) {
        throw new DomainError(400, `المبلغ المخصص للفاتورة #${inv.no} يتجاوز المتبقي (${remDec.toFixed(invScale)})`);
      }
      allocatedByInvoice.set(inv.id, cumulativeAlloc);
      const sumPaidDec = dec(inv.paidAmount).add(allocDec).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
      const invNetDec = dec(inv.netAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
      const newPaidDec = sumPaidDec.gt(invNetDec) ? invNetDec : sumPaidDec;
      await tx.invoiceSales.update({
        where: { id: inv.id },
        data: { paidAmount: newPaidDec },
      });
      allocatedForeignDec = allocatedForeignDec.add(allocDec);
      const invRateDec = dec(inv.exchangeRate).gt(0) ? dec(inv.exchangeRate) : new Prisma.Decimal(1);
      arCreditBaseDec = arCreditBaseDec.add(allocDec.mul(invRateDec));
    }

    const allocatedScaledDec = allocatedForeignDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    if (allocatedScaledDec.gt(voucherAmtDec)) {
      throw new DomainError(400, 'مجموع التخصيصات يتجاوز قيمة السند');
    }
    const unallocatedForeignDec = voucherAmtDec.sub(allocatedForeignDec);
    if (unallocatedForeignDec.gt(0)) {
      arCreditBaseDec = arCreditBaseDec.add(unallocatedForeignDec.mul(fxRateDec));
    }
    const arCreditBaseFinalDec = arCreditBaseDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const arCreditBase = arCreditBaseFinalDec.toNumber();

    const baseCashDec = toBaseDec(voucherAmtDec, fxRateDec, 2);
    const baseCash = baseCashDec.toNumber();
    const fxDiffDec = baseCashDec.sub(arCreditBaseFinalDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const fxDiff = fxDiffDec.toNumber();

    const jeLines: any[] = [
      {
        accountId: v.cashAccountId,
        debit: baseCashDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: isForeign ? voucherAmtDec : 0,
        foreignCredit: 0,
        customerId: v.customerId,
        note: `تحصيل سند قبض #${v.no}`,
      },
      {
        accountId: arAccId,
        debit: 0,
        credit: arCreditBaseFinalDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: 0,
        foreignCredit: isForeign ? voucherAmtDec : 0,
        customerId: v.customerId,
        note: `تسوية ذمم العميل - سند #${v.no}`,
      },
    ];

    if (fxDiffDec.gt(new Prisma.Decimal('0.005'))) {
      const fxGainId = await getSystemAccountId(SystemAccountKey.FX_GAIN, tx);
      jeLines.push({
        accountId: fxGainId,
        debit: 0,
        credit: fxDiffDec,
        customerId: v.customerId,
        note: `ربح فرق عملة - سند قبض #${v.no}`,
      });
    } else if (fxDiffDec.lt(new Prisma.Decimal('-0.005'))) {
      const fxLossId = await getSystemAccountId(SystemAccountKey.FX_LOSS, tx);
      jeLines.push({
        accountId: fxLossId,
        debit: fxDiffDec.abs(),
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
        branchId: effBranchId,
        userId,
        createdBy: actorName,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    await tx.customer.update({
      where: { id: v.customerId },
      data: { currentBalance: { decrement: arCreditBaseFinalDec } },
    });

    await tx.receiptVoucher.update({
      where: { id: v.id },
      data: {
        status: 'posted',
        baseAmount: baseCashDec,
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
      allocations: { include: { salesInvoice: { include: { currency: true } } } },
    },
  });
  const creditMap = await loadPostedSalesReturnCreditMap(
    (full.allocations ?? []).map((a) => a.salesInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  return mapReceiptDto(full, creditMap);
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
        exchangeRate: dec(v.exchangeRate),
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
      const inv = await tx.invoiceSales.findUnique({
        where: { id: a.salesInvoiceId },
        include: { currency: true },
      });
      if (inv) {
        if (inv.currencyId !== v.currencyId) {
          throw new DomainError(
            400,
            `لا يمكن عكس تخصيص سند القبض على الفاتورة #${inv.no} لاختلاف العملة`
          );
        }
        const invScale = Math.max(0, Math.min(6, Number(inv.currency?.decimal ?? 2)));
        const reverted = Prisma.Decimal.max(
          0,
          dec(inv.paidAmount).sub(dec(a.allocatedAmount))
        ).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
        await tx.invoiceSales.update({
          where: { id: inv.id },
          data: { paidAmount: reverted },
        });
      }
    }

    const arCreditSumDec = origJe.lines
      .filter((l) => l.account.code === '1103')
      .reduce((s, l) => s.add(dec(l.credit)), new Prisma.Decimal(0))
      .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const revertBalDec = arCreditSumDec.gt(0)
      ? arCreditSumDec
      : dec(v.baseAmount).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    await tx.customer.update({
      where: { id: v.customerId },
      data: { currentBalance: { increment: revertBalDec } },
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
      allocations: { include: { salesInvoice: { include: { currency: true } } } },
    },
  });
  const creditMap = await loadPostedSalesReturnCreditMap(
    (full.allocations ?? []).map((a) => a.salesInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  return mapReceiptDto(full, creditMap);
}

// ==================== PAYMENT VOUCHERS ====================

function mapPaymentDto(
  v: any,
  purchaseReturnCreditMap?: Map<number, Prisma.Decimal>
) {
  const scale = Math.max(0, Math.min(6, Number(v.currency?.decimal ?? 2)));
  const fxDec = dec(v.exchangeRate ?? 1);
  const amtDec = dec(v.amount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseDec = dec(v.baseAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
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
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    amount: amtDec.toNumber(),
    amountDecimal: amtDec.toFixed(scale),
    baseAmount: baseDec.toNumber(),
    baseAmountDecimal: baseDec.toFixed(2),
    isAdvance: v.isAdvance,
    referenceNo: v.referenceNo ?? null,
    note: v.note ?? null,
    status: v.status,
    branchId: v.branchId ?? null,
    financialPeriodId: v.financialPeriodId ?? null,
    journalEntryId: v.journalEntryId ?? null,
    reversalJournalEntryId: v.reversalJournalEntryId ?? null,
    createdBy: v.createdBy ?? null,
    postedAt: v.postedAt ? v.postedAt.toISOString() : null,
    allocations: (v.allocations ?? []).map((a: any) => {
      const inv = a.purchaseInvoice;
      const invScale =
        inv?.currency?.decimal !== undefined && inv?.currency?.decimal !== null
          ? Math.max(0, Math.min(6, Number(inv.currency.decimal)))
          : scale;
      const netDec = inv ? dec(inv.netAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP) : new Prisma.Decimal(0);
      const paidDec = inv ? dec(inv.paidAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP) : new Prisma.Decimal(0);
      const remDec = inv
        ? computeInvoiceBalanceDec({
            invoiceId: inv.id,
            partnerId: inv.supplierId ?? null,
            expectedBranchId: inv.branchId ?? null,
            status: inv.status,
            paymentType: inv.paymentType,
            currencyId: inv.currencyId ?? null,
            exchangeRate: inv.exchangeRate ?? 1,
            netAmount: netDec,
            paidAmount: paidDec,
            scale: invScale,
            postedReturnCredit: purchaseReturnCreditMap?.get(inv.id) ?? 0,
          }).outstandingDec
        : new Prisma.Decimal(0);
      const allocDec = dec(a.allocatedAmount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const allocBaseDec = dec(a.allocatedBaseAmount).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      return {
        invoiceId: a.purchaseInvoiceId,
        invoiceNo: inv?.invoiceNo ?? 0,
        invoiceDate: inv?.date ? formatDateIso(inv.date) : '',
        invoiceNetAmount: netDec.toNumber(),
        invoiceNetAmountDecimal: netDec.toFixed(invScale),
        invoicePaidAmount: paidDec.toNumber(),
        invoicePaidAmountDecimal: paidDec.toFixed(invScale),
        invoiceRemainingAmount: remDec.toNumber(),
        invoiceRemainingAmountDecimal: remDec.toFixed(invScale),
        allocatedAmount: allocDec.toNumber(),
        allocatedAmountDecimal: allocDec.toFixed(scale),
        allocatedBaseAmount: allocBaseDec.toNumber(),
        allocatedBaseAmountDecimal: allocBaseDec.toFixed(2),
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
      allocations: { include: { purchaseInvoice: { include: { currency: true } } } },
    },
    orderBy: { id: 'desc' },
  });
  const invoices = list.flatMap((v) =>
    (v.allocations ?? []).map((a) => a.purchaseInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  const creditMap = await loadPostedPurchaseReturnCreditMap(invoices);
  return list.map((v) => mapPaymentDto(v, creditMap));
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
    const fxInDec = resolveDecInput(input.exchangeRate, input.exchangeRateDecimal, 1);
    const { currency, exchangeRateDec: resolvedFxDec } = await resolveCurrencyAndRate(
      input.currencyId,
      fxInDec,
      tx
    );
    const fxRateDec = fxInDec.gt(0) && !currency.isDefault ? fxInDec : resolvedFxDec;
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const amountDec = resolveDecInput(input.amount, input.amountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    if (amountDec.lte(0)) {
      throw new DomainError(400, 'مبلغ سند الصرف يجب أن يكون أكبر من صفر');
    }
    const baseAmountDec = toBaseDec(amountDec, fxRateDec, 2);
    const amount = amountDec;
    const baseAmount = baseAmountDec;
    const effRate = fxRateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

    let resolvedTargetAccountId: number | null = null;
    if (input.voucherType === 'SUPPLIER') {
      if (!input.supplierId) throw new DomainError(400, 'يجب اختيار المورد');
      const sup = await tx.supplier.findUnique({ where: { id: input.supplierId } });
      if (!sup) throw new DomainError(404, 'المورد غير موجود');
      resolvedTargetAccountId = await getSystemAccountId(SystemAccountKey.AP, tx);

      const seenInvoiceIds = new Set<number>();
      const allocatedByInvoice = new Map<number, Prisma.Decimal>();
      let allocTotalDec = new Prisma.Decimal(0);
      for (const a of input.allocations ?? []) {
        const allocA = resolveDecInput(a.allocatedAmount, a.allocatedAmountDecimal, 0);
        if (allocA.lte(0)) {
          throw new DomainError(400, 'يجب أن يكون مبلغ التخصيص أكبر من صفر');
        }
        if (seenInvoiceIds.has(a.invoiceId)) {
          throw new DomainError(400, `لا يمكن تكرار نفس الفاتورة (#${a.invoiceId}) أكثر من مرة في نفس السند`);
        }
        seenInvoiceIds.add(a.invoiceId);
        const inv = await tx.invoicePurchase.findUnique({
          where: { id: a.invoiceId },
          include: { currency: true },
        });
        if (!inv || inv.supplierId !== sup.id || inv.status !== 'posted' || inv.paymentType !== 'credit') {
          throw new DomainError(400, `فاتورة المشتريات #${inv?.invoiceNo ?? a.invoiceId} غير مؤهلة للسداد`);
        }
        if (inv.currencyId !== currency.id) {
          throw new DomainError(
            400,
            `عملة سند الصرف لا تطابق عملة الفاتورة #${inv.invoiceNo}؛ التخصيص بعملة مختلفة غير مدعوم`
          );
        }
        const invScale = Math.max(0, Math.min(6, Number(inv.currency?.decimal ?? scale)));
        const scaledAlloc = allocA.toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
        if (scaledAlloc.lte(0)) {
          throw new DomainError(400, `يجب أن يكون مبلغ التخصيص للفاتورة #${inv.invoiceNo} أكبر من صفر`);
        }
        const cumulativeAlloc = (allocatedByInvoice.get(inv.id) ?? new Prisma.Decimal(0)).add(scaledAlloc);
        const retCreditDec = await getPostedPurchaseReturnCreditForInvoice(inv, tx);
        const remDec = computeInvoiceBalanceDec({
          invoiceId: inv.id,
          partnerId: inv.supplierId ?? null,
          expectedBranchId: inv.branchId ?? null,
          status: inv.status,
          paymentType: inv.paymentType,
          currencyId: inv.currencyId ?? null,
          exchangeRate: inv.exchangeRate ?? 1,
          netAmount: inv.netAmount,
          paidAmount: inv.paidAmount,
          scale: invScale,
          postedReturnCredit: retCreditDec,
        }).outstandingDec;
        if (cumulativeAlloc.gt(remDec)) {
          throw new DomainError(400, `المبلغ المخصص يتجاوز المتبقي على الفاتورة #${inv.invoiceNo} (${remDec.toFixed(invScale)})`);
        }
        allocatedByInvoice.set(inv.id, cumulativeAlloc);
        allocTotalDec = allocTotalDec.add(scaledAlloc);
      }
      if (allocTotalDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).gt(amountDec)) {
        throw new DomainError(400, 'مجموع التخصيص يتجاوز قيمة سند الصرف');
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
        ? (input.allocations ?? []).map((a: any) => {
            const aDec = resolveDecInput(a.allocatedAmount, a.allocatedAmountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
            return {
              purchaseInvoiceId: a.invoiceId,
              allocatedAmount: aDec,
              allocatedBaseAmount: toBaseDec(aDec, fxRateDec, 2),
            };
          })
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
          exchangeRate: effRate,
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
          exchangeRate: effRate,
          amount,
          baseAmount,
          isAdvance:
            Boolean(input.isAdvance) || (input.voucherType === 'SUPPLIER' && allocRows.length === 0),
          referenceNo: input.referenceNo ?? null,
          note: input.note ?? null,
          status: 'draft',
          branchId: resolveRequiredBranchId([input.branchId]),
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
      allocations: { include: { purchaseInvoice: { include: { currency: true } } } },
    },
  });
  const creditMap = await loadPostedPurchaseReturnCreditMap(
    (full.allocations ?? []).map((a) => a.purchaseInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  return mapPaymentDto(full, creditMap);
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

    const effBranchId = resolveRequiredBranchId([v.branchId]);
    const period = await requireOpenPeriod(v.date, tx);
    await requireCashOrBankAccount(v.cashAccountId, tx);
    const { currency, exchangeRate: fxRate, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(
      v.currencyId,
      v.exchangeRate,
      tx
    );
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const isForeign = !currency.isDefault;
    const voucherAmtDec = dec(v.amount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const baseCashDec = toBaseDec(voucherAmtDec, fxRateDec, 2);

    const jeLines: any[] = [];

    if (v.voucherType === 'SUPPLIER') {
      if (!v.supplierId) throw new DomainError(400, 'المورد غير محدد');
      const apAccId = await getSystemAccountId(SystemAccountKey.AP, tx);
      let allocForeignDec = new Prisma.Decimal(0);
      let apDebitBaseDec = new Prisma.Decimal(0);

      const seenInvoiceIds = new Set<number>();
      const allocatedByInvoice = new Map<number, Prisma.Decimal>();
      for (const a of v.allocations) {
        if (seenInvoiceIds.has(a.purchaseInvoiceId)) {
          throw new DomainError(400, `لا يمكن تكرار نفس الفاتورة (#${a.purchaseInvoiceId}) أكثر من مرة في نفس السند`);
        }
        seenInvoiceIds.add(a.purchaseInvoiceId);
        const inv = await tx.invoicePurchase.findUnique({
          where: { id: a.purchaseInvoiceId },
          include: { currency: true },
        });
        if (!inv || inv.status !== 'posted' || inv.paymentType !== 'credit' || inv.supplierId !== v.supplierId) {
          throw new DomainError(400, `فاتورة المشتريات غير مؤهلة للسداد`);
        }
        if (inv.currencyId !== currency.id) {
          throw new DomainError(
            400,
            `عملة سند الصرف لا تطابق عملة الفاتورة #${inv.invoiceNo}؛ التخصيص بعملة مختلفة غير مدعوم`
          );
        }
        const invScale = Math.max(0, Math.min(6, Number(inv.currency?.decimal ?? scale)));
        const allocDec = dec(a.allocatedAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
        if (allocDec.lte(0)) {
          throw new DomainError(400, `يجب أن يكون مبلغ التخصيص للفاتورة #${inv.invoiceNo} أكبر من صفر`);
        }
        const cumulativeAlloc = (allocatedByInvoice.get(inv.id) ?? new Prisma.Decimal(0)).add(allocDec);
        const retCreditDec = await getPostedPurchaseReturnCreditForInvoice(inv, tx);
        const remDec = computeInvoiceBalanceDec({
          invoiceId: inv.id,
          partnerId: inv.supplierId ?? null,
          expectedBranchId: inv.branchId ?? null,
          status: inv.status,
          paymentType: inv.paymentType,
          currencyId: inv.currencyId ?? null,
          exchangeRate: inv.exchangeRate ?? 1,
          netAmount: inv.netAmount,
          paidAmount: inv.paidAmount,
          scale: invScale,
          postedReturnCredit: retCreditDec,
        }).outstandingDec;
        if (cumulativeAlloc.gt(remDec)) {
          throw new DomainError(400, `المبلغ المخصص يتجاوز المتبقي على الفاتورة #${inv.invoiceNo} (${remDec.toFixed(invScale)})`);
        }
        allocatedByInvoice.set(inv.id, cumulativeAlloc);
        const sumPaidDec = dec(inv.paidAmount).add(allocDec).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
        const invNetDec = dec(inv.netAmount).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
        const newPaidDec = sumPaidDec.gt(invNetDec) ? invNetDec : sumPaidDec;
        await tx.invoicePurchase.update({
          where: { id: inv.id },
          data: { paidAmount: newPaidDec },
        });
        allocForeignDec = allocForeignDec.add(allocDec);
        const invRateDec = dec(inv.exchangeRate).gt(0) ? dec(inv.exchangeRate) : new Prisma.Decimal(1);
        apDebitBaseDec = apDebitBaseDec.add(allocDec.mul(invRateDec));
      }

      const allocScaledDec = allocForeignDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      if (allocScaledDec.gt(voucherAmtDec)) {
        throw new DomainError(400, 'مجموع التخصيصات يتجاوز قيمة السند');
      }
      const unallocatedDec = voucherAmtDec.sub(allocForeignDec);
      if (unallocatedDec.gt(0)) {
        apDebitBaseDec = apDebitBaseDec.add(unallocatedDec.mul(fxRateDec));
      }
      const apDebitBaseFinalDec = apDebitBaseDec.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

      jeLines.push(
        {
          accountId: apAccId,
          debit: apDebitBaseFinalDec,
          credit: 0,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          foreignDebit: isForeign ? voucherAmtDec : 0,
          foreignCredit: 0,
          supplierId: v.supplierId,
          note: `سداد ذمم المورد - سند #${v.no}`,
        },
        {
          accountId: v.cashAccountId,
          debit: 0,
          credit: baseCashDec,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          foreignDebit: 0,
          foreignCredit: isForeign ? voucherAmtDec : 0,
          supplierId: v.supplierId,
          note: `صرف نقدي/بنكي - سند #${v.no}`,
        }
      );

      const fxDiffDec = apDebitBaseFinalDec.sub(baseCashDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      if (fxDiffDec.gt(new Prisma.Decimal('0.005'))) {
        const fxGainId = await getSystemAccountId(SystemAccountKey.FX_GAIN, tx);
        jeLines.push({
          accountId: fxGainId,
          debit: 0,
          credit: fxDiffDec,
          supplierId: v.supplierId,
          note: `ربح فرق عملة - سند صرف #${v.no}`,
        });
      } else if (fxDiffDec.lt(new Prisma.Decimal('-0.005'))) {
        const fxLossId = await getSystemAccountId(SystemAccountKey.FX_LOSS, tx);
        jeLines.push({
          accountId: fxLossId,
          debit: fxDiffDec.abs(),
          credit: 0,
          supplierId: v.supplierId,
          note: `خسارة فرق عملة - سند صرف #${v.no}`,
        });
      }

      await tx.supplier.update({
        where: { id: v.supplierId },
        data: { currentBalance: { decrement: apDebitBaseFinalDec } },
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
          debit: baseCashDec,
          credit: 0,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          foreignDebit: isForeign ? voucherAmtDec : 0,
          foreignCredit: 0,
          note: v.note ?? `سند صرف #${v.no}`,
        },
        {
          accountId: v.cashAccountId,
          debit: 0,
          credit: baseCashDec,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          foreignDebit: 0,
          foreignCredit: isForeign ? voucherAmtDec : 0,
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
        branchId: effBranchId,
        userId,
        createdBy: actorName,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    await tx.paymentVoucher.update({
      where: { id: v.id },
      data: {
        status: 'posted',
        baseAmount: baseCashDec,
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
      allocations: { include: { purchaseInvoice: { include: { currency: true } } } },
    },
  });
  const creditMap = await loadPostedPurchaseReturnCreditMap(
    (full.allocations ?? []).map((a) => a.purchaseInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  return mapPaymentDto(full, creditMap);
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
        exchangeRate: dec(v.exchangeRate),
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
        const inv = await tx.invoicePurchase.findUnique({
          where: { id: a.purchaseInvoiceId },
          include: { currency: true },
        });
        if (inv) {
          if (inv.currencyId !== v.currencyId) {
            throw new DomainError(
              400,
              `لا يمكن عكس تخصيص سند الصرف على الفاتورة #${inv.invoiceNo} لاختلاف العملة`
            );
          }
          const invScale = Math.max(0, Math.min(6, Number(inv.currency?.decimal ?? 2)));
          const reverted = Prisma.Decimal.max(
            0,
            dec(inv.paidAmount).sub(dec(a.allocatedAmount))
          ).toDecimalPlaces(invScale, Prisma.Decimal.ROUND_HALF_UP);
          await tx.invoicePurchase.update({
            where: { id: inv.id },
            data: { paidAmount: reverted },
          });
        }
      }
      const apDebitSumDec = origJe.lines
        .filter((l) => l.account.code === '2101')
        .reduce((s, l) => s.add(dec(l.debit)), new Prisma.Decimal(0))
        .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const revertBalDec = apDebitSumDec.gt(0)
        ? apDebitSumDec
        : dec(v.baseAmount).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      await tx.supplier.update({
        where: { id: v.supplierId },
        data: { currentBalance: { increment: revertBalDec } },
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
      allocations: { include: { purchaseInvoice: { include: { currency: true } } } },
    },
  });
  const creditMap = await loadPostedPurchaseReturnCreditMap(
    (full.allocations ?? []).map((a) => a.purchaseInvoice).filter((inv): inv is NonNullable<typeof inv> => Boolean(inv))
  );
  return mapPaymentDto(full, creditMap);
}

// ==================== EXPENSES ====================

function mapExpenseDto(e: any) {
  const scale = Math.max(0, Math.min(6, Number(e.currency?.decimal ?? 2)));
  const fxDec = dec(e.exchangeRate ?? 1);
  const amtDec = dec(e.amount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const rateDec = dec(e.taxRate ?? 0);
  const taxDec = dec(e.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const netDec = dec(e.netAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseNetDec = dec(e.baseNetAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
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
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    amount: amtDec.toNumber(),
    amountDecimal: amtDec.toFixed(scale),
    taxConfigId: e.taxConfigId ?? null,
    taxCode: e.taxCode ?? 'ZERO',
    taxRate: rateDec.toNumber(),
    taxRateDecimal: formatExactDec(rateDec),
    isTaxInclusive: Boolean(e.isTaxInclusive),
    isTaxExempt: Boolean(e.isTaxExempt),
    taxAmount: taxDec.toNumber(),
    taxAmountDecimal: taxDec.toFixed(scale),
    netAmount: netDec.toNumber(),
    netAmountDecimal: netDec.toFixed(scale),
    baseNetAmount: baseNetDec.toNumber(),
    baseNetAmountDecimal: baseNetDec.toFixed(2),
    referenceNo: e.referenceNo ?? null,
    note: e.note ?? null,
    status: e.status,
    branchId: e.branchId ?? null,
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

    const fxInDec = resolveDecInput(input.exchangeRate, input.exchangeRateDecimal, 1);
    const { currency, exchangeRateDec: resolvedFxDec } = await resolveCurrencyAndRate(
      input.currencyId,
      fxInDec,
      tx
    );
    const fxRateDec = fxInDec.gt(0) && !currency.isDefault ? fxInDec : resolvedFxDec;
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));

    const hasConfigOrRate =
      Boolean(input.taxConfigId) ||
      (input.taxRate !== undefined && input.taxRate !== null) ||
      Boolean(input.taxRateDecimal?.trim()) ||
      Boolean(input.isTaxExempt);

    let taxConfigId: number | null = null;
    let taxCode = 'ZERO';
    let taxRateDec = new Prisma.Decimal(0);
    let isTaxInclusive = Boolean(input.isTaxInclusive);
    let isTaxExempt = Boolean(input.isTaxExempt);
    const inputAmtDec = resolveDecInput(input.amount, input.amountDecimal, 0);
    const inputTaxDec = resolveDecInput(input.taxAmount ?? 0, input.taxAmountDecimal, 0);
    let amtDec = inputAmtDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    let taxDec = inputTaxDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    let netDec = amtDec.add(taxDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

    if (hasConfigOrRate) {
      const profile = await resolveHeaderTaxProfile(
        {
          documentDate: dateStr,
          taxConfigId: input.taxConfigId ?? null,
          taxRate: input.taxRate ?? null,
          taxRateDecimal: input.taxRateDecimal ?? null,
          isTaxInclusive: input.isTaxInclusive ?? false,
          isTaxExempt: input.isTaxExempt ?? false,
          defaultZeroIfUnconfigured: true,
        },
        tx
      );
      taxConfigId = profile.taxConfigId;
      taxCode = profile.code;
      taxRateDec = dec(profile.rateDecimal ?? profile.rate);
      isTaxInclusive = profile.isInclusive;
      isTaxExempt = profile.isExempt;
      const calc = computeAmountTax(
        inputAmtDec,
        taxRateDec,
        profile.isInclusive,
        profile.isExempt,
        profile.taxType,
        scale
      );
      amtDec = dec(calc.taxableAmountDecimal);
      taxDec = dec(calc.taxAmountDecimal);
      netDec = dec(calc.netAmountDecimal);
    } else if (taxDec.gt(0) && amtDec.gt(0)) {
      taxRateDec = Prisma.Decimal.min(1, taxDec.div(amtDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP));
      taxCode = 'CUSTOM';
    }

    const baseNetDec = toBaseDec(netDec, fxRateDec, 2);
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
      exchangeRate: fxRateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP),
      amount: amtDec,
      taxConfigId,
      taxCode,
      taxRate: taxRateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP),
      isTaxInclusive,
      isTaxExempt,
      taxAmount: taxDec,
      netAmount: netDec,
      baseNetAmount: baseNetDec,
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
          branchId: resolveRequiredBranchId([input.branchId]),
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
    const effBranchId = resolveRequiredBranchId([e.branchId]);
    const period = await requireOpenPeriod(e.date, tx);
    if (!e.expenseAccount.isLeaf || !e.expenseAccount.isActive || e.expenseAccount.type !== AccountType.EXPENSE) {
      throw new DomainError(400, 'حساب المصروف غير نشط أو غير صالح');
    }

    const creditAccountId =
      e.paymentMode === 'PAID'
        ? (await requireCashOrBankAccount(e.cashAccountId!, tx)).id
        : await getSystemAccountId(SystemAccountKey.ACCRUED_EXPENSES, tx);

    const { currency, exchangeRateDec: resolvedFxDec } = await resolveCurrencyAndRate(
      e.currencyId,
      e.exchangeRate,
      tx
    );
    const fxRateDec = dec(e.exchangeRate).gt(0) && !currency.isDefault ? dec(e.exchangeRate) : resolvedFxDec;
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const isForeign = !currency.isDefault;

    const baseNetDec = toBaseDec(e.netAmount, fxRateDec, 2);
    const baseTaxDec = toBaseDec(e.taxAmount, fxRateDec, 2);
    let baseExpDec = toBaseDec(e.amount, fxRateDec, 2);
    const diffDec = baseNetDec.sub(baseExpDec.add(baseTaxDec)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (!diffDec.isZero()) baseExpDec = baseExpDec.add(diffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

    const foreignExpDec = dec(e.amount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const foreignNetDec = dec(e.netAmount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const foreignTaxDec = dec(e.taxAmount).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

    const jeLines: any[] = [
      {
        accountId: e.expenseAccountId,
        debit: baseExpDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: isForeign ? foreignExpDec : 0,
        foreignCredit: 0,
        note: e.note ?? e.expenseAccount.name,
      },
      {
        accountId: creditAccountId,
        debit: 0,
        credit: baseNetDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: 0,
        foreignCredit: isForeign ? foreignNetDec : 0,
        note: e.paymentMode === 'PAID' ? `دفع مصروف #${e.no}` : `مصروف مستحق #${e.no}`,
      },
    ];
    if (baseTaxDec.gt(0)) {
      const taxInId = await resolveTaxAccountId(e.taxConfigId, false, tx);
      jeLines.push({
        accountId: taxInId,
        debit: baseTaxDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        foreignDebit: isForeign ? foreignTaxDec : 0,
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
        branchId: effBranchId,
        userId,
        createdBy: actorName,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines: jeLines,
      },
      tx
    );

    await tx.expense.update({
      where: { id: e.id },
      data: {
        status: 'posted',
        baseNetAmount: baseNetDec,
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
        exchangeRate: dec(e.exchangeRate),
        reversalOfId: origJe.id,
        lines: origJe.lines.map((l) => ({
          accountId: l.accountId,
          debit: dec(l.credit),
          credit: dec(l.debit),
          currencyId: l.currencyId,
          exchangeRate: dec(l.exchangeRate ?? 1),
          foreignDebit: dec(l.foreignCredit ?? 0),
          foreignCredit: dec(l.foreignDebit ?? 0),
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
