import { Router, Request, Response, NextFunction } from 'express';
import { Prisma } from '@prisma/client';
import {
  dec,
  DomainError,
  findFinancialPeriodForDate,
  formatDateIso,
  nextSequence,
  prisma,
  resolveCurrencyAndRate,
  resolveDecInput,
  roundMoney,
  toBaseAmount,
  toBaseDec,
  toUtcDateOnly,
} from '../services/accountingService';
import {
  formatExactDec,
  resolveConsistentOptionalBranchId,
  resolveRequiredBranchId,
} from '../services/branchResolution';
import {
  computeInvoiceLinesTax,
  computeProportionalReturnLine,
  resolveHeaderTaxProfile,
} from '../services/taxPhase4Service';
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

import {
  mapProductDto,
  mapPurchaseReturnDto,
  mapSalesReturnDto,
} from '../mappers/dtoMappers';
import { asyncHandler } from '../middleware/errorHandler';
import { applyListFilterAndPage, parseListQuery } from '../validation/schemas';

const phase3Routes = Router();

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
    const effBranch = canAccessAllBranches(auth)
      ? resolveRequiredBranchId([body.branchId, auth.branchId])
      : auth.branchId;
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
    const rawCode = Array.isArray(req.params.code) ? req.params.code[0] : req.params.code;
    res.json(await lookupProductByBarcode(decodeURIComponent(String(rawCode ?? '')), branchId));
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
        taxConfigId: body.taxConfigId ?? null,
        isTaxExempt: body.isTaxExempt,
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
    const fullProduct = await prisma.product.findUniqueOrThrow({
      where: { id: updated.id },
      include: {
        category: true,
        productStock: {
          include: { warehouse: true, productUnits: { include: { unit: true } } },
        },
        batches: true,
      },
    });
    res.json(mapProductDto(fullProduct));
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

    if (!id) {
      return res.status(400).json({
        error: 'معرف التسوية غير صالح',
      });
    }

    // جلب التسوية الحالية مع فرع مستودعها.
    const existing = await prisma.inventoryAdjustment.findUnique({
      where: { id },
      include: {
        warehouse: {
          select: { branchId: true },
        },
      },
    });

    if (!existing) {
      return res.status(404).json({
        error: 'التسوية المخزنية غير موجودة',
      });
    }

    // التحقق من فرع السجل الحالي قبل السماح بتغييره.
    const existingBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
    ]);

    if (!(await enforceBranchAccess(req, res, existingBranchId))) {
      return;
    }

    const body = parseBody(inventoryAdjustmentSchema, req, res);
    if (!body) return;

    // التحقق من فرع المستودع الجديد أيضاً.
    const newWarehouseBranchId = await resolveWarehouseBranchId(
      body.warehouseId
    );

    if (
      !(await enforceBranchAccess(
        req,
        res,
        newWarehouseBranchId
      ))
    ) {
      return;
    }

    const auth = req.auth!;

    res.json(
      await saveAdjustmentDraft(
        id,
        body,
        auth.id,
        auth.username
      )
    );
  })
);

phase3Routes.post(
  '/inventory-adjustments/:id/post',
  requirePermission('inventory_count', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التسوية غير صالح' });
    const existing = await prisma.inventoryAdjustment.findUnique({
      where: { id },
      include: {
        warehouse: {
          select: { branchId: true },
        },
      },
    });

    if (!existing) {
      return res.status(404).json({
        error: 'التسوية غير موجودة',
      });
    }

    const effectiveBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
    ]);

    if (!(await enforceBranchAccess(req, res, effectiveBranchId))) {
      return;
    }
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
    const existing = await prisma.inventoryAdjustment.findUnique({
      where: { id },
      include: {
        warehouse: {
          select: { branchId: true },
        },
      },
    });

    if (!existing) {
      return res.status(404).json({
        error: 'التسوية غير موجودة',
      });
    }

    const effectiveBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
    ]);

    if (!(await enforceBranchAccess(req, res, effectiveBranchId))) {
      return;
    }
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
    const existing = await prisma.inventoryAdjustment.findUnique({
      where: { id },
      include: {
        warehouse: {
          select: { branchId: true },
        },
      },
    });

    if (!existing) {
      return res.status(404).json({
        error: 'التسوية غير موجودة',
      });
    }

    const effectiveBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
    ]);

    if (!(await enforceBranchAccess(req, res, effectiveBranchId))) {
      return;
    }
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
    const q = parseListQuery(req);
    const where: Prisma.SalesReturnWhereInput = {
      ...(q.status ? { status: q.status } : {}),
      ...(q.from || q.to
        ? {
            date: {
              ...(q.from ? { gte: toUtcDateOnly(q.from) } : {}),
              ...(q.to ? { lte: toUtcDateOnly(q.to) } : {}),
            },
          }
        : {}),
    };
    const list = await prisma.salesReturn.findMany({
      where,
      include: {
        invoiceSales: { include: { warehouse: { select: { branchId: true } } } },
        warehouse: { select: { branchId: true } },
        customer: true,
        currency: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
      orderBy: { id: q.sortDir },
    });
    const visibleList = canAccessAllBranches(auth)
      ? list
      : list.filter(
          (r) =>
            resolveConsistentOptionalBranchId([
              r.branchId,
              r.warehouse?.branchId,
              r.invoiceSales
                ? resolveConsistentOptionalBranchId([
                    r.invoiceSales.branchId,
                    r.invoiceSales.warehouse?.branchId,
                  ])
                : null,
            ]) === auth.branchId
        );
    const mapped = visibleList.map(mapSalesReturnDto);
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (r, s) =>
          String(r.invoiceNo).includes(s) ||
          r.customerName.toLowerCase().includes(s) ||
          (r.note ?? '').toLowerCase().includes(s)
      )
    );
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
    const dateStr = formatDateIso(invDate);
    const reqFx = (body as any).exchangeRateDecimal ?? body.exchangeRate ?? null;
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(body.currencyId, reqFx);
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const period = await findFinancialPeriodForDate(invDate);
    const invoiceNo = await nextSequence('sales_return');
    const cust = await prisma.customer.findUnique({ where: { id: body.customerId } });
    const partnerIsTaxExempt = Boolean(cust?.isTaxExempt);
    const refSale = await prisma.invoiceSales.findUnique({
      where: { id: body.saleId },
      include: { items: { include: { productStock: true } } },
    });
    if (!refSale) {
      return res.status(404).json({ success: false, message: 'فاتورة المبيعات المرجعية غير موجودة' });
    }
    const saleWhBranchId = await resolveWarehouseBranchId(refSale.warehouseId);
    const resolvedReturnBranchId = resolveRequiredBranchId([
      whBranchId,
      refSale.branchId,
      saleWhBranchId,
    ]);

    const hasExplicitTax =
      Boolean(body.taxConfigId) ||
      Boolean(body.taxCode) ||
      body.taxRate !== undefined ||
      Boolean((body as any).taxRateDecimal?.trim()) ||
      body.isTaxInclusive !== undefined ||
      body.isTaxExempt !== undefined;

    const headerProfile =
      hasExplicitTax || !refSale || partnerIsTaxExempt
        ? await resolveHeaderTaxProfile({
            documentDate: dateStr,
            taxConfigId: body.taxConfigId ?? refSale?.taxConfigId ?? null,
            taxCode: body.taxCode ?? refSale?.taxCode ?? null,
            taxRate: body.taxRate ?? (refSale ? refSale.taxRate : null),
            taxRateDecimal: (body as any).taxRateDecimal ?? (refSale ? formatExactDec(dec(refSale.taxRate)) : null),
            isTaxInclusive: body.isTaxInclusive ?? refSale?.isTaxInclusive ?? null,
            isTaxExempt: body.isTaxExempt ?? refSale?.isTaxExempt ?? null,
            partnerIsTaxExempt,
          })
        : {
            taxConfigId: refSale.taxConfigId ?? null,
            code: refSale.taxCode,
            name: refSale.taxName,
            rate: Number(refSale.taxRate),
            rateDecimal: formatExactDec(dec(refSale.taxRate)),
            taxType: refSale.taxType,
            calculationMode: refSale.taxCalculationMode,
            isInclusive: refSale.isTaxInclusive,
            isExempt: refSale.isTaxExempt,
            salesAccountId: null,
            purchaseAccountId: null,
          };

    let sumTaxableDec = new Prisma.Decimal(0);
    let sumTaxDec = new Prisma.Decimal(0);
    let sumNetDec = new Prisma.Decimal(0);
    const itemsCreate: any[] = [];
    for (const i of body.items) {
      const prod = await prisma.product.findUnique({ where: { id: i.productId } });
      const origItem = refSale?.items.find((o) => o.productStock.productId === i.productId);
      const useProp =
        !partnerIsTaxExempt &&
        !headerProfile.isExempt &&
        !prod?.isTaxExempt &&
        i.isTaxExempt !== true &&
        !i.taxConfigId &&
        i.taxRate === undefined &&
        !(i as any).taxRateDecimal?.trim() &&
        i.isTaxInclusive === undefined &&
        Boolean(origItem);

      const retQtyDec = resolveDecInput(i.quantity, (i as any).quantityDecimal, 0);
      const retPriceDec = resolveDecInput(i.price, (i as any).priceDecimal, 0);

      let lineTaxableDec = new Prisma.Decimal(0);
      let lineTaxDec = new Prisma.Decimal(0);
      let lineNetDec = new Prisma.Decimal(0);
      let effRateDec = dec(headerProfile.rateDecimal);
      let taxType = headerProfile.taxType;
      let taxCode = headerProfile.code;
      let taxConfigId = headerProfile.taxConfigId;
      let isIncl = headerProfile.isInclusive;
      let isEx = headerProfile.isExempt;

      if (useProp && origItem) {
        const origTaxableDec =
          dec(origItem.taxableAmount ?? 0).gt(0) || origItem.isTaxInclusive
            ? dec(origItem.taxableAmount ?? 0)
            : dec(origItem.quantity)
                .mul(dec(origItem.price))
                .sub(dec(origItem.discount))
                .toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
        const res = computeProportionalReturnLine({
          returnQuantity: retQtyDec,
          returnUnitPrice: retPriceDec,
          originalQuantity: dec(origItem.quantity),
          originalTaxableAmount: origTaxableDec,
          originalTaxAmount: dec(origItem.taxAmount ?? 0),
          originalTaxRate: dec(origItem.taxRate ?? '0.15'),
          isInclusive: origItem.isTaxInclusive,
          isExempt: origItem.isTaxExempt,
          taxType: origItem.taxType,
          decimals: scale,
        });
        lineTaxableDec = dec(res.taxableAmountDecimal);
        lineTaxDec = dec(res.taxAmountDecimal);
        lineNetDec = dec(res.netAmountDecimal);
        effRateDec = dec(res.effectiveRateDecimal);
        taxType = res.taxType;
        taxCode = origItem.taxCode;
        taxConfigId = origItem.taxConfigId;
        isIncl = res.isInclusive;
        isEx = res.isExempt;
      } else {
        const { aggregate, lineProfiles } = await computeInvoiceLinesTax({
          documentDate: dateStr,
          headerProfile,
          partnerIsTaxExempt,
          decimals: scale,
          items: [
            {
              productId: i.productId,
              quantity: retQtyDec,
              quantityDecimal: (i as any).quantityDecimal ?? null,
              price: retPriceDec,
              priceDecimal: (i as any).priceDecimal ?? null,
              taxConfigId: i.taxConfigId ?? null,
              taxRate: i.taxRate ?? null,
              taxRateDecimal: (i as any).taxRateDecimal ?? null,
              isTaxInclusive: i.isTaxInclusive ?? null,
              isTaxExempt: i.isTaxExempt ?? null,
            },
          ],
        });
        const lr = aggregate.lines[0];
        const lp = lineProfiles[0];
        lineTaxableDec = dec(lr.taxableAmountDecimal);
        lineTaxDec = dec(lr.taxAmountDecimal);
        lineNetDec = dec(lr.netAmountDecimal);
        effRateDec = dec(lr.effectiveRateDecimal);
        taxType = lr.taxType;
        taxCode = lp.code;
        taxConfigId = lp.taxConfigId;
        isIncl = lr.isInclusive;
        isEx = lr.isExempt;
      }

      sumTaxableDec = sumTaxableDec.add(lineTaxableDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      sumTaxDec = sumTaxDec.add(lineTaxDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      sumNetDec = sumNetDec.add(lineNetDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      itemsCreate.push({
        productId: i.productId,
        quantity: retQtyDec,
        price: retPriceDec,
        total: lineTaxableDec,
        taxConfigId,
        taxCode,
        taxRate: effRateDec,
        taxType,
        isTaxInclusive: isIncl,
        isTaxExempt: isEx,
        taxableAmount: lineTaxableDec,
        taxAmount: lineTaxDec,
        batchId: i.batchId ?? null,
        batchNo: i.batchNo ?? null,
        expiryDate: i.expiryDate ? toUtcDateOnly(i.expiryDate) : null,
      });
    }
    const baseNetAmountDec = toBaseDec(sumNetDec, fxRateDec, 2);

    const created = await prisma.salesReturn.create({
      data: {
        invoiceNo,
        date: invDate,
        saleId: body.saleId,
        customerId: body.customerId,
        userId: auth.id,
        warehouseId: body.warehouseId,
        branchId: canAccessAllBranches(auth)
          ? resolvedReturnBranchId
          : resolveRequiredBranchId([resolvedReturnBranchId, auth.branchId]),
        financialPeriodId: period?.id ?? null,
        paymentType: body.paymentType,
        status: 'draft',
        total: sumTaxableDec,
        taxConfigId: headerProfile.taxConfigId,
        taxCode: headerProfile.code,
        taxName: headerProfile.name,
        taxRate: dec(headerProfile.rateDecimal),
        taxType: headerProfile.taxType,
        taxCalculationMode: headerProfile.calculationMode,
        isTaxInclusive: headerProfile.isInclusive,
        isTaxExempt: headerProfile.isExempt,
        taxableAmount: sumTaxableDec,
        taxAmount: sumTaxDec,
        netAmount: sumNetDec,
        baseNetAmount: baseNetAmountDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        note: body.note ?? null,
        items: { create: itemsCreate },
      },
      include: {
        invoiceSales: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
        customer: true,
        currency: true,
      },
    });
    const dto = mapSalesReturnDto(created);
    if (scale > 2) {
      dto.totalAmount = sumTaxableDec.toNumber();
      dto.totalAmountDecimal = sumTaxableDec.toFixed(scale);
      dto.taxableAmount = sumTaxableDec.toNumber();
      dto.taxableAmountDecimal = sumTaxableDec.toFixed(scale);
      dto.taxAmount = sumTaxDec.toNumber();
      dto.taxAmountDecimal = sumTaxDec.toFixed(scale);
      dto.netAmount = sumNetDec.toNumber();
      dto.netAmountDecimal = sumNetDec.toFixed(scale);
      dto.baseNetAmount = baseNetAmountDec.toNumber();
      dto.baseNetAmountDecimal = baseNetAmountDec.toFixed(2);
      dto.items = dto.items.map((itDto: any, idx: number) => {
        const ic = itemsCreate[idx];
        return ic
          ? {
              ...itDto,
              price: dec(ic.price).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
              priceDecimal: dec(ic.price).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toFixed(scale),
              taxableAmount: dec(ic.taxableAmount).toNumber(),
              taxableAmountDecimal: dec(ic.taxableAmount).toFixed(scale),
              taxAmount: dec(ic.taxAmount).toNumber(),
              taxAmountDecimal: dec(ic.taxAmount).toFixed(scale),
            }
          : itDto;
      });
    }
    res.status(201).json(dto);
  })
);

phase3Routes.post(
  '/sales-returns/:id/post',
  requirePermission('sales_return', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المبيعات غير صالح' });
    const existing = await prisma.salesReturn.findUnique({
      where: { id },
      include: {
        warehouse: { select: { branchId: true } },
        invoiceSales: { include: { warehouse: { select: { branchId: true } } } },
      },
    });
    if (!existing) return res.status(404).json({ error: 'مردود المبيعات غير موجود' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
      existing.invoiceSales
        ? resolveConsistentOptionalBranchId([
            existing.invoiceSales.branchId,
            existing.invoiceSales.warehouse?.branchId,
          ])
        : null,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    await postSalesReturn(id, req.auth!.id, req.auth!.username);
    const full = await prisma.salesReturn.findUniqueOrThrow({
      where: { id },
      include: {
        invoiceSales: true,
        customer: true,
        currency: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
    });
    res.json(mapSalesReturnDto(full));
  })
);

phase3Routes.delete(
  '/sales-returns/:id',
  requirePermission('sales_return', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المبيعات غير صالح' });
    const existing = await prisma.salesReturn.findUnique({
      where: { id },
      include: {
        warehouse: { select: { branchId: true } },
        invoiceSales: { include: { warehouse: { select: { branchId: true } } } },
      },
    });
    if (!existing) return res.status(404).json({ error: 'مردود المبيعات غير موجود' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
      existing.invoiceSales
        ? resolveConsistentOptionalBranchId([
            existing.invoiceSales.branchId,
            existing.invoiceSales.warehouse?.branchId,
          ])
        : null,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    if (existing.status !== 'draft') {
      const msg =
        existing.status === 'posted'
          ? 'لا يمكن حذف مردود مرحل'
          : `لا يمكن حذف مردود المبيعات إلا في حالة المسودة (الحالة الحالية: ${existing.status})`;
      return res.status(400).json({ error: msg });
    }
    await prisma.salesReturn.delete({ where: { id } });
    res.json({ ok: true });
  })
);

phase3Routes.get(
  '/purchase-returns',
  requireAnyView(['purchase_return']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const where: Prisma.PurchaseReturnWhereInput = {
      ...(q.status ? { status: q.status } : {}),
      ...(q.from || q.to
        ? {
            date: {
              ...(q.from ? { gte: toUtcDateOnly(q.from) } : {}),
              ...(q.to ? { lte: toUtcDateOnly(q.to) } : {}),
            },
          }
        : {}),
    };
    const list = await prisma.purchaseReturn.findMany({
      where,
      include: {
        invoicePurchase: { include: { warehouse: { select: { branchId: true } } } },
        warehouse: { select: { branchId: true } },
        supplier: true,
        currency: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
      orderBy: { id: q.sortDir },
    });
    const visibleList = canAccessAllBranches(auth)
      ? list
      : list.filter(
          (r) =>
            resolveConsistentOptionalBranchId([
              r.branchId,
              r.warehouse?.branchId,
              r.invoicePurchase
                ? resolveConsistentOptionalBranchId([
                    r.invoicePurchase.branchId,
                    r.invoicePurchase.warehouse?.branchId,
                  ])
                : null,
            ]) === auth.branchId
        );
    const mapped = visibleList.map(mapPurchaseReturnDto);
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (r, s) =>
          String(r.invoiceNo).includes(s) ||
          r.supplierName.toLowerCase().includes(s) ||
          (r.note ?? '').toLowerCase().includes(s)
      )
    );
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
    const dateStr = formatDateIso(invDate);
    const reqFx = (body as any).exchangeRateDecimal ?? body.exchangeRate ?? null;
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(body.currencyId, reqFx);
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const period = await findFinancialPeriodForDate(invDate);
    const invoiceNo = await nextSequence('purchase_return');
    const sup = await prisma.supplier.findUnique({ where: { id: body.supplierId } });
    const partnerIsTaxExempt = Boolean(sup?.isTaxExempt);
    const refPurchase = await prisma.invoicePurchase.findUnique({
      where: { id: body.purchaseId },
      include: { items: true },
    });
    if (!refPurchase) {
      return res.status(404).json({ success: false, message: 'فاتورة المشتريات المرجعية غير موجودة' });
    }
    const purchaseWhBranchId = await resolveWarehouseBranchId(refPurchase.warehouseId);
    const resolvedReturnBranchId = resolveRequiredBranchId([
      whBranchId,
      refPurchase.branchId,
      purchaseWhBranchId,
    ]);

    const hasExplicitTax =
      Boolean(body.taxConfigId) ||
      Boolean(body.taxCode) ||
      body.taxRate !== undefined ||
      Boolean((body as any).taxRateDecimal?.trim()) ||
      body.isTaxInclusive !== undefined ||
      body.isTaxExempt !== undefined;

    const headerProfile =
      hasExplicitTax || !refPurchase || partnerIsTaxExempt
        ? await resolveHeaderTaxProfile({
            documentDate: dateStr,
            taxConfigId: body.taxConfigId ?? refPurchase?.taxConfigId ?? null,
            taxCode: body.taxCode ?? refPurchase?.taxCode ?? null,
            taxRate: body.taxRate ?? (refPurchase ? refPurchase.taxRate : null),
            taxRateDecimal: (body as any).taxRateDecimal ?? (refPurchase ? formatExactDec(dec(refPurchase.taxRate)) : null),
            isTaxInclusive: body.isTaxInclusive ?? refPurchase?.isTaxInclusive ?? null,
            isTaxExempt: body.isTaxExempt ?? refPurchase?.isTaxExempt ?? null,
            partnerIsTaxExempt,
          })
        : {
            taxConfigId: refPurchase.taxConfigId ?? null,
            code: refPurchase.taxCode,
            name: refPurchase.taxName,
            rate: Number(refPurchase.taxRate),
            rateDecimal: formatExactDec(dec(refPurchase.taxRate)),
            taxType: refPurchase.taxType,
            calculationMode: refPurchase.taxCalculationMode,
            isInclusive: refPurchase.isTaxInclusive,
            isExempt: refPurchase.isTaxExempt,
            salesAccountId: null,
            purchaseAccountId: null,
          };

    let sumTaxableDec = new Prisma.Decimal(0);
    let sumTaxDec = new Prisma.Decimal(0);
    let sumNetDec = new Prisma.Decimal(0);
    const itemsCreate: any[] = [];
    for (const i of body.items) {
      const prod = await prisma.product.findUnique({ where: { id: i.productId } });
      const origItem = refPurchase?.items.find((o) => o.productId === i.productId);
      const useProp =
        !partnerIsTaxExempt &&
        !headerProfile.isExempt &&
        !prod?.isTaxExempt &&
        i.isTaxExempt !== true &&
        !i.taxConfigId &&
        i.taxRate === undefined &&
        !(i as any).taxRateDecimal?.trim() &&
        i.isTaxInclusive === undefined &&
        Boolean(origItem);

      const retQtyDec = resolveDecInput(i.quantity, (i as any).quantityDecimal, 0);
      const retPriceDec = resolveDecInput(i.price, (i as any).priceDecimal, 0);

      let lineTaxableDec = new Prisma.Decimal(0);
      let lineTaxDec = new Prisma.Decimal(0);
      let lineNetDec = new Prisma.Decimal(0);
      let effRateDec = dec(headerProfile.rateDecimal);
      let taxType = headerProfile.taxType;
      let taxCode = headerProfile.code;
      let taxConfigId = headerProfile.taxConfigId;
      let isIncl = headerProfile.isInclusive;
      let isEx = headerProfile.isExempt;

      if (useProp && origItem) {
        const origTaxableDec =
          dec(origItem.taxableAmount ?? 0).gt(0) || origItem.isTaxInclusive
            ? dec(origItem.taxableAmount ?? 0)
            : dec(origItem.quantity)
                .mul(dec(origItem.price))
                .sub(dec(origItem.discount))
                .toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
        const res = computeProportionalReturnLine({
          returnQuantity: retQtyDec,
          returnUnitPrice: retPriceDec,
          originalQuantity: dec(origItem.quantity),
          originalTaxableAmount: origTaxableDec,
          originalTaxAmount: dec(origItem.taxAmount ?? 0),
          originalTaxRate: dec(origItem.taxRate ?? '0.15'),
          isInclusive: origItem.isTaxInclusive,
          isExempt: origItem.isTaxExempt,
          taxType: origItem.taxType,
          decimals: scale,
        });
        lineTaxableDec = dec(res.taxableAmountDecimal);
        lineTaxDec = dec(res.taxAmountDecimal);
        lineNetDec = dec(res.netAmountDecimal);
        effRateDec = dec(res.effectiveRateDecimal);
        taxType = res.taxType;
        taxCode = origItem.taxCode;
        taxConfigId = origItem.taxConfigId;
        isIncl = res.isInclusive;
        isEx = res.isExempt;
      } else {
        const { aggregate, lineProfiles } = await computeInvoiceLinesTax({
          documentDate: dateStr,
          headerProfile,
          partnerIsTaxExempt,
          decimals: scale,
          items: [
            {
              productId: i.productId,
              quantity: retQtyDec,
              quantityDecimal: (i as any).quantityDecimal ?? null,
              price: retPriceDec,
              priceDecimal: (i as any).priceDecimal ?? null,
              taxConfigId: i.taxConfigId ?? null,
              taxRate: i.taxRate ?? null,
              taxRateDecimal: (i as any).taxRateDecimal ?? null,
              isTaxInclusive: i.isTaxInclusive ?? null,
              isTaxExempt: i.isTaxExempt ?? null,
            },
          ],
        });
        const lr = aggregate.lines[0];
        const lp = lineProfiles[0];
        lineTaxableDec = dec(lr.taxableAmountDecimal);
        lineTaxDec = dec(lr.taxAmountDecimal);
        lineNetDec = dec(lr.netAmountDecimal);
        effRateDec = dec(lr.effectiveRateDecimal);
        taxType = lr.taxType;
        taxCode = lp.code;
        taxConfigId = lp.taxConfigId;
        isIncl = lr.isInclusive;
        isEx = lr.isExempt;
      }

      sumTaxableDec = sumTaxableDec.add(lineTaxableDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      sumTaxDec = sumTaxDec.add(lineTaxDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      sumNetDec = sumNetDec.add(lineNetDec).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      itemsCreate.push({
        productId: i.productId,
        quantity: retQtyDec,
        price: retPriceDec,
        total: lineTaxableDec,
        taxConfigId,
        taxCode,
        taxRate: effRateDec,
        taxType,
        isTaxInclusive: isIncl,
        isTaxExempt: isEx,
        taxableAmount: lineTaxableDec,
        taxAmount: lineTaxDec,
        batchId: i.batchId ?? null,
        batchNo: i.batchNo ?? null,
        expiryDate: i.expiryDate ? toUtcDateOnly(i.expiryDate) : null,
      });
    }
    const baseNetAmountDec = toBaseDec(sumNetDec, fxRateDec, 2);

    const created = await prisma.purchaseReturn.create({
      data: {
        invoiceNo,
        date: invDate,
        purchaseId: body.purchaseId,
        supplierId: body.supplierId,
        userId: auth.id,
        warehouseId: body.warehouseId,
        branchId: canAccessAllBranches(auth)
          ? resolvedReturnBranchId
          : resolveRequiredBranchId([resolvedReturnBranchId, auth.branchId]),
        financialPeriodId: period?.id ?? null,
        paymentType: body.paymentType,
        status: 'draft',
        total: sumTaxableDec,
        taxConfigId: headerProfile.taxConfigId,
        taxCode: headerProfile.code,
        taxName: headerProfile.name,
        taxRate: dec(headerProfile.rateDecimal),
        taxType: headerProfile.taxType,
        taxCalculationMode: headerProfile.calculationMode,
        isTaxInclusive: headerProfile.isInclusive,
        isTaxExempt: headerProfile.isExempt,
        taxableAmount: sumTaxableDec,
        taxAmount: sumTaxDec,
        netAmount: sumNetDec,
        baseNetAmount: baseNetAmountDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        note: body.note ?? null,
        items: { create: itemsCreate },
      },
      include: {
        invoicePurchase: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
        supplier: true,
        currency: true,
      },
    });
    const dto = mapPurchaseReturnDto(created);
    if (scale > 2) {
      dto.totalAmount = sumTaxableDec.toNumber();
      dto.totalAmountDecimal = sumTaxableDec.toFixed(scale);
      dto.taxableAmount = sumTaxableDec.toNumber();
      dto.taxableAmountDecimal = sumTaxableDec.toFixed(scale);
      dto.taxAmount = sumTaxDec.toNumber();
      dto.taxAmountDecimal = sumTaxDec.toFixed(scale);
      dto.netAmount = sumNetDec.toNumber();
      dto.netAmountDecimal = sumNetDec.toFixed(scale);
      dto.baseNetAmount = baseNetAmountDec.toNumber();
      dto.baseNetAmountDecimal = baseNetAmountDec.toFixed(2);
      dto.items = dto.items.map((itDto: any, idx: number) => {
        const ic = itemsCreate[idx];
        return ic
          ? {
              ...itDto,
              price: dec(ic.price).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
              priceDecimal: dec(ic.price).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toFixed(scale),
              taxableAmount: dec(ic.taxableAmount).toNumber(),
              taxableAmountDecimal: dec(ic.taxableAmount).toFixed(scale),
              taxAmount: dec(ic.taxAmount).toNumber(),
              taxAmountDecimal: dec(ic.taxAmount).toFixed(scale),
            }
          : itDto;
      });
    }
    res.status(201).json(dto);
  })
);

phase3Routes.post(
  '/purchase-returns/:id/post',
  requirePermission('purchase_return', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المشتريات غير صالح' });
    const existing = await prisma.purchaseReturn.findUnique({
      where: { id },
      include: {
        warehouse: { select: { branchId: true } },
        invoicePurchase: { include: { warehouse: { select: { branchId: true } } } },
      },
    });
    if (!existing) return res.status(404).json({ error: 'مردود المشتريات غير موجود' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
      existing.invoicePurchase
        ? resolveConsistentOptionalBranchId([
            existing.invoicePurchase.branchId,
            existing.invoicePurchase.warehouse?.branchId,
          ])
        : null,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    await postPurchaseReturn(id, req.auth!.id, req.auth!.username);
    const full = await prisma.purchaseReturn.findUniqueOrThrow({
      where: { id },
      include: {
        invoicePurchase: true,
        supplier: true,
        currency: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
    });
    res.json(mapPurchaseReturnDto(full));
  })
);

phase3Routes.delete(
  '/purchase-returns/:id',
  requirePermission('purchase_return', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف مردود المشتريات غير صالح' });
    const existing = await prisma.purchaseReturn.findUnique({
      where: { id },
      include: {
        warehouse: { select: { branchId: true } },
        invoicePurchase: { include: { warehouse: { select: { branchId: true } } } },
      },
    });
    if (!existing) return res.status(404).json({ error: 'مردود المشتريات غير موجود' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
      existing.invoicePurchase
        ? resolveConsistentOptionalBranchId([
            existing.invoicePurchase.branchId,
            existing.invoicePurchase.warehouse?.branchId,
          ])
        : null,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    if (existing.status !== 'draft') {
      const msg =
        existing.status === 'posted'
          ? 'لا يمكن حذف مردود مرحل'
          : `لا يمكن حذف مردود المشتريات إلا في حالة المسودة (الحالة الحالية: ${existing.status})`;
      return res.status(400).json({ error: msg });
    }
    await prisma.purchaseReturn.delete({ where: { id } });
    res.json({ ok: true });
  })
);

export default phase3Routes;
