import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { Prisma } from '@prisma/client';
import { createApp } from '../src/app';
import { prisma, dec } from '../src/services/accountingService';
import { hashPassword } from '../src/utils/password';
import { clearRateLimitStores } from '../src/middleware/rateLimit';

process.env.NODE_ENV = 'test';
process.env.JWT_SECRET =
  'test-only-ephemeral-jwt-signing-key-at-least-64-characters-long-123456';

/**
 * Shared Golden Scenario Parity Contract Test:
 * Uses the exact same fixture inputs and assertions as Android's
 * `Phase1TaxReconciliationRobolectricTest.phase1_localParityContractGoldenScenarioViaHttp`
 * to guarantee symmetric *Decimal responses across Local Mode and External Mode HTTP routes.
 */
test('Parity Contract: External HTTP routes match Android Local Mode golden scenario', async () => {
  clearRateLimitStores();
  const pwHash = await hashPassword('admin123');
  const p = prisma as any;

  const accounts = [
    { id: 1, code: '1101', name: 'الصندوق', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: true, systemAccountMap: { key: 'CASH' } },
    { id: 2, code: '6000', name: 'الضرائب', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: false, isActive: true, parentId: null, isSystem: true },
    { id: 10, code: '6101', name: 'ضريبة المخرجات', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2, isSystem: true, systemAccountMap: { key: 'TAX_OUTPUT' } },
    { id: 11, code: '6102', name: 'ضريبة المدخلات', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: 2, isSystem: true, systemAccountMap: { key: 'TAX_INPUT' } },
    { id: 12, code: '6103', name: 'ضريبة 5% مخرجات', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2, isSystem: false },
    { id: 13, code: '6104', name: 'ضريبة 5% مدخلات', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: 2, isSystem: false },
    { id: 20, code: '4101', name: 'مبيعات', type: 'REVENUE', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: null, isSystem: true },
    { id: 21, code: '1104', name: 'المخزون', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: true },
    { id: 22, code: '5201', name: 'مصروفات عامة', type: 'EXPENSE', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, isSystem: false },
  ];

  const taxConfigs = [
    { id: 1, code: 'VAT15', name: 'ضريبة القيمة المضافة', rate: dec('0.15'), taxType: 'VAT', isDefault: true, isActive: true, salesAccountId: 10, purchaseAccountId: 11 },
    { id: 2, code: 'VAT5', name: 'ضريبة 5%', rate: dec('0.05'), taxType: 'VAT', isDefault: false, isActive: true, salesAccountId: 12, purchaseAccountId: 13 },
  ];

  const invoicePurchases = [
    {
      id: 1, invoiceNo: 101, date: new Date('2026-02-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(2000), discountTotal: dec(0), taxableAmount: dec(2000), taxAmount: dec('100.00'), netAmount: dec('2100.00'), baseNetAmount: dec('2100.00'),
      taxConfigId: 2, taxCode: 'VAT5', taxName: 'ضريبة 5%', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 2, invoiceNo: 102, date: new Date('2026-06-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(400), discountTotal: dec(0), taxableAmount: dec(400), taxAmount: dec('20.00'), netAmount: dec('420.00'), baseNetAmount: dec('420.00'),
      taxConfigId: 2, taxCode: 'VAT5', taxName: 'ضريبة 5%', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  ];

  const invoiceSales = [
    {
      id: 1, no: 201, date: new Date('2026-02-10T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(1000), discountTotal: dec(0), taxableAmount: dec(1000), taxAmount: dec('150.00'), netAmount: dec('1150.00'), baseNetAmount: dec('1150.00'),
      taxConfigId: 1, taxCode: 'VAT15', taxName: 'ضريبة 15%', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 2, no: 202, date: new Date('2026-06-10T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(600), discountTotal: dec(0), taxableAmount: dec(600), taxAmount: dec('90.00'), netAmount: dec('690.00'), baseNetAmount: dec('690.00'),
      taxConfigId: 1, taxCode: 'VAT15', taxName: 'ضريبة 15%', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  ];

  const expenses = [
    {
      id: 1, no: 301, date: new Date('2026-06-15T00:00:00Z'), status: 'posted', branchId: 1,
      exchangeRate: dec(1), taxableAmount: dec(200), taxAmount: dec('10.00'), netAmount: dec('210.00'),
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
  ];

  const user = {
    id: 1, no: 1, username: 'admin', name: 'المدير', email: 'admin@albasit.sa', password: pwHash,
    isActive: true, branchId: null, tokenVersion: 1, branch: null,
    userRoles: [{
      role: {
        name: 'مدير النظام',
        rolePermissions: [
          '*:*', 'chart_of_accounts:view', 'reports_financial:view', 'reports_tax:view', 'reports_tax:print', 'settings_branches:view',
        ].map((code) => ({ permission: { code, name: code } })),
      },
    }],
  };

  p.user = { findUnique: async () => user };
  p.revokedToken = {
    findUnique: async () => null,
    deleteMany: async () => ({ count: 0 }),
  };
  p.branch = { findMany: async () => [{ id: 1, no: 1, name: 'الفرع الرئيسي' }] };
  p.warehouse = { findMany: async () => [{ id: 1, branchId: 1 }] };
  p.account = {
    findMany: async () => accounts,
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
    findMany: async (args?: any) => {
      const f = args?.where?.date;
      return invoiceSales.filter((s) => {
        const iso = s.date.toISOString().slice(0, 10);
        if (f?.gte && iso < new Date(f.gte).toISOString().slice(0, 10)) return false;
        if (f?.lte && iso > new Date(f.lte).toISOString().slice(0, 10)) return false;
        return true;
      });
    },
  };
  p.invoicePurchase = {
    findMany: async (args?: any) => {
      const f = args?.where?.date;
      return invoicePurchases.filter((s) => {
        const iso = s.date.toISOString().slice(0, 10);
        if (f?.gte && iso < new Date(f.gte).toISOString().slice(0, 10)) return false;
        if (f?.lte && iso > new Date(f.lte).toISOString().slice(0, 10)) return false;
        return true;
      });
    },
  };
  p.salesReturn = { findMany: async () => [] };
  p.purchaseReturn = { findMany: async () => [] };
  p.expense = {
    findMany: async (args?: any) => {
      const f = args?.where?.date;
      return expenses.filter((s) => {
        const iso = s.date.toISOString().slice(0, 10);
        if (f?.gte && iso < new Date(f.gte).toISOString().slice(0, 10)) return false;
        if (f?.lte && iso > new Date(f.lte).toISOString().slice(0, 10)) return false;
        return true;
      });
    },
  };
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

    const taxDto: any = await (await fetch(`${baseUrl}/reports/tax?fromDate=2026-06-01&toDate=2026-06-30&branchId=1`, { headers })).json();
    assert.equal(taxDto.netOutputTaxDecimal, '90.00');
    assert.equal(taxDto.netRecoverableInputTaxDecimal, '30.00');
    assert.equal(taxDto.netTaxPayableDecimal, '60.00');

    const reconDto: any = await (await fetch(`${baseUrl}/reports/tax-reconciliation?fromDate=2026-06-01&toDate=2026-06-30&branchId=1`, { headers })).json();
    assert.equal(reconDto.isFullyReconciled, true);
    assert.equal(reconDto.outputTaxGlBalanceDecimal, '90.00');
    assert.equal(reconDto.inputTaxGlBalanceDecimal, '30.00');
    assert.equal(reconDto.netGlPayableDecimal, '60.00');
    assert.equal(reconDto.glOpeningNetPayableDecimal, '50.00');
    assert.equal(reconDto.glClosingNetPayableDecimal, '110.00');

    const tbDto: any = await (await fetch(`${baseUrl}/reports/trial-balance?fromDate=2026-06-01&toDate=2026-06-30&branchId=1`, { headers })).json();
    assert.equal(tbDto.isBalanced, true);
    assert.equal(tbDto.differenceDecimal, '0.00');

    const glDto: any = await (await fetch(`${baseUrl}/reports/general-ledger?accountId=13&fromDate=2026-06-01&toDate=2026-06-30&branchId=1`, { headers })).json();
    assert.equal(glDto.openingBalanceDecimal, '100.00');
    assert.equal(glDto.totalDebitDecimal, '30.00');
    assert.equal(glDto.closingBalanceDecimal, '130.00');

    const accLedgerDto: any = await (await fetch(`${baseUrl}/accounts/13/ledger?fromDate=2026-06-01&toDate=2026-06-30&branchId=1`, { headers })).json();
    assert.equal(accLedgerDto.openingBalanceDecimal, '100.00');
    assert.equal(accLedgerDto.closingBalanceDecimal, '130.00');

    const accountsArr: any[] = await (await fetch(`${baseUrl}/accounts?branchId=1`, { headers })).json();
    const vat5InAcc = accountsArr.find((a) => a.code === '6104');
    assert.equal(vat5InAcc.balanceDecimal, '130.00');

    // CSV export parity route
    const csvRes = await fetch(`${baseUrl}/reports/export?reportType=tax-reconciliation&format=csv&fromDate=2026-06-01&toDate=2026-06-30&branchId=1`, { headers });
    assert.equal(csvRes.status, 200);
    const csvBody = await csvRes.text();
    assert.ok(csvBody.includes('90.00'));
    assert.ok(csvBody.includes('30.00'));
    assert.ok(csvBody.includes('130.00'));
  } finally {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});
