import { PrismaClient, AccountType, NormalBalance, SystemAccountKey } from '@prisma/client';
import { hashPassword } from '../src/utils/password';

const prisma = new PrismaClient();

async function main() {
  const mainBranch = await prisma.branch.upsert({
    where: { no: 1 },
    update: {},
    create: {
      no: 1,
      name: 'الفرع الرئيسي - الرياض',
      address: 'طريق الملك فهد، الرياض',
      phone: '0112345678',
      managerName: 'أحمد العتيبي',
    },
  });

  const mainWarehouse = await prisma.warehouse.upsert({
    where: { no: 1 },
    update: { code: 'WH-001' },
    create: {
      no: 1,
      code: 'WH-001',
      name: 'المستودع الرئيسي',
      address: 'الحي الصناعي الثاني',
      phone: '0118765432',
      isActive: true,
      branchId: mainBranch.id,
    },
  });

  await prisma.inventoryPolicy.upsert({
    where: { id: 1 },
    update: {},
    create: {
      id: 1,
      allowNegativeStock: false,
      costingMethod: 'WAC',
      expiryWarningDays: 30,
      blockExpiredIssue: true,
      allocationPolicy: 'FEFO',
      enforceBatchOnTracked: true,
    },
  });

  await prisma.currency.upsert({
    where: { code: 'SAR' },
    update: {},
    create: {
      no: 1,
      code: 'SAR',
      name: 'ريال سعودي',
      symbol: 'ر.س',
      decimal: 2,
      exchangeRate: 1.0,
      isDefault: true,
    },
  });

  await prisma.currency.upsert({
    where: { code: 'USD' },
    update: {},
    create: {
      no: 2,
      code: 'USD',
      name: 'دولار أمريكي',
      symbol: '$',
      decimal: 2,
      exchangeRate: 3.75,
      isDefault: false,
    },
  });

  const adminRole = await prisma.role.upsert({
    where: { name: 'مدير النظام' },
    update: {},
    create: { name: 'مدير النظام' },
  });

  const passwordHash = await hashPassword('admin123');
  const adminUser = await prisma.user.upsert({
    where: { username: 'admin' },
    update: {},
    create: {
      no: 1,
      username: 'admin',
      name: 'خالد المنصور',
      email: 'admin@almizan.sa',
      password: passwordHash,
      isActive: true,
      branchId: mainBranch.id,
    },
  });

  await prisma.userRole.upsert({
    where: { userId_roleId: { userId: adminUser.id, roleId: adminRole.id } },
    update: {},
    create: { userId: adminUser.id, roleId: adminRole.id },
  });

  // Chart of Accounts (Section 4 of sys_anlsis)
  const rootAccounts = [
    { code: '1000', name: 'الأصول', type: AccountType.ASSET, normal: NormalBalance.DEBIT, isLeaf: false },
    { code: '2000', name: 'الخصوم', type: AccountType.LIABILITY, normal: NormalBalance.CREDIT, isLeaf: false },
    { code: '3000', name: 'الإيرادات', type: AccountType.REVENUE, normal: NormalBalance.CREDIT, isLeaf: false },
    { code: '4000', name: 'المصاريف', type: AccountType.EXPENSE, normal: NormalBalance.DEBIT, isLeaf: false },
    { code: '5000', name: 'حقوق الملكية', type: AccountType.EQUITY, normal: NormalBalance.CREDIT, isLeaf: false },
    { code: '6000', name: 'الضرائب', type: AccountType.LIABILITY, normal: NormalBalance.CREDIT, isLeaf: false },
  ];

  const parentMap = new Map<string, number>();
  for (const acc of rootAccounts) {
    const saved = await prisma.account.upsert({
      where: { code: acc.code },
      update: {},
      create: {
        code: acc.code,
        name: acc.name,
        type: acc.type,
        normalBalance: acc.normal,
        isSystem: true,
        isLeaf: acc.isLeaf,
      },
    });
    parentMap.set(acc.code, saved.id);
  }

  const leafAccounts: Array<{
    code: string;
    name: string;
    type: AccountType;
    normal: NormalBalance;
    parentCode: string;
    systemKey?: SystemAccountKey;
  }> = [
    { code: '1101', name: 'الصندوق', type: AccountType.ASSET, normal: NormalBalance.DEBIT, parentCode: '1000', systemKey: SystemAccountKey.CASH },
    { code: '1102', name: 'البنك', type: AccountType.ASSET, normal: NormalBalance.DEBIT, parentCode: '1000', systemKey: SystemAccountKey.BANK },
    { code: '1103', name: 'العملاء (الذمم المدينة)', type: AccountType.ASSET, normal: NormalBalance.DEBIT, parentCode: '1000', systemKey: SystemAccountKey.AR },
    { code: '1104', name: 'المخزون', type: AccountType.ASSET, normal: NormalBalance.DEBIT, parentCode: '1000', systemKey: SystemAccountKey.INVENTORY },
    { code: '1201', name: 'الأصول الثابتة', type: AccountType.ASSET, normal: NormalBalance.DEBIT, parentCode: '1000' },
    { code: '2101', name: 'الموردين (الذمم الدائنة)', type: AccountType.LIABILITY, normal: NormalBalance.CREDIT, parentCode: '2000', systemKey: SystemAccountKey.AP },
    { code: '2102', name: 'مصاريف مستحقة الدفع', type: AccountType.LIABILITY, normal: NormalBalance.CREDIT, parentCode: '2000', systemKey: SystemAccountKey.ACCRUED_EXPENSES },
    { code: '2201', name: 'القروض', type: AccountType.LIABILITY, normal: NormalBalance.CREDIT, parentCode: '2000' },
    { code: '3101', name: 'المبيعات', type: AccountType.REVENUE, normal: NormalBalance.CREDIT, parentCode: '3000', systemKey: SystemAccountKey.REVENUE },
    { code: '3102', name: 'مردود المبيعات', type: AccountType.REVENUE, normal: NormalBalance.DEBIT, parentCode: '3000', systemKey: SystemAccountKey.SALES_RETURN },
    { code: '3103', name: 'خصومات ممنوحة', type: AccountType.REVENUE, normal: NormalBalance.DEBIT, parentCode: '3000' },
    { code: '3201', name: 'أرباح فروقات العملة', type: AccountType.REVENUE, normal: NormalBalance.CREDIT, parentCode: '3000', systemKey: SystemAccountKey.FX_GAIN },
    { code: '4101', name: 'المشتريات', type: AccountType.EXPENSE, normal: NormalBalance.DEBIT, parentCode: '4000', systemKey: SystemAccountKey.PURCHASES },
    { code: '4102', name: 'مردود المشتريات', type: AccountType.EXPENSE, normal: NormalBalance.CREDIT, parentCode: '4000', systemKey: SystemAccountKey.PURCHASE_RETURN },
    { code: '4103', name: 'خصومات مكتسبة', type: AccountType.EXPENSE, normal: NormalBalance.CREDIT, parentCode: '4000' },
    { code: '4104', name: 'تكلفة البضاعة المباعة', type: AccountType.EXPENSE, normal: NormalBalance.DEBIT, parentCode: '4000', systemKey: SystemAccountKey.COGS },
    { code: '4105', name: 'فروقات الجرد المخزني', type: AccountType.EXPENSE, normal: NormalBalance.DEBIT, parentCode: '4000', systemKey: SystemAccountKey.ADJUSTMENT },
    { code: '4201', name: 'خسائر فروقات العملة', type: AccountType.EXPENSE, normal: NormalBalance.DEBIT, parentCode: '4000', systemKey: SystemAccountKey.FX_LOSS },
    { code: '5101', name: 'رأس المال', type: AccountType.EQUITY, normal: NormalBalance.CREDIT, parentCode: '5000' },
    { code: '5102', name: 'الأرباح والخسائر', type: AccountType.EQUITY, normal: NormalBalance.CREDIT, parentCode: '5000', systemKey: SystemAccountKey.RETAINED_EARNINGS },
    { code: '5103', name: 'تسوية الأرصدة الافتتاحية', type: AccountType.EQUITY, normal: NormalBalance.CREDIT, parentCode: '5000', systemKey: SystemAccountKey.OPENING_EQUITY },
    { code: '6101', name: 'ضريبة المخرجات', type: AccountType.LIABILITY, normal: NormalBalance.CREDIT, parentCode: '6000', systemKey: SystemAccountKey.TAX_OUTPUT },
    { code: '6102', name: 'ضريبة المدخلات', type: AccountType.ASSET, normal: NormalBalance.DEBIT, parentCode: '6000', systemKey: SystemAccountKey.TAX_INPUT },
  ];

  for (const acc of leafAccounts) {
    const saved = await prisma.account.upsert({
      where: { code: acc.code },
      update: {},
      create: {
        code: acc.code,
        name: acc.name,
        type: acc.type,
        normalBalance: acc.normal,
        isSystem: true,
        isLeaf: true,
        parentId: parentMap.get(acc.parentCode),
      },
    });
    if (acc.systemKey) {
      await prisma.systemAccountMap.upsert({
        where: { key: acc.systemKey },
        update: { accountId: saved.id },
        create: { key: acc.systemKey, accountId: saved.id },
      });
    }
  }

  // Operating Expenses group & leaf accounts
  const opExpParent = await prisma.account.upsert({
    where: { code: '4300' },
    update: {},
    create: {
      code: '4300',
      name: 'المصاريف التشغيلية والعمومية',
      type: AccountType.EXPENSE,
      normalBalance: NormalBalance.DEBIT,
      isSystem: true,
      isLeaf: false,
      parentId: parentMap.get('4000'),
    },
  });
  for (const opAcc of [
    { code: '4301', name: 'رواتب وأجور' },
    { code: '4302', name: 'إيجار ومرافق' },
    { code: '4303', name: 'كهرباء واتصالات' },
    { code: '4304', name: 'تسويق وضيافة' },
    { code: '4305', name: 'مصاريف عمومية أخرى' },
  ]) {
    await prisma.account.upsert({
      where: { code: opAcc.code },
      update: {},
      create: {
        code: opAcc.code,
        name: opAcc.name,
        type: AccountType.EXPENSE,
        normalBalance: NormalBalance.DEBIT,
        isSystem: false,
        isLeaf: true,
        parentId: opExpParent.id,
      },
    });
  }

  const taxOutputAcc = await prisma.account.findUnique({ where: { code: '6101' } });
  const taxInputAcc = await prisma.account.findUnique({ where: { code: '6102' } });
  const defaultTaxes = [
    {
      code: 'VAT15',
      name: 'ضريبة القيمة المضافة',
      rate: 0.15,
      taxType: 'VAT',
      calculationMode: 'EXCLUSIVE',
      isDefault: true,
      isActive: true,
      description: 'الضريبة القياسية الافتراضية 15% (غير شاملة للضريبة)',
    },
    {
      code: 'ZERO',
      name: 'خاضع بنسبة صفرية (0%)',
      rate: 0.0,
      taxType: 'ZERO_RATED',
      calculationMode: 'EXCLUSIVE',
      isDefault: false,
      isActive: true,
      description: 'معاملات خاضعة للضريبة بنسبة 0%',
    },
    {
      code: 'EXEMPT',
      name: 'معفى من الضريبة',
      rate: 0.0,
      taxType: 'EXEMPT',
      calculationMode: 'EXCLUSIVE',
      isDefault: false,
      isActive: true,
      description: 'معاملات وأصناف معفاة من الضريبة',
    },
  ];
  for (const t of defaultTaxes) {
    await prisma.taxConfig.upsert({
      where: { code: t.code },
      update: {},
      create: {
        ...t,
        salesAccountId: taxOutputAcc?.id ?? null,
        purchaseAccountId: taxInputAcc?.id ?? null,
      },
    });
  }

  for (const seq of [
    'sales_invoice',
    'purchase_invoice',
    'sales_return',
    'purchase_return',
    'adjustment',
    'product',
    'customer',
    'supplier',
    'journal_entry',
    'receipt_voucher',
    'payment_voucher',
    'expense',
    'opening_batch',
    'warehouse_transfer',
    'stock_count',
  ]) {
    const startVal = ['journal_entry', 'receipt_voucher', 'payment_voucher', 'expense', 'opening_batch', 'warehouse_transfer', 'stock_count'].includes(seq) ? 0 : 100;
    await prisma.sequence.upsert({
      where: { name: seq },
      update: {},
      create: { name: seq, currentNo: startVal },
    });
  }

  // Ensure open Fiscal Years & Monthly Financial Periods for 2026 and current year
  const monthNames = [
    'يناير', 'فبراير', 'مارس', 'أبريل', 'مايو', 'يونيو',
    'يوليو', 'أغسطس', 'سبتمبر', 'أكتوبر', 'نوفمبر', 'ديسمبر',
  ];
  const currentYr = new Date().getUTCFullYear();
  const yearsToSeed = Array.from(new Set([2026, currentYr]));
  for (const yr of yearsToSeed) {
    const fy = await prisma.fiscalYear.upsert({
      where: { code: `FY-${yr}` },
      update: {},
      create: {
        code: `FY-${yr}`,
        name: `السنة المالية ${yr}`,
        startDate: new Date(Date.UTC(yr, 0, 1)),
        endDate: new Date(Date.UTC(yr, 11, 31)),
        status: 'open',
        isDefault: yr === currentYr,
      },
    });
    for (let m = 1; m <= 12; m++) {
      const startDate = new Date(Date.UTC(yr, m - 1, 1));
      const endDate = new Date(Date.UTC(yr, m, 0));
      await prisma.financialPeriod.upsert({
        where: { fiscalYearId_periodNumber: { fiscalYearId: fy.id, periodNumber: m } },
        update: {},
        create: {
          fiscalYearId: fy.id,
          periodNumber: m,
          name: `${monthNames[m - 1]} ${yr}`,
          periodType: 'MONTHLY',
          startDate,
          endDate,
          status: 'open',
        },
      });
    }
  }

  const cat1 = await prisma.category.upsert({
    where: { no: 1 },
    update: {},
    create: { no: 1, name: 'الأجهزة الإلكترونية', description: 'أجهزة حاسب وطابعات ونقاط بيع' },
  });
  const unitPiece = await prisma.unit.upsert({
    where: { no: 1 },
    update: {},
    create: { no: 1, name: 'حبة', description: 'الوحدة الأساسية المفردة' },
  });
  const unitBox = await prisma.unit.upsert({
    where: { no: 2 },
    update: {},
    create: { no: 2, name: 'كرتون', description: 'عبوة مجمعة' },
  });

  const prod1 = await prisma.product.upsert({
    where: { no: 1001 },
    update: {},
    create: {
      no: 1001,
      name: 'طابعة فواتير حرارية Epson',
      barcode: '628100010011',
      categoryId: cat1.id,
      isStopped: false,
      notes: 'طابعة إيصالات سريعة 80مم',
    },
  });

  const stock1 = await prisma.productStock.upsert({
    where: { productId_warehouseId: { productId: prod1.id, warehouseId: mainWarehouse.id } },
    update: { avgCostBase: 480 },
    create: { productId: prod1.id, warehouseId: mainWarehouse.id, quantity: 25, avgCostBase: 480 },
  });

  await prisma.productUnit.upsert({
    where: { productStockId_unitId: { productStockId: stock1.id, unitId: unitPiece.id } },
    update: {},
    create: {
      productStockId: stock1.id,
      unitId: unitPiece.id,
      isBaseUnit: true,
      factor: 1,
      salePrice: 650,
      purchasePrice: 480,
      costPrice: 480,
    },
  });

  await prisma.productUnit.upsert({
    where: { productStockId_unitId: { productStockId: stock1.id, unitId: unitBox.id } },
    update: {},
    create: {
      productStockId: stock1.id,
      unitId: unitBox.id,
      isBaseUnit: false,
      factor: 5,
      salePrice: 3100,
      purchasePrice: 2350,
      costPrice: 2350,
    },
  });

  console.log('Seeded AlMizan ERP database successfully.');
}

main()
  .catch((e) => {
    console.error(e);
    process.exit(1);
  })
  .finally(async () => {
    await prisma.$disconnect();
  });
