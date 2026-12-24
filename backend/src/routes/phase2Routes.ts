import { Router, Request, Response } from 'express';
import { prisma } from '../services/accountingService';
import { resolveRequiredBranchId } from '../services/branchResolution';
import { asyncHandler } from '../middleware/errorHandler';
import {
  canAccessAllBranches,
  enforceBranchAccess,
  requireAnyView,
  requirePermission,
} from '../middleware/rbac';
import {
  accountSaveSchema,
  applyListFilterAndPage,
  expenseSchema,
  fiscalYearCreateSchema,
  manualJournalEntrySchema,
  openingBalanceBatchSchema,
  parseBody,
  parseListQuery,
  parsePositiveId,
  parseStrictOptionalPositiveId,
  paymentVoucherSchema,
  receiptVoucherSchema,
  reopenPeriodSchema,
  reversalSchema,
} from '../validation/schemas';
import {
  closeFiscalYear,
  closePeriod,
  createFiscalYear,
  deleteAccount,
  deleteDraftJournalEntry,
  deleteOpeningBalance,
  getAccountLedger,
  getAccountsTree,
  getAgingReport,
  getCashBankSummary,
  getFiscalYears,
  getJournalEntries,
  getOpeningBalances,
  postManualJournalEntry,
  postOpeningBalance,
  previewClosePeriod,
  reopenPeriod,
  reverseJournalEntry,
  reverseOpeningBalance,
  saveAccount,
  saveManualJournalEntry,
  saveOpeningBalance,
  toggleAccountActive,
} from '../services/accountingPhase2Service';
import {
  deleteExpense,
  deletePaymentVoucher,
  deleteReceiptVoucher,
  getExpenses,
  getPaymentVouchers,
  getReceiptVouchers,
  postExpense,
  postPaymentVoucher,
  postReceiptVoucher,
  reverseExpense,
  reversePaymentVoucher,
  reverseReceiptVoucher,
  saveExpense,
  savePaymentVoucher,
  saveReceiptVoucher,
} from '../services/voucherExpenseService';

const phase2Routes = Router();

function parseOptionalReversalBody(req: Request, res: Response) {
  if (!req.body || Object.keys(req.body).length === 0) {
    return { date: null, reason: null };
  }
  return parseBody(reversalSchema, req, res);
}

// ==================== Chart of Accounts ====================
phase2Routes.get(
  '/accounts',
  requireAnyView([
    'chart_of_accounts',
    'reports_financial',
    'journal_entries',
    'receipt_vouchers',
    'payment_vouchers',
    'expenses',
    'opening_balances',
    'reports_aging',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const rawBranch = parseStrictOptionalPositiveId(req.query.branchId, 'الفرع');
    if (rawBranch !== null && !(await enforceBranchAccess(req, res, rawBranch))) {
      return;
    }
    const branchId = canAccessAllBranches(auth) ? rawBranch : auth.branchId;
    res.json(await getAccountsTree(branchId));
  })
);

phase2Routes.post(
  '/accounts',
  requirePermission('chart_of_accounts', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(accountSaveSchema, req, res);
    if (!body) return;
    res.status(201).json(await saveAccount(null, body, req.auth!.id));
  })
);

phase2Routes.put(
  '/accounts/:id',
  requirePermission('chart_of_accounts', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الحساب غير صالح' });
    const body = parseBody(accountSaveSchema, req, res);
    if (!body) return;
    res.json(await saveAccount(id, body, req.auth!.id));
  })
);

phase2Routes.post(
  '/accounts/:id/toggle-active',
  requirePermission('chart_of_accounts', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الحساب غير صالح' });
    res.json(await toggleAccountActive(id, req.auth!.id));
  })
);

phase2Routes.delete(
  '/accounts/:id',
  requirePermission('chart_of_accounts', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الحساب غير صالح' });
    await deleteAccount(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف الحساب بنجاح' });
  })
);

phase2Routes.get(
  '/accounts/:id/ledger',
  requireAnyView(['chart_of_accounts', 'reports_financial', 'journal_entries']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الحساب غير صالح' });
    const auth = req.auth!;
    const fromDate =
      typeof req.query.from === 'string'
        ? req.query.from
        : typeof req.query.fromDate === 'string'
          ? req.query.fromDate
          : null;
    const toDate =
      typeof req.query.to === 'string'
        ? req.query.to
        : typeof req.query.toDate === 'string'
          ? req.query.toDate
          : null;
    const rawBranch = parseStrictOptionalPositiveId(req.query.branchId, 'الفرع');
    if (rawBranch !== null && !(await enforceBranchAccess(req, res, rawBranch))) {
      return;
    }
    const branchId = canAccessAllBranches(auth) ? rawBranch : auth.branchId;
    res.json(await getAccountLedger(id, fromDate, toDate, branchId));
  })
);

// ==================== Manual Journal Entries ====================
phase2Routes.get(
  '/journal-entries',
  requireAnyView(['journal_entries', 'reports_financial', 'fiscal_periods']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    let items = await getJournalEntries(branchId);
    if (q.status) items = items.filter((e: any) => e.status === q.status);
    if (q.from) items = items.filter((e: any) => e.date >= q.from!);
    if (q.to) items = items.filter((e: any) => e.date <= q.to!);
    res.json(
      applyListFilterAndPage(
        items,
        q,
        (e: any, s) =>
          String(e.entryNo).includes(s) ||
          (e.description ?? '').toLowerCase().includes(s) ||
          (e.referenceNo ?? '').toLowerCase().includes(s)
      )
    );
  })
);

phase2Routes.post(
  '/journal-entries',
  requirePermission('journal_entries', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(manualJournalEntrySchema, req, res);
    if (!body) return;
    const lineBranches = Array.from(
      new Set(
        body.lines
          .map((l) => l.branchId)
          .filter((b): b is number => b !== null && b !== undefined)
      )
    );
    for (const lb of lineBranches) {
      if (!(await enforceBranchAccess(req, res, lb))) return;
    }
    const effBranch = canAccessAllBranches(auth)
      ? lineBranches.length > 1
        ? null
        : resolveRequiredBranchId([body.branchId, ...lineBranches])
      : auth.branchId;
    if (!(await enforceBranchAccess(req, res, effBranch))) return;
    const saved = await saveManualJournalEntry(
      null,
      { ...body, branchId: effBranch },
      auth.id,
      auth.username
    );
    res.status(201).json(saved);
  })
);

phase2Routes.put(
  '/journal-entries/:id',
  requirePermission('journal_entries', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف القيد غير صالح' });
    const existing = await prisma.journalEntry.findUnique({
      where: { id },
      include: { lines: { select: { branchId: true } } },
    });
    if (!existing) return res.status(404).json({ error: 'القيد المحاسبي غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    for (const l of existing.lines) {
      if (!(await enforceBranchAccess(req, res, l.branchId))) return;
    }
    const body = parseBody(manualJournalEntrySchema, req, res);
    if (!body) return;
    const lineBranches = Array.from(
      new Set(
        body.lines
          .map((l) => l.branchId)
          .filter((b): b is number => b !== null && b !== undefined)
      )
    );
    for (const lb of lineBranches) {
      if (!(await enforceBranchAccess(req, res, lb))) return;
    }
    const auth = req.auth!;
    const effBranch = canAccessAllBranches(auth)
      ? lineBranches.length > 1
        ? null
        : body.branchId !== undefined
        ? body.branchId
        : existing.branchId
      : existing.branchId ?? auth.branchId;
    if (!(await enforceBranchAccess(req, res, effBranch))) return;
    const saved = await saveManualJournalEntry(
      id,
      { ...body, branchId: effBranch },
      auth.id,
      auth.username
    );
    res.json(saved);
  })
);

phase2Routes.delete(
  '/journal-entries/:id',
  requirePermission('journal_entries', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف القيد غير صالح' });
    const existing = await prisma.journalEntry.findUnique({
      where: { id },
      include: { lines: { select: { branchId: true } } },
    });
    if (!existing) return res.status(404).json({ error: 'القيد المحاسبي غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    for (const l of existing.lines) {
      if (!(await enforceBranchAccess(req, res, l.branchId))) return;
    }
    await deleteDraftJournalEntry(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف مسودة القيد' });
  })
);

phase2Routes.post(
  '/journal-entries/:id/post',
  requirePermission('journal_entries', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف القيد غير صالح' });
    const existing = await prisma.journalEntry.findUnique({
      where: { id },
      include: { lines: { select: { branchId: true } } },
    });
    if (!existing) return res.status(404).json({ error: 'القيد المحاسبي غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    for (const l of existing.lines) {
      if (!(await enforceBranchAccess(req, res, l.branchId))) return;
    }
    res.json(await postManualJournalEntry(id, req.auth!.id));
  })
);

phase2Routes.post(
  '/journal-entries/:id/reverse',
  requirePermission('journal_entries', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف القيد غير صالح' });
    const existing = await prisma.journalEntry.findUnique({
      where: { id },
      include: { lines: { select: { branchId: true } } },
    });
    if (!existing) return res.status(404).json({ error: 'القيد المحاسبي غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    for (const l of existing.lines) {
      if (!(await enforceBranchAccess(req, res, l.branchId))) return;
    }
    const body = parseOptionalReversalBody(req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await reverseJournalEntry(id, body, auth.id, auth.username));
  })
);

// ==================== Customer Receipt Vouchers ====================
phase2Routes.get(
  '/receipt-vouchers',
  requireAnyView(['receipt_vouchers', 'customers', 'reports_customers']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    let items = await getReceiptVouchers(branchId);
    if (q.status) items = items.filter((v: any) => v.status === q.status);
    if (q.from) items = items.filter((v: any) => v.date >= q.from!);
    if (q.to) items = items.filter((v: any) => v.date <= q.to!);
    res.json(
      applyListFilterAndPage(
        items,
        q,
        (v: any, s) =>
          String(v.no).includes(s) ||
          (v.customerName ?? '').toLowerCase().includes(s) ||
          (v.referenceNo ?? '').toLowerCase().includes(s)
      )
    );
  })
);

phase2Routes.post(
  '/receipt-vouchers',
  requirePermission('receipt_vouchers', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(receiptVoucherSchema, req, res);
    if (!body) return;
    const effBranch = canAccessAllBranches(auth)
      ? resolveRequiredBranchId([body.branchId])
      : auth.branchId;
    if (!(await enforceBranchAccess(req, res, effBranch))) return;
    res.status(201).json(
      await saveReceiptVoucher(null, { ...body, branchId: effBranch }, auth.id, auth.username)
    );
  })
);

phase2Routes.put(
  '/receipt-vouchers/:id',
  requirePermission('receipt_vouchers', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند القبض غير صالح' });
    const existing = await prisma.receiptVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند القبض غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseBody(receiptVoucherSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(
      await saveReceiptVoucher(id, { ...body, branchId: existing.branchId }, auth.id, auth.username)
    );
  })
);

phase2Routes.delete(
  '/receipt-vouchers/:id',
  requirePermission('receipt_vouchers', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند القبض غير صالح' });
    const existing = await prisma.receiptVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند القبض غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    await deleteReceiptVoucher(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف سند القبض' });
  })
);

phase2Routes.post(
  '/receipt-vouchers/:id/post',
  requirePermission('receipt_vouchers', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند القبض غير صالح' });
    const existing = await prisma.receiptVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند القبض غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const auth = req.auth!;
    res.json(await postReceiptVoucher(id, auth.id, auth.username));
  })
);

phase2Routes.post(
  '/receipt-vouchers/:id/reverse',
  requirePermission('receipt_vouchers', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند القبض غير صالح' });
    const existing = await prisma.receiptVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند القبض غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseOptionalReversalBody(req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await reverseReceiptVoucher(id, body, auth.id, auth.username));
  })
);

// ==================== Supplier & General Payment Vouchers ====================
phase2Routes.get(
  '/payment-vouchers',
  requireAnyView(['payment_vouchers', 'suppliers', 'reports_suppliers']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    let items = await getPaymentVouchers(branchId);
    if (q.status) items = items.filter((v: any) => v.status === q.status);
    if (q.from) items = items.filter((v: any) => v.date >= q.from!);
    if (q.to) items = items.filter((v: any) => v.date <= q.to!);
    res.json(
      applyListFilterAndPage(
        items,
        q,
        (v: any, s) =>
          String(v.no).includes(s) ||
          (v.supplierName ?? '').toLowerCase().includes(s) ||
          (v.payeeName ?? '').toLowerCase().includes(s) ||
          (v.referenceNo ?? '').toLowerCase().includes(s)
      )
    );
  })
);

phase2Routes.post(
  '/payment-vouchers',
  requirePermission('payment_vouchers', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(paymentVoucherSchema, req, res);
    if (!body) return;
    const effBranch = canAccessAllBranches(auth)
      ? resolveRequiredBranchId([body.branchId])
      : auth.branchId;
    if (!(await enforceBranchAccess(req, res, effBranch))) return;
    res.status(201).json(
      await savePaymentVoucher(null, { ...body, branchId: effBranch }, auth.id, auth.username)
    );
  })
);

phase2Routes.put(
  '/payment-vouchers/:id',
  requirePermission('payment_vouchers', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند الصرف غير صالح' });
    const existing = await prisma.paymentVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند الصرف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseBody(paymentVoucherSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(
      await savePaymentVoucher(id, { ...body, branchId: existing.branchId }, auth.id, auth.username)
    );
  })
);

phase2Routes.delete(
  '/payment-vouchers/:id',
  requirePermission('payment_vouchers', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند الصرف غير صالح' });
    const existing = await prisma.paymentVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند الصرف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    await deletePaymentVoucher(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف سند الصرف' });
  })
);

phase2Routes.post(
  '/payment-vouchers/:id/post',
  requirePermission('payment_vouchers', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند الصرف غير صالح' });
    const existing = await prisma.paymentVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند الصرف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const auth = req.auth!;
    res.json(await postPaymentVoucher(id, auth.id, auth.username));
  })
);

phase2Routes.post(
  '/payment-vouchers/:id/reverse',
  requirePermission('payment_vouchers', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف سند الصرف غير صالح' });
    const existing = await prisma.paymentVoucher.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'سند الصرف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseOptionalReversalBody(req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await reversePaymentVoucher(id, body, auth.id, auth.username));
  })
);

// ==================== Expenses ====================
phase2Routes.get(
  '/expenses',
  requireAnyView(['expenses', 'payment_vouchers', 'reports_financial']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    let items = await getExpenses(branchId);
    if (q.status) items = items.filter((v: any) => v.status === q.status);
    if (q.from) items = items.filter((v: any) => v.date >= q.from!);
    if (q.to) items = items.filter((v: any) => v.date <= q.to!);
    res.json(
      applyListFilterAndPage(
        items,
        q,
        (v: any, s) =>
          String(v.no).includes(s) ||
          (v.expenseAccountName ?? '').toLowerCase().includes(s) ||
          (v.payeeName ?? '').toLowerCase().includes(s)
      )
    );
  })
);

phase2Routes.post(
  '/expenses',
  requirePermission('expenses', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(expenseSchema, req, res);
    if (!body) return;
    const effBranch = canAccessAllBranches(auth)
      ? resolveRequiredBranchId([body.branchId])
      : auth.branchId;
    if (!(await enforceBranchAccess(req, res, effBranch))) return;
    res.status(201).json(
      await saveExpense(null, { ...body, branchId: effBranch }, auth.id, auth.username)
    );
  })
);

phase2Routes.put(
  '/expenses/:id',
  requirePermission('expenses', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المصروف غير صالح' });
    const existing = await prisma.expense.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'المصروف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseBody(expenseSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(
      await saveExpense(id, { ...body, branchId: existing.branchId }, auth.id, auth.username)
    );
  })
);

phase2Routes.delete(
  '/expenses/:id',
  requirePermission('expenses', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المصروف غير صالح' });
    const existing = await prisma.expense.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'المصروف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    await deleteExpense(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف المصروف' });
  })
);

phase2Routes.post(
  '/expenses/:id/post',
  requirePermission('expenses', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المصروف غير صالح' });
    const existing = await prisma.expense.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'المصروف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const auth = req.auth!;
    res.json(await postExpense(id, auth.id, auth.username));
  })
);

phase2Routes.post(
  '/expenses/:id/reverse',
  requirePermission('expenses', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المصروف غير صالح' });
    const existing = await prisma.expense.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'المصروف غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseOptionalReversalBody(req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await reverseExpense(id, body, auth.id, auth.username));
  })
);

// ==================== Opening Balances ====================
phase2Routes.get(
  '/opening-balances',
  requirePermission('opening_balances', 'view'),
  asyncHandler(async (_req, res) => {
    res.json(await getOpeningBalances());
  })
);

phase2Routes.post(
  '/opening-balances',
  requirePermission('opening_balances', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(openingBalanceBatchSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.status(201).json(await saveOpeningBalance(null, body, auth.id, auth.username));
  })
);

phase2Routes.put(
  '/opening-balances/:id',
  requirePermission('opening_balances', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الدفعة غير صالح' });
    const body = parseBody(openingBalanceBatchSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await saveOpeningBalance(id, body, auth.id, auth.username));
  })
);

phase2Routes.delete(
  '/opening-balances/:id',
  requirePermission('opening_balances', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الدفعة غير صالح' });
    await deleteOpeningBalance(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف دفعة الأرصدة الافتتاحية' });
  })
);

phase2Routes.post(
  '/opening-balances/:id/post',
  requirePermission('opening_balances', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الدفعة غير صالح' });
    const auth = req.auth!;
    res.json(await postOpeningBalance(id, auth.id, auth.username));
  })
);

phase2Routes.post(
  '/opening-balances/:id/reverse',
  requirePermission('opening_balances', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الدفعة غير صالح' });
    const body = parseOptionalReversalBody(req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await reverseOpeningBalance(id, body, auth.id, auth.username));
  })
);

// ==================== Fiscal Years & Financial Periods ====================
phase2Routes.get(
  '/fiscal-years',
  requireAnyView(['fiscal_periods', 'opening_balances', 'journal_entries']),
  asyncHandler(async (_req, res) => {
    res.json(await getFiscalYears());
  })
);

phase2Routes.post(
  '/fiscal-years',
  requirePermission('fiscal_periods', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(fiscalYearCreateSchema, req, res);
    if (!body) return;
    res.status(201).json(await createFiscalYear(body, req.auth!.id));
  })
);

phase2Routes.post(
  '/fiscal-years/:id/close',
  requirePermission('fiscal_periods', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف السنة المالية غير صالح' });
    const auth = req.auth!;
    res.json(await closeFiscalYear(id, auth.id, auth.username));
  })
);

phase2Routes.get(
  '/financial-periods/:id/close-preview',
  requirePermission('fiscal_periods', 'view'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفترة المالية غير صالح' });
    res.json(await previewClosePeriod(id));
  })
);

phase2Routes.post(
  '/financial-periods/:id/close',
  requirePermission('fiscal_periods', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفترة المالية غير صالح' });
    const auth = req.auth!;
    res.json(await closePeriod(id, auth.id, auth.username));
  })
);

phase2Routes.post(
  '/financial-periods/:id/reopen',
  requirePermission('fiscal_periods', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفترة المالية غير صالح' });
    const body = parseBody(reopenPeriodSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await reopenPeriod(id, body.reason, auth.id, auth.username));
  })
);

// ==================== Aging & Cash/Bank Reports ====================
phase2Routes.get(
  '/reports/aging',
  requireAnyView([
    'reports_aging',
    'reports_customers',
    'reports_suppliers',
    'reports_financial',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const rawType = typeof req.query.type === 'string' ? req.query.type : 'customer';
    const type = rawType === 'supplier' ? 'supplier' : 'customer';
    const asOf =
      typeof req.query.asOf === 'string'
        ? req.query.asOf
        : typeof req.query.asOfDate === 'string'
          ? req.query.asOfDate
          : null;
    const rawBranch = parseStrictOptionalPositiveId(req.query.branchId, 'الفرع');
    if (rawBranch !== null && !(await enforceBranchAccess(req, res, rawBranch))) {
      return;
    }
    const branchId = canAccessAllBranches(auth) ? rawBranch : auth.branchId;
    res.json(await getAgingReport(type, asOf, branchId));
  })
);

phase2Routes.get(
  '/reports/cash-bank',
  requireAnyView([
    'reports_aging',
    'reports_financial',
    'receipt_vouchers',
    'payment_vouchers',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const fromDate =
      typeof req.query.from === 'string'
        ? req.query.from
        : typeof req.query.fromDate === 'string'
          ? req.query.fromDate
          : null;
    const toDate =
      typeof req.query.to === 'string'
        ? req.query.to
        : typeof req.query.toDate === 'string'
          ? req.query.toDate
          : null;
    const rawBranch = parseStrictOptionalPositiveId(req.query.branchId, 'الفرع');
    if (rawBranch !== null && !(await enforceBranchAccess(req, res, rawBranch))) {
      return;
    }
    const branchId = canAccessAllBranches(auth) ? rawBranch : auth.branchId;
    res.json(await getCashBankSummary(fromDate, toDate, branchId));
  })
);

export default phase2Routes;
