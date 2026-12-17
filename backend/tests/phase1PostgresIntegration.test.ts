import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { AccountType, NormalBalance, Prisma, SystemAccountKey } from '@prisma/client';
import { createApp } from '../src/app';
import {
  createBalancedJournalEntry,
  dec,
  postPurchaseInvoice,
  postSalesInvoice,
  prisma,
} from '../src/services/accountingService';
import { reverseJournalEntry } from '../src/services/accountingPhase2Service';
import { postPurchaseReturn, postSalesReturn } from '../src/services/inventoryPhase3Service';
import { getTaxReconciliationReport } from '../src/services/reportingPhase4Service';
import { hashPassword } from '../src/utils/password';
import { clearRateLimitStores } from '../src/middleware/rateLimit';

process.env.NODE_ENV = 'test';
process.env.JWT_SECRET =
  process.env.JWT_SECRET ||
  'pg-integration-test-jwt-signing-key-at-least-64-characters-long-987654';

function loadSharedParityFixtures(): any {
  const fixturePath = path.resolve(__dirname, '../../fixtures/phase1_parity_fixtures.json');
  return JSON.parse(fs.readFileSync(fixturePath, 'utf8'));
}

interface SeedContext {
  branch1Id: number;
  branch2Id: number;
  wh1Id: number;
  wh2Id: number;
  sarId: number;
  cashId: number;
  arId: number;
  apId: number;
  inventoryId: number;
  revenueId: number;
  cogsId: number;
  expId: number;
  taxRootId: number;
  taxOutId: number;
  taxInId: number;
  vat15Id: number;
  productId: number;
  stock1Id: number;
  stock2Id: number;
  customerId: number;
  supplierId: number;
  userId: number;
}

async function resetAndSeedMinimalErp(): Promise<SeedContext> {
  clearRateLimitStores();

  const tables: Array<{ tablename: string }> = await prisma.$queryRawUnsafe(
    `SELECT tablename FROM pg_tables WHERE schemaname = 'public' AND tablename <> '_prisma_migrations'`
  );
  if (tables.length > 0) {
    const quoted = tables.map((t) => `"${t.tablename.replace(/"/g, '""')}"`).join(', ');
    await prisma.$executeRawUnsafe(`TRUNCATE TABLE ${quoted} RESTART IDENTITY CASCADE`);
  }

  const branch1 = await prisma.branch.create({
    data: { no: 1, name: 'الفرع الرئيسي' },
  });
  const branch2 = await prisma.branch.create({
    data: { no: 2, name: 'فرع جدة' },
  });

  const wh1 = await prisma.warehouse.create({
    data: { no: 1, code: 'WH-001', name: 'المستودع 1', branchId: branch1.id, isActive: true },
  });
  const wh2 = await prisma.warehouse.create({
    data: { no: 2, code: 'WH-002', name: 'المستودع 2', branchId: branch2.id, isActive: true },
  });

  await prisma.inventoryPolicy.create({
    data: {
      id: 1,
      allowNegativeStock: false,
      costingMethod: 'WAC',
      expiryWarningDays: 30,
      blockExpiredIssue: true,
      allocationPolicy: 'FEFO',
      enforceBatchOnTracked: true,
    },
  });

  const sar = await prisma.currency.create({
    data: {
      no: 1,
      code: 'SAR',
      name: 'ريال سعودي',
      symbol: 'ر.س',
      decimal: 2,
      exchangeRate: 1,
      isDefault: true,
    },
  });

  const role = await prisma.role.create({ data: { name: 'مدير النظام' } });
  const perm = await prisma.permission.create({ data: { code: '*:*', name: 'Full Access' } });
  await prisma.rolePermission.create({ data: { roleId: role.id, permissionId: perm.id } });

  const pwHash = await hashPassword('admin123');
  const user = await prisma.user.create({
    data: {
      no: 1,
      username: 'admin',
      name: 'مدير الاختبار',
      email: 'admin@albasit.sa',
      password: pwHash,
      isActive: true,
      branchId: null,
      tokenVersion: 1,
    },
  });
  await prisma.userRole.create({ data: { userId: user.id, roleId: role.id } });

  const rootAsset = await prisma.account.create({
    data: { code: '1000', name: 'الأصول', type: AccountType.ASSET, normalBalance: NormalBalance.DEBIT, isSystem: true, isLeaf: false },
  });
  const rootLiab = await prisma.account.create({
    data: { code: '2000', name: 'الخصوم', type: AccountType.LIABILITY, normalBalance: NormalBalance.CREDIT, isSystem: true, isLeaf: false },
  });
  const rootRev = await prisma.account.create({
    data: { code: '3000', name: 'الإيرادات', type: AccountType.REVENUE, normalBalance: NormalBalance.CREDIT, isSystem: true, isLeaf: false },
  });
  const rootExp = await prisma.account.create({
    data: { code: '4000', name: 'المصاريف', type: AccountType.EXPENSE, normalBalance: NormalBalance.DEBIT, isSystem: true, isLeaf: false },
  });
  const rootEq = await prisma.account.create({
    data: { code: '5000', name: 'حقوق الملكية', type: AccountType.EQUITY, normalBalance: NormalBalance.CREDIT, isSystem: true, isLeaf: false },
  });
  const taxRoot = await prisma.account.create({
    data: { code: '6000', name: 'الضرائب', type: AccountType.LIABILITY, normalBalance: NormalBalance.CREDIT, isSystem: true, isLeaf: false },
  });

  const makeLeaf = async (
    code: string,
    name: string,
    type: AccountType,
    normalBalance: NormalBalance,
    parentId: number,
    systemKey?: SystemAccountKey,
    systemTag?: string
  ) => {
    const acc = await prisma.account.create({
      data: {
        code,
        name,
        type,
        normalBalance,
        parentId,
        isSystem: Boolean(systemKey),
        isLeaf: true,
        isActive: true,
        systemTag: systemTag ?? null,
      },
    });
    if (systemKey) {
      await prisma.systemAccountMap.create({ data: { key: systemKey, accountId: acc.id } });
    }
    return acc;
  };

  const cash = await makeLeaf('1101', 'الصندوق', AccountType.ASSET, NormalBalance.DEBIT, rootAsset.id, SystemAccountKey.CASH);
  await makeLeaf('1102', 'البنك', AccountType.ASSET, NormalBalance.DEBIT, rootAsset.id, SystemAccountKey.BANK);
  const ar = await makeLeaf('1103', 'العملاء', AccountType.ASSET, NormalBalance.DEBIT, rootAsset.id, SystemAccountKey.AR);
  const inventory = await makeLeaf('1104', 'المخزون', AccountType.ASSET, NormalBalance.DEBIT, rootAsset.id, SystemAccountKey.INVENTORY);
  const ap = await makeLeaf('2101', 'الموردين', AccountType.LIABILITY, NormalBalance.CREDIT, rootLiab.id, SystemAccountKey.AP);
  await makeLeaf('2102', 'مصاريف مستحقة', AccountType.LIABILITY, NormalBalance.CREDIT, rootLiab.id, SystemAccountKey.ACCRUED_EXPENSES);
  const revenue = await makeLeaf('3101', 'المبيعات', AccountType.REVENUE, NormalBalance.CREDIT, rootRev.id, SystemAccountKey.REVENUE);
  await makeLeaf('3102', 'مردود المبيعات', AccountType.REVENUE, NormalBalance.DEBIT, rootRev.id, SystemAccountKey.SALES_RETURN);
  await makeLeaf('4101', 'المشتريات', AccountType.EXPENSE, NormalBalance.DEBIT, rootExp.id, SystemAccountKey.PURCHASES);
  await makeLeaf('4102', 'مردود المشتريات', AccountType.EXPENSE, NormalBalance.CREDIT, rootExp.id, SystemAccountKey.PURCHASE_RETURN);
  const cogs = await makeLeaf('4104', 'تكلفة البضاعة المباعة', AccountType.EXPENSE, NormalBalance.DEBIT, rootExp.id, SystemAccountKey.COGS);
  await makeLeaf('4105', 'فروقات الجرد', AccountType.EXPENSE, NormalBalance.DEBIT, rootExp.id, SystemAccountKey.ADJUSTMENT);
  const expAcc = await makeLeaf('4301', 'مصاريف تشغيلية', AccountType.EXPENSE, NormalBalance.DEBIT, rootExp.id);
  await makeLeaf('5102', 'الأرباح والخسائر', AccountType.EQUITY, NormalBalance.CREDIT, rootEq.id, SystemAccountKey.RETAINED_EARNINGS);
  await makeLeaf('5103', 'تسوية الأرصدة الافتتاحية', AccountType.EQUITY, NormalBalance.CREDIT, rootEq.id, SystemAccountKey.OPENING_EQUITY);

  const taxOut = await makeLeaf('6101', 'ضريبة المخرجات', AccountType.LIABILITY, NormalBalance.CREDIT, taxRoot.id, SystemAccountKey.TAX_OUTPUT, 'TAX_OUTPUT');
  const taxIn = await makeLeaf('6102', 'ضريبة المدخلات', AccountType.ASSET, NormalBalance.DEBIT, taxRoot.id, SystemAccountKey.TAX_INPUT, 'TAX_INPUT');

  const vat15 = await prisma.taxConfig.create({
    data: {
      code: 'VAT15',
      name: 'ضريبة القيمة المضافة 15%',
      rate: dec('0.15'),
      taxType: 'VAT',
      calculationMode: 'EXCLUSIVE',
      isDefault: true,
      isActive: true,
      salesAccountId: taxOut.id,
      purchaseAccountId: taxIn.id,
    },
  });
  await prisma.taxConfig.create({
    data: {
      code: 'ZERO',
      name: 'صفري',
      rate: dec('0'),
      taxType: 'ZERO_RATED',
      calculationMode: 'EXCLUSIVE',
      isDefault: false,
      isActive: true,
      salesAccountId: taxOut.id,
      purchaseAccountId: taxIn.id,
    },
  });

  const fy = await prisma.fiscalYear.create({
    data: {
      code: 'FY-2026',
      name: 'السنة المالية 2026',
      startDate: new Date(Date.UTC(2026, 0, 1)),
      endDate: new Date(Date.UTC(2026, 11, 31)),
      status: 'open',
      isDefault: true,
    },
  });
  for (let m = 1; m <= 12; m++) {
    await prisma.financialPeriod.create({
      data: {
        fiscalYearId: fy.id,
        periodNumber: m,
        name: `2026-${String(m).padStart(2, '0')}`,
        periodType: 'MONTHLY',
        startDate: new Date(Date.UTC(2026, m - 1, 1)),
        endDate: new Date(Date.UTC(2026, m, 0)),
        status: 'open',
      },
    });
  }

  for (const seq of [
    'sales_invoice', 'purchase_invoice', 'sales_return', 'purchase_return',
    'journal_entry', 'customer', 'supplier', 'product', 'category', 'unit', 'currency',
  ]) {
    await prisma.sequence.create({ data: { name: seq, currentNo: 100 } });
  }

  const cat = await prisma.category.create({ data: { no: 1, name: 'عام' } });
  const unit = await prisma.unit.create({ data: { no: 1, name: 'حبة' } });
  const prod = await prisma.product.create({
    data: { no: 1001, name: 'صنف اختبار', categoryId: cat.id, unitPrecision: 3 },
  });
  const stock1 = await prisma.productStock.create({
    data: { productId: prod.id, warehouseId: wh1.id, quantity: 200, avgCostBase: 50 },
  });
  const stock2 = await prisma.productStock.create({
    data: { productId: prod.id, warehouseId: wh2.id, quantity: 200, avgCostBase: 50 },
  });
  await prisma.productUnit.create({
    data: { productStockId: stock1.id, unitId: unit.id, isBaseUnit: true, factor: 1, salePrice: 100, purchasePrice: 50, costPrice: 50 },
  });
  await prisma.productUnit.create({
    data: { productStockId: stock2.id, unitId: unit.id, isBaseUnit: true, factor: 1, salePrice: 100, purchasePrice: 50, costPrice: 50 },
  });

  const customer = await prisma.customer.create({ data: { no: 1, name: 'عميل اختبار' } });
  const supplier = await prisma.supplier.create({ data: { no: 1, name: 'مورد اختبار' } });

  return {
    branch1Id: branch1.id,
    branch2Id: branch2.id,
    wh1Id: wh1.id,
    wh2Id: wh2.id,
    sarId: sar.id,
    cashId: cash.id,
    arId: ar.id,
    apId: ap.id,
    inventoryId: inventory.id,
    revenueId: revenue.id,
    cogsId: cogs.id,
    expId: expAcc.id,
    taxRootId: taxRoot.id,
    taxOutId: taxOut.id,
    taxInId: taxIn.id,
    vat15Id: vat15.id,
    productId: prod.id,
    stock1Id: stock1.id,
    stock2Id: stock2.id,
    customerId: customer.id,
    supplierId: supplier.id,
    userId: user.id,
  };
}

async function withServer(fn: (baseUrl: string, token: string) => Promise<void>) {
  const app = createApp();
  const server = http.createServer(app);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', () => resolve()));
  const addr = server.address() as { port: number };
  const baseUrl = `http://127.0.0.1:${addr.port}/api/v1`;
  try {
    const loginRes = await fetch(`${baseUrl}/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'admin123' }),
    });
    assert.equal(loginRes.status, 200, 'Admin login must succeed against real PostgreSQL');
    const { token } = (await loginRes.json()) as { token: string };
    await fn(baseUrl, token);
  } finally {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
}

test.before(async () => {
  if (!process.env.DATABASE_URL?.trim()) {
    throw new Error('DATABASE_URL is required for PostgreSQL integration tests');
  }
  await prisma.$connect();
});

test.after(async () => {
  await prisma.$disconnect();
});

test('PG 01: Prisma schema & constraints match Phase 1 requirements (GlBalance composite key, JournalLine.branchId, Decimal precision)', async () => {
  await resetAndSeedMinimalErp();

  const cols: Array<{ table_name: string; column_name: string; data_type: string; numeric_precision: number | null; numeric_scale: number | null }> =
    await prisma.$queryRawUnsafe(`
      SELECT table_name, column_name, data_type, numeric_precision, numeric_scale
      FROM information_schema.columns
      WHERE table_schema = 'public'
        AND (
          (table_name = 'JournalLine' AND column_name IN ('branchId', 'debit', 'credit'))
          OR (table_name = 'GlBalance' AND column_name IN ('branchId', 'debit', 'credit', 'opening'))
          OR (table_name = 'Account' AND column_name = 'systemTag')
          OR (table_name = 'TaxConfig' AND column_name = 'rate')
          OR (table_name = 'Currency' AND column_name = 'exchangeRate')
        )
    `);

  const byKey = new Map(cols.map((c) => [`${c.table_name}.${c.column_name}`, c]));
  assert.ok(byKey.has('JournalLine.branchId'), 'JournalLine.branchId must exist in Postgres');
  assert.ok(byKey.has('GlBalance.branchId'), 'GlBalance.branchId must exist in Postgres');
  assert.ok(byKey.has('Account.systemTag'), 'Account.systemTag must exist in Postgres');
  assert.equal(byKey.get('TaxConfig.rate')?.data_type, 'numeric');
  assert.equal(byKey.get('TaxConfig.rate')?.numeric_scale, 6);
  assert.equal(byKey.get('Currency.exchangeRate')?.numeric_scale, 6);
  assert.equal(byKey.get('GlBalance.debit')?.numeric_scale, 4);

  const indexes: Array<{ indexdef: string }> = await prisma.$queryRawUnsafe(`
    SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'GlBalance'
  `);
  assert.ok(
    indexes.some((ix) => ix.indexdef.includes('"accountId"') && ix.indexdef.includes('"branchId"') && ix.indexdef.includes('UNIQUE')),
    'GlBalance must enforce unique index over (accountId, year, month, branchId)'
  );
});

test('PG 02: KWD 3-decimal & 0.05555 fractional tax rate round-trip persisted in Postgres + exact *Decimal HTTP DTOs', async () => {
  const ctx = await resetAndSeedMinimalErp();
  const kwdFx = loadSharedParityFixtures().kwdPrecision;

  await withServer(async (baseUrl, token) => {
    const authHeaders = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };

    const currRes = await fetch(`${baseUrl}/currencies`, {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({
        code: 'KWD',
        name: 'دينار كويتي',
        symbol: 'د.ك',
        decimal: 3,
        exchangeRate: 12.123456,
        exchangeRateDecimal: kwdFx.exchangeRateDecimal,
        isDefault: false,
      }),
    });
    assert.equal(currRes.status, 201);
    const kwdCurr: any = await currRes.json();
    assert.equal(kwdCurr.decimal, 3);
    assert.equal(kwdCurr.exchangeRateDecimal, kwdFx.exchangeRateDecimal);

    const invRes = await fetch(`${baseUrl}/sales-invoices`, {
      method: 'POST',
      headers: authHeaders,
      body: JSON.stringify({
        date: '2026-06-10',
        customerId: ctx.customerId,
        paymentType: 'cash',
        warehouseId: ctx.wh1Id,
        currencyId: kwdCurr.id,
        exchangeRateDecimal: kwdFx.exchangeRateDecimal,
        taxRateDecimal: kwdFx.taxRateDecimal,
        items: [
          {
            productStockId: ctx.stock1Id,
            quantity: 2.5,
            quantityDecimal: kwdFx.quantityDecimal,
            price: 12.345,
            priceDecimal: kwdFx.priceDecimal,
            discountDecimal: kwdFx.discountDecimal,
          },
        ],
      }),
    });
    assert.equal(invRes.status, 201);
    const invDto: any = await invRes.json();
    assert.equal(invDto.taxRateDecimal, kwdFx.expectedEffectiveRateDecimal);
    assert.equal(invDto.taxableAmountDecimal, kwdFx.expectedTaxableAmountDecimal);
    assert.equal(invDto.taxAmountDecimal, kwdFx.expectedTaxAmountDecimal);
    assert.equal(invDto.netAmountDecimal, kwdFx.expectedNetAmountDecimal);
    assert.equal(invDto.baseNetAmountDecimal, kwdFx.expectedBaseNetAmountDecimal);
  });
});

test('PG 03: Multi-branch sales & split-line JE write branch-scoped GlBalance rows and pass full-month 4-way reconciliation (APPLIED)', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const inv1 = await prisma.invoiceSales.create({
    data: {
      no: 501,
      date: new Date('2026-06-05T00:00:00Z'),
      paymentType: 'cash',
      isCash: true,
      status: 'draft',
      customerId: ctx.customerId,
      warehouseId: ctx.wh1Id,
      branchId: ctx.branch1Id,
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      totalAmount: dec('100.00'),
      discountTotal: dec(0),
      taxableAmount: dec('100.00'),
      taxAmount: dec('15.00'),
      netAmount: dec('115.00'),
      baseNetAmount: dec('115.00'),
      items: {
        create: {
          productStockId: ctx.stock1Id,
          quantity: dec(1),
          price: dec(100),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('100.00'),
          taxAmount: dec('15.00'),
        },
      },
    },
  });
  await postSalesInvoice(inv1.id, ctx.userId, 'admin');

  const inv2 = await prisma.invoiceSales.create({
    data: {
      no: 502,
      date: new Date('2026-06-06T00:00:00Z'),
      paymentType: 'cash',
      isCash: true,
      status: 'draft',
      customerId: ctx.customerId,
      warehouseId: ctx.wh2Id,
      branchId: ctx.branch2Id,
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      totalAmount: dec('200.00'),
      discountTotal: dec(0),
      taxableAmount: dec('200.00'),
      taxAmount: dec('30.00'),
      netAmount: dec('230.00'),
      baseNetAmount: dec('230.00'),
      items: {
        create: {
          productStockId: ctx.stock2Id,
          quantity: dec(2),
          price: dec(100),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('200.00'),
          taxAmount: dec('30.00'),
        },
      },
    },
  });
  await postSalesInvoice(inv2.id, ctx.userId, 'admin');

  await createBalancedJournalEntry({
    date: '2026-06-08',
    description: 'قيد ضريبي موزع على فرعين',
    sourceType: 'MANUAL',
    sourceId: 0,
    branchId: null,
    lines: [
      { accountId: ctx.expId, debit: 50, credit: 0, branchId: ctx.branch1Id },
      { accountId: ctx.taxOutId, debit: 0, credit: 20, branchId: ctx.branch1Id },
      { accountId: ctx.taxOutId, debit: 0, credit: 30, branchId: ctx.branch2Id },
    ],
  });

  const glRows = await prisma.glBalance.findMany({
    where: { accountId: ctx.taxOutId, year: 2026, month: 6 },
    orderBy: { branchId: 'asc' },
  });
  const b1Row = glRows.find((r) => r.branchId === ctx.branch1Id);
  const b2Row = glRows.find((r) => r.branchId === ctx.branch2Id);
  assert.ok(b1Row && dec(b1Row.credit).eq(35), 'Branch 1 GlBalance must equal 15 + 20 = 35');
  assert.ok(b2Row && dec(b2Row.credit).eq(60), 'Branch 2 GlBalance must equal 30 + 30 = 60');

  const fullReport = await getTaxReconciliationReport({ fromDate: '2026-06-01', toDate: '2026-06-30' });
  assert.equal(fullReport.glBalanceCheckStatus, 'APPLIED');
  assert.equal(fullReport.glBalanceCheckApplied, true);
  assert.equal(fullReport.glBalanceSkippedReason, null);
  assert.equal(fullReport.outputTaxGlBalanceDecimal, '95.00');
  assert.equal(fullReport.isFullyReconciled, true);
});

test('PG 04: Branch filter and partial-month range return SKIPPED_PARTIAL_OR_BRANCH_FILTER without false GL_BALANCE_DRIFT', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const inv = await prisma.invoiceSales.create({
    data: {
      no: 503,
      date: new Date('2026-06-10T00:00:00Z'),
      paymentType: 'cash',
      isCash: true,
      status: 'draft',
      customerId: ctx.customerId,
      warehouseId: ctx.wh1Id,
      branchId: ctx.branch1Id,
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      totalAmount: dec('100.00'),
      discountTotal: dec(0),
      taxableAmount: dec('100.00'),
      taxAmount: dec('15.00'),
      netAmount: dec('115.00'),
      baseNetAmount: dec('115.00'),
      items: {
        create: {
          productStockId: ctx.stock1Id,
          quantity: dec(1),
          price: dec(100),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('100.00'),
          taxAmount: dec('15.00'),
        },
      },
    },
  });
  await postSalesInvoice(inv.id, ctx.userId, 'admin');

  const branchFiltered = await getTaxReconciliationReport({
    fromDate: '2026-06-01',
    toDate: '2026-06-30',
    branchId: ctx.branch1Id,
  });
  assert.equal(branchFiltered.glBalanceCheckStatus, 'SKIPPED_PARTIAL_OR_BRANCH_FILTER');
  assert.equal(branchFiltered.glBalanceCheckApplied, false);
  assert.ok(branchFiltered.glBalanceSkippedReason && branchFiltered.glBalanceSkippedReason.length > 0);
  assert.equal(branchFiltered.discrepancies.some((d: any) => d.sourceType === 'GL_BALANCE_DRIFT'), false);

  const partialMonth = await getTaxReconciliationReport({
    fromDate: '2026-06-01',
    toDate: '2026-06-15',
  });
  assert.equal(partialMonth.glBalanceCheckStatus, 'SKIPPED_PARTIAL_OR_BRANCH_FILTER');
  assert.equal(partialMonth.glBalanceCheckApplied, false);
  assert.ok(partialMonth.glBalanceSkippedReason && partialMonth.glBalanceSkippedReason.length > 0);
});

test('PG 05: Forced GlBalance drift triggers GL_BALANCE_DRIFT ERROR and isFullyReconciled=false on full unfiltered month', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const inv = await prisma.invoiceSales.create({
    data: {
      no: 504,
      date: new Date('2026-07-05T00:00:00Z'),
      paymentType: 'cash',
      isCash: true,
      status: 'draft',
      customerId: ctx.customerId,
      warehouseId: ctx.wh1Id,
      branchId: ctx.branch1Id,
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      totalAmount: dec('100.00'),
      discountTotal: dec(0),
      taxableAmount: dec('100.00'),
      taxAmount: dec('15.00'),
      netAmount: dec('115.00'),
      baseNetAmount: dec('115.00'),
      items: {
        create: {
          productStockId: ctx.stock1Id,
          quantity: dec(1),
          price: dec(100),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('100.00'),
          taxAmount: dec('15.00'),
        },
      },
    },
  });
  await postSalesInvoice(inv.id, ctx.userId, 'admin');

  await prisma.glBalance.updateMany({
    where: { accountId: ctx.taxOutId, year: 2026, month: 7, branchId: ctx.branch1Id },
    data: { credit: dec('99.00') },
  });

  const report = await getTaxReconciliationReport({ fromDate: '2026-07-01', toDate: '2026-07-31' });
  assert.equal(report.glBalanceCheckStatus, 'APPLIED');
  assert.equal(report.isFullyReconciled, false);
  assert.ok(report.discrepancies.some((d: any) => d.sourceType === 'GL_BALANCE_DRIFT' && d.severity === 'ERROR'));
});

test('PG 06: Non-61* systemTag & 6000 subtree tax account discovery + decoy non-discovery in Postgres', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const customTaxOut = await prisma.account.create({
    data: {
      code: '2777',
      name: 'التزام ضريبي خاص',
      type: AccountType.LIABILITY,
      normalBalance: NormalBalance.CREDIT,
      parentId: ctx.taxRootId,
      isLeaf: true,
      isActive: true,
      systemTag: 'TAX_OUTPUT',
    },
  });
  const unlinkedSubtree = await prisma.account.create({
    data: {
      code: '2888',
      name: 'حساب فرعي غير مربوط',
      type: AccountType.LIABILITY,
      normalBalance: NormalBalance.CREDIT,
      parentId: ctx.taxRootId,
      isLeaf: true,
      isActive: true,
    },
  });
  const decoyNonTax = await prisma.account.create({
    data: {
      code: '2999',
      name: 'ضريبة بلدية محلية',
      type: AccountType.LIABILITY,
      normalBalance: NormalBalance.CREDIT,
      parentId: null,
      isLeaf: true,
      isActive: true,
    },
  });

  await createBalancedJournalEntry({
    date: '2026-08-10',
    description: 'قيد ضرائب متنوعة',
    sourceType: 'MANUAL',
    sourceId: 0,
    branchId: ctx.branch1Id,
    lines: [
      { accountId: ctx.cashId, debit: 55, credit: 0, branchId: ctx.branch1Id },
      { accountId: customTaxOut.id, debit: 0, credit: 25, branchId: ctx.branch1Id },
      { accountId: unlinkedSubtree.id, debit: 0, credit: 10, branchId: ctx.branch1Id },
      { accountId: decoyNonTax.id, debit: 0, credit: 20, branchId: ctx.branch1Id },
    ],
  });

  const report = await getTaxReconciliationReport({ fromDate: '2026-08-01', toDate: '2026-08-31' });
  assert.ok(report.accountChecks.some((c: any) => c.accountCode === '2777'));
  assert.ok(report.accountChecks.some((c: any) => c.accountCode === '2888'));
  assert.equal(report.accountChecks.some((c: any) => c.accountCode === '2999'), false);
  assert.ok(report.discrepancies.some((d: any) => d.sourceType === 'TAX_ACCOUNT_UNLINKED' && d.severity === 'WARNING'));
});

test('PG 07: Sales/Purchase Return parent branch fallback & Phase 2 paidAmount non-mutation invariant', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const sale = await prisma.invoiceSales.create({
    data: {
      no: 601,
      date: new Date('2026-06-05T00:00:00Z'),
      paymentType: 'credit',
      isCash: false,
      status: 'draft',
      customerId: ctx.customerId,
      warehouseId: ctx.wh2Id,
      branchId: ctx.branch2Id,
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      totalAmount: dec('200.00'),
      discountTotal: dec(0),
      taxableAmount: dec('200.00'),
      taxAmount: dec('30.00'),
      netAmount: dec('230.00'),
      baseNetAmount: dec('230.00'),
      paidAmount: dec('50.00'),
      items: {
        create: {
          productStockId: ctx.stock2Id,
          quantity: dec(2),
          price: dec(100),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('200.00'),
          taxAmount: dec('30.00'),
        },
      },
    },
  });
  await postSalesInvoice(sale.id, ctx.userId, 'admin');

  const sr = await prisma.salesReturn.create({
    data: {
      invoiceNo: 701,
      date: new Date('2026-06-12T00:00:00Z'),
      saleId: sale.id,
      customerId: ctx.customerId,
      warehouseId: ctx.wh2Id,
      branchId: null,
      paymentType: 'credit',
      status: 'draft',
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      total: dec('100.00'),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      taxableAmount: dec('100.00'),
      taxAmount: dec('15.00'),
      netAmount: dec('115.00'),
      baseNetAmount: dec('115.00'),
      items: {
        create: {
          productId: ctx.productId,
          quantity: dec(1),
          price: dec(100),
          total: dec('100.00'),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('100.00'),
          taxAmount: dec('15.00'),
        },
      },
    },
  });
  await postSalesReturn(sr.id, ctx.userId, 'admin');

  const saleAfter = await prisma.invoiceSales.findUniqueOrThrow({ where: { id: sale.id } });
  assert.equal(dec(saleAfter.paidAmount).toFixed(2), '50.00', 'Phase 2 invariant: SalesReturn must NOT mutate parent InvoiceSales.paidAmount');

  const purch = await prisma.invoicePurchase.create({
    data: {
      invoiceNo: 801,
      date: new Date('2026-06-05T00:00:00Z'),
      supplierId: ctx.supplierId,
      warehouseId: ctx.wh2Id,
      branchId: ctx.branch2Id,
      paymentType: 'credit',
      status: 'draft',
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      total: dec('115.00'),
      totalAmount: dec('100.00'),
      discountTotal: dec(0),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      taxableAmount: dec('100.00'),
      taxAmount: dec('15.00'),
      netAmount: dec('115.00'),
      baseNetAmount: dec('115.00'),
      paidAmount: dec('25.00'),
      items: {
        create: {
          productId: ctx.productId,
          quantity: dec(2),
          price: dec(50),
          total: dec('100.00'),
          totalLineAmount: dec('100.00'),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('100.00'),
          taxAmount: dec('15.00'),
        },
      },
    },
  });
  await postPurchaseInvoice(purch.id, ctx.userId, 'admin');

  const pr = await prisma.purchaseReturn.create({
    data: {
      invoiceNo: 901,
      date: new Date('2026-06-14T00:00:00Z'),
      purchaseId: purch.id,
      supplierId: ctx.supplierId,
      warehouseId: ctx.wh2Id,
      branchId: null,
      paymentType: 'credit',
      status: 'draft',
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      total: dec('50.00'),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      taxableAmount: dec('50.00'),
      taxAmount: dec('7.50'),
      netAmount: dec('57.50'),
      baseNetAmount: dec('57.50'),
      items: {
        create: {
          productId: ctx.productId,
          quantity: dec(1),
          price: dec(50),
          total: dec('50.00'),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('50.00'),
          taxAmount: dec('7.50'),
        },
      },
    },
  });
  await postPurchaseReturn(pr.id, ctx.userId, 'admin');

  const purchAfter = await prisma.invoicePurchase.findUniqueOrThrow({ where: { id: purch.id } });
  assert.equal(dec(purchAfter.paidAmount).toFixed(2), '25.00', 'Phase 2 invariant: PurchaseReturn must NOT mutate parent InvoicePurchase.paidAmount');

  const b2Recon = await getTaxReconciliationReport({
    fromDate: '2026-06-01',
    toDate: '2026-06-30',
    branchId: ctx.branch2Id,
  });
  assert.equal(b2Recon.outputTaxSnapshotTotalDecimal, '15.00');
  assert.equal(b2Recon.inputTaxSnapshotTotalDecimal, '7.50');
  assert.equal(b2Recon.isFullyReconciled, true);
});

test('PG 08: Reversal chain & cross-period REVERSAL_CROSS_PERIOD diagnostic in Postgres', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const orig = await createBalancedJournalEntry({
    date: '2026-09-25',
    description: 'قيد مبيعات سبتمبر',
    sourceType: 'MANUAL',
    sourceId: 0,
    branchId: ctx.branch1Id,
    lines: [
      { accountId: ctx.cashId, debit: 115, credit: 0, branchId: ctx.branch1Id },
      { accountId: ctx.revenueId, debit: 0, credit: 100, branchId: ctx.branch1Id },
      { accountId: ctx.taxOutId, debit: 0, credit: 15, branchId: ctx.branch1Id },
    ],
  });

  await reverseJournalEntry(orig.id, { date: '2026-10-03', reason: 'عكس عبر الفترة' }, ctx.userId, 'admin');

  const octReport = await getTaxReconciliationReport({
    fromDate: '2026-10-01',
    toDate: '2026-10-31',
    branchId: ctx.branch1Id,
  });
  assert.ok(
    octReport.discrepancies.some((d: any) => d.sourceType === 'REVERSAL_CROSS_PERIOD'),
    'Cross-period reversal must emit REVERSAL_CROSS_PERIOD diagnostic'
  );

  // Also test dangling reversal persisted in DB (brokenReversalCount = 1, ERROR)
  await prisma.journalEntry.create({
    data: {
      entryNo: 9999,
      date: new Date('2026-10-15T00:00:00Z'),
      description: 'عكس يتيم مكسور',
      sourceType: 'REVERSAL',
      sourceId: 888888,
      reversalOfId: 888888,
      branchId: null,
      status: 'posted',
      lines: {
        create: [
          { accountId: ctx.cashId, debit: 0, credit: 10, branchId: null },
          { accountId: ctx.taxOutId, debit: 10, credit: 0, branchId: null },
        ],
      },
    },
  });
  const brokenReport = await getTaxReconciliationReport({
    fromDate: '2026-10-01',
    toDate: '2026-10-31',
    branchId: ctx.branch1Id,
  });
  assert.equal(brokenReport.hasBranchResolutionIssues, true);
  assert.equal(brokenReport.brokenReversalCount, 1);
  assert.equal(brokenReport.isFullyReconciled, false);
});

test('PG 09: Orphan tax JE without tax snapshot Leg 4 mismatch detection', async () => {
  const ctx = await resetAndSeedMinimalErp();

  await createBalancedJournalEntry({
    date: '2026-11-12',
    description: 'قيد يتيم على الضريبة بدون فاتورة',
    sourceType: 'SALES',
    sourceId: 9999,
    branchId: ctx.branch1Id,
    lines: [
      { accountId: ctx.cashId, debit: 20, credit: 0, branchId: ctx.branch1Id },
      { accountId: ctx.taxOutId, debit: 0, credit: 20, branchId: ctx.branch1Id },
    ],
  });

  const report = await getTaxReconciliationReport({ fromDate: '2026-11-01', toDate: '2026-11-30' });
  assert.equal(report.isFullyReconciled, false);
  assert.equal(report.outputTaxSnapshotTotalDecimal, '0.00');
  assert.equal(report.outputTaxReportTotalDecimal, '0.00');
  assert.equal(report.outputTaxGlBalanceDecimal, '20.00');
  assert.ok(
    report.discrepancies.some((d) => d.severity === 'ERROR' && d.sourceType === 'SALES'),
    'Leg 4 orphan tax JE must emit an ERROR discrepancy with sourceType SALES'
  );
  assert.ok(
    report.accountChecks.some((c) => c.accountId === ctx.taxOutId && c.glVsReportDiffDecimal === '20.00'),
    'Tax output account check must reflect 20.00 Leg 4 glVsReportDiffDecimal'
  );
});

test('PG 10: Concurrent invoice posting safety — duplicate claim 409 & parallel distinct invoices without GlBalance race', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const makeDraft = async (no: number) =>
    prisma.invoiceSales.create({
      data: {
        no,
        date: new Date('2026-12-05T00:00:00Z'),
        paymentType: 'cash',
        isCash: true,
        status: 'draft',
        customerId: ctx.customerId,
        warehouseId: ctx.wh1Id,
        branchId: ctx.branch1Id,
        currencyId: ctx.sarId,
        exchangeRate: dec(1),
        taxConfigId: ctx.vat15Id,
        taxCode: 'VAT15',
        taxRate: dec('0.15'),
        totalAmount: dec('100.00'),
        discountTotal: dec(0),
        taxableAmount: dec('100.00'),
        taxAmount: dec('15.00'),
        netAmount: dec('115.00'),
        baseNetAmount: dec('115.00'),
        items: {
          create: {
            productStockId: ctx.stock1Id,
            quantity: dec(1),
            price: dec(100),
            taxConfigId: ctx.vat15Id,
            taxCode: 'VAT15',
            taxRate: dec('0.15'),
            taxableAmount: dec('100.00'),
            taxAmount: dec('15.00'),
          },
        },
      },
    });

  const d1 = await makeDraft(710);
  const d2 = await makeDraft(711);
  const d3 = await makeDraft(712);

  // Double-post race on same invoice -> one succeeds, one throws 409 Conflict
  const dupResults = await Promise.allSettled([
    postSalesInvoice(d1.id, ctx.userId, 'admin'),
    postSalesInvoice(d1.id, ctx.userId, 'admin'),
  ]);
  assert.equal(dupResults.filter((r) => r.status === 'fulfilled').length, 1);
  const rejected = dupResults.filter((r): r is PromiseRejectedResult => r.status === 'rejected');
  assert.equal(rejected.length, 1);
  assert.equal((rejected[0].reason as any)?.statusCode, 409);

  // Concurrent distinct invoices on the same (account, month, branch) -> zero P2002 & exact GlBalance sum
  await Promise.all([
    postSalesInvoice(d2.id, ctx.userId, 'admin'),
    postSalesInvoice(d3.id, ctx.userId, 'admin'),
  ]);

  const gl = await prisma.glBalance.findFirstOrThrow({
    where: { accountId: ctx.taxOutId, year: 2026, month: 12, branchId: ctx.branch1Id },
  });
  assert.equal(dec(gl.credit).toFixed(2), '45.00', '3 concurrent/parallel invoices x 15.00 tax = 45.00 exact');
});

test('PG 11: Strict REST HTTP 400 validation & empty branchId handling against live Postgres', async () => {
  await resetAndSeedMinimalErp();
  const validation = loadSharedParityFixtures().strictBranchValidation;

  await withServer(async (baseUrl, token) => {
    const headers = { Authorization: `Bearer ${token}` };
    const endpoints = [
      '/accounts',
      '/reports/tax-reconciliation',
      '/reports/tax',
      '/reports/trial-balance',
      '/reports/aging',
      '/reports/cash-bank',
      '/reports/financial',
      '/dashboard/summary',
    ];
    for (const ep of endpoints) {
      const okRes = await fetch(`${baseUrl}${ep}?${validation.emptyBranchQuery}`, { headers });
      assert.equal(okRes.status, 200, `${ep}?branchId= must succeed`);

      const dupRes = await fetch(`${baseUrl}${ep}?${validation.duplicateBranchQuery}`, { headers });
      assert.equal(dupRes.status, 400, `${ep} duplicate branchId must return 400`);

      for (const bad of validation.invalidBranchIds) {
        const badRes = await fetch(`${baseUrl}${ep}?branchId=${encodeURIComponent(bad)}`, { headers });
        assert.equal(badRes.status, 400, `${ep}?branchId=${bad} must return 400`);
      }
    }
  });
});

test('PG 12: Live Postgres CSV export parity emits exact *Decimal precision strings', async () => {
  const ctx = await resetAndSeedMinimalErp();

  const inv = await prisma.invoiceSales.create({
    data: {
      no: 820,
      date: new Date('2026-06-20T00:00:00Z'),
      paymentType: 'cash',
      isCash: true,
      status: 'draft',
      customerId: ctx.customerId,
      warehouseId: ctx.wh1Id,
      branchId: ctx.branch1Id,
      currencyId: ctx.sarId,
      exchangeRate: dec(1),
      taxConfigId: ctx.vat15Id,
      taxCode: 'VAT15',
      taxRate: dec('0.15'),
      totalAmount: dec('123.45'),
      discountTotal: dec(0),
      taxableAmount: dec('123.45'),
      taxAmount: dec('18.52'),
      netAmount: dec('141.97'),
      baseNetAmount: dec('141.97'),
      items: {
        create: {
          productStockId: ctx.stock1Id,
          quantity: dec(1),
          price: dec('123.45'),
          taxConfigId: ctx.vat15Id,
          taxCode: 'VAT15',
          taxRate: dec('0.15'),
          taxableAmount: dec('123.45'),
          taxAmount: dec('18.52'),
        },
      },
    },
  });
  await postSalesInvoice(inv.id, ctx.userId, 'admin');

  await withServer(async (baseUrl, token) => {
    const csvRes = await fetch(
      `${baseUrl}/reports/export?reportType=tax-reconciliation&format=csv&fromDate=2026-06-01&toDate=2026-06-30`,
      { headers: { Authorization: `Bearer ${token}` } }
    );
    assert.equal(csvRes.status, 200);
    const body = await csvRes.text();
    assert.ok(body.includes('18.52'), 'CSV must contain exact *Decimal output tax value 18.52');
  });
});
