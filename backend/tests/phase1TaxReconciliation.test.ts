import test, { beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { Prisma } from '@prisma/client';
import { prisma, dec } from '../src/services/accountingService';
import { getTaxReport, getTaxReconciliationReport } from '../src/services/reportingPhase4Service';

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
        .map((a) => ({ ...a })),
  };
  p.systemAccountMap = {
    findUnique: async (args: any) =>
      state.systemAccountMaps.find((m) => m.key === args?.where?.key) ?? null,
  };
  p.taxConfig = {
    findMany: async (args?: any) =>
      state.taxConfigs.filter((t) => matchesWhereSimple(t, args?.where)),
  };
  p.warehouse = {
    findMany: async () => state.warehouses,
  };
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
