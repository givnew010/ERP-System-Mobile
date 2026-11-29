import { Router } from 'express';
import bcrypt from 'bcryptjs';
import jwt from 'jsonwebtoken';
import {
  prisma,
  nextSequence,
  postSalesInvoice,
  postPurchaseInvoice,
  recordAuditLog,
} from '../services/accountingService';

const router = Router();
const JWT_SECRET = process.env.JWT_SECRET || 'almizan-dev-secret-change-me';

// Auth
router.post('/auth/login', async (req, res) => {
  try {
    const { username, password } = req.body;
    const user = await prisma.user.findUnique({
      where: { username },
      include: { userRoles: { include: { role: true } }, branch: true },
    });
    if (!user || !user.isActive) {
      return res.status(401).json({ error: 'بيانات الدخول غير صحيحة أو الحساب موقوف' });
    }
    const valid = await bcrypt.compare(password, user.password);
    if (!valid) {
      return res.status(401).json({ error: 'كلمة المرور غير صحيحة' });
    }
    const token = jwt.sign({ userId: user.id, username: user.username }, JWT_SECRET, {
      expiresIn: '7d',
    });
    res.json({
      token,
      user: {
        id: user.id,
        username: user.username,
        name: user.name,
        email: user.email,
        role: user.userRoles[0]?.role.name ?? 'محاسب',
        branchName: user.branch?.name ?? 'الفرع الرئيسي',
      },
    });
  } catch (err: any) {
    res.status(500).json({ error: err.message });
  }
});

// Dashboard Summary
router.get('/dashboard/summary', async (_req, res) => {
  try {
    const [salesAgg, purchasesAgg, productsCount, customersCount, suppliersCount, stocks] =
      await Promise.all([
        prisma.invoiceSales.aggregate({
          where: { status: 'posted' },
          _sum: { netAmount: true },
          _count: true,
        }),
        prisma.invoicePurchase.aggregate({
          where: { status: 'posted' },
          _sum: { netAmount: true },
          _count: true,
        }),
        prisma.product.count(),
        prisma.customer.count(),
        prisma.supplier.count(),
        prisma.productStock.findMany({ include: { productUnits: true } }),
      ]);

    const inventoryValue = stocks.reduce((sum, st) => {
      const base = st.productUnits.find((u) => u.isBaseUnit) ?? st.productUnits[0];
      return sum + st.quantity * (base?.costPrice ?? 0);
    }, 0);

    res.json({
      totalSales: salesAgg._sum.netAmount ?? 0,
      postedSalesCount: salesAgg._count,
      totalPurchases: purchasesAgg._sum.netAmount ?? 0,
      postedPurchasesCount: purchasesAgg._count,
      inventoryValue,
      productsCount,
      customersCount,
      suppliersCount,
    });
  } catch (err: any) {
    res.status(500).json({ error: err.message });
  }
});

// Next Sequential Numbers (last saved + 1)
router.get('/sequences/next', async (_req, res) => {
  try {
    const [
      branch,
      warehouse,
      category,
      unit,
      currency,
      user,
      customer,
      supplier,
      product,
      salesInvoice,
      salesReturn,
      purchaseInvoice,
      purchaseReturn,
      adjustment,
    ] = await Promise.all([
      prisma.branch.aggregate({ _max: { no: true } }),
      prisma.warehouse.aggregate({ _max: { no: true } }),
      prisma.category.aggregate({ _max: { no: true } }),
      prisma.unit.aggregate({ _max: { no: true } }),
      prisma.currency.aggregate({ _max: { id: true } }),
      prisma.user.aggregate({ _max: { id: true } }),
      prisma.customer.aggregate({ _max: { no: true } }),
      prisma.supplier.aggregate({ _max: { no: true } }),
      prisma.product.aggregate({ _max: { no: true } }),
      prisma.invoiceSales.aggregate({ _max: { no: true } }),
      prisma.salesReturn.aggregate({ _max: { invoiceNo: true } }),
      prisma.invoicePurchase.aggregate({ _max: { invoiceNo: true } }),
      prisma.purchaseReturn.aggregate({ _max: { invoiceNo: true } }),
      prisma.inventoryAdjustment.aggregate({ _max: { id: true } }),
    ]);
    res.json({
      branch: (branch._max.no ?? 0) + 1,
      warehouse: (warehouse._max.no ?? 0) + 1,
      category: (category._max.no ?? 0) + 1,
      unit: (unit._max.no ?? 0) + 1,
      currency: (currency._max.id ?? 0) + 1,
      user: (user._max.id ?? 0) + 1,
      customer: (customer._max.no ?? 0) + 1,
      supplier: (supplier._max.no ?? 0) + 1,
      product: (product._max.no ?? 1000) + 1,
      salesInvoice: (salesInvoice._max.no ?? 100) + 1,
      salesReturn: (salesReturn._max.invoiceNo ?? 100) + 1,
      purchaseInvoice: (purchaseInvoice._max.invoiceNo ?? 100) + 1,
      purchaseReturn: (purchaseReturn._max.invoiceNo ?? 100) + 1,
      adjustment: (adjustment._max.id ?? 100) + 1,
    });
  } catch (err: any) {
    res.status(500).json({ error: err.message });
  }
});

// Branches
router.get('/branches', async (_req, res) => {
  res.json(await prisma.branch.findMany({ orderBy: { id: 'desc' } }));
});
router.post('/branches', async (req, res) => {
  const no = req.body.no || (await nextSequence('branch'));
  res.status(201).json(await prisma.branch.create({ data: { ...req.body, no } }));
});
router.put('/branches/:id', async (req, res) => {
  res.json(await prisma.branch.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/branches/:id', async (req, res) => {
  await prisma.branch.delete({ where: { id: Number(req.params.id) } });
  res.json({ ok: true });
});

// Warehouses
router.get('/warehouses', async (_req, res) => {
  res.json(await prisma.warehouse.findMany({ include: { branch: true }, orderBy: { id: 'desc' } }));
});
router.post('/warehouses', async (req, res) => {
  const no = req.body.no || (await nextSequence('warehouse'));
  res.status(201).json(await prisma.warehouse.create({ data: { ...req.body, no } }));
});
router.put('/warehouses/:id', async (req, res) => {
  res.json(await prisma.warehouse.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/warehouses/:id', async (req, res) => {
  await prisma.warehouse.delete({ where: { id: Number(req.params.id) } });
  res.json({ ok: true });
});

// Categories
router.get('/categories', async (_req, res) => {
  res.json(await prisma.category.findMany({ orderBy: { id: 'desc' } }));
});
router.post('/categories', async (req, res) => {
  const no = req.body.no || (await nextSequence('category'));
  res.status(201).json(await prisma.category.create({ data: { ...req.body, no } }));
});
router.put('/categories/:id', async (req, res) => {
  res.json(await prisma.category.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/categories/:id', async (req, res) => {
  const id = Number(req.params.id);
  const count = await prisma.product.count({ where: { categoryId: id } });
  if (count > 0) return res.status(400).json({ error: 'لا يمكن حذف تصنيف مرتبط بمنتجات' });
  await prisma.category.delete({ where: { id } });
  res.json({ ok: true });
});

// Units
router.get('/units', async (_req, res) => {
  res.json(await prisma.unit.findMany({ orderBy: { id: 'desc' } }));
});
router.post('/units', async (req, res) => {
  const no = req.body.no || (await nextSequence('unit'));
  res.status(201).json(await prisma.unit.create({ data: { ...req.body, no } }));
});
router.put('/units/:id', async (req, res) => {
  res.json(await prisma.unit.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/units/:id', async (req, res) => {
  const id = Number(req.params.id);
  const count = await prisma.productUnit.count({ where: { unitId: id } });
  if (count > 0) return res.status(400).json({ error: 'لا يمكن حذف وحدة مستخدمة في منتجات' });
  await prisma.unit.delete({ where: { id } });
  res.json({ ok: true });
});

// Currencies
router.get('/currencies', async (_req, res) => {
  res.json(await prisma.currency.findMany({ orderBy: { id: 'desc' } }));
});
router.post('/currencies', async (req, res) => {
  res.status(201).json(await prisma.currency.create({ data: req.body }));
});
router.put('/currencies/:id', async (req, res) => {
  res.json(await prisma.currency.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/currencies/:id', async (req, res) => {
  await prisma.currency.delete({ where: { id: Number(req.params.id) } });
  res.json({ ok: true });
});

// Customers + Import + Statement
router.get('/customers', async (_req, res) => {
  res.json(await prisma.customer.findMany({ orderBy: { id: 'desc' } }));
});
router.post('/customers', async (req, res) => {
  const no = req.body.no || (await nextSequence('customer'));
  const opening = Number(req.body.openingBalance || 0);
  const created = await prisma.customer.create({
    data: { ...req.body, no, currentBalance: req.body.currentBalance ?? opening },
  });
  await recordAuditLog('Customer', 'CREATE', null, null, created);
  res.status(201).json(created);
});
router.post('/customers/import', async (req, res) => {
  const rows = Array.isArray(req.body.rows) ? req.body.rows : [];
  const created = [];
  for (const row of rows) {
    const no = await nextSequence('customer');
    created.push(
      await prisma.customer.create({
        data: {
          no,
          name: row.name,
          phone: row.phone,
          address: row.address,
          openingBalance: Number(row.openingBalance || 0),
          currentBalance: Number(row.openingBalance || 0),
          balanceType: row.balanceType || 'debit',
        },
      })
    );
  }
  res.status(201).json({ importedCount: created.length, items: created });
});
router.put('/customers/:id', async (req, res) => {
  res.json(await prisma.customer.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/customers/:id', async (req, res) => {
  const id = Number(req.params.id);
  const invCount = await prisma.invoiceSales.count({ where: { customerId: id } });
  if (invCount > 0) return res.status(400).json({ error: 'لا يمكن حذف عميل مرتبط بفواتير مبيعات' });
  await prisma.customer.delete({ where: { id } });
  res.json({ ok: true });
});

// Suppliers + Import
router.get('/suppliers', async (_req, res) => {
  res.json(await prisma.supplier.findMany({ orderBy: { id: 'desc' } }));
});
router.post('/suppliers', async (req, res) => {
  const no = req.body.no || (await nextSequence('supplier'));
  const opening = Number(req.body.openingBalance || 0);
  const created = await prisma.supplier.create({
    data: { ...req.body, no, currentBalance: req.body.currentBalance ?? opening },
  });
  res.status(201).json(created);
});
router.put('/suppliers/:id', async (req, res) => {
  res.json(await prisma.supplier.update({ where: { id: Number(req.params.id) }, data: req.body }));
});
router.delete('/suppliers/:id', async (req, res) => {
  const id = Number(req.params.id);
  const invCount = await prisma.invoicePurchase.count({ where: { supplierId: id } });
  if (invCount > 0) return res.status(400).json({ error: 'لا يمكن حذف مورد مرتبط بفواتير مشتريات' });
  await prisma.supplier.delete({ where: { id } });
  res.json({ ok: true });
});

// Products + ProductStock + ProductUnits
router.get('/products', async (_req, res) => {
  const products = await prisma.product.findMany({
    include: {
      category: true,
      productStock: {
        include: {
          warehouse: true,
          productUnits: { include: { unit: true } },
        },
      },
    },
    orderBy: { id: 'desc' },
  });
  res.json(products);
});
router.post('/products', async (req, res) => {
  const no = req.body.no || (await nextSequence('product'));
  const { name, barcode, categoryId, warehouseId, isStopped, notes, units } = req.body;
  const product = await prisma.product.create({
    data: {
      no,
      name,
      barcode,
      categoryId,
      isStopped: Boolean(isStopped ?? false),
      notes,
    },
  });
  const stock = await prisma.productStock.create({
    data: {
      productId: product.id,
      warehouseId: warehouseId || 1,
      quantity: Number(req.body.initialQuantity || 0),
    },
  });
  if (Array.isArray(units)) {
    for (const u of units) {
      await prisma.productUnit.create({
        data: {
          productStockId: stock.id,
          unitId: u.unitId,
          isBaseUnit: Boolean(u.isBaseUnit),
          factor: Number(u.factor || 1),
          salePrice: Number(u.salePrice || 0),
          purchasePrice: Number(u.purchasePrice || 0),
          costPrice: Number(u.costPrice || 0),
        },
      });
    }
  }
  res.status(201).json(product);
});
router.delete('/products/:id', async (req, res) => {
  const id = Number(req.params.id);
  const movCount = await prisma.stockMovement.count({ where: { productId: id } });
  if (movCount > 0) return res.status(400).json({ error: 'لا يمكن حذف منتج له حركات مخزنية' });
  await prisma.productStock.deleteMany({ where: { productId: id } });
  await prisma.product.delete({ where: { id } });
  res.json({ ok: true });
});

// Sales Invoices
router.get('/sales-invoices', async (_req, res) => {
  res.json(
    await prisma.invoiceSales.findMany({
      include: { customer: true, currency: true, items: { include: { productStock: { include: { product: true } } } } },
      orderBy: { id: 'desc' },
    })
  );
});
router.post('/sales-invoices', async (req, res) => {
  const no = req.body.no || (await nextSequence('sales_invoice'));
  const { customerId, paymentType, warehouseId, currencyId, note, items } = req.body;
  const totalAmount = (items || []).reduce((s: number, i: any) => s + i.quantity * i.price, 0);
  const discountTotal = (items || []).reduce((s: number, i: any) => s + (i.discount || 0), 0);
  const taxable = Math.max(0, totalAmount - discountTotal);
  const taxAmount = Number((taxable * 0.15).toFixed(2));
  const netAmount = Number((taxable + taxAmount).toFixed(2));

  const created = await prisma.invoiceSales.create({
    data: {
      no,
      date: req.body.date ? new Date(req.body.date) : new Date(),
      isCash: paymentType === 'cash',
      paymentType: paymentType || 'cash',
      status: 'draft',
      customerId,
      warehouseId: warehouseId || 1,
      currencyId: currencyId || 1,
      totalAmount,
      discountTotal,
      taxAmount,
      netAmount,
      note,
      items: {
        create: (items || []).map((i: any) => ({
          productStockId: i.productStockId,
          unitName: i.unitName,
          factor: i.factor || 1,
          quantity: i.quantity,
          price: i.price,
          discount: i.discount || 0,
        })),
      },
    },
    include: { items: true, customer: true },
  });
  res.status(201).json(created);
});
router.post('/sales-invoices/:id/post', async (req, res) => {
  try {
    res.json(await postSalesInvoice(Number(req.params.id)));
  } catch (err: any) {
    res.status(400).json({ error: err.message });
  }
});
router.delete('/sales-invoices/:id', async (req, res) => {
  const inv = await prisma.invoiceSales.findUnique({ where: { id: Number(req.params.id) } });
  if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
  if (inv.status === 'posted') return res.status(400).json({ error: 'لا يمكن حذف فاتورة مرحلة' });
  await prisma.invoiceSales.delete({ where: { id: inv.id } });
  res.json({ ok: true });
});

// Purchase Invoices
router.get('/purchase-invoices', async (_req, res) => {
  res.json(
    await prisma.invoicePurchase.findMany({
      include: { supplier: true, currency: true, items: { include: { product: true } } },
      orderBy: { id: 'desc' },
    })
  );
});
router.post('/purchase-invoices', async (req, res) => {
  const invoiceNo = req.body.invoiceNo || (await nextSequence('purchase_invoice'));
  const { supplierId, paymentType, warehouseId, currencyId, note, items } = req.body;
  const totalAmount = (items || []).reduce((s: number, i: any) => s + i.quantity * i.price, 0);
  const discountTotal = (items || []).reduce((s: number, i: any) => s + (i.discount || 0), 0);
  const taxable = Math.max(0, totalAmount - discountTotal);
  const taxAmount = Number((taxable * 0.15).toFixed(2));
  const netAmount = Number((taxable + taxAmount).toFixed(2));

  const created = await prisma.invoicePurchase.create({
    data: {
      invoiceNo,
      date: req.body.date ? new Date(req.body.date) : new Date(),
      supplierId,
      warehouseId: warehouseId || 1,
      currencyId: currencyId || 1,
      paymentType: paymentType || 'cash',
      total: netAmount,
      totalAmount,
      discountTotal,
      taxAmount,
      netAmount,
      note,
      status: 'draft',
      items: {
        create: (items || []).map((i: any) => ({
          productId: i.productId,
          unitId: i.unitId,
          productUnitId: i.productUnitId,
          quantity: i.quantity,
          price: i.price,
          discount: i.discount || 0,
          total: i.quantity * i.price - (i.discount || 0),
          totalLineAmount: i.quantity * i.price - (i.discount || 0),
        })),
      },
    },
    include: { items: true, supplier: true },
  });
  res.status(201).json(created);
});
router.post('/purchase-invoices/:id/post', async (req, res) => {
  try {
    res.json(await postPurchaseInvoice(Number(req.params.id)));
  } catch (err: any) {
    res.status(400).json({ error: err.message });
  }
});

// Chart of Accounts & Journal Entries & Financial Reports
router.get('/accounts', async (_req, res) => {
  res.json(await prisma.account.findMany({ orderBy: { code: 'asc' } }));
});
router.get('/journal-entries', async (_req, res) => {
  res.json(
    await prisma.journalEntry.findMany({
      include: { lines: { include: { account: true } } },
      orderBy: { id: 'desc' },
    })
  );
});
router.get('/reports/financial', async (_req, res) => {
  const accounts = await prisma.account.findMany({
    include: { journalLines: true },
    orderBy: { code: 'asc' },
  });
  const trialBalance = accounts.map((a) => {
    const debit = a.journalLines.reduce((s, l) => s + Number(l.debit), 0);
    const credit = a.journalLines.reduce((s, l) => s + Number(l.credit), 0);
    return { code: a.code, name: a.name, type: a.type, debit, credit, balance: debit - credit };
  });
  res.json({ trialBalance });
});
router.get('/audit-logs', async (_req, res) => {
  res.json(await prisma.auditLog.findMany({ orderBy: { id: 'desc' }, take: 100 }));
});

export default router;
