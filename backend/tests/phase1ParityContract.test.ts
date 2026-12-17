import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { createApp } from '../src/app';
import { prisma, dec, toBaseDec } from '../src/services/accountingService';
import { computeLineTax } from '../src/services/taxPhase4Service';
import { getTaxReconciliationReport } from '../src/services/reportingPhase4Service';
import { BackendBranchResolver } from '../src/services/branchResolution';
import { hashPassword } from '../src/utils/password';
import { clearRateLimitStores } from '../src/middleware/rateLimit';

process.env.NODE_ENV = 'test';
process.env.JWT_SECRET =
  'test-only-ephemeral-jwt-signing-key-at-least-64-characters-long-123456';

function loadSharedParityFixtures(): any {
  const fixturePath = path.resolve(__dirname, '../../fixtures/phase1_parity_fixtures.json');
  return JSON.parse(fs.readFileSync(fixturePath, 'utf8'));
}

/**
 * Shared Golden Scenario & REST Validation Parity Contract Test:
 * Loads `/fixtures/phase1_parity_fixtures.json` identically with Android's
 * `Phase1TaxReconciliationRobolectricTest` to guarantee symmetric *Decimal responses,
 * non-61* systemTag discovery, return parent branch fallback, Aging/CashBank/Financial
 * branch filtering, and strict HTTP 400 validation across both modes.
 */
test('Parity Contract: External HTTP routes match shared /fixtures/phase1_parity_fixtures.json contract', async () => {
  const fixtures = loadSharedParityFixtures();
  assert.equal(fixtures.scenarios.length, 15, 'Shared parity fixture must define all 15 scenarios');
  const gp = fixtures.goldenPeriod;
  const np = gp.nonPrefixAccounts;

  clearRateLimitStores();
  const pwHash = await hashPassword('admin123');
  const p = prisma as any;

  const accounts = [
    { id: 1, code: '1101', name: 'الصندوق', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: true, systemTag: null, systemAccountMap: { key: 'CASH' } },
    { id: 2, code: '6000', name: 'الضرائب', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: false, isActive: true, parentId: null, isSystem: true, systemTag: null },
    { id: 10, code: np.taggedOutput.code, name: np.taggedOutput.name, type: np.taggedOutput.type, normalBalance: np.taggedOutput.normalBalance, isLeaf: true, isActive: true, parentId: 2, isSystem: true, systemTag: np.taggedOutput.systemTag, systemAccountMap: { key: 'TAX_OUTPUT' } },
    { id: 11, code: np.taggedInput.code, name: np.taggedInput.name, type: np.taggedInput.type, normalBalance: np.taggedInput.normalBalance, isLeaf: true, isActive: true, parentId: 2, isSystem: true, systemTag: np.taggedInput.systemTag, systemAccountMap: { key: 'TAX_INPUT' } },
    { id: 12, code: np.configOutput.code, name: np.configOutput.name, type: np.configOutput.type, normalBalance: np.configOutput.normalBalance, isLeaf: true, isActive: true, parentId: 2, isSystem: false, systemTag: null },
    { id: 13, code: np.configInput.code, name: np.configInput.name, type: np.configInput.type, normalBalance: np.configInput.normalBalance, isLeaf: true, isActive: true, parentId: 2, isSystem: false, systemTag: null },
    { id: 20, code: '4101', name: 'مبيعات', type: 'REVENUE', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: null, isSystem: true, systemTag: null, systemAccountMap: { key: 'REVENUE' } },
    { id: 21, code: '1104', name: 'المخزون', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: true, systemTag: null, systemAccountMap: { key: 'INVENTORY' } },
    { id: 22, code: '5201', name: 'مصروفات عامة', type: 'EXPENSE', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: false, systemTag: null, systemAccountMap: { key: 'EXPENSE' } },
    { id: 23, code: np.unrelatedDecoyWithTaxWordInName.code, name: np.unrelatedDecoyWithTaxWordInName.name, type: 'EXPENSE', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: false, systemTag: null },
  ];

  const taxConfigs = [
    { id: 1, code: 'VAT15', name: 'ضريبة القيمة المضافة', rate: dec('0.15'), taxType: 'VAT', isDefault: true, isActive: true, salesAccountId: 10, purchaseAccountId: 11 },
    { id: 2, code: 'VAT5', name: 'ضريبة 5%', rate: dec('0.05'), taxType: 'VAT', isDefault: false, isActive: true, salesAccountId: 12, purchaseAccountId: 13 },
  ];

  const invoicePurchases = [
    {
      id: 1, invoiceNo: 101, date: new Date('2026-02-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(2000), discountTotal: dec(0), taxableAmount: dec(2000), taxAmount: dec('100.00'), netAmount: dec('2100.00'), baseNetAmount: dec('2100.00'),
      paidAmount: dec('2100.00'), paymentType: 'cash',
      taxConfigId: 2, taxCode: 'VAT5', taxName: 'ضريبة 5%', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 2, invoiceNo: 102, date: new Date('2026-06-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(400), discountTotal: dec(0), taxableAmount: dec(400), taxAmount: dec('20.00'), netAmount: dec('420.00'), baseNetAmount: dec('420.00'),
      paidAmount: dec('420.00'), paymentType: 'cash',
      taxConfigId: 2, taxCode: 'VAT5', taxName: 'ضريبة 5%', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  ];

  const invoiceSales = [
    {
      id: 1, no: 201, date: new Date('2026-02-10T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(1000), discountTotal: dec(0), taxableAmount: dec(1000), taxAmount: dec('150.00'), netAmount: dec('1150.00'), baseNetAmount: dec('1150.00'),
      paidAmount: dec('1150.00'), paymentType: 'cash',
      taxConfigId: 1, taxCode: 'VAT15', taxName: 'ضريبة 15%', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 2, no: 202, date: new Date('2026-06-10T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(600), discountTotal: dec(0), taxableAmount: dec(600), taxAmount: dec('90.00'), netAmount: dec('690.00'), baseNetAmount: dec('690.00'),
      paidAmount: dec('690.00'), paymentType: 'cash',
      taxConfigId: 1, taxCode: 'VAT15', taxName: 'ضريبة 15%', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  ];

  // Sales Return in June with branchId=null & warehouseId=null referencing invoiceSales#2 (branchId=1) -> parent fallback!
  const salesReturns = [
    {
      id: 1, returnNo: 401, date: new Date('2026-06-20T00:00:00Z'), status: 'posted', branchId: null, warehouseId: null, saleId: 2,
      exchangeRate: dec(1), totalAmount: dec(100), discountTotal: dec(0), taxableAmount: dec(100), taxAmount: dec('15.00'), netAmount: dec('115.00'), baseNetAmount: dec('115.00'),
      taxConfigId: 1, taxCode: 'VAT15', taxName: 'ضريبة 15%', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  ];

  const expenses = [
    {
      id: 1, no: 301, date: new Date('2026-06-15T00:00:00Z'), status: 'posted', branchId: 1,
      expenseAccountId: 22, expenseAccount: { id: 22, code: '5201', name: 'مصروفات عامة' },
      paymentMode: 'PAID', category: 'مصروفات', description: 'مصروف يونيو',
      exchangeRate: dec(1), amount: dec(200), taxableAmount: dec(200), taxAmount: dec('10.00'), netAmount: dec('210.00'), baseNetAmount: dec('210.00'),
      taxConfigId: 2, taxCode: 'VAT5', taxName: 'ضريبة 5%', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false,
      journalEntryId: 5,
    },
  ];

  const journalEntries = [
    { id: 1, entryNo: 1, date: new Date('2026-02-05T00:00:00Z'), sourceType: 'INVOICE_PURCHASE', sourceId: 1, branchId: 1, status: 'posted', reversalOfId: null, description: 'شراء فبراير' },
    { id: 2, entryNo: 2, date: new Date('2026-02-10T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 1, branchId: 1, status: 'posted', reversalOfId: null, description: 'بيع فبراير' },
    { id: 3, entryNo: 3, date: new Date('2026-06-05T00:00:00Z'), sourceType: 'INVOICE_PURCHASE', sourceId: 2, branchId: 1, status: 'posted', reversalOfId: null, description: 'شراء يونيو' },
    { id: 4, entryNo: 4, date: new Date('2026-06-10T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 2, branchId: 1, status: 'posted', reversalOfId: null, description: 'بيع يونيو' },
    { id: 5, entryNo: 5, date: new Date('2026-06-15T00:00:00Z'), sourceType: 'EXPENSE', sourceId: 1, branchId: 1, status: 'posted', reversalOfId: null, description: 'مصروف يونيو' },
    { id: 6, entryNo: 6, date: new Date('2026-06-20T00:00:00Z'), sourceType: 'SALES_RETURN', sourceId: 1, branchId: null, status: 'posted', reversalOfId: null, description: 'مرتجع مبيعات يونيو' },
    { id: 7, entryNo: 7, date: new Date('2026-06-22T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'رسوم بلدية غير مستردة' },
  ];

  const journalLines = [
    // JE 1: Pur 2000 + Tax 100 = Cash 2100
    { id: 1, journalEntryId: 1, accountId: 21, debit: dec('2000.00'), credit: dec(0), branchId: 1 },
    { id: 2, journalEntryId: 1, accountId: 13, debit: dec('100.00'), credit: dec(0), branchId: 1 },
    { id: 3, journalEntryId: 1, accountId: 1, debit: dec(0), credit: dec('2100.00'), branchId: 1 },
    // JE 2: Cash 1150 = Rev 1000 + Tax 150
    { id: 4, journalEntryId: 2, accountId: 1, debit: dec('1150.00'), credit: dec(0), branchId: 1 },
    { id: 5, journalEntryId: 2, accountId: 20, debit: dec(0), credit: dec('1000.00'), branchId: 1 },
    { id: 6, journalEntryId: 2, accountId: 10, debit: dec(0), credit: dec('150.00'), branchId: 1 },
    // JE 3: Pur 400 + Tax 20 = Cash 420
    { id: 7, journalEntryId: 3, accountId: 21, debit: dec('400.00'), credit: dec(0), branchId: 1 },
    { id: 8, journalEntryId: 3, accountId: 13, debit: dec('20.00'), credit: dec(0), branchId: 1 },
    { id: 9, journalEntryId: 3, accountId: 1, debit: dec(0), credit: dec('420.00'), branchId: 1 },
    // JE 4: Cash 690 = Rev 600 + Tax 90
    { id: 10, journalEntryId: 4, accountId: 1, debit: dec('690.00'), credit: dec(0), branchId: 1 },
    { id: 11, journalEntryId: 4, accountId: 20, debit: dec(0), credit: dec('600.00'), branchId: 1 },
    { id: 12, journalEntryId: 4, accountId: 10, debit: dec(0), credit: dec('90.00'), branchId: 1 },
    // JE 5: Exp 200 + Tax 10 = Cash 210
    { id: 13, journalEntryId: 5, accountId: 22, debit: dec('200.00'), credit: dec(0), branchId: 1 },
    { id: 14, journalEntryId: 5, accountId: 13, debit: dec('10.00'), credit: dec(0), branchId: 1 },
    { id: 15, journalEntryId: 5, accountId: 1, debit: dec(0), credit: dec('210.00'), branchId: 1 },
    // JE 6: Sales Return 100 + Tax 15 = Cash 115
    { id: 16, journalEntryId: 6, accountId: 20, debit: dec('100.00'), credit: dec(0), branchId: null },
    { id: 17, journalEntryId: 6, accountId: 10, debit: dec('15.00'), credit: dec(0), branchId: null },
    { id: 18, journalEntryId: 6, accountId: 1, debit: dec(0), credit: dec('115.00'), branchId: null },
    // JE 7: Decoy expense 50 on account 5299 ("ضريبة بلدية") -> MUST NOT pollute Tax Reconciliation!
    { id: 19, journalEntryId: 7, accountId: 23, debit: dec('50.00'), credit: dec(0), branchId: 1 },
    { id: 20, journalEntryId: 7, accountId: 1, debit: dec(0), credit: dec('50.00'), branchId: 1 },
  ];

  const user = {
    id: 1, no: 1, username: 'admin', name: 'المدير', email: 'admin@albasit.sa', password: pwHash,
    isActive: true, branchId: null, tokenVersion: 1, branch: null,
    userRoles: [{
      role: {
        name: 'مدير النظام',
        rolePermissions: [
          '*:*', 'dashboard:view', 'chart_of_accounts:view', 'reports_financial:view', 'reports_tax:view', 'reports_tax:print', 'reports_aging:view', 'settings_branches:view',
        ].map((code) => ({ permission: { code, name: code } })),
      },
    }],
  };

  const filterByDate = (arr: any[], f: any) =>
    arr.filter((s) => {
      const iso = s.date.toISOString().slice(0, 10);
      if (f?.gte && iso < new Date(f.gte).toISOString().slice(0, 10)) return false;
      if (f?.lte && iso > new Date(f.lte).toISOString().slice(0, 10)) return false;
      return true;
    });

  p.user = { findUnique: async () => user };
  p.revokedToken = { findUnique: async () => null, deleteMany: async () => ({ count: 0 }) };
  p.branch = { findMany: async () => [{ id: 1, no: 1, name: 'الفرع الرئيسي' }] };
  p.warehouse = { findMany: async () => [{ id: 1, branchId: 1 }] };
  p.customer = { findMany: async () => [], findUnique: async () => null };
  p.supplier = { findMany: async () => [], findUnique: async () => null };
  p.currency = { findMany: async () => [{ id: 1, code: 'SAR', name: 'ريال', isDefault: true, decimal: 2, exchangeRate: dec(1) }] };
  p.account = {
    findMany: async (args?: any) => {
      const where = args?.where;
      return accounts.filter((a) => {
        if (!where) return true;
        if (Array.isArray(where.code?.in)) return where.code.in.includes(a.code);
        return true;
      });
    },
    findUnique: async (args: any) => accounts.find((a) => a.id === args?.where?.id) ?? null,
  };
  p.systemAccountMap = {
    findUnique: async (args: any) => {
      if (args?.where?.key === 'TAX_OUTPUT') return { key: 'TAX_OUTPUT', accountId: 10 };
      if (args?.where?.key === 'TAX_INPUT') return { key: 'TAX_INPUT', accountId: 11 };
      return null;
    },
  };
  p.taxConfig = { findMany: async () => taxConfigs };
  p.invoiceSales = {
    findMany: async (args?: any) =>
      filterByDate(invoiceSales, args?.where?.date).map((s) => ({ ...s, customer: s.customer ?? null, items: s.items ?? [] })),
  };
  p.invoicePurchase = {
    findMany: async (args?: any) =>
      filterByDate(invoicePurchases, args?.where?.date).map((s) => ({ ...s, supplier: s.supplier ?? null, items: s.items ?? [] })),
  };
  p.salesReturn = {
    findMany: async (args?: any) =>
      filterByDate(salesReturns, args?.where?.date).map((s) => ({ ...s, customer: s.customer ?? null, items: s.items ?? [] })),
  };
  p.purchaseReturn = { findMany: async () => [] };
  p.expense = { findMany: async (args?: any) => filterByDate(expenses, args?.where?.date) };
  p.journalEntry = {
    findMany: async () => journalEntries.map((j) => ({ ...j, lines: journalLines.filter((l) => l.journalEntryId === j.id) })),
  };
  p.journalLine = {
    findMany: async (args?: any) => {
      const accId = args?.where?.accountId;
      return journalLines
        .filter((l) => accId == null || l.accountId === accId)
        .map((l) => ({ ...l, journalEntry: journalEntries.find((j) => j.id === l.journalEntryId)! }));
    },
  };
  p.glBalance = { findMany: async () => [] };
  p.receiptVoucher = { findMany: async () => [] };
  p.paymentVoucher = { findMany: async () => [] };
  p.inventoryAdjustment = { findMany: async () => [] };
  p.warehouseTransfer = { findMany: async () => [] };
  p.inventoryPolicy = {
    findUnique: async () => ({ id: 1, key: 'DEFAULT', costingMethod: 'FIFO', allowNegativeStock: false, expiryAlertDays: 30 }),
  };
  p.financialPeriod = { findMany: async () => [] };
  p.stockCountSession = { findMany: async () => [] };
  p.stockReservation = { findMany: async () => [] };
  p.stockAlert = { findMany: async () => [] };
  p.product = { findMany: async () => [], count: async () => 0 };
  p.productBatch = { findMany: async () => [] };
  p.productStock = { findMany: async () => [] };
  p.stockMovement = { findMany: async () => [] };
  p.auditLog = { create: async () => ({ id: 1 }) };

  const app = createApp();
  const server = http.createServer(app);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', () => resolve()));
  const addr = server.address() as any;
  const baseUrl = `http://127.0.0.1:${addr.port}/api/v1`;

  try {
    const loginRes = await fetch(`${baseUrl}/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'admin123' }),
    });
    assert.equal(loginRes.status, 200);
    const { token } = (await loginRes.json()) as any;
    const headers = { Authorization: `Bearer ${token}` };

    const qs = `fromDate=${gp.fromDate}&toDate=${gp.toDate}&branchId=${gp.branchId}`;

    // 1. Tax Report (Scenario 01 & 06)
    const taxDto: any = await (await fetch(`${baseUrl}/reports/tax?${qs}`, { headers })).json();
    assert.equal(taxDto.netOutputTaxDecimal, gp.expected.taxReport.netOutputTaxDecimal);
    assert.equal(taxDto.netRecoverableInputTaxDecimal, gp.expected.taxReport.netRecoverableInputTaxDecimal);
    assert.equal(taxDto.netTaxPayableDecimal, gp.expected.taxReport.netTaxPayableDecimal);
    for (const excluded of gp.expected.taxReport.excludedAccountCodes) {
      assert.equal(taxDto.byAccount.some((b: any) => b.accountCode === excluded), false);
    }

    // 2. Tax Reconciliation Report (Scenario 01 & 14)
    const reconDto: any = await (await fetch(`${baseUrl}/reports/tax-reconciliation?${qs}`, { headers })).json();
    assert.equal(reconDto.isFullyReconciled, gp.expected.taxReconciliation.isFullyReconciled);
    assert.equal(reconDto.outputTaxGlBalanceDecimal, gp.expected.taxReconciliation.outputTaxGlBalanceDecimal);
    assert.equal(reconDto.inputTaxGlBalanceDecimal, gp.expected.taxReconciliation.inputTaxGlBalanceDecimal);
    assert.equal(reconDto.netGlPayableDecimal, gp.expected.taxReconciliation.netGlPayableDecimal);
    assert.equal(reconDto.glOpeningNetPayableDecimal, gp.expected.taxReconciliation.glOpeningNetPayableDecimal);
    assert.equal(reconDto.glClosingNetPayableDecimal, gp.expected.taxReconciliation.glClosingNetPayableDecimal);
    assert.equal(reconDto.hasBranchResolutionIssues, gp.expected.taxReconciliation.hasBranchResolutionIssues);
    assert.equal(reconDto.glBalanceCheckSupported, true);
    assert.equal(reconDto.glBalanceCheckApplied, false);
    assert.equal(reconDto.glBalanceCheckStatus, 'SKIPPED_PARTIAL_OR_BRANCH_FILTER');
    assert.ok(typeof reconDto.glBalanceSkippedReason === 'string' && reconDto.glBalanceSkippedReason.length > 0);

    // 3. Trial Balance & General Ledger & Account Ledger & Accounts Tree
    const tbDto: any = await (await fetch(`${baseUrl}/reports/trial-balance?${qs}`, { headers })).json();
    assert.equal(tbDto.isBalanced, gp.expected.trialBalance.isBalanced);
    assert.equal(tbDto.differenceDecimal, gp.expected.trialBalance.differenceDecimal);

    const glDto: any = await (await fetch(`${baseUrl}/reports/general-ledger?accountId=13&${qs}`, { headers })).json();
    assert.equal(glDto.openingBalanceDecimal, gp.expected.vat5InputLedger.openingBalanceDecimal);
    assert.equal(glDto.totalDebitDecimal, gp.expected.vat5InputLedger.totalDebitDecimal);
    assert.equal(glDto.closingBalanceDecimal, gp.expected.vat5InputLedger.closingBalanceDecimal);

    const accLedgerDto: any = await (await fetch(`${baseUrl}/accounts/13/ledger?${qs}`, { headers })).json();
    assert.equal(accLedgerDto.openingBalanceDecimal, gp.expected.vat5InputLedger.openingBalanceDecimal);
    assert.equal(accLedgerDto.closingBalanceDecimal, gp.expected.vat5InputLedger.closingBalanceDecimal);

    const accountsArr: any[] = await (await fetch(`${baseUrl}/accounts?branchId=${gp.branchId}`, { headers })).json();
    const vat5InAcc = accountsArr.find((a) => a.code === np.configInput.code);
    assert.equal(vat5InAcc.balanceDecimal, gp.expected.vat5InputLedger.closingBalanceDecimal);

    // 4. Financial, Aging, Cash-Bank & Dashboard Summary branchId + *Decimal parity
    const finDto: any = await (await fetch(`${baseUrl}/reports/financial?branchId=${gp.branchId}`, { headers })).json();
    assert.equal(typeof finDto.totalRevenueDecimal, 'string');
    assert.equal(typeof finDto.totalAssetsDecimal, 'string');

    const agingDto: any = await (await fetch(`${baseUrl}/reports/aging?branchId=${gp.branchId}`, { headers })).json();
    assert.equal(agingDto.branchId, gp.expected.agingReport.branchId);
    assert.equal(agingDto.grandTotalDecimal, gp.expected.agingReport.grandTotalDecimal);

    const cashBankDto: any = await (await fetch(`${baseUrl}/reports/cash-bank?branchId=${gp.branchId}`, { headers })).json();
    assert.equal(cashBankDto.branchId, gp.expected.cashBankSummary.branchId);
    assert.equal(typeof cashBankDto.totalNetBalanceDecimal, 'string');

    const dashRes = await fetch(`${baseUrl}/dashboard/summary?branchId=${gp.branchId}&fromDate=${gp.fromDate}&toDate=${gp.toDate}`, { headers });
    assert.equal(dashRes.status, 200);
    const dashDto: any = await dashRes.json();
    assert.equal(typeof dashDto.totalSalesDecimal, 'string');

    // 5. CSV export parity route
    const csvRes = await fetch(`${baseUrl}/reports/export?reportType=tax-reconciliation&format=csv&${qs}`, { headers });
    assert.equal(csvRes.status, 200);
    const csvBody = await csvRes.text();
    assert.ok(csvBody.includes(gp.expected.taxReconciliation.outputTaxGlBalanceDecimal));
    assert.ok(csvBody.includes(gp.expected.taxReconciliation.inputTaxGlBalanceDecimal));
    assert.ok(csvBody.includes(gp.expected.vat5InputLedger.closingBalanceDecimal));

    // 6. Strict REST branchId HTTP 400 validation & empty-to-null parity across all endpoints (Scenario 15)
    const strictEndpoints = [
      '/accounts',
      '/accounts/13/ledger',
      '/reports/tax-reconciliation',
      '/reports/tax',
      '/reports/trial-balance',
      '/reports/aging',
      '/reports/cash-bank',
      '/reports/financial',
      '/dashboard/summary',
    ];
    for (const ep of strictEndpoints) {
      const emptyRes = await fetch(`${baseUrl}${ep}?${fixtures.strictBranchValidation.emptyBranchQuery}`, { headers });
      assert.equal(emptyRes.status, 200, `${ep}?branchId= must treat empty param as null (HTTP 200)`);

      const dupRes = await fetch(`${baseUrl}${ep}?${fixtures.strictBranchValidation.duplicateBranchQuery}`, { headers });
      assert.equal(dupRes.status, 400, `${ep} duplicate branchId must return HTTP 400`);

      for (const bad of fixtures.strictBranchValidation.invalidBranchIds) {
        const res = await fetch(`${baseUrl}${ep}?branchId=${encodeURIComponent(bad)}`, { headers });
        assert.equal(res.status, 400, `${ep}?branchId=${JSON.stringify(bad)} must return HTTP 400`);
      }
    }
  } finally {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});

test('Parity Contract: Shared 15-scenario fixtures (KWD 3dp precision, empty period, reversal chains, glBalance status)', async () => {
  const fixtures = loadSharedParityFixtures();
  assert.equal(fixtures.scenarios.length, 15);

  // Scenario 03: KWD 3-decimal + 0.05555 fractional tax rate + 6-decimal FX rate exact parity
  const kwd = fixtures.kwdPrecision;
  const line = computeLineTax(
    {
      quantity: kwd.quantityDecimal,
      price: kwd.priceDecimal,
      discount: kwd.discountDecimal,
      taxRate: kwd.taxRateDecimal,
      isInclusive: false,
      isExempt: false,
    },
    kwd.decimalPlaces
  );
  assert.equal(line.effectiveRateDecimal, kwd.expectedEffectiveRateDecimal);
  assert.equal(line.taxableAmountDecimal, kwd.expectedTaxableAmountDecimal);
  assert.equal(line.taxAmountDecimal, kwd.expectedTaxAmountDecimal);
  assert.equal(line.netAmountDecimal, kwd.expectedNetAmountDecimal);
  const baseNet = toBaseDec(dec(line.netAmountDecimal), dec(kwd.exchangeRateDecimal), 2).toFixed(2);
  assert.equal(baseNet, kwd.expectedBaseNetAmountDecimal);

  // Scenario 04 & 14: Empty full-month period with empty glBalances -> APPLIED + exact "0.00" strings
  const p = prisma as any;
  p.account = {
    findMany: async () => [
      { id: 10, code: '6101', name: 'ضريبة المخرجات', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2, systemTag: 'TAX_OUTPUT', systemAccountMap: { key: 'TAX_OUTPUT' } },
      { id: 11, code: '6102', name: 'ضريبة المدخلات', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: 2, systemTag: 'TAX_INPUT', systemAccountMap: { key: 'TAX_INPUT' } },
    ],
  };
  p.taxConfig = { findMany: async () => [] };
  p.branch = { findMany: async () => [{ id: 1, no: 1, name: 'الفرع الرئيسي' }] };
  p.warehouse = { findMany: async () => [{ id: 1, branchId: 1 }] };
  p.invoiceSales = { findMany: async () => [] };
  p.salesReturn = { findMany: async () => [] };
  p.invoicePurchase = { findMany: async () => [] };
  p.purchaseReturn = { findMany: async () => [] };
  p.expense = { findMany: async () => [] };
  p.journalEntry = { findMany: async () => [] };
  p.journalLine = { findMany: async () => [] };
  p.glBalance = { findMany: async () => [] };
  const emptyFull = await getTaxReconciliationReport({ fromDate: '2024-12-01', toDate: '2024-12-31' });
  assert.equal(emptyFull.isFullyReconciled, true);
  assert.equal(emptyFull.netGlPayableDecimal, '0.00');
  assert.equal(emptyFull.glBalanceCheckStatus, 'APPLIED');
  assert.equal(emptyFull.glBalanceSkippedReason, null);

  // Scenario 08: All 10 reversal chain cases match shared reversalChainCases expectations
  const jeFixtures = [
    { id: 1000, sourceType: 'INVOICE_SALES', sourceId: 500, branchId: 2, reversalOfId: null, status: 'posted' },
    { id: 1001, sourceType: 'REVERSAL', sourceId: 1000, branchId: null, reversalOfId: 1000, status: 'posted' },
    { id: 1002, sourceType: 'REVERSAL', sourceId: 1001, branchId: null, reversalOfId: 1001, status: 'posted' },
    { id: 1003, sourceType: 'REVERSAL', sourceId: 1002, branchId: null, reversalOfId: 1002, status: 'posted' },
    { id: 1004, sourceType: 'REVERSAL', sourceId: 1003, branchId: null, reversalOfId: 1003, status: 'posted' },
    { id: 1005, sourceType: 'REVERSAL', sourceId: 1004, branchId: null, reversalOfId: 1004, status: 'posted' },
    { id: 1006, sourceType: 'REVERSAL', sourceId: 1005, branchId: null, reversalOfId: 1005, status: 'posted' },
    { id: 1007, sourceType: 'REVERSAL', sourceId: 1007, branchId: null, reversalOfId: 1007, status: 'posted' },
    { id: 1008, sourceType: 'REVERSAL', sourceId: 1009, branchId: null, reversalOfId: 1009, status: 'posted' },
    { id: 1009, sourceType: 'REVERSAL', sourceId: 1008, branchId: null, reversalOfId: 1008, status: 'posted' },
    { id: 1010, sourceType: 'REVERSAL', sourceId: 999999, branchId: null, reversalOfId: 999999, status: 'posted' },
    { id: 1011, sourceType: 'REVERSAL', sourceId: 1000, branchId: 1, reversalOfId: 1000, status: 'posted' },
    { id: 1012, sourceType: 'MANUAL', sourceId: 0, branchId: 2, reversalOfId: null, status: 'draft' },
    { id: 1013, sourceType: 'REVERSAL', sourceId: 1012, branchId: null, reversalOfId: 1012, status: 'posted' },
  ];
  const resolver = new BackendBranchResolver({
    warehouses: new Map([[1, { id: 1, branchId: 1 }], [2, { id: 2, branchId: 2 }]]),
    salesBranches: new Map([[500, 2]]),
    purchaseBranches: new Map(),
    salesReturnBranches: new Map(),
    purchaseReturnBranches: new Map(),
    receiptBranches: new Map(),
    paymentBranches: new Map(),
    expenseBranches: new Map(),
    adjustmentBranches: new Map(),
    transferBranches: new Map(),
    journalEntries: jeFixtures,
  });
  const byName: Record<string, number> = {
    NONE: 1000,
    LEVEL_1: 1001,
    LEVEL_2: 1002,
    DEPTH_5: 1005,
    DEPTH_EXCEEDED: 1006,
    DIRECT_CYCLE: 1007,
    INDIRECT_CYCLE: 1008,
    DANGLING_TARGET: 1010,
    BRANCH_CONFLICT: 1011,
    DRAFT_IN_CHAIN: 1013,
  };
  for (const c of fixtures.reversalChainCases) {
    const je = jeFixtures.find((x) => x.id === byName[c.name])!;
    const res = resolver.resolveJournalEntry(je);
    assert.equal(res.effectiveBranchId, c.expectedBranchId, `Chain ${c.name} effectiveBranchId mismatch`);
    assert.equal(res.issueCode, c.expectedIssueCode, `Chain ${c.name} issueCode mismatch`);
  }
});

