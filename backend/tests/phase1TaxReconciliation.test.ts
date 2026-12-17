import test, { beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { Prisma } from '@prisma/client';
import {
  createBalancedJournalEntry,
  prisma,
  dec,
} from '../src/services/accountingService';
import { getAccountLedger, getAccountsTree } from '../src/services/accountingPhase2Service';
import {
  getGeneralLedgerReport,
  getTaxReconciliationReport,
  getTaxReport,
  getTrialBalanceReport,
} from '../src/services/reportingPhase4Service';
import { aggregateDocumentLines, computeLineTax } from '../src/services/taxPhase4Service';
import { mapCurrencyDto, mapSalesInvoiceDto, mapSalesReturnDto } from '../src/mappers/dtoMappers';
import { BackendBranchResolver, BranchIssueCode } from '../src/services/branchResolution';

interface MockTaxState {
  accounts: any[];
  systemAccountMaps: any[];
  taxConfigs: any[];
  warehouses: any[];
  invoiceSales: any[];
  salesReturns: any[];
  invoicePurchases: any[];
  purchaseReturns: any[];
  expenses: any[];
  journalEntries: any[];
  journalLines: any[];
  glBalances: any[];
}

const state: MockTaxState = {
  accounts: [],
  systemAccountMaps: [],
  taxConfigs: [],
  warehouses: [],
  invoiceSales: [],
  salesReturns: [],
  invoicePurchases: [],
  purchaseReturns: [],
  expenses: [],
  journalEntries: [],
  journalLines: [],
  glBalances: [],
};

function matchesDateFilter(date: Date, filter: any): boolean {
  if (!filter) return true;
  const iso = date.toISOString().slice(0, 10);
  if (filter.gte && iso < new Date(filter.gte).toISOString().slice(0, 10)) return false;
  if (filter.lte && iso > new Date(filter.lte).toISOString().slice(0, 10)) return false;
  return true;
}

function matchesWhereSimple(row: any, where: any): boolean {
  if (!where) return true;
  for (const [k, v] of Object.entries(where)) {
    if (v === undefined) continue;
    if (k === 'OR' && Array.isArray(v)) {
      if (!v.some((sub) => matchesWhereSimple(row, sub))) return false;
      continue;
    }
    if (k === 'NOT') {
      if (matchesWhereSimple(row, v)) return false;
      continue;
    }
    if (k === 'date' && v && typeof v === 'object') {
      if (!matchesDateFilter(row.date, v)) return false;
      continue;
    }
    if (k === 'journalEntry' && v && typeof v === 'object') {
      const je = state.journalEntries.find((j) => j.id === row.journalEntryId);
      if (!je || !matchesWhereSimple(je, v)) return false;
      continue;
    }
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      const cond = v as any;
      if ('in' in cond) {
        if (!cond.in.includes(row[k])) return false;
        continue;
      }
      if ('notIn' in cond) {
        if (cond.notIn.includes(row[k])) return false;
        continue;
      }
    }
    if (row[k] !== v) return false;
  }
  return true;
}

function installPrismaTaxMock() {
  const p = prisma as any;
  p.account = {
    findMany: async (args?: any) =>
      state.accounts
        .filter((a) => matchesWhereSimple(a, args?.where))
        .map((a) => ({
          ...a,
          systemAccountMap: state.systemAccountMaps.find((m) => m.accountId === a.id) ?? null,
        })),
    findUnique: async (args: any) => {
      const found = state.accounts.find((a) => matchesWhereSimple(a, args?.where));
      return found
        ? {
            ...found,
            systemAccountMap: state.systemAccountMaps.find((m) => m.accountId === found.id) ?? null,
          }
        : null;
    },
  };
  p.systemAccountMap = {
    findUnique: async (args: any) =>
      state.systemAccountMaps.find((m) => m.key === args?.where?.key) ?? null,
  };
  p.taxConfig = {
    findMany: async (args?: any) =>
      state.taxConfigs.filter((t) => matchesWhereSimple(t, args?.where)),
  };
  p.branch = {
    findMany: async () => [
      { id: 1, no: 1, name: 'الفرع الرئيسي' },
      { id: 2, no: 2, name: 'الفرع الثاني' },
    ],
  };
  p.warehouse = {
    findMany: async () => state.warehouses,
  };
  p.customer = { findMany: async () => [] };
  p.supplier = { findMany: async () => [] };
  p.auditLog = { create: async () => ({ id: 1 }) };
  p.invoiceSales = {
    findMany: async (args?: any) =>
      state.invoiceSales
        .filter((s) => matchesWhereSimple(s, args?.where))
        .map((s) => ({ ...s, customer: s.customer ?? null, items: s.items ?? [] })),
  };
  p.salesReturn = {
    findMany: async (args?: any) =>
      state.salesReturns
        .filter((s) => matchesWhereSimple(s, args?.where))
        .map((s) => ({ ...s, customer: s.customer ?? null, items: s.items ?? [] })),
  };
  p.invoicePurchase = {
    findMany: async (args?: any) =>
      state.invoicePurchases
        .filter((s) => matchesWhereSimple(s, args?.where))
        .map((s) => ({ ...s, supplier: s.supplier ?? null, items: s.items ?? [] })),
  };
  p.purchaseReturn = {
    findMany: async (args?: any) =>
      state.purchaseReturns
        .filter((s) => matchesWhereSimple(s, args?.where))
        .map((s) => ({ ...s, supplier: s.supplier ?? null, items: s.items ?? [] })),
  };
  p.expense = {
    findMany: async (args?: any) =>
      state.expenses.filter((e) => matchesWhereSimple(e, args?.where)),
  };
  p.journalEntry = {
    findMany: async (args?: any) =>
      state.journalEntries
        .filter((j) => matchesWhereSimple(j, args?.where))
        .map((j) => ({
          ...j,
          lines: state.journalLines.filter((l) => l.journalEntryId === j.id),
        })),
  };
  p.journalLine = {
    findMany: async (args?: any) =>
      state.journalLines
        .filter((l) => matchesWhereSimple(l, args?.where))
        .map((l) => ({
          ...l,
          journalEntry: state.journalEntries.find((j) => j.id === l.journalEntryId)!,
        })),
  };
  p.glBalance = {
    findMany: async (args?: any) =>
      state.glBalances.filter((g) => matchesWhereSimple(g, args?.where)),
  };
  p.receiptVoucher = { findMany: async () => [] };
  p.paymentVoucher = { findMany: async () => [] };
  p.inventoryAdjustment = { findMany: async () => [] };
  p.warehouseTransfer = { findMany: async () => [] };
}

function seedBase() {
  state.accounts = [
    { id: 1, code: '1101', name: 'الصندوق', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null },
    { id: 2, code: '6000', name: 'الضرائب', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: false, isActive: true, parentId: null },
    { id: 10, code: '6101', name: 'ضريبة المخرجات', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2 },
    { id: 11, code: '6102', name: 'ضريبة المدخلات', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: 2 },
    { id: 12, code: '6103', name: 'ضريبة مخرجات 5%', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2 },
    { id: 13, code: '6104', name: 'ضريبة مدخلات 5%', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: 2 },
  ];
  state.systemAccountMaps = [
    { key: 'TAX_OUTPUT', accountId: 10 },
    { key: 'TAX_INPUT', accountId: 11 },
  ];
  state.taxConfigs = [
    { id: 1, code: 'VAT15', name: 'ضريبة القيمة المضافة', rate: new Prisma.Decimal('0.15'), taxType: 'VAT', isDefault: true, isActive: true, salesAccountId: 10, purchaseAccountId: 11 },
    { id: 2, code: 'VAT5', name: 'ضريبة مخفضة 5%', rate: new Prisma.Decimal('0.05'), taxType: 'VAT', isDefault: false, isActive: true, salesAccountId: 12, purchaseAccountId: 13 },
  ];
  state.warehouses = [
    { id: 1, branchId: 1 },
    { id: 2, branchId: 2 },
  ];
  state.invoiceSales = [];
  state.salesReturns = [];
  state.invoicePurchases = [];
  state.purchaseReturns = [];
  state.expenses = [];
  state.journalEntries = [];
  state.journalLines = [];
  state.glBalances = [];
}

installPrismaTaxMock();

beforeEach(() => {
  seedBase();
});

test('External Mode: multi-account 4-way reconciliation with Prisma.Decimal precision, opening/closing separation, and GlBalance parity', async () => {
  // Pre-period February transaction on 6103 (Opening balance = 25.00)
  state.invoiceSales.push({
    id: 1,
    no: 101,
    date: new Date('2026-02-10T00:00:00Z'),
    status: 'posted',
    branchId: 1,
    warehouseId: 1,
    exchangeRate: dec(1),
    totalAmount: dec(500),
    discountTotal: dec(0),
    taxableAmount: dec(500),
    taxAmount: dec('25.00'),
    netAmount: dec('525.00'),
    baseNetAmount: dec('525.00'),
    taxConfigId: 2,
    taxCode: 'VAT5',
    taxName: 'ضريبة مخفضة 5%',
    taxRate: dec('0.05'),
    taxType: 'VAT',
    isTaxInclusive: false,
    isTaxExempt: false,
    items: [],
  });
  state.journalEntries.push({
    id: 1,
    entryNo: 1,
    date: new Date('2026-02-10T00:00:00Z'),
    sourceType: 'INVOICE_SALES',
    sourceId: 1,
    branchId: 1,
    status: 'posted',
    reversalOfId: null,
  });
  state.journalLines.push({
    id: 1,
    journalEntryId: 1,
    accountId: 12,
    debit: dec(0),
    credit: dec('25.00'),
    branchId: 1,
  });

  // June period docs: fractional sums that would fail under naive IEEE-754 if unrounded, + multi-account + draft exclusion
  state.invoiceSales.push(
    {
      id: 2,
      no: 102,
      date: new Date('2026-06-05T00:00:00Z'),
      status: 'posted',
      branchId: 1,
      warehouseId: 1,
      exchangeRate: dec(1),
      totalAmount: dec('100.50'),
      discountTotal: dec(0),
      taxableAmount: dec('100.50'),
      taxAmount: dec('15.08'),
      netAmount: dec('115.58'),
      baseNetAmount: dec('115.58'),
      taxConfigId: 1,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      taxType: 'VAT',
      isTaxInclusive: false,
      isTaxExempt: false,
      items: [],
    },
    {
      id: 3,
      no: 103,
      date: new Date('2026-06-08T00:00:00Z'),
      status: 'posted',
      branchId: 1,
      warehouseId: 1,
      exchangeRate: dec(1),
      totalAmount: dec('200.00'),
      discountTotal: dec(0),
      taxableAmount: dec('200.00'),
      taxAmount: dec('10.00'),
      netAmount: dec('210.00'),
      baseNetAmount: dec('210.00'),
      taxConfigId: 2,
      taxCode: 'VAT5',
      taxRate: dec('0.05'),
      taxType: 'VAT',
      isTaxInclusive: false,
      isTaxExempt: false,
      items: [],
    },
    {
      id: 4,
      no: 104,
      date: new Date('2026-06-09T00:00:00Z'),
      status: 'draft', // MUST be excluded
      branchId: 1,
      warehouseId: 1,
      exchangeRate: dec(1),
      totalAmount: dec('999.00'),
      discountTotal: dec(0),
      taxableAmount: dec('999.00'),
      taxAmount: dec('149.85'),
      netAmount: dec('1148.85'),
      baseNetAmount: dec('1148.85'),
      taxConfigId: 1,
      items: [],
    },
  );
  state.invoicePurchases.push({
    id: 1,
    invoiceNo: 201,
    date: new Date('2026-06-11T00:00:00Z'),
    status: 'posted',
    branchId: 1,
    warehouseId: 1,
    exchangeRate: dec(1),
    totalAmount: dec('120.00'),
    discountTotal: dec(0),
    taxableAmount: dec('120.00'),
    taxAmount: dec('6.00'),
    netAmount: dec('126.00'),
    baseNetAmount: dec('126.00'),
    taxConfigId: 2,
    taxCode: 'VAT5',
    taxRate: dec('0.05'),
    taxType: 'VAT',
    isTaxInclusive: false,
    isTaxExempt: false,
    items: [],
  });

  state.journalEntries.push(
    { id: 2, entryNo: 2, date: new Date('2026-06-05T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 2, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 3, entryNo: 3, date: new Date('2026-06-08T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 3, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 4, entryNo: 4, date: new Date('2026-06-11T00:00:00Z'), sourceType: 'INVOICE_PURCHASE', sourceId: 1, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 5, entryNo: 5, date: new Date('2026-06-12T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'draft', reversalOfId: null },
  );
  state.journalLines.push(
    { id: 2, journalEntryId: 2, accountId: 10, debit: dec(0), credit: dec('15.08'), branchId: 1 },
    { id: 3, journalEntryId: 3, accountId: 12, debit: dec(0), credit: dec('10.00'), branchId: 1 },
    { id: 4, journalEntryId: 4, accountId: 13, debit: dec('6.00'), credit: dec(0), branchId: 1 },
    { id: 5, journalEntryId: 5, accountId: 10, debit: dec(0), credit: dec('500.00'), branchId: 1 },
  );

  // Matching GlBalance monthly buckets for June 2026
  state.glBalances.push(
    { accountId: 10, year: 2026, month: 6, branchId: null, debit: dec(0), credit: dec('15.08'), opening: dec(0) },
    { accountId: 12, year: 2026, month: 6, branchId: null, debit: dec(0), credit: dec('10.00'), opening: dec(0) },
    { accountId: 13, year: 2026, month: 6, branchId: null, debit: dec('6.00'), credit: dec(0), opening: dec(0) },
  );

  const report = await getTaxReport({ fromDate: '2026-06-01', toDate: '2026-06-30' });
  assert.equal(report.netOutputTax, 25.08);
  assert.equal(report.netRecoverableInputTax, 6.0);
  assert.equal(report.netTaxPayable, 19.08);
  assert.equal(report.byAccount.length, 3);

  const recon = await getTaxReconciliationReport({ fromDate: '2026-06-01', toDate: '2026-06-30' });
  assert.equal(recon.isFullyReconciled, true);
  assert.equal(recon.outputTaxGlBalance, 25.08);
  assert.equal(recon.inputTaxGlBalance, 6.0);
  assert.equal(recon.glOpeningNetPayable, 25.0);
  assert.equal(recon.glClosingNetPayable, 44.08);

  const c6103 = recon.accountChecks.find((c: any) => c.accountCode === '6103');
  assert.equal(c6103.glOpeningBalance, 25.0);
  assert.equal(c6103.glLedgerBalance, 10.0);
  assert.equal(c6103.reportTaxTotal, 10.0);
  assert.equal(c6103.glClosingBalance, 35.0);
  assert.equal(c6103.glBalanceTableAmount, 10.0);

  // Introduce GlBalance drift on account 6103 -> MUST trigger GL_BALANCE_DRIFT ERROR
  state.glBalances[1].credit = dec('22.50');
  const reconDrift = await getTaxReconciliationReport({ fromDate: '2026-06-01', toDate: '2026-06-30' });
  assert.equal(reconDrift.isFullyReconciled, false);
  assert.ok(reconDrift.discrepancies.some((d: any) => d.sourceType === 'GL_BALANCE_DRIFT' && d.severity === 'ERROR'));
});

test('External Mode: opposite-sign manual adjustments canceling in net payable still fail per-account check', async () => {
  state.journalEntries.push(
    { id: 10, entryNo: 10, date: new Date('2026-06-15T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'يدوي 1' },
    { id: 11, entryNo: 11, date: new Date('2026-06-16T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'يدوي 2' },
  );
  state.journalLines.push(
    { id: 10, journalEntryId: 10, accountId: 10, debit: dec(0), credit: dec('50.00'), branchId: 1 },
    { id: 11, journalEntryId: 11, accountId: 11, debit: dec('50.00'), credit: dec(0), branchId: 1 },
  );

  const recon = await getTaxReconciliationReport({ fromDate: '2026-06-01', toDate: '2026-06-30' });
  assert.equal(recon.manualTaxAdjustments, 0);
  assert.equal(recon.netGlPayable, 0);
  assert.equal(recon.isFullyReconciled, false);
  assert.equal(recon.accountChecks.find((c: any) => c.accountCode === '6101').isReconciled, false);
  assert.equal(recon.accountChecks.find((c: any) => c.accountCode === '6102').isReconciled, false);
});

test('External Mode: branch isolation, cross-period reversal, and snapshot mismatch detection', async () => {
  // Branch 1 vs Branch 2 sales
  state.invoiceSales.push(
    {
      id: 20, no: 20, date: new Date('2026-08-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(100), discountTotal: dec(0), taxableAmount: dec(100), taxAmount: dec(15), netAmount: dec(115), baseNetAmount: dec(115),
      taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 21, no: 21, date: new Date('2026-08-06T00:00:00Z'), status: 'posted', branchId: 2, warehouseId: 2,
      exchangeRate: dec(1), totalAmount: dec(200), discountTotal: dec(0), taxableAmount: dec(200), taxAmount: dec(30), netAmount: dec(230), baseNetAmount: dec(230),
      taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  );
  state.journalEntries.push(
    { id: 20, entryNo: 20, date: new Date('2026-08-05T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 20, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 21, entryNo: 21, date: new Date('2026-08-06T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 21, branchId: 2, status: 'posted', reversalOfId: null },
    // Cross-period expense & reversal (orig in March branch 1, reversal in August branch 1)
    { id: 22, entryNo: 22, date: new Date('2026-03-01T00:00:00Z'), sourceType: 'EXPENSE', sourceId: 99, branchId: 1, status: 'reversed', reversalOfId: null },
    { id: 23, entryNo: 23, date: new Date('2026-08-10T00:00:00Z'), sourceType: 'REVERSAL', sourceId: 22, branchId: 1, status: 'posted', reversalOfId: 22 },
  );
  state.journalLines.push(
    { id: 20, journalEntryId: 20, accountId: 10, debit: dec(0), credit: dec(15), branchId: 1 },
    { id: 21, journalEntryId: 21, accountId: 10, debit: dec(0), credit: dec(30), branchId: 2 },
    { id: 22, journalEntryId: 22, accountId: 11, debit: dec(12), credit: dec(0), branchId: 1 },
    { id: 23, journalEntryId: 23, accountId: 11, debit: dec(0), credit: dec(12), branchId: 1 },
  );

  const reconB2 = await getTaxReconciliationReport({ fromDate: '2026-08-01', toDate: '2026-08-31', branchId: 2 });
  assert.equal(reconB2.isFullyReconciled, true);
  assert.equal(reconB2.outputTaxSnapshotTotal, 30);

  const reconB1 = await getTaxReconciliationReport({ fromDate: '2026-08-01', toDate: '2026-08-31', branchId: 1 });
  assert.equal(reconB1.manualTaxAdjustments, 0);
  assert.ok(reconB1.discrepancies.some((d: any) => d.sourceType === 'REVERSAL_CROSS_PERIOD' && d.severity === 'WARNING'));
  assert.equal(reconB1.isFullyReconciled, false);

  // Corrupt Branch 2 invoice snapshot -> MUST flag ERROR + invoiceVsJournalDiff
  state.invoiceSales[1].taxAmount = dec(38);
  const reconB2Corrupt = await getTaxReconciliationReport({ fromDate: '2026-08-01', toDate: '2026-08-31', branchId: 2 });
  assert.equal(reconB2Corrupt.isFullyReconciled, false);
  assert.ok(reconB2Corrupt.discrepancies.some((d: any) => d.severity === 'ERROR' && d.sourceType === 'SALES_INVOICE'));
  assert.equal(reconB2Corrupt.accountChecks.find((c: any) => c.accountCode === '6101').invoiceVsJournalDiff, 8);
});

test('External Mode: empty period, inactive historical tax config, and zero-net TAX_ACCOUNT_UNLINKED', async () => {
  // 1. Empty period returns "0.00" strings and clean reconciliation
  const emptyTax = await getTaxReport({ fromDate: '2026-12-01', toDate: '2026-12-31' });
  const emptyRecon = await getTaxReconciliationReport({ fromDate: '2026-12-01', toDate: '2026-12-31' });
  assert.equal(emptyTax.netOutputTaxDecimal, '0.00');
  assert.equal(emptyTax.netRecoverableInputTaxDecimal, '0.00');
  assert.equal(emptyTax.netTaxPayableDecimal, '0.00');
  assert.equal(emptyRecon.isFullyReconciled, true);
  assert.equal(emptyRecon.discrepancies.length, 0);

  // 2. Inactive historical account 6105 & inactive TaxConfig still reconcile
  state.accounts.push(
    { id: 14, code: '6105', name: 'ضريبة مخرجات تاريخية', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: false, parentId: 2 },
    { id: 15, code: '6199', name: 'حساب ضريبي غير مربوط', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2 },
  );
  state.taxConfigs.push({
    id: 3, code: 'VATHIST', name: 'ضريبة تاريخية', rate: dec('0.05'), taxType: 'VAT', isDefault: false, isActive: false, salesAccountId: 14, purchaseAccountId: null,
  });
  state.invoiceSales.push({
    id: 30, no: 301, date: new Date('2026-04-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
    exchangeRate: dec(1), totalAmount: dec(500), discountTotal: dec(0), taxableAmount: dec(500), taxAmount: dec('25.00'), netAmount: dec('525.00'), baseNetAmount: dec('525.00'),
    taxConfigId: 3, taxCode: 'VATHIST', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
  });
  state.journalEntries.push(
    { id: 30, entryNo: 30, date: new Date('2026-04-05T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 30, branchId: 1, status: 'posted', reversalOfId: null },
    // Zero-net debit==credit (10 vs 10) on unlinked tax account 6199
    { id: 31, entryNo: 31, date: new Date('2026-04-12T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'حركة صفرية غير مربوطة' },
  );
  state.journalLines.push(
    { id: 30, journalEntryId: 30, accountId: 14, debit: dec(0), credit: dec('25.00'), branchId: 1 },
    { id: 31, journalEntryId: 31, accountId: 15, debit: dec('10.00'), credit: dec(0), branchId: 1 },
    { id: 32, journalEntryId: 31, accountId: 15, debit: dec(0), credit: dec('10.00'), branchId: 1 },
  );

  const aprilRecon = await getTaxReconciliationReport({ fromDate: '2026-04-01', toDate: '2026-04-30' });
  const histCheck = aprilRecon.accountChecks.find((c: any) => c.accountCode === '6105');
  assert.equal(histCheck.invoiceSnapshotTotalDecimal, '25.00');
  assert.equal(histCheck.glLedgerBalanceDecimal, '25.00');
  assert.equal(histCheck.reportTaxTotalDecimal, '25.00');
  assert.equal(histCheck.isReconciled, true);
  assert.ok(
    aprilRecon.discrepancies.some((d: any) => d.sourceType === 'TAX_ACCOUNT_UNLINKED' && d.severity === 'WARNING' && d.sourceId === 15),
    'Zero-net debit == credit on unlinked tax account MUST emit TAX_ACCOUNT_UNLINKED warning'
  );
});

test('External Mode: sub-cent precision across Trial Balance, GL, Account Ledger, and Tax', async () => {
  state.accounts.push({ id: 20, code: '4101', name: 'إيرادات المبيعات', type: 'REVENUE', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: null });
  state.journalEntries.push(
    { id: 40, entryNo: 40, date: new Date('2026-05-10T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'عشرة أسطر 0.004' },
    { id: 41, entryNo: 41, date: new Date('2026-05-11T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'تقريب 0.005' },
  );
  let nextLineId = 40;
  for (let i = 0; i < 10; i++) {
    state.journalLines.push(
      { id: nextLineId++, journalEntryId: 40, accountId: 1, debit: dec('0.004'), credit: dec(0), branchId: 1, currencyId: 1, exchangeRate: dec('0.004'), foreignDebit: dec(1), foreignCredit: dec(0), note: null },
      { id: nextLineId++, journalEntryId: 40, accountId: 20, debit: dec(0), credit: dec('0.004'), branchId: 1, currencyId: 1, exchangeRate: dec('0.004'), foreignDebit: dec(0), foreignCredit: dec(1), note: null },
    );
  }
  state.journalLines.push(
    { id: nextLineId++, journalEntryId: 41, accountId: 1, debit: dec('0.005'), credit: dec(0), branchId: 1, currencyId: 1, exchangeRate: dec(1), foreignDebit: dec('0.005'), foreignCredit: dec(0), note: null },
    { id: nextLineId++, journalEntryId: 41, accountId: 10, debit: dec(0), credit: dec('0.005'), branchId: 1, currencyId: 1, exchangeRate: dec(1), foreignDebit: dec(0), foreignCredit: dec('0.005'), note: null },
  );

  const tb = await getTrialBalanceReport({ fromDate: '2026-05-01', toDate: '2026-05-31', branchId: 1 });
  assert.equal(tb.isBalanced, true);
  assert.equal(tb.differenceDecimal, '0.00');
  const cashRow = tb.rows.find((r: any) => r.accountId === 1);
  assert.equal(cashRow.periodDebitDecimal, '0.045');

  const gl = await getGeneralLedgerReport({ accountId: 1, fromDate: '2026-05-01', toDate: '2026-05-31', branchId: 1 });
  assert.equal(gl.totalDebitDecimal, '0.045');
  assert.equal(gl.closingBalanceDecimal, '0.045');

  const ledger = await getAccountLedger(1, '2026-05-01', '2026-05-31', 1);
  assert.equal(ledger.totalDebitDecimal, '0.045');
  assert.equal(ledger.closingBalanceDecimal, '0.045');

  const recon = await getTaxReconciliationReport({ fromDate: '2026-05-01', toDate: '2026-05-31', branchId: 1 });
  assert.equal(recon.outputTaxGlBalanceDecimal, '0.005');
  assert.equal(recon.outputTaxGlBalance, 0.01); // HALF_UP
});

test('External Mode: non-silent filtered diagnostics, header-vs-line BRANCH_CONFLICT, recursive REVERSAL chain, and Leg 4 failure', async () => {
  // Unresolvable JE in JULY (branchId = null, source MANUAL) -> NEVER defaults to branch 1 and is NON-SILENT under branch filter!
  state.journalEntries.push(
    { id: 50, entryNo: 50, date: new Date('2026-07-05T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: null, status: 'posted', reversalOfId: null, description: 'بلا فرع' },
  );
  state.journalLines.push(
    { id: 50, journalEntryId: 50, accountId: 10, debit: dec(0), credit: dec('20.00'), branchId: null },
  );

  const unfilteredJuly = await getTaxReconciliationReport({ fromDate: '2026-07-01', toDate: '2026-07-31' });
  assert.equal(unfilteredJuly.hasBranchResolutionIssues, true);
  assert.equal(unfilteredJuly.unresolvableBranchCount, 1);
  assert.equal(unfilteredJuly.unresolvableTaxTotalDecimal, '20.00');
  assert.ok(unfilteredJuly.discrepancies.some((d: any) => d.sourceType === 'UNRESOLVABLE_BRANCH' && d.severity === 'WARNING'));

  const b1July = await getTaxReconciliationReport({ fromDate: '2026-07-01', toDate: '2026-07-31', branchId: 1 });
  assert.equal(b1July.outputTaxGlBalanceDecimal, '0.00');
  assert.equal(b1July.hasBranchResolutionIssues, true);
  assert.equal(b1July.unresolvableBranchCount, 1);
  assert.equal(b1July.unresolvableTaxTotalDecimal, '20.00');
  assert.equal(b1July.isFullyReconciled, false);
  assert.ok(
    b1July.discrepancies.some(
      (d: any) => d.sourceType === 'UNRESOLVABLE_BRANCH' && d.severity === 'ERROR' && d.sourceId === 0 && d.documentNo === null
    ),
    'Filtered mode must emit safe aggregate ERROR UNRESOLVABLE_BRANCH without leaking sourceId/documentNo'
  );

  // Branch 2 sale + depth-2 REVERSAL chain in SEPTEMBER (cleanly reconciled!)
  state.invoiceSales.push({
    id: 51, no: 501, date: new Date('2026-09-08T00:00:00Z'), status: 'posted', branchId: 2, warehouseId: 2,
    exchangeRate: dec(1), totalAmount: dec(200), discountTotal: dec(0), taxableAmount: dec(200), taxAmount: dec(30), netAmount: dec(230), baseNetAmount: dec(230),
    taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
  });
  state.journalEntries.push(
    { id: 51, entryNo: 51, date: new Date('2026-09-08T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 51, branchId: 2, status: 'posted', reversalOfId: null },
    { id: 52, entryNo: 52, date: new Date('2026-09-09T00:00:00Z'), sourceType: 'REVERSAL', sourceId: 51, branchId: null, status: 'posted', reversalOfId: 51 },
    { id: 53, entryNo: 53, date: new Date('2026-09-10T00:00:00Z'), sourceType: 'REVERSAL', sourceId: 52, branchId: null, status: 'posted', reversalOfId: 52 },
  );
  state.journalLines.push(
    { id: 51, journalEntryId: 51, accountId: 10, debit: dec(0), credit: dec('30.00'), branchId: 2 },
    { id: 52, journalEntryId: 52, accountId: 10, debit: dec('30.00'), credit: dec(0), branchId: null },
    { id: 53, journalEntryId: 53, accountId: 10, debit: dec(0), credit: dec('30.00'), branchId: null },
  );

  const b2Chain = await getTaxReconciliationReport({ fromDate: '2026-09-01', toDate: '2026-09-30', branchId: 2 });
  assert.equal(b2Chain.outputTaxGlBalanceDecimal, '30.00');
  assert.equal(b2Chain.isFullyReconciled, true);

  // Header-vs-Line BRANCH_CONFLICT: JE header = 1, line = 2 -> ERROR even unfiltered AND zero leakage into branch 1 or 2!
  state.journalEntries.push(
    { id: 54, entryNo: 54, date: new Date('2026-09-12T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'تعارض سطر' },
  );
  state.journalLines.push(
    { id: 54, journalEntryId: 54, accountId: 10, debit: dec(0), credit: dec('99.00'), branchId: 2 },
  );
  const conflictUnfiltered = await getTaxReconciliationReport({ fromDate: '2026-09-01', toDate: '2026-09-30' });
  assert.equal(conflictUnfiltered.isFullyReconciled, false);
  assert.ok(conflictUnfiltered.discrepancies.some((d: any) => d.sourceType === 'BRANCH_CONFLICT' && d.severity === 'ERROR'));

  const conflictB2 = await getTaxReconciliationReport({ fromDate: '2026-09-01', toDate: '2026-09-30', branchId: 2 });
  assert.equal(conflictB2.outputTaxGlBalanceDecimal, '30.00'); // Conflicting 99.00 line does NOT leak into branch 2!
  assert.equal(conflictB2.isFullyReconciled, false);
  assert.ok(conflictB2.discrepancies.some((d: any) => d.sourceType === 'BRANCH_CONFLICT' && d.severity === 'ERROR'));

  // AccountsTree branchId isolation
  const b2Accounts = await getAccountsTree(2);
  assert.equal(b2Accounts.find((a: any) => a.code === '6101')?.balanceDecimal, '30.00');

  // Independent Leg 4 mismatch (orphan INVOICE_SALES JE for branch 1 -> glLedgerBalance != reportTaxTotal)
  state.journalEntries.push(
    { id: 55, entryNo: 55, date: new Date('2026-09-15T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 999999, branchId: 1, status: 'posted', reversalOfId: null },
  );
  state.journalLines.push(
    { id: 55, journalEntryId: 55, accountId: 10, debit: dec(0), credit: dec('15.00'), branchId: 1 },
  );
  const leg4Fail = await getTaxReconciliationReport({ fromDate: '2026-09-01', toDate: '2026-09-30', branchId: 1 });
  assert.equal(leg4Fail.isFullyReconciled, false);
  assert.equal(leg4Fail.outputTaxGlBalanceDecimal, '15.00');
  assert.equal(leg4Fail.outputTaxReportTotalDecimal, '0.00');
  assert.equal(leg4Fail.accountChecks.find((c: any) => c.accountCode === '6101').glVsReportDiffDecimal, '15.00');
});

test('External Mode: non-61* systemTag & structural tax discovery (NEVER matching Account.name or arbitrary doc amounts)', async () => {
  // Custom non-61* accounts:
  // - 2391 (systemTag=TAX_OUTPUT)
  // - 1491 (systemTag=TAX_INPUT)
  // - 2888 (untagged leaf under parentId=2 '6000' tax subtree, unlinked to TaxConfig -> discovered structurally + emits TAX_ACCOUNT_UNLINKED)
  // - 2999 (unrelated LIABILITY with NO tax parent/tag/config whose JE amount matches invoice tax 10.00 -> MUST NOT be discovered)
  // - 5299 (expense account whose name contains "ضريبة" -> MUST NOT be discovered)
  state.accounts.push(
    { id: 201, code: '2391', name: 'ذمم التزامات المخرجات', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: null, systemTag: 'TAX_OUTPUT' },
    { id: 202, code: '1491', name: 'ذمم أصول المدخلات', type: 'ASSET', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, systemTag: 'TAX_INPUT' },
    { id: 203, code: '2888', name: 'التزام تنظيمي قديم', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: 2, systemTag: null },
    { id: 204, code: '5299', name: 'ضريبة بلدية ورسوم مستهلكة', type: 'EXPENSE', normalBalance: 'DEBIT', isLeaf: true, isActive: true, parentId: null, systemTag: null },
    { id: 205, code: '2999', name: 'التزام مورد أجنبي', type: 'LIABILITY', normalBalance: 'CREDIT', isLeaf: true, isActive: true, parentId: null, systemTag: null },
  );
  state.taxConfigs.push({
    id: 10, code: 'CUSTOM_NP', name: 'ضريبة مخصصة', rate: dec('0.15'), taxType: 'VAT', isDefault: false, isActive: true, salesAccountId: 201, purchaseAccountId: 202,
  });

  state.invoiceSales.push(
    {
      id: 201, no: 201, date: new Date('2026-03-05T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(100), discountTotal: dec(0), taxableAmount: dec(100), taxAmount: dec('15.00'), netAmount: dec('115.00'), baseNetAmount: dec('115.00'),
      taxConfigId: 10, taxCode: 'CUSTOM_NP', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 202, no: 202, date: new Date('2026-03-06T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(200), discountTotal: dec(0), taxableAmount: dec(200), taxAmount: dec('10.00'), netAmount: dec('210.00'), baseNetAmount: dec('210.00'),
      taxConfigId: null, taxCode: 'LEGACY', taxRate: dec('0.05'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
  );
  state.invoicePurchases.push({
    id: 201, invoiceNo: 301, date: new Date('2026-03-07T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
    exchangeRate: dec(1), totalAmount: dec(100), discountTotal: dec(0), taxableAmount: dec(100), taxAmount: dec('15.00'), netAmount: dec('115.00'), baseNetAmount: dec('115.00'),
    taxConfigId: 10, taxCode: 'CUSTOM_NP', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
  });
  state.journalEntries.push(
    { id: 201, entryNo: 201, date: new Date('2026-03-05T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 201, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 202, entryNo: 202, date: new Date('2026-03-06T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 202, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 203, entryNo: 203, date: new Date('2026-03-07T00:00:00Z'), sourceType: 'INVOICE_PURCHASE', sourceId: 201, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 204, entryNo: 204, date: new Date('2026-03-08T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: 1, status: 'posted', reversalOfId: null, description: 'مصروف بلدي' },
    // Unrelated JE on 2999 whose amount happens to equal invoice #202 taxAmount (10.00)
    { id: 205, entryNo: 205, date: new Date('2026-03-09T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 998877, branchId: 1, status: 'posted', reversalOfId: null },
  );
  state.journalLines.push(
    { id: 201, journalEntryId: 201, accountId: 201, debit: dec(0), credit: dec('15.00'), branchId: 1 },
    { id: 202, journalEntryId: 202, accountId: 203, debit: dec(0), credit: dec('10.00'), branchId: 1 },
    { id: 203, journalEntryId: 203, accountId: 202, debit: dec('15.00'), credit: dec(0), branchId: 1 },
    { id: 204, journalEntryId: 204, accountId: 204, debit: dec('77.00'), credit: dec(0), branchId: 1 },
    { id: 205, journalEntryId: 205, accountId: 205, debit: dec(0), credit: dec('10.00'), branchId: 1 },
  );

  const recon = await getTaxReconciliationReport({ fromDate: '2026-03-01', toDate: '2026-03-31', branchId: 1 });
  assert.ok(recon.accountChecks.some((c: any) => c.accountCode === '2391'), 'Non-61* TAX_OUTPUT systemTag discovered');
  assert.ok(recon.accountChecks.some((c: any) => c.accountCode === '1491'), 'Non-61* TAX_INPUT systemTag discovered');
  assert.ok(recon.accountChecks.some((c: any) => c.accountCode === '2888'), 'Account under 6000 tax subtree discovered');
  assert.ok(
    recon.discrepancies.some((d: any) => d.sourceType === 'TAX_ACCOUNT_UNLINKED' && d.severity === 'WARNING'),
    'Unlinked structural tax account under 6000 emits TAX_ACCOUNT_UNLINKED warning'
  );
  assert.equal(
    recon.accountChecks.some((c: any) => c.accountCode === '2999'),
    false,
    'Unrelated LIABILITY account matching an invoice tax amount MUST NOT be discovered'
  );
  assert.equal(
    recon.accountChecks.some((c: any) => c.accountCode === '5299'),
    false,
    'Unrelated account containing word ضريبة in name MUST NOT be discovered'
  );
  assert.equal(recon.outputTaxGlBalanceDecimal, '25.00');
  assert.equal(recon.inputTaxGlBalanceDecimal, '15.00');
});

test('External Mode: all 10 Reversal Chain cases, line-level branch split, return parent fallback, and bounded GL_BALANCE_DRIFT scope', async () => {
  // 1. Verify all 10 Reversal Chain cases via BackendBranchResolver
  const jeFixtures = [
    // Root B2 entry
    { id: 1000, sourceType: 'INVOICE_SALES', sourceId: 500, branchId: 2, reversalOfId: null, status: 'posted' },
    // Level 1..5 chain -> all inherit Branch 2 with issueCode = null
    { id: 1001, sourceType: 'REVERSAL', sourceId: 1000, branchId: null, reversalOfId: 1000, status: 'posted' },
    { id: 1002, sourceType: 'REVERSAL', sourceId: 1001, branchId: null, reversalOfId: 1001, status: 'posted' },
    { id: 1003, sourceType: 'REVERSAL', sourceId: 1002, branchId: null, reversalOfId: 1002, status: 'posted' },
    { id: 1004, sourceType: 'REVERSAL', sourceId: 1003, branchId: null, reversalOfId: 1003, status: 'posted' },
    { id: 1005, sourceType: 'REVERSAL', sourceId: 1004, branchId: null, reversalOfId: 1004, status: 'posted' },
    // Level 6 -> DEPTH_EXCEEDED
    { id: 1006, sourceType: 'REVERSAL', sourceId: 1005, branchId: null, reversalOfId: 1005, status: 'posted' },
    // DIRECT_CYCLE
    { id: 1007, sourceType: 'REVERSAL', sourceId: 1007, branchId: null, reversalOfId: 1007, status: 'posted' },
    // INDIRECT_CYCLE (1008 <-> 1009)
    { id: 1008, sourceType: 'REVERSAL', sourceId: 1009, branchId: null, reversalOfId: 1009, status: 'posted' },
    { id: 1009, sourceType: 'REVERSAL', sourceId: 1008, branchId: null, reversalOfId: 1008, status: 'posted' },
    // DANGLING_TARGET
    { id: 1010, sourceType: 'REVERSAL', sourceId: 999999, branchId: null, reversalOfId: 999999, status: 'posted' },
    // BRANCH_CONFLICT (header branch 1 reversing branch 2 entry 1000)
    { id: 1011, sourceType: 'REVERSAL', sourceId: 1000, branchId: 1, reversalOfId: 1000, status: 'posted' },
    // DRAFT_IN_CHAIN (1012 is draft, 1013 reverses 1012)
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

  assert.equal(resolver.resolveJournalEntry(jeFixtures[0]).effectiveBranchId, 2); // NONE
  assert.equal(resolver.resolveJournalEntry(jeFixtures[1]).effectiveBranchId, 2); // LEVEL_1
  assert.equal(resolver.resolveJournalEntry(jeFixtures[2]).effectiveBranchId, 2); // LEVEL_2
  assert.equal(resolver.resolveJournalEntry(jeFixtures[5]).effectiveBranchId, 2); // DEPTH_5
  assert.equal(resolver.resolveJournalEntry(jeFixtures[5]).issueCode, null);
  assert.equal(resolver.resolveJournalEntry(jeFixtures[6]).issueCode, BranchIssueCode.DEPTH_EXCEEDED);
  assert.equal(resolver.resolveJournalEntry(jeFixtures[7]).issueCode, BranchIssueCode.DIRECT_CYCLE);
  assert.equal(resolver.resolveJournalEntry(jeFixtures[8]).issueCode, BranchIssueCode.INDIRECT_CYCLE);
  assert.equal(resolver.resolveJournalEntry(jeFixtures[10]).issueCode, BranchIssueCode.DANGLING_TARGET);
  assert.equal(resolver.resolveJournalEntry(jeFixtures[11]).issueCode, BranchIssueCode.BRANCH_CONFLICT);
  assert.equal(resolver.resolveJournalEntry(jeFixtures[13]).issueCode, BranchIssueCode.DRAFT_IN_CHAIN);

  // 2. End-to-end report behavior for broken reversal + Sales Return parent fallback + line-level branch split
  state.invoiceSales.push({
    id: 300, no: 300, date: new Date('2026-10-02T00:00:00Z'), status: 'posted', branchId: 2, warehouseId: 2,
    exchangeRate: dec(1), totalAmount: dec(200), discountTotal: dec(0), taxableAmount: dec(200), taxAmount: dec('30.00'), netAmount: dec('230.00'), baseNetAmount: dec('230.00'),
    taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
  });
  // SalesReturn has branchId=null, warehouseId=null, saleId=300 -> resolves to Branch 2 via parent fallback!
  state.salesReturns.push({
    id: 300, returnNo: 300, date: new Date('2026-10-05T00:00:00Z'), status: 'posted', branchId: null, warehouseId: null, saleId: 300,
    exchangeRate: dec(1), totalAmount: dec(100), discountTotal: dec(0), taxableAmount: dec(100), taxAmount: dec('15.00'), netAmount: dec('115.00'), baseNetAmount: dec('115.00'),
    taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
  });
  state.journalEntries.push(
    { id: 300, entryNo: 300, date: new Date('2026-10-02T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 300, branchId: 2, status: 'posted', reversalOfId: null },
    { id: 301, entryNo: 301, date: new Date('2026-10-05T00:00:00Z'), sourceType: 'SALES_RETURN', sourceId: 300, branchId: null, status: 'posted', reversalOfId: null },
    // Line-level split JE (header branchId = null; line 1 -> branch 1, line 2 -> branch 2)
    { id: 302, entryNo: 302, date: new Date('2026-10-10T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: null, status: 'posted', reversalOfId: null, description: 'توزيع فروع بالأسطر' },
  );
  state.journalLines.push(
    { id: 300, journalEntryId: 300, accountId: 10, debit: dec(0), credit: dec('30.00'), branchId: 2 },
    { id: 301, journalEntryId: 301, accountId: 10, debit: dec('15.00'), credit: dec(0), branchId: null },
    { id: 302, journalEntryId: 302, accountId: 10, debit: dec(0), credit: dec('10.00'), branchId: 1 },
    { id: 303, journalEntryId: 302, accountId: 10, debit: dec(0), credit: dec('20.00'), branchId: 2 },
  );

  // Bounded GL_BALANCE_DRIFT scope check: glBalances has mismatch, but must ONLY apply to unfiltered full-month range!
  state.glBalances.push({ accountId: 10, year: 2026, month: 10, branchId: null, debit: dec(0), credit: dec('999.00'), opening: dec(0) });

  const octFiltered = await getTaxReconciliationReport({ fromDate: '2026-10-01', toDate: '2026-10-31', branchId: 2 });
  assert.equal(octFiltered.glBalanceCheckSupported, true);
  assert.equal(octFiltered.glBalanceCheckApplied, false);
  assert.equal(octFiltered.glBalanceCheckStatus, 'SKIPPED_PARTIAL_OR_BRANCH_FILTER');
  assert.ok(octFiltered.glBalanceSkippedReason && octFiltered.glBalanceSkippedReason.length > 0);
  assert.equal(octFiltered.outputTaxSnapshotTotalDecimal, '15.00'); // 30 sale - 15 return inheriting branch 2!
  assert.equal(octFiltered.outputTaxGlBalanceDecimal, '35.00'); // 15 net + 20 line split in branch 2

  const octPartial = await getTaxReconciliationReport({ fromDate: '2026-10-01', toDate: '2026-10-15' });
  assert.equal(octPartial.glBalanceCheckSupported, true);
  assert.equal(octPartial.glBalanceCheckApplied, false);
  assert.equal(octPartial.glBalanceCheckStatus, 'SKIPPED_PARTIAL_OR_BRANCH_FILTER');
  assert.ok(octPartial.glBalanceSkippedReason && octPartial.glBalanceSkippedReason.length > 0);

  const octFullUnfiltered = await getTaxReconciliationReport({ fromDate: '2026-10-01', toDate: '2026-10-31' });
  assert.equal(octFullUnfiltered.glBalanceCheckSupported, true);
  assert.equal(octFullUnfiltered.glBalanceCheckApplied, true);
  assert.equal(octFullUnfiltered.glBalanceCheckStatus, 'APPLIED');
  assert.equal(octFullUnfiltered.glBalanceSkippedReason, null);
  assert.ok(octFullUnfiltered.discrepancies.some((d: any) => d.sourceType === 'GL_BALANCE_DRIFT' && d.severity === 'ERROR'));

  // Add broken dangling reversal in November -> brokenReversalCount == 1 & ERROR even under branch filter
  state.journalEntries.push(
    { id: 310, entryNo: 310, date: new Date('2026-11-05T00:00:00Z'), sourceType: 'REVERSAL', sourceId: 888888, branchId: null, status: 'posted', reversalOfId: 888888 },
  );
  state.journalLines.push(
    { id: 310, journalEntryId: 310, accountId: 10, debit: dec('40.00'), credit: dec(0), branchId: null },
  );
  const novFiltered = await getTaxReconciliationReport({ fromDate: '2026-11-01', toDate: '2026-11-30', branchId: 1 });
  assert.equal(novFiltered.hasBranchResolutionIssues, true);
  assert.equal(novFiltered.brokenReversalCount, 1);
  assert.equal(novFiltered.brokenReversalTaxTotalDecimal, '40.00');
  assert.equal(novFiltered.isFullyReconciled, false);
  assert.ok(novFiltered.discrepancies.some((d: any) => d.sourceType === 'DANGLING_TARGET' && d.severity === 'ERROR' && d.sourceId === 0));
});

test('External Mode Phase D: multi-branch GlBalance aggregation without false drift & per-line branch bucketing in createBalancedJournalEntry', async () => {
  // Sales 100 + 15 VAT on Branch 1, Sales 200 + 30 VAT on Branch 2, Manual Adj -5 VAT on null branch
  state.invoiceSales.push(
    {
      id: 401, no: 401, date: new Date('2026-12-03T00:00:00Z'), status: 'posted', branchId: 1, warehouseId: 1,
      exchangeRate: dec(1), totalAmount: dec(100), discountTotal: dec(0), taxableAmount: dec(100), taxAmount: dec('15.00'), netAmount: dec('115.00'), baseNetAmount: dec('115.00'),
      taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    },
    {
      id: 402, no: 402, date: new Date('2026-12-04T00:00:00Z'), status: 'posted', branchId: 2, warehouseId: 2,
      exchangeRate: dec(1), totalAmount: dec(200), discountTotal: dec(0), taxableAmount: dec(200), taxAmount: dec('30.00'), netAmount: dec('230.00'), baseNetAmount: dec('230.00'),
      taxConfigId: 1, taxCode: 'VAT15', taxRate: dec('0.15'), taxType: 'VAT', isTaxInclusive: false, isTaxExempt: false, items: [],
    }
  );
  state.journalEntries.push(
    { id: 401, entryNo: 401, date: new Date('2026-12-03T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 401, branchId: 1, status: 'posted', reversalOfId: null },
    { id: 402, entryNo: 402, date: new Date('2026-12-04T00:00:00Z'), sourceType: 'INVOICE_SALES', sourceId: 402, branchId: 2, status: 'posted', reversalOfId: null },
    { id: 403, entryNo: 403, date: new Date('2026-12-05T00:00:00Z'), sourceType: 'MANUAL', sourceId: 0, branchId: null, status: 'posted', reversalOfId: null, description: 'تسوية ضريبية مركزية' },
  );
  state.journalLines.push(
    { id: 401, journalEntryId: 401, accountId: 10, debit: dec(0), credit: dec('15.00'), branchId: 1 },
    { id: 402, journalEntryId: 402, accountId: 10, debit: dec(0), credit: dec('30.00'), branchId: 2 },
    { id: 403, journalEntryId: 403, accountId: 10, debit: dec('5.00'), credit: dec(0), branchId: null },
  );

  // Per-branch + null GlBalance rows summing to net credit 40.00 (15 + 30 - 5)
  state.glBalances.push(
    { accountId: 10, year: 2026, month: 12, branchId: 1, debit: dec(0), credit: dec('15.00'), opening: dec(0) },
    { accountId: 10, year: 2026, month: 12, branchId: 2, debit: dec(0), credit: dec('30.00'), opening: dec(0) },
    { accountId: 10, year: 2026, month: 12, branchId: null, debit: dec('5.00'), credit: dec(0), opening: dec(0) },
  );

  const decFull = await getTaxReconciliationReport({ fromDate: '2026-12-01', toDate: '2026-12-31' });
  assert.equal(decFull.glBalanceCheckStatus, 'APPLIED');
  assert.equal(decFull.glBalanceSkippedReason, null);
  assert.equal(decFull.outputTaxGlBalanceDecimal, '40.00');
  assert.equal(decFull.discrepancies.some((d: any) => d.sourceType === 'GL_BALANCE_DRIFT'), false);

  // Mutate branch 2 bucket to 28.00 -> must detect GL_BALANCE_DRIFT (40.00 vs 38.00)
  state.glBalances[1].credit = dec('28.00');
  const decDrift = await getTaxReconciliationReport({ fromDate: '2026-12-01', toDate: '2026-12-31' });
  assert.equal(decDrift.isFullyReconciled, false);
  assert.ok(decDrift.discrepancies.some((d: any) => d.sourceType === 'GL_BALANCE_DRIFT' && d.severity === 'ERROR'));

  // Verify createBalancedJournalEntry + updateGlBalanceForEntry buckets GlBalance per line.branchId
  const p = prisma as any;
  const upserts: any[] = [];
  let seq = 500;
  p.__isUnitMock = true;
  p.financialPeriod = {
    findFirst: async () => ({
      id: 1,
      name: '2026-12',
      status: 'open',
      fiscalYear: { name: '2026', status: 'open' },
    }),
  };
  p.sequence = { upsert: async () => ({ currentNo: ++seq }) };
  p.account.update = async () => ({});
  p.journalEntry.create = async ({ data }: any) => ({ id: 900, ...data, lines: [] });
  p.glBalance.findFirst = async () => null;
  p.glBalance.create = async ({ data }: any) => {
    upserts.push({ op: 'create', ...data });
    return data;
  };
  p.glBalance.update = async ({ data }: any) => {
    upserts.push({ op: 'update', ...data });
    return data;
  };

  try {
    await createBalancedJournalEntry(
      {
        date: '2026-12-15',
        description: 'Split branch JE',
        sourceType: 'MANUAL',
        sourceId: 0,
        branchId: 1,
        lines: [
          { accountId: 1, debit: 50, credit: 0, branchId: 1 },
          { accountId: 10, debit: 0, credit: 20, branchId: 1 },
          { accountId: 10, debit: 0, credit: 30, branchId: 2 },
        ],
      },
      p
    );
  } finally {
    delete p.__isUnitMock;
  }
  const taxB1 = upserts.find((u) => u.accountId === 10 && u.branchId === 1);
  const taxB2 = upserts.find((u) => u.accountId === 10 && u.branchId === 2);
  assert.ok(taxB1 && dec(taxB1.credit).eq(20), 'Line branch 1 bucketed into GlBalance branchId=1');
  assert.ok(taxB2 && dec(taxB2.credit).eq(30), 'Line branch 2 bucketed into GlBalance branchId=2');
});

test('External Mode Phase B: KWD 3-decimal tax calculation, 0.05555 rate preservation, and *Decimal DTO mappers', () => {
  const kwdLine = computeLineTax(
    {
      quantity: '2.500',
      price: '12.345',
      discount: '0',
      taxRate: '0.05555',
      isInclusive: false,
      isExempt: false,
    },
    3
  );
  assert.equal(kwdLine.effectiveRateDecimal, '0.05555');
  assert.equal(kwdLine.taxableAmountDecimal, '30.863');
  assert.equal(kwdLine.taxAmountDecimal, '1.714');
  assert.equal(kwdLine.netAmountDecimal, '32.577');

  const kwdAgg = aggregateDocumentLines(
    [
      { quantity: '1', price: '10.001', taxRate: '0.05555' },
      { quantity: '1', price: '20.002', taxRate: '0.05555' },
    ],
    3
  );
  assert.equal(kwdAgg.taxableAmountDecimal, '30.003');
  assert.equal(kwdAgg.taxAmountDecimal, '1.667');
  assert.equal(kwdAgg.netAmountDecimal, '31.670');

  const currDto = mapCurrencyDto({
    id: 2,
    no: 2,
    code: 'KWD',
    name: 'دينار كويتي',
    symbol: 'د.ك',
    decimal: 3,
    exchangeRate: dec('12.123456'),
    isDefault: false,
  });
  assert.equal(currDto.exchangeRateDecimal, '12.123456');

  const invDto = mapSalesInvoiceDto({
    id: 10,
    no: 10,
    date: new Date('2026-06-01T00:00:00Z'),
    isCash: true,
    paymentType: 'cash',
    status: 'posted',
    customerId: 1,
    customer: { name: 'عميل كويتي' },
    warehouseId: 1,
    branchId: 1,
    currencyId: 2,
    currency: { code: 'KWD', decimal: 3 },
    exchangeRate: dec('12.123456'),
    totalAmount: dec('30.003'),
    discountTotal: dec('0'),
    taxRate: dec('0.05555'),
    taxType: 'VAT',
    taxCalculationMode: 'EXCLUSIVE',
    isTaxInclusive: false,
    isTaxExempt: false,
    taxableAmount: dec('30.003'),
    taxAmount: dec('1.667'),
    netAmount: dec('31.670'),
    baseNetAmount: dec('383.95'),
    paidAmount: dec('0'),
    items: [],
  });
  assert.equal(invDto.currencyDecimalPlaces, 3);
  assert.equal(invDto.taxRateDecimal, '0.05555');
  assert.equal(invDto.exchangeRateDecimal, '12.123456');
  assert.equal(invDto.taxableAmountDecimal, '30.003');
  assert.equal(invDto.taxAmountDecimal, '1.667');
  assert.equal(invDto.netAmountDecimal, '31.670');
  assert.equal(invDto.baseNetAmountDecimal, '383.95');

  const retDto = mapSalesReturnDto({
    id: 77,
    invoiceNo: 77,
    date: new Date('2026-06-02T00:00:00Z'),
    saleId: 10,
    customerId: 1,
    warehouseId: 1,
    branchId: 2,
    paymentType: 'credit',
    status: 'draft',
    currencyId: 2,
    currency: { code: 'KWD', decimal: 3 },
    exchangeRate: dec('12.123456'),
    total: dec('10.001'),
    taxRate: dec('0.05555'),
    taxableAmount: dec('10.001'),
    taxAmount: dec('0.556'),
    netAmount: dec('10.557'),
    baseNetAmount: dec('127.99'),
    items: [],
  });
  assert.equal(retDto.branchId, 2);
  assert.equal(retDto.netAmountDecimal, '10.557');
});


