import { Router, Request, Response, NextFunction } from 'express';
import { Prisma } from '@prisma/client';
import {
  DomainError,
  computeTaxAndNet,
  dec,
  findFinancialPeriodForDate,
  nextSequence,
  prisma,
  resolveCurrencyAndRate,
  roundMoney,
  toBaseAmount,
  toUtcDateOnly,
} from '../services/accountingService';
import {
  canAccessAllBranches,
  enforceBranchAccess,
  requireAnyView,
  requirePermission,
  resolveWarehouseBranchId,
} from '../middleware/rbac';
import {
  assertUniqueBarcode,
  cancelCountSession,
  createCountSession,
  deleteDraftAdjustment,
  deleteDraftTransfer,
  deleteWarehouse,
  ensureStockWithUnits,
  getAdjustmentsDto,
  getBatchesDto,
  getCountSessionsDto,
  getExpiryAlertsDto,
  getInventoryPolicyDto,
  getInventoryReconciliationReport,
  getProductStockDetails,
  getStockMovementsFiltered,
  getTransfersDto,
  getWarehouseDetails,
  getWarehousesDto,
  lookupProductByBarcode,
  postAdjustment,
  postCountSession,
  postPurchaseReturn,
  postSalesReturn,
  postTransfer,
  refreshCountSnapshot,
  reverseAdjustment,
  reverseTransfer,
  saveAdjustmentDraft,
  saveBatchMetadata,
  saveTransfer,
  saveWarehouse,
  scanBarcodeInCountSession,
  updateCountSessionItems,
  updateInventoryPolicy,
} from '../services/inventoryPhase3Service';
import {
  inventoryAdjustmentSchema,
  inventoryPolicySchema,
  parseBody,
  parsePositiveId,
  productBatchSchema,
  productSchema,
  purchaseReturnSchema,
  salesReturnSchema,
  stockCountCreateSchema,
  stockCountItemsUpdateSchema,
  stockCountScanSchema,
  warehouseSchema,
  warehouseTransferSchema,
} from '../validation/schemas';

const phase3Routes = Router();

function handleError(res: Response, err: any) {
  if (err instanceof DomainError) {
    return res.status(err.statusCode).json({ error: err.message });
  }
  if (err && typeof err.code === 'string') {
    if (err.code === 'P2002') {
      return res.status(400).json({ error: 'توجد قيمة مكررة تتعارض مع سجل حالي' });
    }
    if (err.code === 'P2025') {
      return res.status(404).json({ error: 'السجل المطلوب غير موجود' });
    }
    if (err.code === 'P2003') {
      return res.status(400).json({ error: 'مرجع السجل المرتبط غير صالح' });
    }
  }
  return res.status(500).json({ error: 'حدث خطأ داخلي أثناء معالجة الطلب' });
}

const asyncHandler =
  (fn: (req: Request, res: Response, next: NextFunction) => Promise<any>) =>
  (req: Request, res: Response, next: NextFunction) =>
    Promise.resolve(fn(req, res, next)).catch((err) => handleError(res, err));

// ==================== Inventory Policy ====================
phase3Routes.get(
  '/inventory/policy',
  requireAnyView([
    'settings_general',
    'inventory_count',
    'warehouse_transfers',
    'product_batches',
    'sales_invoice',
    'purchase_invoice',
  ]),
  asyncHandler(async (_req, res) => {
    res.json(await getInventoryPolicyDto());
  })
);

phase3Routes.put(
  '/inventory/policy',
  requirePermission('settings_general', 'edit'),
  asyncHandler(async (req, res) => {
    const body = parseBody(inventoryPolicySchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await updateInventoryPolicy(body, auth.id, auth.username));
  })
);

// ==================== Warehouses Extended ====================
phase3Routes.get(
  '/warehouses',
  requireAnyView([
    'settings_warehouses',
    'sales_invoice',
    'purchase_invoice',
    'products',
    'inventory_count',
    'warehouse_transfers',
    'stock_movements',
    'product_batches',
    'inventory_valuation',
    'settings_general',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getWarehousesDto(branchId));
  })
);

phase3Routes.get(
  '/warehouses/:id/details',
  requireAnyView(['settings_warehouses', 'inventory_valuation', 'products']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المستودع غير صالح' });
    const whBranchId = await resolveWarehouseBranchId(id);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    res.json(await getWarehouseDetails(id));
  })
);

phase3Routes.post(
  '/warehouses',
  requirePermission('settings_warehouses', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(warehouseSchema, req, res);
    if (!body) return;
    const effBranch = canAccessAllBranches(auth) ? (body.branchId ?? auth.branchId ?? 1) : auth.branchId;
    if (!(await enforceBranchAccess(req, res, effBranch))) return;
    res.status(201).json(await saveWarehouse(null, { ...body, branchId: effBranch }, auth.id));
  })
);

phase3Routes.put(
  '/warehouses/:id',
  requirePermission('settings_warehouses', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المستودع غير صالح' });
    const whBranchId = await resolveWarehouseBranchId(id);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const body = parseBody(warehouseSchema, req, res);
    if (!body) return;
    res.json(await saveWarehouse(id, body, req.auth!.id));
  })
);

phase3Routes.delete(
  '/warehouses/:id',
  requirePermission('settings_warehouses', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المستودع غير صالح' });
    const whBranchId = await resolveWarehouseBranchId(id);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    await deleteWarehouse(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف المستودع بنجاح' });
  })
);

// ==================== Products Barcode, Stock Details & Edit ====================
phase3Routes.get(
  '/products/barcode/:code',
  requireAnyView(['products', 'sales_invoice', 'purchase_invoice', 'inventory_count', 'warehouse_transfers']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await lookupProductByBarcode(decodeURIComponent(req.params.code), branchId));
  })
);

phase3Routes.get(
  '/products/:id/stock-details',
  requireAnyView(['products', 'reports_products', 'inventory_valuation']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الصنف غير صالح' });
    res.json(await getProductStockDetails(id));
  })
);

phase3Routes.put(
  '/products/:id',
  requirePermission('products', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الصنف غير صالح' });
    const body = parseBody(productSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;

    const existing = await prisma.product.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'الصنف غير موجود' });

    const cleanBarcode = await assertUniqueBarcode(body.barcode, id);
    const updated = await prisma.product.update({
      where: { id },
      data: {
        name: body.name,
        barcode: cleanBarcode,
        categoryId: body.categoryId,
        isStopped: body.isStopped,
        notes: body.notes ?? null,
        unitPrecision: body.unitPrecision,
        trackBatch: body.trackBatch,
        trackExpiry: body.trackExpiry,
        allowNegativeStock: body.allowNegativeStock ?? null,
        minStockLevel: body.minStockLevel,
      },
    });

    const stock = await ensureStockWithUnits(id, body.warehouseId);
    if (body.units.length > 0) {
      await prisma.productUnit.deleteMany({ where: { productStockId: stock.id } });
      for (const u of body.units) {
        await prisma.productUnit.create({
          data: {
            productStockId: stock.id,
            unitId: u.unitId,
            isBaseUnit: u.isBaseUnit,
            factor: u.factor,
            salePrice: u.salePrice,
            purchasePrice: u.purchasePrice,
            costPrice: u.costPrice,
          },
        });
      }
      const base = body.units.find((u) => u.isBaseUnit) ?? body.units[0];
      if (base && Number(stock.avgCostBase) <= 0 && base.costPrice > 0) {
        await prisma.productStock.update({
          where: { id: stock.id },
          data: { avgCostBase: base.costPrice },
        });
      }
    }
    res.json(updated);
  })
);

// ==================== Warehouse Transfers ====================
phase3Routes.get(
  '/warehouse-transfers',
  requireAnyView(['warehouse_transfers', 'inventory_count', 'reports_products']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getTransfersDto(branchId));
  })
);

phase3Routes.post(
  '/warehouse-transfers',
  requirePermission('warehouse_transfers', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(warehouseTransferSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.fromWarehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const saved = await saveTransfer(null, body, auth.id, auth.username);
    if (body.status === 'posted') {
      res.status(201).json(await postTransfer(saved.id, auth.id, auth.username));
      return;
    }
    res.status(201).json(saved);
  })
);

phase3Routes.put(
  '/warehouse-transfers/:id',
  requirePermission('warehouse_transfers', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التحويل غير صالح' });
    const existing = await prisma.warehouseTransfer.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التحويل المخزني غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const body = parseBody(warehouseTransferSchema, req, res);
    if (!body) return;
    const auth = req.auth!;
    res.json(await saveTransfer(id, body, auth.id, auth.username));
  })
);

phase3Routes.post(
  '/warehouse-transfers/:id/post',
  requirePermission('warehouse_transfers', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التحويل غير صالح' });
    const existing = await prisma.warehouseTransfer.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التحويل المخزني غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const auth = req.auth!;
    res.json(await postTransfer(id, auth.id, auth.username));
  })
);

phase3Routes.post(
  '/warehouse-transfers/:id/reverse',
  requirePermission('warehouse_transfers', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التحويل غير صالح' });
    const existing = await prisma.warehouseTransfer.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التحويل المخزني غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    const auth = req.auth!;
    res.json(await reverseTransfer(id, auth.id, auth.username));
  })
);

phase3Routes.delete(
  '/warehouse-transfers/:id',
  requirePermission('warehouse_transfers', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التحويل غير صالح' });
    const existing = await prisma.warehouseTransfer.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التحويل المخزني غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    await deleteDraftTransfer(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف مسودة التحويل المخزني' });
  })
);

// ==================== Stock Movements ====================
phase3Routes.get(
  '/stock-movements',
  requireAnyView(['stock_movements', 'inventory_count', 'products', 'reports_products']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    const productId = typeof req.query.productId === 'string' ? parsePositiveId(req.query.productId) : null;
    const warehouseId = typeof req.query.warehouseId === 'string' ? parsePositiveId(req.query.warehouseId) : null;
    const movementType = typeof req.query.movementType === 'string' ? req.query.movementType : null;
    const fromDate = typeof req.query.from === 'string' ? req.query.from : null;
    const toDate = typeof req.query.to === 'string' ? req.query.to : null;
    res.json(
      await getStockMovementsFiltered(
        { productId, warehouseId, movementType, fromDate, toDate },
        branchId
      )
    );
  })
);

// ==================== Batches & Expiry Alerts ====================
phase3Routes.get(
  '/batches',
  requireAnyView(['product_batches', 'products', 'sales_invoice', 'purchase_invoice', 'warehouse_transfers', 'inventory_count']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    const productId = typeof req.query.productId === 'string' ? parsePositiveId(req.query.productId) : null;
    const warehouseId = typeof req.query.warehouseId === 'string' ? parsePositiveId(req.query.warehouseId) : null;
    const status = typeof req.query.status === 'string' ? req.query.status : null;
    res.json(await getBatchesDto({ productId, warehouseId, status, allowedBranchId: branchId }));
  })
);

phase3Routes.get(
  '/batches/alerts',
  requireAnyView(['product_batches', 'products', 'dashboard', 'reports_products']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getExpiryAlertsDto(branchId));
  })
);

phase3Routes.post(
  '/batches',
  requirePermission('product_batches', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(productBatchSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    res.status(201).json(await saveBatchMetadata(body, req.auth!.id));
  })
);

// ==================== Controlled Adjustments ====================
phase3Routes.get(
  '/inventory-adjustments',
  requireAnyView(['inventory_count', 'reports_products']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getAdjustmentsDto(branchId));
  })
);

phase3Routes.post(
  '/inventory-adjustments',
  requirePermission('inventory_count', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(inventoryAdjustmentSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const draft = await saveAdjustmentDraft(null, body, auth.id, auth.username);
    if (req.query.post === 'true' || body.status === 'posted') {
      res.status(201).json(await postAdjustment(draft.id, auth.id, auth.username));
      return;
    }
    res.status(201).json(draft);
  })
);

phase3Routes.put(
  '/inventory-adjustments/:id',
  requirePermission('inventory_count', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التسوية غير صالح' });
    const body = parseBody(inventoryAdjustmentSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const auth = req.auth!;
    res.json(await saveAdjustmentDraft(id, body, auth.id, auth.username));
  })
);

phase3Routes.post(
  '/inventory-adjustments/:id/post',
  requirePermission('inventory_count', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التسوية غير صالح' });
    const existing = await prisma.inventoryAdjustment.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التسوية غير موجودة' });
    const whBranchId = await resolveWarehouseBranchId(existing.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const auth = req.auth!;
    res.json(await postAdjustment(id, auth.id, auth.username));
  })
);

phase3Routes.post(
  '/inventory-adjustments/:id/reverse',
  requirePermission('inventory_count', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التسوية غير صالح' });
    const existing = await prisma.inventoryAdjustment.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التسوية غير موجودة' });
    const whBranchId = await resolveWarehouseBranchId(existing.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const auth = req.auth!;
    res.json(await reverseAdjustment(id, auth.id, auth.username));
  })
);

phase3Routes.delete(
  '/inventory-adjustments/:id',
  requirePermission('inventory_count', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التسوية غير صالح' });
    const existing = await prisma.inventoryAdjustment.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'التسوية غير موجودة' });
    const whBranchId = await resolveWarehouseBranchId(existing.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    await deleteDraftAdjustment(id, req.auth!.id);
    res.json({ ok: true, message: 'تم حذف مسودة التسوية' });
  })
);

// ==================== Stock Count Sessions ====================
phase3Routes.get(
  '/stock-counts',
  requireAnyView(['inventory_count', 'reports_products']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getCountSessionsDto(branchId));
  })
);

phase3Routes.post(
  '/stock-counts',
  requirePermission('inventory_count', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(stockCountCreateSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const auth = req.auth!;
    res.status(201).json(await createCountSession(body.warehouseId, body.date, body.note, auth.id, auth.username));
  })
);

phase3Routes.put(
  '/stock-counts/:id/items',
  requirePermission('inventory_count', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف جلسة الجرد غير صالح' });
    const body = parseBody(stockCountItemsUpdateSchema, req, res);
    if (!body) return;
    res.json(await updateCountSessionItems(id, body.items, req.auth!.id));
  })
);

phase3Routes.post(
  '/stock-counts/:id/scan',
  requirePermission('inventory_count', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف جلسة الجرد غير صالح' });
    const body = parseBody(stockCountScanSchema, req, res);
    if (!body) return;
    res.json(await scanBarcodeInCountSession(id, body, req.auth!.id));
  })
);

phase3Routes.post(
  '/stock-counts/:id/refresh-snapshot',
  requirePermission('inventory_count', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف جلسة الجرد غير صالح' });
    res.json(await refreshCountSnapshot(id, req.auth!.id));
  })
);

phase3Routes.post(
  '/stock-counts/:id/post',
  requirePermission('inventory_count', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف جلسة الجرد غير صالح' });
    const allowConflicts = req.query.allowConflicts === 'true';
    const auth = req.auth!;
    res.json(await postCountSession(id, allowConflicts, auth.id, auth.username));
  })
);

phase3Routes.post(
  '/stock-counts/:id/cancel',
  requirePermission('inventory_count', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف جلسة الجرد غير صالح' });
    res.json(await cancelCountSession(id, req.auth!.id));
  })
);

// ==================== Inventory Valuation & GL Reconciliation ====================
phase3Routes.get(
  '/inventory/reconciliation',
  requireAnyView(['inventory_valuation', 'reports_products', 'reports_financial']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getInventoryReconciliationReport(branchId));
  })
);

phase3Routes.get(
  '/inventory/valuation',
  requireAnyView(['inventory_valuation', 'reports_products', 'reports_financial']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branchId = canAccessAllBranches(auth) ? null : auth.branchId;
    res.json(await getInventoryReconciliationReport(branchId));
  })
);

// ==================== Sales & Purchase Returns ====================
phase3Routes.get(
  '/sales-returns',
  requireAnyView(['sales_return', 'reports_sales']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const list = await prisma.salesReturn.findMany({
      where: canAccessAllBranches(auth) ? {} : { branchId: auth.branchId },
      include: { customer: true, currency: true, items: { include: { product: true } } },
      orderBy: { id: 'desc' },
    });
    res.json(list);
  })
);

phase3Routes.post(
  '/sales-returns',
  requirePermission('sales_return', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(salesReturnSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const invDate = body.date ? toUtcDateOnly(body.date) : toUtcDateOnly(new Date());
    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(body.currencyId, body.exchangeRate ?? null);
    const period = await findFinancialPeriodForDate(invDate);
    const invoiceNo = await nextSequence('sales_return');
    const total = roundMoney(
      body.items.reduce((s, i) => s.add(dec(i.quantity).mul(dec(i.price))), new Prisma.Decimal(0)).toNumber(),
      currency.decimal
    );
    const { taxAmount, netAmount } = computeTaxAndNet(total, 0.15, currency.decimal);
    const baseNetAmount = toBaseAmount(netAmount, fxRate);

    const created = await prisma.salesReturn.create({
      data: {
        invoiceNo,
        date: invDate,
        saleId: body.saleId,
        customerId: body.customerId,
        userId: auth.id,
        warehouseId: body.warehouseId,
        branchId: canAccessAllBranches(auth) ? (whBranchId ?? auth.branchId) : auth.branchId,
        financialPeriodId: period?.id ?? null,
        paymentType: body.paymentType,
        status: 'draft',
        total,
        taxAmount,
        netAmount,
        baseNetAmount,
        currencyId: currency.id,
        exchangeRate: fxRate,
        note: body.note ?? null,
        items: {
          create: body.items.map((i) => ({
            productId: i.productId,
            quantity: i.quantity,
            price: i.price,
            total: roundMoney(dec(i.quantity).mul(dec(i.price)).toNumber(), currency.decimal),
            batchId: i.batchId ?? null,
            batchNo: i.batchNo ?? null,
            expiryDate: i.expiryDate ? toUtcDateOnly(i.expiryDate) : null,
          })),
        },
      },
      include: { items: true, customer: true, currency: true },
    });
    res.status(201).json(created);
  })
);

phase3Routes.post(
  '/sales-returns/:id/post',
  requirePermission('sales_return', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المبيعات غير صالح' });
    const existing = await prisma.salesReturn.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'مردود المبيعات غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    res.json(await postSalesReturn(id, req.auth!.id, req.auth!.username));
  })
);

phase3Routes.delete(
  '/sales-returns/:id',
  requirePermission('sales_return', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المبيعات غير صالح' });
    const existing = await prisma.salesReturn.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'مردود المبيعات غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    if (existing.status === 'posted') return res.status(400).json({ error: 'لا يمكن حذف مردود مرحل' });
    await prisma.salesReturn.delete({ where: { id } });
    res.json({ ok: true });
  })
);

phase3Routes.get(
  '/purchase-returns',
  requireAnyView(['purchase_return']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const list = await prisma.purchaseReturn.findMany({
      where: canAccessAllBranches(auth) ? {} : { branchId: auth.branchId },
      include: { supplier: true, currency: true, items: { include: { product: true } } },
      orderBy: { id: 'desc' },
    });
    res.json(list);
  })
);

phase3Routes.post(
  '/purchase-returns',
  requirePermission('purchase_return', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(purchaseReturnSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const invDate = body.date ? toUtcDateOnly(body.date) : toUtcDateOnly(new Date());
    const { currency, exchangeRate: fxRate } = await resolveCurrencyAndRate(body.currencyId, body.exchangeRate ?? null);
    const period = await findFinancialPeriodForDate(invDate);
    const invoiceNo = await nextSequence('purchase_return');
    const total = roundMoney(
      body.items.reduce((s, i) => s.add(dec(i.quantity).mul(dec(i.price))), new Prisma.Decimal(0)).toNumber(),
      currency.decimal
    );
    const { taxAmount, netAmount } = computeTaxAndNet(total, 0.15, currency.decimal);
    const baseNetAmount = toBaseAmount(netAmount, fxRate);

    const created = await prisma.purchaseReturn.create({
      data: {
        invoiceNo,
        date: invDate,
        purchaseId: body.purchaseId,
        supplierId: body.supplierId,
        userId: auth.id,
        warehouseId: body.warehouseId,
        branchId: canAccessAllBranches(auth) ? (whBranchId ?? auth.branchId) : auth.branchId,
        financialPeriodId: period?.id ?? null,
        paymentType: body.paymentType,
        status: 'draft',
        total,
        taxAmount,
        netAmount,
        baseNetAmount,
        currencyId: currency.id,
        exchangeRate: fxRate,
        note: body.note ?? null,
        items: {
          create: body.items.map((i) => ({
            productId: i.productId,
            quantity: i.quantity,
            price: i.price,
            total: roundMoney(dec(i.quantity).mul(dec(i.price)).toNumber(), currency.decimal),
            batchId: i.batchId ?? null,
            batchNo: i.batchNo ?? null,
            expiryDate: i.expiryDate ? toUtcDateOnly(i.expiryDate) : null,
          })),
        },
      },
      include: { items: true, supplier: true, currency: true },
    });
    res.status(201).json(created);
  })
);

phase3Routes.post(
  '/purchase-returns/:id/post',
  requirePermission('purchase_return', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المشتريات غير صالح' });
    const existing = await prisma.purchaseReturn.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'مردود المشتريات غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    res.json(await postPurchaseReturn(id, req.auth!.id, req.auth!.username));
  })
);

phase3Routes.delete(
  '/purchase-returns/:id',
  requirePermission('purchase_return', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المشتريات غير صالح' });
    const existing = await prisma.purchaseReturn.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'مردود المشتريات غير موجود' });
    if (!(await enforceBranchAccess(req, res, existing.branchId))) return;
    if (existing.status === 'posted') return res.status(400).json({ error: 'لا يمكن حذف مردود مرحل' });
    await prisma.purchaseReturn.delete({ where: { id } });
    res.json({ ok: true });
  })
);

export default phase3Routes;
