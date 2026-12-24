import { Prisma, SystemAccountKey } from '@prisma/client';
import {
  DbClient,
  DomainError,
  createBalancedJournalEntry,
  dec,
  formatDateIso,
  getSystemAccountId,
  nextSequence,
  prisma,
  recordAuditLog,
  requireOpenPeriod,
  resolveCurrencyAndRate,
  roundMoney,
  toBaseAmount,
  toBaseDec,
  toUtcDateOnly,
} from './accountingService';
import {
  formatExactDec,
  resolveConsistentOptionalBranchId,
  resolveRequiredBranchId,
} from './branchResolution';

// ==================== Inventory Math Helpers ====================

export function validateQuantityPrecision(
  qty: number | string | Prisma.Decimal,
  unitPrecision: number,
  fieldLabel = 'الكمية'
): Prisma.Decimal {
  const d = dec(qty);

  if (!d.isFinite() || d.lt(0)) {
    throw new DomainError(400, `${fieldLabel} يجب أن تكون رقماً غير سالب`);
  }

  const scale = Math.max(0, Math.min(6, unitPrecision));

  const rounded = d.toDecimalPlaces(
    scale,
    Prisma.Decimal.ROUND_HALF_UP
  );

  if (!d.eq(rounded) && d.sub(rounded).abs().gt(new Prisma.Decimal('0.000001'))) {
    throw new DomainError(
      400,
      `${fieldLabel} (${d.toString()}) تتجاوز الدقة العشرية المسموحة للصنف (${scale} خانات)`
    );
  }

  return rounded;
}

export function computeWacDec(
  currentQtyBase: number | string | Prisma.Decimal,
  currentAvgCostBase: number | string | Prisma.Decimal,
  incomingQtyBase: number | string | Prisma.Decimal,
  incomingUnitCostBase: number | string | Prisma.Decimal
): Prisma.Decimal {
  const curQty = dec(currentQtyBase);
  const curAvg = dec(currentAvgCostBase);
  const inQty = dec(incomingQtyBase);
  const inCost = dec(incomingUnitCostBase);
  if (inQty.lte(0)) return curAvg.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  if (curQty.lte(0)) return inCost.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  const totalQty = curQty.add(inQty);
  if (totalQty.lte(0)) return inCost.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  const totalVal = curQty.mul(curAvg).add(inQty.mul(inCost));
  return totalVal.div(totalQty).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
}

export function computeWac(
  currentQtyBase: number,
  currentAvgCostBase: number,
  incomingQtyBase: number,
  incomingUnitCostBase: number
): number {
  return computeWacDec(currentQtyBase, currentAvgCostBase, incomingQtyBase, incomingUnitCostBase).toNumber();
}

export function resolveAllowNegative(
  globalAllow: boolean,
  productAllow: boolean | null | undefined
): boolean {
  return productAllow !== null && productAllow !== undefined ? productAllow : globalAllow;
}

export function assertStockAvailable(params: {
  productName: string;
  warehouseName: string;
  availableBase: Prisma.Decimal;
  requestedBase: Prisma.Decimal;
  allowNegative: boolean;
}) {
  if (params.allowNegative) return;

  const availableDec = params.availableBase;
  const requestedDec = params.requestedBase;

  const epsilon = new Prisma.Decimal('0.000001');

  if (requestedDec.gt(availableDec.add(epsilon))) {
    throw new DomainError(
      400,
      `الرصيد غير كافٍ للصنف (${params.productName}) في مستودع (${params.warehouseName}): المتاح ${availableDec.toFixed(4)} والمطلوب ${requestedDec.toFixed(4)}`
    );
  }
}

export function classifyExpiry(
  expiryDate: Date | string | null | undefined,
  warningDays = 30,
  todayStr = formatDateIso(new Date())
): { level: 'VALID' | 'EXPIRING_SOON' | 'EXPIRED' | 'NONE'; daysToExpiry: number | null } {
  if (!expiryDate) return { level: 'NONE', daysToExpiry: null };
  const expIso = formatDateIso(expiryDate);
  if (!expIso) return { level: 'NONE', daysToExpiry: null };
  const expMs = Date.parse(`${expIso}T00:00:00Z`);
  const todayMs = Date.parse(`${todayStr.slice(0, 10)}T00:00:00Z`);
  if (!Number.isFinite(expMs) || !Number.isFinite(todayMs)) return { level: 'NONE', daysToExpiry: null };
  const days = Math.round((expMs - todayMs) / 86_400_000);
  if (days < 0) return { level: 'EXPIRED', daysToExpiry: days };
  if (days <= warningDays) return { level: 'EXPIRING_SOON', daysToExpiry: days };
  return { level: 'VALID', daysToExpiry: days };
}

// ==================== Policy & Helpers ====================

export async function ensureInventoryPolicy(db: DbClient = prisma) {
  const existing = await db.inventoryPolicy.findUnique({ where: { id: 1 } });
  if (existing) return existing;
  return db.inventoryPolicy.create({
    data: {
      id: 1,
      allowNegativeStock: false,
      costingMethod: 'WAC',
      expiryWarningDays: 30,
      blockExpiredIssue: true,
      allocationPolicy: 'FEFO',
      enforceBatchOnTracked: true,
      updatedBy: 'النظام',
    },
  });
}

export async function getInventoryPolicyDto(db: DbClient = prisma) {
  const p = await ensureInventoryPolicy(db);
  return {
    id: p.id,
    allowNegativeStock: p.allowNegativeStock,
    costingMethod: p.costingMethod,
    expiryWarningDays: p.expiryWarningDays,
    blockExpiredIssue: p.blockExpiredIssue,
    allocationPolicy: p.allocationPolicy,
    enforceBatchOnTracked: p.enforceBatchOnTracked,
    updatedBy: p.updatedBy ?? null,
    updatedAt: p.updatedAt.toISOString(),
  };
}

export async function updateInventoryPolicy(
  input: {
    allowNegativeStock: boolean;
    costingMethod: 'WAC';
    expiryWarningDays: number;
    blockExpiredIssue: boolean;
    allocationPolicy: 'FEFO' | 'FIFO';
    enforceBatchOnTracked: boolean;
  },
  userId: number,
  actorName: string
) {
  await ensureInventoryPolicy();
  const updated = await prisma.inventoryPolicy.update({
    where: { id: 1 },
    data: {
      allowNegativeStock: input.allowNegativeStock,
      costingMethod: input.costingMethod,
      expiryWarningDays: input.expiryWarningDays,
      blockExpiredIssue: input.blockExpiredIssue,
      allocationPolicy: input.allocationPolicy,
      enforceBatchOnTracked: input.enforceBatchOnTracked,
      updatedBy: actorName,
    },
  });
  await recordAuditLog('InventoryPolicy', 'UPDATE', userId, null, updated).catch(() => {});
  return getInventoryPolicyDto();
}

export async function requireActiveWarehouse(warehouseId: number, db: DbClient = prisma) {
  const wh = await db.warehouse.findUnique({ where: { id: warehouseId } });
  if (!wh) throw new DomainError(404, 'المستودع غير موجود');
  if (!wh.isActive) {
    throw new DomainError(400, `المستودع (${wh.name}) معطّل؛ لا يمكن الترحيل عليه`);
  }
  return wh;
}

export async function effectiveAvgCostForStockDec(
  stock: { id: number; avgCostBase: number | Prisma.Decimal },
  db: DbClient = prisma
): Promise<Prisma.Decimal> {
  const stockAvgDec = dec(stock.avgCostBase);
  if (stockAvgDec.gt(0)) return stockAvgDec.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  const baseUnit = await db.productUnit.findFirst({
    where: { productStockId: stock.id, isBaseUnit: true },
  });
  if (baseUnit && dec(baseUnit.costPrice).gt(0)) {
    return dec(baseUnit.costPrice).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  }
  const anyUnit = await db.productUnit.findFirst({
    where: { productStockId: stock.id },
    orderBy: { id: 'asc' },
  });
  if (!anyUnit) return new Prisma.Decimal(0);
  const fDec = dec(anyUnit.factor);
  const costDec = dec(anyUnit.costPrice);
  const cDec = costDec.gt(0) ? costDec : dec(anyUnit.purchasePrice);
  return fDec.gt(0)
    ? cDec.div(fDec).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
    : new Prisma.Decimal(0);
}

export async function effectiveAvgCostForStock(
  stock: { id: number; avgCostBase: number | Prisma.Decimal },
  db: DbClient = prisma
): Promise<number> {
  return (await effectiveAvgCostForStockDec(stock, db)).toNumber();
}

export async function syncBaseCostToUnits(
  productStockId: number,
  avgCostBase: number | Prisma.Decimal,
  db: DbClient = prisma
) {
  const safeAvgDec = Prisma.Decimal.max(
    0,
    dec(avgCostBase).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
  );
  await db.productStock.update({
    where: { id: productStockId },
    data: { avgCostBase: safeAvgDec },
  });
  const units = await db.productUnit.findMany({ where: { productStockId } });
  for (const u of units) {
    const uFactorDec = dec(u.factor).gt(0) ? dec(u.factor) : new Prisma.Decimal(1);
    const newCostDec = safeAvgDec.mul(uFactorDec).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    await db.productUnit.update({
      where: { id: u.id },
      data: { costPrice: newCostDec },
    });
  }
}

export async function ensureStockWithUnits(
  productId: number,
  warehouseId: number,
  db: DbClient = prisma
) {
  let stock = await db.productStock.findUnique({
    where: { productId_warehouseId: { productId, warehouseId } },
  });
  if (!stock) {
    const template = await db.productStock.findFirst({
      where: { productId },
      include: { productUnits: true },
      orderBy: { id: 'asc' },
    });
    stock = await db.productStock.create({
      data: {
        productId,
        warehouseId,
        quantity: 0,
        avgCostBase: template?.avgCostBase ?? 0,
      },
    });
    if (template && template.productUnits.length > 0) {
      for (const u of template.productUnits) {
        await db.productUnit.create({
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
    }
  }
  return stock;
}

// ==================== Barcode Uniqueness & Lookup ====================

export async function assertUniqueBarcode(
  barcode: string | null | undefined,
  excludeProductId: number | null,
  db: DbClient = prisma
): Promise<string | null> {
  const clean = barcode?.trim() || null;
  if (!clean) return null;
  const conflict = await db.product.findFirst({
    where: {
      barcode: { equals: clean, mode: 'insensitive' },
      ...(excludeProductId ? { id: { not: excludeProductId } } : {}),
    },
  });
  if (conflict) {
    throw new DomainError(400, `الباركود (${clean}) مستخدم مسبقاً للمنتج (${conflict.name})`);
  }
  return clean;
}

export async function lookupProductByBarcode(
  rawBarcode: string,
  allowedBranchId: number | null
) {
  const clean = rawBarcode.trim();
  if (!clean) throw new DomainError(400, 'يرجى إدخال الباركود للبحث');
  const product = await prisma.product.findFirst({
    where: { barcode: { equals: clean, mode: 'insensitive' } },
    include: {
      category: true,
      productStock: {
        where: allowedBranchId ? { warehouse: { branchId: allowedBranchId } } : {},
        include: {
          warehouse: true,
          productUnits: { include: { unit: true } },
        },
      },
    },
  });
  if (!product) {
    return { found: false, barcode: clean, product: null };
  }
  const activeBatches = await prisma.productBatch.count({
    where: { productId: product.id, status: 'ACTIVE', remainingQtyBase: { gt: 0 } },
  });
  const totalQty = roundMoney(
    product.productStock.reduce((s, st) => s + Number(st.quantity), 0),
    product.unitPrecision
  );
  return {
    found: true,
    barcode: clean,
    product: {
      ...product,
      totalQty,
      activeBatchesCount: activeBatches,
    },
  };
}

// ==================== Batch Receiving / Consumption ====================

export async function receiveIntoBatch(
  params: {
    productId: number;
    warehouseId: number;
    batchNo: string;
    manufacturingDate?: string | Date | null;
    expiryDate?: string | Date | null;
    qtyBase: number | Prisma.Decimal;
    unitCostBase: number | Prisma.Decimal;
    sourceType: string;
    sourceId?: number | null;
  },
  db: DbClient = prisma
) {
  const cleanBatch = params.batchNo.trim();
  if (!cleanBatch) throw new DomainError(400, 'رقم التشغيلة (Batch) مطلوب');
  const mfg = params.manufacturingDate ? toUtcDateOnly(params.manufacturingDate) : null;
  const exp = params.expiryDate ? toUtcDateOnly(params.expiryDate) : null;
  const qtyBaseDec = dec(params.qtyBase).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
  const unitCostDec = dec(params.unitCostBase).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);

  const existing = await db.productBatch.findUnique({
    where: {
      productId_warehouseId_batchNo: {
        productId: params.productId,
        warehouseId: params.warehouseId,
        batchNo: cleanBatch,
      },
    },
  });
  if (existing) {
    const curRemDec = dec(existing.remainingQtyBase);
    const nextAvgDec = computeWacDec(curRemDec, existing.unitCostBase, qtyBaseDec, unitCostDec);
    const nextRemDec = curRemDec.add(qtyBaseDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
    const nextRecDec = dec(existing.receivedQtyBase).add(qtyBaseDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
    const updated = await db.productBatch.update({
      where: { id: existing.id },
      data: {
        receivedQtyBase: nextRecDec,
        remainingQtyBase: nextRemDec,
        unitCostBase: nextAvgDec,
        manufacturingDate: mfg ?? existing.manufacturingDate,
        expiryDate: exp ?? existing.expiryDate,
        status: nextRemDec.gt(0) ? 'ACTIVE' : 'DEPLETED',
      },
    });
    return updated;
  }

  return db.productBatch.create({
    data: {
      productId: params.productId,
      warehouseId: params.warehouseId,
      batchNo: cleanBatch,
      manufacturingDate: mfg,
      expiryDate: exp,
      receivedQtyBase: qtyBaseDec,
      remainingQtyBase: qtyBaseDec,
      unitCostBase: unitCostDec,
      sourceType: params.sourceType,
      sourceId: params.sourceId ?? null,
      status: 'ACTIVE',
    },
  });
}

export interface BatchConsumeChunk {
  batchId: number | null;
  batchNo: string | null;
  qtyBase: Prisma.Decimal;
  expiryDate: Date | null;
}

export async function consumeFromBatches(
  params: {
    productId: number;
    productName: string;
    trackBatch: boolean;
    trackExpiry: boolean;
    warehouseId: number;
    requestedQtyBase: Prisma.Decimal;
    preferredBatchId?: number | null;
    preferredBatchNo?: string | null;
  },
  db: DbClient = prisma
): Promise<BatchConsumeChunk[]> {
  const requestedQtyDec = params.requestedQtyBase.toDecimalPlaces(
    6,
    Prisma.Decimal.ROUND_HALF_UP
  );

  if (!params.trackBatch && !params.trackExpiry && !params.preferredBatchId && !params.preferredBatchNo) {
    return [{
      batchId: null,
      batchNo: null,
      qtyBase: requestedQtyDec,
      expiryDate: null,
    }];
  }

  const policy = await ensureInventoryPolicy(db);
  const batches = await db.productBatch.findMany({
    where: {
      productId: params.productId,
      warehouseId: params.warehouseId,
    },
  });

  if (batches.length === 0) {
    if ((params.trackBatch || params.trackExpiry) && policy.enforceBatchOnTracked) {
      throw new DomainError(
        400,
        `الصنف (${params.productName}) يتتبع التشغيلات/الصلاحية ولا توجد تشغيلات متاحة في المستودع`
      );
    }

    return [{
      batchId: null,
      batchNo: null,
      qtyBase: requestedQtyDec,
      expiryDate: null,
    }];
  }

  const todayIso = formatDateIso(new Date());
  const quantityEpsilon = new Prisma.Decimal('0.000001');

  const candidates = batches.filter((b) => {
    if (b.status === 'BLOCKED') return false;

    if (dec(b.remainingQtyBase).lte(quantityEpsilon)) return false;

    if (policy.blockExpiredIssue && b.expiryDate) {
      const cls = classifyExpiry(
        b.expiryDate,
        policy.expiryWarningDays,
        todayIso
      );

      if (cls.level === 'EXPIRED') return false;
    }

    return true;
  });

  const ordered = [...candidates].sort((a, b) => {
    const aPref =
      (params.preferredBatchId && a.id === params.preferredBatchId) ||
      (params.preferredBatchNo &&
        a.batchNo.toLowerCase() === params.preferredBatchNo.trim().toLowerCase());

    const bPref =
      (params.preferredBatchId && b.id === params.preferredBatchId) ||
      (params.preferredBatchNo &&
        b.batchNo.toLowerCase() === params.preferredBatchNo.trim().toLowerCase());

    if (aPref !== bPref) return aPref ? -1 : 1;

    if (policy.allocationPolicy === 'FIFO') {
      return a.id - b.id;
    }

    const ae = a.expiryDate ? a.expiryDate.getTime() : Number.MAX_SAFE_INTEGER;
    const be = b.expiryDate ? b.expiryDate.getTime() : Number.MAX_SAFE_INTEGER;

    if (ae !== be) return ae - be;

    return a.id - b.id;
  });

  let remainingNeeded = requestedQtyDec;
  const chunks: BatchConsumeChunk[] = [];

  for (const b of ordered) {
    if (remainingNeeded.lte(quantityEpsilon)) break;

    const availableDec = dec(b.remainingQtyBase);
    if (availableDec.lte(0)) continue;

    const takeDec = availableDec.gte(remainingNeeded)
      ? remainingNeeded
      : availableDec;

    const newRemainingDec = availableDec
      .sub(takeDec)
      .toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

    await db.productBatch.update({
      where: { id: b.id },
      data: {
        remainingQtyBase: newRemainingDec,
        status: newRemainingDec.lte(quantityEpsilon)
          ? 'DEPLETED'
          : 'ACTIVE',
      },
    });

    chunks.push({
      batchId: b.id,
      batchNo: b.batchNo,
      qtyBase: takeDec.toDecimalPlaces(
        6,
        Prisma.Decimal.ROUND_HALF_UP
      ),
      expiryDate: b.expiryDate,
    });

    remainingNeeded = remainingNeeded.sub(takeDec);
  }

  if (remainingNeeded.gt(quantityEpsilon)) {
    const anyExpired = batches.some(
      (b) =>
        dec(b.remainingQtyBase).gt(0) &&
        b.expiryDate &&
        classifyExpiry(
          b.expiryDate,
          policy.expiryWarningDays,
          todayIso
        ).level === 'EXPIRED'
    );

    if ((params.trackBatch || params.trackExpiry) && policy.enforceBatchOnTracked) {
      throw new DomainError(
        400,
        anyExpired && policy.blockExpiredIssue
          ? `الكمية المطلوبة من (${params.productName}) تتجاوز التشغيلات الصالحة؛ تم حظر الصرف من تشغيلات منتهية الصلاحية`
          : `الكمية المتاحة في تشغيلات (${params.productName}) غير كافية`
      );
    }

    chunks.push({
      batchId: null,
      batchNo: null,
      qtyBase: remainingNeeded.toDecimalPlaces(
        6,
        Prisma.Decimal.ROUND_HALF_UP
      ),
      expiryDate: null,
    });
  }

  return chunks;
}

// ==================== Warehouses ====================

export async function getWarehousesDto(allowedBranchId: number | null) {
  const warehouses = await prisma.warehouse.findMany({
    where: allowedBranchId ? { branchId: allowedBranchId } : {},
    include: {
      branch: true,
      stock: {
        include: { productUnits: true },
      },
    },
    orderBy: { id: 'desc' },
  });

  const ZERO = new Prisma.Decimal(0);
  const MIN_NON_ZERO = new Prisma.Decimal('0.0001');
  return warehouses.map((w) => {
    const totalQuantityDec = w.stock.reduce((s, st) => s.add(dec(st.quantity)), ZERO);
    const totalValuationDec = w.stock.reduce((s, st) => {
      const base = st.productUnits.find((u) => u.isBaseUnit) ?? st.productUnits[0];
      const avgRaw = dec(st.avgCostBase ?? 0);
      const avgDec = avgRaw.gt(0) ? avgRaw : dec(base?.costPrice ?? 0);
      return s.add(dec(st.quantity).mul(avgDec));
    }, ZERO);
    return {
      id: w.id,
      no: w.no,
      code: w.code ?? `WH-${String(w.no).padStart(3, '0')}`,
      name: w.name,
      address: w.address,
      phone: w.phone,
      description: w.description,
      isActive: w.isActive,
      branchId: w.branchId,
      branchName: w.branch?.name ?? null,
      totalProducts: w.stock.filter((st) => dec(st.quantity).abs().gt(MIN_NON_ZERO)).length,
      totalQuantity: roundMoney(totalQuantityDec, 4),
      totalValuation: roundMoney(totalValuationDec, 2),
    };
  });
}

export async function getWarehouseDetails(warehouseId: number) {
  const wh = await prisma.warehouse.findUnique({
    where: { id: warehouseId },
    include: { branch: true },
  });
  if (!wh) throw new DomainError(404, 'المستودع غير موجود');

  const stocks = await prisma.productStock.findMany({
    where: { warehouseId },
    include: {
      product: true,
      productUnits: { include: { unit: true } },
    },
  });

  const ZERO = new Prisma.Decimal(0);
  const MIN_NON_ZERO = new Prisma.Decimal('0.0001');
  let totalQuantityDec = ZERO;
  let totalValuationDec = ZERO;
  let totalProducts = 0;

  const items = stocks.map((st) => {
    const base = st.productUnits.find((u) => u.isBaseUnit) ?? st.productUnits[0];
    const qtyDec = dec(st.quantity);
    const avgRaw = dec(st.avgCostBase ?? 0);
    const avgDec = avgRaw.gt(0) ? avgRaw : dec(base?.costPrice ?? 0);
    const totalValueDec = qtyDec.mul(avgDec);
    const minLevelDec = dec(st.product.minStockLevel ?? 0);
    totalQuantityDec = totalQuantityDec.add(qtyDec);
    totalValuationDec = totalValuationDec.add(totalValueDec);
    if (qtyDec.abs().gt(MIN_NON_ZERO)) totalProducts++;
    return {
      productId: st.productId,
      productNo: st.product.no,
      productName: st.product.name,
      barcode: st.product.barcode,
      baseUnitName: base?.unit?.name ?? 'حبة',
      quantityBase: roundMoney(qtyDec, st.product.unitPrecision),
      avgCostBase: roundMoney(avgDec, 4),
      totalValue: roundMoney(totalValueDec, 2),
      minStockLevel: minLevelDec.toNumber(),
      isLowStock: qtyDec.lte(minLevelDec),
    };
  });

  const movements = await getStockMovementsFiltered({ warehouseId }, null);

  return {
    warehouse: {
      id: wh.id,
      no: wh.no,
      code: wh.code ?? `WH-${String(wh.no).padStart(3, '0')}`,
      name: wh.name,
      address: wh.address,
      phone: wh.phone,
      description: wh.description,
      isActive: wh.isActive,
      branchId: wh.branchId,
      branchName: wh.branch?.name ?? null,
      totalProducts,
      totalQuantity: roundMoney(totalQuantityDec, 4),
      totalValuation: roundMoney(totalValuationDec, 2),
    },
    items,
    recentMovements: movements.slice(0, 50),
  };
}

export async function saveWarehouse(
  id: number | null,
  body: {
    code?: string | null;
    name: string;
    address?: string | null;
    phone?: string | null;
    description?: string | null;
    isActive: boolean;
    branchId?: number | null;
  },
  userId: number
) {
  const cleanName = body.name.trim();
  const existing = id ? await prisma.warehouse.findUnique({ where: { id } }) : null;
  if (id && !existing) throw new DomainError(404, 'المستودع غير موجود');

  const no = existing?.no ?? (await nextSequence('warehouse'));
  const normalizedCode = (body.code?.trim() || `WH-${String(no).padStart(3, '0')}`).toUpperCase();

  const dup = await prisma.warehouse.findFirst({
    where: {
      code: { equals: normalizedCode, mode: 'insensitive' },
      ...(id ? { id: { not: id } } : {}),
    },
  });
  if (dup) {
    throw new DomainError(400, `كود المستودع (${normalizedCode}) مستخدم مسبقاً`);
  }

  const saved = id
    ? await prisma.warehouse.update({
        where: { id },
        data: {
          code: normalizedCode,
          name: cleanName,
          address: body.address ?? null,
          phone: body.phone ?? null,
          description: body.description ?? null,
          isActive: body.isActive,
          branchId: body.branchId ?? existing?.branchId ?? null,
        },
        include: { branch: true },
      })
    : await prisma.warehouse.create({
        data: {
          no,
          code: normalizedCode,
          name: cleanName,
          address: body.address ?? null,
          phone: body.phone ?? null,
          description: body.description ?? null,
          isActive: body.isActive,
          branchId: resolveRequiredBranchId([body.branchId]),
        },
        include: { branch: true },
      });

  await recordAuditLog('Warehouse', id ? 'UPDATE' : 'CREATE', userId, existing, saved).catch(() => {});
  return {
    id: saved.id,
    no: saved.no,
    code: saved.code,
    name: saved.name,
    address: saved.address,
    phone: saved.phone,
    description: saved.description,
    isActive: saved.isActive,
    branchId: saved.branchId,
    branchName: saved.branch?.name ?? null,
  };
}

export async function deleteWarehouse(id: number, userId: number) {
  const existing = await prisma.warehouse.findUnique({ where: { id } });
  if (!existing) throw new DomainError(404, 'المستودع غير موجود');

  const [movCount, nonZeroStock, invSales, invPurchases, transfers, counts, adjustments, batches] =
    await Promise.all([
      prisma.stockMovement.count({ where: { warehouseId: id } }),
      prisma.productStock.count({ where: { warehouseId: id, quantity: { not: 0 } } }),
      prisma.invoiceSales.count({ where: { warehouseId: id } }),
      prisma.invoicePurchase.count({ where: { warehouseId: id } }),
      prisma.warehouseTransfer.count({ where: { OR: [{ fromWarehouseId: id }, { toWarehouseId: id }] } }),
      prisma.stockCountSession.count({ where: { warehouseId: id } }),
      prisma.inventoryAdjustment.count({ where: { warehouseId: id } }),
      prisma.productBatch.count({ where: { warehouseId: id } }),
    ]);

  if (
    movCount > 0 ||
    nonZeroStock > 0 ||
    invSales > 0 ||
    invPurchases > 0 ||
    transfers > 0 ||
    counts > 0 ||
    adjustments > 0 ||
    batches > 0
  ) {
    throw new DomainError(
      400,
      'لا يمكن حذف مستودع مرتبط بحركات أو أرصدة أو فواتير أو تحويلات مخزنية؛ يمكنك تعطيله بدلاً من حذفه'
    );
  }

  await prisma.productStock.deleteMany({ where: { warehouseId: id } });
  await prisma.warehouse.delete({ where: { id } });
  await recordAuditLog('Warehouse', 'DELETE', userId, existing, null).catch(() => {});
}

// ==================== Product Details & Stock Movements ====================

export async function getProductStockDetails(productId: number) {
  const product = await prisma.product.findUnique({
    where: { id: productId },
    include: {
      category: true,
      productStock: {
        include: {
          warehouse: true,
          productUnits: { include: { unit: true } },
        },
      },
    },
  });
  if (!product) throw new DomainError(404, 'الصنف غير موجود');

  const warehouseStocks = product.productStock.map((st) => {
    const base = st.productUnits.find((u) => u.isBaseUnit) ?? st.productUnits[0];
    const qtyDec = dec(st.quantity);
    const avgRaw = dec(st.avgCostBase ?? 0);
    const avgDec = avgRaw.gt(0) ? avgRaw : dec(base?.costPrice ?? 0);
    const totalValueDec = qtyDec.mul(avgDec);
    return {
      stockId: st.id,
      warehouseId: st.warehouseId,
      warehouseName: st.warehouse.name,
      quantity: roundMoney(qtyDec, product.unitPrecision),
      avgCostBase: roundMoney(avgDec, 4),
      totalValue: roundMoney(totalValueDec, 2),
      isActiveWarehouse: st.warehouse.isActive,
    };
  });

  const batches = await getBatchesDto({ productId });
  const movements = await getStockMovementsFiltered({ productId }, null);

  return {
    product,
    warehouseStocks,
    batches,
    movements,
  };
}

export async function getStockMovementsFiltered(
  filters: {
    productId?: number | null;
    warehouseId?: number | null;
    movementType?: string | null;
    fromDate?: string | null;
    toDate?: string | null;
  },
  allowedBranchId: number | null
) {
  const where: Prisma.StockMovementWhereInput = {};
  if (filters.productId) where.productId = filters.productId;
  if (filters.warehouseId) where.warehouseId = filters.warehouseId;
  if (filters.movementType?.trim()) where.movementType = filters.movementType.trim();
  if (allowedBranchId) where.warehouse = { branchId: allowedBranchId };
  if (filters.fromDate || filters.toDate) {
    where.date = {
      ...(filters.fromDate ? { gte: toUtcDateOnly(filters.fromDate) } : {}),
      ...(filters.toDate ? { lte: new Date(`${filters.toDate.slice(0, 10)}T23:59:59.999Z`) } : {}),
    };
  }

  const list = await prisma.stockMovement.findMany({
    where,
    include: { product: true, warehouse: true },
    orderBy: [{ date: 'desc' }, { id: 'desc' }],
    take: 500,
  });

  return list.map((m) => ({
    id: m.id,
    productId: m.productId,
    productName: m.product.name,
    warehouseId: m.warehouseId,
    warehouseName: m.warehouse.name,
    date: formatDateIso(m.date),
    movementType: m.movementType,
    referenceType: m.referenceType,
    referenceId: m.referenceId,
    quantityBaseIn: Number(m.quantityBaseIn),
    quantityBaseOut: Number(m.quantityBaseOut),
    beforeQtyBase: m.beforeQtyBase != null ? Number(m.beforeQtyBase) : null,
    afterQtyBase: m.afterQtyBase != null ? Number(m.afterQtyBase) : null,
    unitCostBase: m.unitCostBase != null ? Number(m.unitCostBase) : null,
    totalCost: m.totalCost != null ? Number(m.totalCost) : null,
    unitName: m.unitName,
    factor: m.factor,
    batchId: m.batchId,
    batchNo: m.batchNo,
    createdBy: m.createdBy,
    isReversal: m.isReversal,
    reversalOfId: m.reversalOfId,
    note: m.note,
  }));
}

// ==================== Batches & Expiry Alerts ====================

export async function getBatchesDto(filters?: {
  productId?: number | null;
  warehouseId?: number | null;
  status?: string | null;
  allowedBranchId?: number | null;
}) {
  const policy = await ensureInventoryPolicy();
  const where: Prisma.ProductBatchWhereInput = {};
  if (filters?.productId) where.productId = filters.productId;
  if (filters?.warehouseId) where.warehouseId = filters.warehouseId;
  if (filters?.status?.trim()) where.status = filters.status.trim();
  if (filters?.allowedBranchId) where.warehouse = { branchId: filters.allowedBranchId };

  const batches = await prisma.productBatch.findMany({
    where,
    include: { product: true, warehouse: true },
    orderBy: [{ expiryDate: 'asc' }, { id: 'desc' }],
  });

  const todayIso = formatDateIso(new Date());
  return batches.map((b) => {
    const cls = classifyExpiry(b.expiryDate, policy.expiryWarningDays, todayIso);
    const effectiveStatus =
      cls.level === 'EXPIRED' && Number(b.remainingQtyBase) > 0 && b.status === 'ACTIVE'
        ? 'EXPIRED'
        : b.status;
    return {
      id: b.id,
      productId: b.productId,
      productName: b.product.name,
      warehouseId: b.warehouseId,
      warehouseName: b.warehouse.name,
      batchNo: b.batchNo,
      manufacturingDate: b.manufacturingDate ? formatDateIso(b.manufacturingDate) : null,
      expiryDate: b.expiryDate ? formatDateIso(b.expiryDate) : null,
      receivedQtyBase: Number(b.receivedQtyBase),
      remainingQtyBase: Number(b.remainingQtyBase),
      unitCostBase: Number(b.unitCostBase),
      sourceType: b.sourceType,
      sourceId: b.sourceId,
      status: effectiveStatus,
      expiryAlertLevel: cls.level,
      daysToExpiry: cls.daysToExpiry,
      createdAt: b.createdAt.toISOString(),
    };
  });
}

export async function getExpiryAlertsDto(allowedBranchId: number | null = null) {
  const policy = await ensureInventoryPolicy();
  const all = (await getBatchesDto({ allowedBranchId })).filter(
    (b) => b.remainingQtyBase > 0.000001 && b.status !== 'DEPLETED'
  );
  const expiredBatches = all.filter((b) => b.expiryAlertLevel === 'EXPIRED');
  const expiringSoonBatches = all.filter((b) => b.expiryAlertLevel === 'EXPIRING_SOON');
  return {
    warningDays: policy.expiryWarningDays,
    expiredCount: expiredBatches.length,
    expiringSoonCount: expiringSoonBatches.length,
    expiredBatches,
    expiringSoonBatches,
  };
}

export async function saveBatchMetadata(
  input: {
    id: number;
    productId: number;
    warehouseId: number;
    batchNo: string;
    manufacturingDate?: string | null;
    expiryDate?: string | null;
    receivedQtyBase: number;
    remainingQtyBase: number;
    unitCostBase: number;
    status: string;
  },
  userId: number
) {
  const product = await prisma.product.findUnique({ where: { id: input.productId } });
  if (!product) throw new DomainError(404, 'الصنف غير موجود');
  await requireActiveWarehouse(input.warehouseId);

  const mfg = input.manufacturingDate ? toUtcDateOnly(input.manufacturingDate) : null;
  const exp = input.expiryDate ? toUtcDateOnly(input.expiryDate) : null;

  if (input.id > 0) {
    const existing = await prisma.productBatch.findUnique({ where: { id: input.id } });
    if (!existing) throw new DomainError(404, 'التشغيلة غير موجودة');
    const updated = await prisma.productBatch.update({
      where: { id: existing.id },
      data: {
        batchNo: input.batchNo.trim(),
        manufacturingDate: mfg,
        expiryDate: exp,
        status: input.status,
      },
    });
    await recordAuditLog('ProductBatch', 'UPDATE', userId, existing, updated).catch(() => {});
    return (await getBatchesDto({ productId: updated.productId, warehouseId: updated.warehouseId })).find(
      (b) => b.id === updated.id
    )!;
  }

  const created = await receiveIntoBatch({
    productId: input.productId,
    warehouseId: input.warehouseId,
    batchNo: input.batchNo,
    manufacturingDate: mfg,
    expiryDate: exp,
    qtyBase: input.receivedQtyBase,
    unitCostBase: input.unitCostBase,
    sourceType: 'MANUAL',
  });
  await recordAuditLog('ProductBatch', 'CREATE', userId, null, created).catch(() => {});
  return (await getBatchesDto({ productId: created.productId, warehouseId: created.warehouseId })).find(
    (b) => b.id === created.id
  )!;
}

// ==================== Warehouse Transfers ====================

function formatTransferDto(t: any) {
  const totalCostDec = t.items.reduce(
    (s: Prisma.Decimal, it: any) => s.add(dec(it.totalCost)),
    new Prisma.Decimal(0)
  ).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  return {
    id: t.id,
    no: t.no,
    date: formatDateIso(t.date),
    fromWarehouseId: t.fromWarehouseId,
    fromWarehouseName: t.fromWarehouse?.name ?? '',
    toWarehouseId: t.toWarehouseId,
    toWarehouseName: t.toWarehouse?.name ?? '',
    branchId: t.branchId,
    status: t.status,
    note: t.note,
    createdBy: t.createdBy,
    postedAt: t.postedAt?.toISOString() ?? null,
    reversedAt: t.reversedAt?.toISOString() ?? null,
    reversalOfId: t.reversalOfId,
    totalCost: totalCostDec.toNumber(),
    totalCostDecimal: formatExactDec(totalCostDec),
    items: t.items.map((it: any) => {
      const fDec = dec(it.factor ?? 1);
      const qDec = dec(it.quantity ?? 0);
      const bqDec = dec(it.baseQuantity ?? 0);
      const ucDec = dec(it.unitCostBase ?? 0);
      const tcDec = dec(it.totalCost ?? 0);
      return {
        id: it.id,
        productId: it.productId,
        productName: it.product?.name ?? '',
        unitName: it.unitName,
        factor: fDec.toNumber(),
        factorDecimal: formatExactDec(fDec),
        quantity: qDec.toNumber(),
        quantityDecimal: formatExactDec(qDec),
        baseQuantity: bqDec.toNumber(),
        baseQuantityDecimal: formatExactDec(bqDec),
        unitCostBase: ucDec.toNumber(),
        unitCostBaseDecimal: formatExactDec(ucDec),
        totalCost: tcDec.toNumber(),
        totalCostDecimal: formatExactDec(tcDec),
        batchId: it.batchId,
        batchNo: it.batchNo,
        expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
        note: it.note,
      };
    }),
  };
}

export async function getTransfersDto(allowedBranchId: number | null) {
  const list = await prisma.warehouseTransfer.findMany({
    where: allowedBranchId ? { branchId: allowedBranchId } : {},
    include: {
      fromWarehouse: true,
      toWarehouse: true,
      items: { include: { product: true } },
    },
    orderBy: { id: 'desc' },
  });
  return list.map(formatTransferDto);
}

export async function saveTransfer(
  id: number | null,
  body: {
    date?: string | null;
    fromWarehouseId: number;
    toWarehouseId: number;
    branchId?: number | null;
    note?: string | null;
    items: Array<{
      productId: number;
      unitName: string;
      factor: number;
      quantity: number;
      batchId?: number | null;
      batchNo?: string | null;
      expiryDate?: string | null;
      note?: string | null;
    }>;
  },
  userId: number,
  actorName: string
) {
  if (body.fromWarehouseId === body.toWarehouseId) {
    throw new DomainError(400, 'لا يمكن التحويل من المستودع إلى نفس المستودع');
  }
  return prisma.$transaction(async (tx) => {
    const fromWh = await requireActiveWarehouse(body.fromWarehouseId, tx);
    await requireActiveWarehouse(body.toWarehouseId, tx);

    const existing = id
      ? await tx.warehouseTransfer.findUnique({ where: { id } })
      : null;
    if (id && !existing) throw new DomainError(404, 'التحويل المخزني غير موجود');
    if (existing && existing.status !== 'draft') {
      throw new DomainError(400, 'لا يمكن تعديل تحويل مخزني مرحّل أو معكوس');
    }

    const dt = body.date ? toUtcDateOnly(body.date) : toUtcDateOnly(new Date());
    const no = existing?.no ?? (await nextSequence('warehouse_transfer', tx));
    const resolvedItems = [];

    for (const it of body.items) {
      const product = await tx.product.findUnique({ where: { id: it.productId } });
      if (!product) throw new DomainError(404, `الصنف #${it.productId} غير موجود`);
      const qtyDec = validateQuantityPrecision(it.quantity, product.unitPrecision);
      const factorDec = dec(it.factor).gt(0) ? dec(it.factor) : new Prisma.Decimal(1);
      const baseQtyDec = qtyDec.mul(factorDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const srcStock = await ensureStockWithUnits(product.id, body.fromWarehouseId, tx);
      const avgCostDec = await effectiveAvgCostForStockDec(srcStock, tx);
      resolvedItems.push({
        productId: product.id,
        unitName: it.unitName || 'حبة',
        factor: factorDec,
        quantity: qtyDec,
        baseQuantity: baseQtyDec,
        unitCostBase: avgCostDec,
        totalCost: baseQtyDec.mul(avgCostDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
        batchId: it.batchId ?? null,
        batchNo: it.batchNo ?? null,
        expiryDate: it.expiryDate ? toUtcDateOnly(it.expiryDate) : null,
        note: it.note ?? null,
      });
    }

    if (id) {
      await tx.warehouseTransferItem.deleteMany({ where: { transferId: id } });
      const updated = await tx.warehouseTransfer.update({
        where: { id },
        data: {
          date: dt,
          fromWarehouseId: body.fromWarehouseId,
          toWarehouseId: body.toWarehouseId,
          branchId: resolveRequiredBranchId([body.branchId, fromWh.branchId, existing?.branchId]),
          note: body.note ?? null,
          items: { create: resolvedItems },
        },
        include: { fromWarehouse: true, toWarehouse: true, items: { include: { product: true } } },
      });
      await recordAuditLog('WarehouseTransfer', 'UPDATE', userId, existing, { id, no }, tx);
      return formatTransferDto(updated);
    }

    const created = await tx.warehouseTransfer.create({
      data: {
        no,
        date: dt,
        fromWarehouseId: body.fromWarehouseId,
        toWarehouseId: body.toWarehouseId,
        branchId: resolveRequiredBranchId([body.branchId, fromWh.branchId]),
        status: 'draft',
        note: body.note ?? null,
        createdBy: actorName,
        items: { create: resolvedItems },
      },
      include: { fromWarehouse: true, toWarehouse: true, items: { include: { product: true } } },
    });
    await recordAuditLog('WarehouseTransfer', 'CREATE', userId, null, { id: created.id, no }, tx);
    return formatTransferDto(created);
  });
}

export async function postTransfer(transferId: number, userId: number, actorName: string) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.warehouseTransfer.updateMany({
      where: { id: transferId, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.warehouseTransfer.findUnique({ where: { id: transferId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'التحويل المخزني غير موجود');
      throw new DomainError(409, 'التحويل المخزني مرحّل أو معكوس أو قيد المعالجة مسبقاً');
    }
    const transfer = await tx.warehouseTransfer.findUnique({
      where: { id: transferId },
      include: { fromWarehouse: true, toWarehouse: true, items: { include: { product: true } } },
    });
    if (!transfer) throw new DomainError(404, 'التحويل المخزني غير موجود');
    const fromWh = await requireActiveWarehouse(transfer.fromWarehouseId, tx);
    const toWh = await requireActiveWarehouse(transfer.toWarehouseId, tx);
    const outBranchId = resolveRequiredBranchId([transfer.branchId, fromWh.branchId]);
    const inBranchId = resolveRequiredBranchId([toWh.branchId]);
    const policy = await ensureInventoryPolicy(tx);

    for (const item of transfer.items) {
      const product = item.product;
      const baseQtyDec = dec(item.baseQuantity);
      const srcStock = await ensureStockWithUnits(product.id, transfer.fromWarehouseId, tx);
      const dstStock = await ensureStockWithUnits(product.id, transfer.toWarehouseId, tx);

      const allowNeg = resolveAllowNegative(policy.allowNegativeStock, product.allowNegativeStock);
      assertStockAvailable({
        productName: product.name,
        warehouseName: fromWh.name,
        availableBase: dec(srcStock.quantity),
        requestedBase: baseQtyDec,
        allowNegative: allowNeg,
      });

      const unitCostDec = await effectiveAvgCostForStockDec(srcStock, tx);
      const chunks = await consumeFromBatches(
        {
          productId: product.id,
          productName: product.name,
          trackBatch: product.trackBatch,
          trackExpiry: product.trackExpiry,
          warehouseId: transfer.fromWarehouseId,
          requestedQtyBase: baseQtyDec,
          preferredBatchId: item.batchId,
          preferredBatchNo: item.batchNo,
        },
        tx
      );

      let runningSrcDec = dec(srcStock.quantity);
      let runningDstDec = dec(dstStock.quantity);

      for (const ch of chunks) {
        const chQtyDec = ch.qtyBase;
        const lineCostDec = chQtyDec.mul(unitCostDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const beforeSrcDec = runningSrcDec;
        runningSrcDec = runningSrcDec.sub(chQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
        await tx.stockMovement.create({
          data: {
            productId: product.id,
            warehouseId: transfer.fromWarehouseId,
            movementType: 'TRANSFER_OUT',
            referenceType: 'WAREHOUSE_TRANSFER',
            referenceId: transfer.id,
            userId,
            branchId: outBranchId,
            quantity: chQtyDec,
            quantityBaseOut: chQtyDec,
            beforeQtyBase: beforeSrcDec,
            afterQtyBase: runningSrcDec,
            unitCostBase: unitCostDec,
            totalCost: lineCostDec,
            unitName: item.unitName,
            factor: item.factor,
            batchId: ch.batchId,
            batchNo: ch.batchNo,
            createdBy: actorName,
            note: `صرف تحويل #${transfer.no} إلى ${toWh.name}`,
          },
        });

        let destBatchId: number | null = null;
        if (ch.batchNo) {
          const dstBatch = await receiveIntoBatch(
            {
              productId: product.id,
              warehouseId: transfer.toWarehouseId,
              batchNo: ch.batchNo,
              expiryDate: ch.expiryDate,
              qtyBase: chQtyDec,
              unitCostBase: unitCostDec,
              sourceType: 'WAREHOUSE_TRANSFER',
              sourceId: transfer.id,
            },
            tx
          );
          destBatchId = dstBatch.id;
        }

        const beforeDstDec = runningDstDec;
        runningDstDec = runningDstDec.add(chQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
        const newDstAvgDec = computeWacDec(beforeDstDec, await effectiveAvgCostForStockDec(dstStock, tx), chQtyDec, unitCostDec);
        await syncBaseCostToUnits(dstStock.id, newDstAvgDec, tx);

        await tx.stockMovement.create({
          data: {
            productId: product.id,
            warehouseId: transfer.toWarehouseId,
            movementType: 'TRANSFER_IN',
            referenceType: 'WAREHOUSE_TRANSFER',
            referenceId: transfer.id,
            userId,
            branchId: inBranchId,
            quantity: chQtyDec,
            quantityBaseIn: chQtyDec,
            beforeQtyBase: beforeDstDec,
            afterQtyBase: runningDstDec,
            unitCostBase: unitCostDec,
            totalCost: lineCostDec,
            unitName: item.unitName,
            factor: item.factor,
            batchId: destBatchId,
            batchNo: ch.batchNo,
            createdBy: actorName,
            note: `استلام تحويل #${transfer.no} من ${fromWh.name}`,
          },
        });
      }

      await tx.productStock.update({
        where: { id: srcStock.id },
        data: { quantity: runningSrcDec },
      });
      await tx.productStock.update({
        where: { id: dstStock.id },
        data: { quantity: runningDstDec },
      });

      await tx.warehouseTransferItem.update({
        where: { id: item.id },
        data: {
          unitCostBase: unitCostDec,
          totalCost: baseQtyDec.mul(unitCostDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
        },
      });
    }

    const updated = await tx.warehouseTransfer.update({
      where: { id: transfer.id },
      data: { status: 'posted', postedAt: new Date() },
      include: { fromWarehouse: true, toWarehouse: true, items: { include: { product: true } } },
    });
    await recordAuditLog('WarehouseTransfer', 'POST', userId, null, { id: transfer.id, no: transfer.no }, tx);
    return formatTransferDto(updated);
  });
}

export async function reverseTransfer(transferId: number, userId: number, actorName: string) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.warehouseTransfer.updateMany({
      where: { id: transferId, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.warehouseTransfer.findUnique({ where: { id: transferId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'التحويل المخزني غير موجود');
      throw new DomainError(409, 'يمكن عكس التحويلات المخزنية المرحّلة فقط');
    }
    const transfer = await tx.warehouseTransfer.findUnique({
      where: { id: transferId },
      include: { fromWarehouse: true, toWarehouse: true, items: { include: { product: true } } },
    });
    if (!transfer) throw new DomainError(404, 'التحويل المخزني غير موجود');

    const policy = await ensureInventoryPolicy(tx);
    for (const item of transfer.items) {
      const product = item.product;
      const baseQtyDec = dec(item.baseQuantity);
      const srcStock = await ensureStockWithUnits(product.id, transfer.fromWarehouseId, tx);
      const dstStock = await ensureStockWithUnits(product.id, transfer.toWarehouseId, tx);

      const allowNeg = resolveAllowNegative(policy.allowNegativeStock, product.allowNegativeStock);
      assertStockAvailable({
        productName: product.name,
        warehouseName: transfer.toWarehouse.name,
        availableBase: dec(dstStock.quantity),
        requestedBase: baseQtyDec,
        allowNegative: allowNeg,
      });

      const unitCostDec = dec(item.unitCostBase);
      const lineCostDec = dec(item.totalCost);

      const beforeDstDec = dec(dstStock.quantity);
      const afterDstDec = beforeDstDec.sub(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      await tx.productStock.update({ where: { id: dstStock.id }, data: { quantity: afterDstDec } });
      await tx.stockMovement.create({
        data: {
          productId: product.id,
          warehouseId: transfer.toWarehouseId,
          movementType: 'TRANSFER_REVERSE_OUT',
          referenceType: 'WAREHOUSE_TRANSFER_REVERSE',
          referenceId: transfer.id,
          userId,
          branchId: transfer.branchId,
          quantity: baseQtyDec,
          quantityBaseOut: baseQtyDec,
          beforeQtyBase: beforeDstDec,
          afterQtyBase: afterDstDec,
          unitCostBase: unitCostDec,
          totalCost: lineCostDec,
          unitName: item.unitName,
          factor: item.factor,
          isReversal: true,
          note: `عكس تحويل مخزني #${transfer.no}`,
        },
      });

      const beforeSrcDec = dec(srcStock.quantity);
      const afterSrcDec = beforeSrcDec.add(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      await tx.productStock.update({ where: { id: srcStock.id }, data: { quantity: afterSrcDec } });
      await tx.stockMovement.create({
        data: {
          productId: product.id,
          warehouseId: transfer.fromWarehouseId,
          movementType: 'TRANSFER_REVERSE_IN',
          referenceType: 'WAREHOUSE_TRANSFER_REVERSE',
          referenceId: transfer.id,
          userId,
          branchId: transfer.branchId,
          quantity: baseQtyDec,
          quantityBaseIn: baseQtyDec,
          beforeQtyBase: beforeSrcDec,
          afterQtyBase: afterSrcDec,
          unitCostBase: unitCostDec,
          totalCost: lineCostDec,
          unitName: item.unitName,
          factor: item.factor,
          isReversal: true,
          note: `استرداد عكس تحويل #${transfer.no}`,
        },
      });
    }

    const updated = await tx.warehouseTransfer.update({
      where: { id: transfer.id },
      data: { status: 'reversed', reversedAt: new Date() },
      include: { fromWarehouse: true, toWarehouse: true, items: { include: { product: true } } },
    });
    await recordAuditLog('WarehouseTransfer', 'REVERSE', userId, null, { id: transfer.id, no: transfer.no }, tx);
    return formatTransferDto(updated);
  });
}

export async function deleteDraftTransfer(transferId: number, userId: number) {
  const existing = await prisma.warehouseTransfer.findUnique({ where: { id: transferId } });
  if (!existing) throw new DomainError(404, 'التحويل المخزني غير موجود');
  if (existing.status !== 'draft') {
    throw new DomainError(400, 'لا يمكن حذف تحويل مخزني مرحّل أو معكوس');
  }
  await prisma.warehouseTransfer.delete({ where: { id: transferId } });
  await recordAuditLog('WarehouseTransfer', 'DELETE', userId, existing, null).catch(() => {});
}

// ==================== Controlled Adjustments ====================

function formatAdjustmentDto(adj: any) {
  return {
    id: adj.id,
    no: adj.no ?? adj.id,
    date: formatDateIso(adj.date),
    warehouseId: adj.warehouseId,
    warehouseName: adj.warehouse?.name ?? '',
    branchId: adj.branchId,
    status: adj.status,
    adjustmentType: adj.adjustmentType,
    countSessionId: adj.countSessionId,
    journalEntryId: adj.journalEntryId,
    reversalOfId: adj.reversalOfId,
    createdBy: adj.createdBy,
    postedAt: adj.postedAt?.toISOString() ?? null,
    reversedAt: adj.reversedAt?.toISOString() ?? null,
    note: adj.note,
    items: adj.items.map((it: any) => {
      const fDec = dec(it.factor ?? 1);
      const sysDec = dec(it.systemQty ?? 0);
      const actDec = dec(it.actualQty ?? 0);
      const diffDec = dec(it.quantityDifference ?? 0);
      const ucDec = dec(it.unitCost ?? 0);
      const tcDec = dec(it.totalCost ?? 0);
      return {
        id: it.id,
        productId: it.productId,
        productName: it.product?.name ?? '',
        unitName: it.unitName,
        factor: fDec.toNumber(),
        factorDecimal: formatExactDec(fDec),
        systemQty: sysDec.toNumber(),
        systemQtyDecimal: formatExactDec(sysDec),
        actualQty: actDec.toNumber(),
        actualQtyDecimal: formatExactDec(actDec),
        quantityDifference: diffDec.toNumber(),
        quantityDifferenceDecimal: formatExactDec(diffDec),
        unitCost: ucDec.toNumber(),
        unitCostDecimal: formatExactDec(ucDec),
        totalCost: tcDec.toNumber(),
        totalCostDecimal: formatExactDec(tcDec),
        batchId: it.batchId,
        batchNo: it.batchNo,
        expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
        reason: it.reason,
      };
    }),
  };
}

export async function getAdjustmentsDto(
  allowedBranchId: number | null
) {
  const list = await prisma.inventoryAdjustment.findMany({
    where: allowedBranchId != null
      ? {
          OR: [
            { branchId: allowedBranchId },
            {
              branchId: null,
              warehouse: {
                branchId: allowedBranchId,
              },
            },
          ],
        }
      : {},
    include: {
      warehouse: true,
      items: {
        include: {
          product: true,
        },
      },
    },
    orderBy: {
      id: 'desc',
    },
  });

  const visibleList = allowedBranchId == null
    ? list
    : list.filter((adjustment) => {
        const effectiveBranchId =
          resolveConsistentOptionalBranchId([
            adjustment.branchId,
            adjustment.warehouse?.branchId,
          ]);

        return effectiveBranchId === allowedBranchId;
      });

  return visibleList.map(formatAdjustmentDto);
}

export async function saveAdjustmentDraft(
  id: number | null,
  body: {
    date?: string | null;
    warehouseId: number;
    note?: string | null;
    adjustmentType?: string;
    countSessionId?: number | null;
    items: Array<{
      productId: number;
      unitName?: string;
      factor?: number;
      actualQty: number;
      unitCost?: number;
      batchId?: number | null;
      batchNo?: string | null;
      expiryDate?: string | null;
      reason?: string | null;
    }>;
  },
  userId: number,
  actorName: string
) {
  const wh = await requireActiveWarehouse(body.warehouseId);
  const existing = id ? await prisma.inventoryAdjustment.findUnique({ where: { id } }) : null;
  if (id && !existing) throw new DomainError(404, 'التسوية المخزنية غير موجودة');
  if (existing && existing.status !== 'draft') {
    throw new DomainError(400, 'لا يمكن تعديل تسوية مخزنية مرحلة أو معكوسة');
  }

  const dt = body.date ? toUtcDateOnly(body.date) : toUtcDateOnly(new Date());
  const resolvedItems = [];

  for (const it of body.items) {
    const product = await prisma.product.findUnique({ where: { id: it.productId } });
    if (!product) throw new DomainError(404, `الصنف #${it.productId} غير موجود`);
    const actualQtyDec = validateQuantityPrecision(it.actualQty, product.unitPrecision, 'الكمية الفعلية');
    const factorDec = dec(it.factor ?? 1).gt(0) ? dec(it.factor ?? 1) : new Prisma.Decimal(1);
    const stock = await ensureStockWithUnits(product.id, body.warehouseId);
    const sysBaseDec = dec(stock.quantity);
    const actualBaseDec = actualQtyDec.mul(factorDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
    const diffBaseDec = actualBaseDec.sub(sysBaseDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
    const costDec = it.unitCost && it.unitCost > 0
      ? dec(it.unitCost).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
      : await effectiveAvgCostForStockDec(stock);
    resolvedItems.push({
      productId: product.id,
      unitName: it.unitName ?? 'حبة',
      factor: factorDec,
      systemQty: sysBaseDec,
      actualQty: actualBaseDec,
      quantityDifference: diffBaseDec,
      unitCost: costDec,
      totalCost: diffBaseDec.abs().mul(costDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
      batchId: it.batchId ?? null,
      batchNo: it.batchNo ?? null,
      expiryDate: it.expiryDate ? toUtcDateOnly(it.expiryDate) : null,
      reason: it.reason ?? null,
    });
  }

  const adjBranchId = resolveRequiredBranchId([wh.branchId, existing?.branchId]);
  if (id) {
    await prisma.inventoryAdjustmentItem.deleteMany({ where: { adjustmentId: id } });
    const updated = await prisma.inventoryAdjustment.update({
      where: { id },
      data: {
        date: dt,
        warehouseId: body.warehouseId,
        branchId: adjBranchId,
        note: body.note ?? null,
        items: { create: resolvedItems },
      },
      include: { warehouse: true, items: { include: { product: true } } },
    });
    return formatAdjustmentDto(updated);
  }

  const no = await nextSequence('inventory_adjustment');
  const created = await prisma.inventoryAdjustment.create({
    data: {
      no,
      date: dt,
      userId,
      warehouseId: body.warehouseId,
      branchId: adjBranchId,
      status: 'draft',
      adjustmentType: body.adjustmentType ?? 'MANUAL',
      countSessionId: body.countSessionId ?? null,
      createdBy: actorName,
      note: body.note ?? null,
      items: { create: resolvedItems },
    },
    include: { warehouse: true, items: { include: { product: true } } },
  });
  await recordAuditLog('InventoryAdjustment', 'CREATE', userId, null, { id: created.id, no }).catch(() => {});
  return formatAdjustmentDto(created);
}

export async function postAdjustment(adjustmentId: number, userId: number, actorName: string) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.inventoryAdjustment.updateMany({
      where: { id: adjustmentId, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.inventoryAdjustment.findUnique({ where: { id: adjustmentId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'التسوية المخزنية غير موجودة');
      throw new DomainError(409, 'التسوية المخزنية مرحّلة أو قيد المعالجة مسبقاً');
    }
    const adj = await tx.inventoryAdjustment.findUnique({
      where: { id: adjustmentId },
      include: { warehouse: true, items: { include: { product: true } } },
    });
    if (!adj) throw new DomainError(404, 'التسوية المخزنية غير موجودة');

    const wh = await requireActiveWarehouse(adj.warehouseId, tx);
    const effectiveAdjBranchId = resolveRequiredBranchId([adj.branchId, wh.branchId]);
    const period = await requireOpenPeriod(adj.date, tx);
    const policy = await ensureInventoryPolicy(tx);
    const inventoryAccId = await getSystemAccountId(SystemAccountKey.INVENTORY, tx);
    const adjustmentAccId = await getSystemAccountId(SystemAccountKey.ADJUSTMENT, tx);

    let netValueDiff = new Prisma.Decimal(0);

    for (const item of adj.items) {
      const product = item.product;
      const stock = await ensureStockWithUnits(product.id, adj.warehouseId, tx);
      const beforeQtyDec = dec(stock.quantity);
      const actualBaseDec = dec(item.actualQty);
      const diffDec = actualBaseDec.sub(beforeQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const unitCostDec = dec(item.unitCost).gt(0)
        ? dec(item.unitCost).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
        : await effectiveAvgCostForStockDec(stock, tx);

      await tx.inventoryAdjustmentItem.update({
        where: { id: item.id },
        data: {
          systemQty: beforeQtyDec,
          quantityDifference: diffDec,
          unitCost: unitCostDec,
          totalCost: diffDec.abs().mul(unitCostDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
        },
      });

      if (diffDec.abs().lte(new Prisma.Decimal('0.000001'))) continue;

      if (diffDec.lt(0)) {
        const allowNeg = resolveAllowNegative(policy.allowNegativeStock, product.allowNegativeStock);
        assertStockAvailable({
          productName: product.name,
          warehouseName: wh.name,
          availableBase: beforeQtyDec,
          requestedBase: diffDec.abs(),
          allowNegative: allowNeg,
        });
        if (product.trackBatch || product.trackExpiry || item.batchId || item.batchNo) {
          await consumeFromBatches(
            {
              productId: product.id,
              productName: product.name,
              trackBatch: product.trackBatch,
              trackExpiry: product.trackExpiry,
              warehouseId: adj.warehouseId,
              requestedQtyBase: diffDec.abs(),
              preferredBatchId: item.batchId,
              preferredBatchNo: item.batchNo,
            },
            tx
          );
        }
      } else if (item.batchNo?.trim()) {
        await receiveIntoBatch(
          {
            productId: product.id,
            warehouseId: adj.warehouseId,
            batchNo: item.batchNo.trim(),
            expiryDate: item.expiryDate,
            qtyBase: diffDec,
            unitCostBase: unitCostDec,
            sourceType: 'INVENTORY_ADJUSTMENT',
            sourceId: adj.id,
          },
          tx
        );
      }

      const afterQtyDec = beforeQtyDec.add(diffDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      await tx.productStock.update({
        where: { id: stock.id },
        data: { quantity: afterQtyDec },
      });
      const signedValDec = diffDec.mul(unitCostDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      netValueDiff = netValueDiff.add(signedValDec);

      await tx.stockMovement.create({
        data: {
          productId: product.id,
          warehouseId: adj.warehouseId,
          movementType: diffDec.gt(0) ? 'ADJUSTMENT_IN' : 'ADJUSTMENT_OUT',
          referenceType: 'INVENTORY_ADJUSTMENT',
          referenceId: adj.id,
          userId,
          branchId: effectiveAdjBranchId,
          quantity: diffDec.abs(),
          quantityBaseIn: diffDec.gt(0) ? diffDec : new Prisma.Decimal(0),
          quantityBaseOut: diffDec.lt(0) ? diffDec.abs() : new Prisma.Decimal(0),
          beforeQtyBase: beforeQtyDec,
          afterQtyBase: afterQtyDec,
          unitCostBase: unitCostDec,
          totalCost: signedValDec.abs(),
          unitName: item.unitName,
          factor: item.factor,
          batchId: item.batchId,
          batchNo: item.batchNo,
          createdBy: actorName,
          note: `ترحيل تسوية مخزنية #${adj.no ?? adj.id}`,
        },
      });
    }

    let jeId: number | null = null;
    const netValDec = netValueDiff.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (netValDec.abs().gt(new Prisma.Decimal('0.009'))) {
      const absValDec = netValDec.abs();
      const je = await createBalancedJournalEntry(
        {
          date: adj.date,
          description: `تسوية مخزنية #${adj.no ?? adj.id} - ${wh.name}`,
          sourceType: 'INVENTORY_ADJUSTMENT',
          sourceId: adj.id,
          branchId: effectiveAdjBranchId,
          userId,
          createdBy: actorName,
          financialPeriodId: period.id,
          lines:
            netValDec.gt(0)
              ? [
                  { accountId: inventoryAccId, debit: absValDec, credit: 0, note: 'زيادة تسوية جردية' },
                  { accountId: adjustmentAccId, debit: 0, credit: absValDec, note: 'إيراد فروق جرد' },
                ]
              : [
                  { accountId: adjustmentAccId, debit: absValDec, credit: 0, note: 'عجز تسوية جردية' },
                  { accountId: inventoryAccId, debit: 0, credit: absValDec, note: 'تخفيض مخزون بالعجز' },
                ],
        },
        tx
      );
      jeId = je.id;
    }

    const updated = await tx.inventoryAdjustment.update({
      where: { id: adj.id },
      data: { status: 'posted', postedAt: new Date(), journalEntryId: jeId },
      include: { warehouse: true, items: { include: { product: true } } },
    });
    await recordAuditLog('InventoryAdjustment', 'POST', userId, null, { id: adj.id, jeId }, tx);
    return formatAdjustmentDto(updated);
  });
}

export async function reverseAdjustment(adjustmentId: number, userId: number, actorName: string) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.inventoryAdjustment.updateMany({
      where: { id: adjustmentId, status: 'posted' },
      data: { status: 'reversing' },
    });
    if (claimed.count === 0) {
      const exists = await tx.inventoryAdjustment.findUnique({ where: { id: adjustmentId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'التسوية المخزنية غير موجودة');
      throw new DomainError(409, 'يمكن عكس التسويات المخزنية المرحّلة فقط');
    }
    const adj = await tx.inventoryAdjustment.findUnique({
      where: { id: adjustmentId },
      include: { warehouse: true, items: { include: { product: true } } },
    });
    if (!adj) throw new DomainError(404, 'التسوية المخزنية غير موجودة');

    const period = await requireOpenPeriod(new Date(), tx);
    const policy = await ensureInventoryPolicy(tx);
    const inventoryAccId = await getSystemAccountId(SystemAccountKey.INVENTORY, tx);
    const adjustmentAccId = await getSystemAccountId(SystemAccountKey.ADJUSTMENT, tx);

    let netRevVal = new Prisma.Decimal(0);

    for (const item of adj.items) {
      const diffDec = dec(item.quantityDifference);
      if (diffDec.abs().lte(new Prisma.Decimal('0.000001'))) continue;
      const reverseDeltaDec = diffDec.neg();
      const stock = await ensureStockWithUnits(item.productId, adj.warehouseId, tx);
      const beforeQtyDec = dec(stock.quantity);
      if (reverseDeltaDec.lt(0)) {
        const allowNeg = resolveAllowNegative(policy.allowNegativeStock, item.product.allowNegativeStock);
        assertStockAvailable({
          productName: item.product.name,
          warehouseName: adj.warehouse.name,
          availableBase: beforeQtyDec,
          requestedBase: reverseDeltaDec.abs(),
          allowNegative: allowNeg,
        });
      }
      const afterQtyDec = beforeQtyDec.add(reverseDeltaDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      await tx.productStock.update({ where: { id: stock.id }, data: { quantity: afterQtyDec } });
      const valDec = reverseDeltaDec.mul(dec(item.unitCost)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      netRevVal = netRevVal.add(valDec);

      await tx.stockMovement.create({
        data: {
          productId: item.productId,
          warehouseId: adj.warehouseId,
          movementType: reverseDeltaDec.gt(0) ? 'ADJUSTMENT_REVERSE_IN' : 'ADJUSTMENT_REVERSE_OUT',
          referenceType: 'INVENTORY_ADJUSTMENT_REVERSE',
          referenceId: adj.id,
          userId,
          branchId: adj.branchId,
          quantity: reverseDeltaDec.abs(),
          quantityBaseIn: reverseDeltaDec.gt(0) ? reverseDeltaDec : new Prisma.Decimal(0),
          quantityBaseOut: reverseDeltaDec.lt(0) ? reverseDeltaDec.abs() : new Prisma.Decimal(0),
          beforeQtyBase: beforeQtyDec,
          afterQtyBase: afterQtyDec,
          unitCostBase: item.unitCost,
          totalCost: valDec.abs(),
          unitName: item.unitName,
          factor: item.factor,
          isReversal: true,
          note: `عكس تسوية مخزنية #${adj.no ?? adj.id}`,
        },
      });
    }

    const netRevRoundedDec = netRevVal.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (netRevRoundedDec.abs().gt(new Prisma.Decimal('0.009'))) {
      const absValDec = netRevRoundedDec.abs();
      await createBalancedJournalEntry(
        {
          date: new Date(),
          description: `عكس تسوية مخزنية #${adj.no ?? adj.id}`,
          sourceType: 'INVENTORY_ADJUSTMENT_REVERSE',
          sourceId: adj.id,
          branchId: adj.branchId,
          userId,
          createdBy: actorName,
          financialPeriodId: period.id,
          lines:
            netRevRoundedDec.gt(0)
              ? [
                  { accountId: inventoryAccId, debit: absValDec, credit: 0, note: 'عكس عجز تسوية' },
                  { accountId: adjustmentAccId, debit: 0, credit: absValDec, note: 'عكس فروق جرد' },
                ]
              : [
                  { accountId: adjustmentAccId, debit: absValDec, credit: 0, note: 'عكس زيادة تسوية' },
                  { accountId: inventoryAccId, debit: 0, credit: absValDec, note: 'عكس إضافة مخزون' },
                ],
        },
        tx
      );
    }

    const updated = await tx.inventoryAdjustment.update({
      where: { id: adj.id },
      data: { status: 'reversed', reversedAt: new Date() },
      include: { warehouse: true, items: { include: { product: true } } },
    });
    await recordAuditLog('InventoryAdjustment', 'REVERSE', userId, null, { id: adj.id }, tx);
    return formatAdjustmentDto(updated);
  });
}

export async function deleteDraftAdjustment(adjustmentId: number, userId: number) {
  const existing = await prisma.inventoryAdjustment.findUnique({ where: { id: adjustmentId } });
  if (!existing) throw new DomainError(404, 'التسوية المخزنية غير موجودة');
  if (existing.status !== 'draft') {
    throw new DomainError(400, 'لا يمكن حذف تسوية مخزنية مرحّلة أو معكوسة');
  }
  await prisma.inventoryAdjustment.delete({ where: { id: adjustmentId } });
  await recordAuditLog('InventoryAdjustment', 'DELETE', userId, existing, null).catch(() => {});
}

// ==================== Stock Count Sessions ====================

async function formatCountSessionDto(sessionId: number, db: DbClient = prisma) {
  const s = await db.stockCountSession.findUnique({
    where: { id: sessionId },
    include: {
      warehouse: true,
      items: { include: { product: true }, orderBy: { id: 'asc' } },
    },
  });
  if (!s) throw new DomainError(404, 'جلسة الجرد غير موجودة');

  const postMoves =
    s.status === 'posted' || s.status === 'cancelled'
      ? []
      : await db.stockMovement.findMany({
          where: { warehouseId: s.warehouseId, id: { gt: s.lastMovementIdAtSnapshot } },
          select: { productId: true },
        });
  const conflictPids = new Set(postMoves.map((m) => m.productId));

  return {
    id: s.id,
    no: s.no,
    date: formatDateIso(s.date),
    warehouseId: s.warehouseId,
    warehouseName: s.warehouse.name,
    branchId: s.branchId,
    status: s.status,
    snapshotAt: s.snapshotAt.toISOString(),
    lastMovementIdAtSnapshot: s.lastMovementIdAtSnapshot,
    adjustmentId: s.adjustmentId,
    note: s.note,
    createdBy: s.createdBy,
    postedAt: s.postedAt?.toISOString() ?? null,
    hasPostSnapshotMovements: postMoves.length > 0,
    postSnapshotMovementCount: postMoves.length,
    items: s.items.map((it) => {
      const snapDec = dec(it.snapshotQtyBase);
      const cntDec = it.countedQtyBase != null ? dec(it.countedQtyBase) : null;
      const varQtyDec = dec(it.varianceQtyBase);
      const ucDec = dec(it.unitCostBase);
      const varValDec = dec(it.varianceValue);
      return {
        id: it.id,
        productId: it.productId,
        productName: it.product.name,
        barcode: it.product.barcode,
        batchId: it.batchId,
        batchNo: it.batchNo,
        snapshotQtyBase: snapDec.toNumber(),
        snapshotQtyBaseDecimal: formatExactDec(snapDec),
        countedQtyBase: cntDec != null ? cntDec.toNumber() : null,
        countedQtyBaseDecimal: cntDec != null ? formatExactDec(cntDec) : null,
        varianceQtyBase: varQtyDec.toNumber(),
        varianceQtyBaseDecimal: formatExactDec(varQtyDec),
        unitCostBase: ucDec.toNumber(),
        unitCostBaseDecimal: formatExactDec(ucDec),
        varianceValue: varValDec.toNumber(),
        varianceValueDecimal: formatExactDec(varValDec),
        reason: it.reason,
        hasMovementConflict: conflictPids.has(it.productId) || it.hasMovementConflict,
      };
    }),
  };
}

export async function getCountSessionsDto(allowedBranchId: number | null) {
  const list = await prisma.stockCountSession.findMany({
    where: allowedBranchId ? { branchId: allowedBranchId } : {},
    select: { id: true },
    orderBy: { id: 'desc' },
  });
  return Promise.all(list.map((s) => formatCountSessionDto(s.id)));
}

export async function createCountSession(
  warehouseId: number,
  dateStr: string | null | undefined,
  note: string | null | undefined,
  userId: number,
  actorName: string
) {
  const wh = await requireActiveWarehouse(warehouseId);
  const dt = dateStr ? toUtcDateOnly(dateStr) : toUtcDateOnly(new Date());
  const no = await nextSequence('stock_count');
  const maxMov = await prisma.stockMovement.aggregate({
    where: { warehouseId },
    _max: { id: true },
  });
  const stocks = await prisma.productStock.findMany({
    where: { warehouseId },
    include: { product: true },
  });

  const itemCreates = [];
  for (const st of stocks) {
    const avgDec = await effectiveAvgCostForStockDec(st);
    itemCreates.push({
      productId: st.productId,
      snapshotQtyBase: st.quantity,
      unitCostBase: avgDec,
    });
  }

  const created = await prisma.stockCountSession.create({
    data: {
      no,
      date: dt,
      warehouseId,
      branchId: resolveRequiredBranchId([wh.branchId]),
      status: 'draft',
      lastMovementIdAtSnapshot: maxMov._max.id ?? 0,
      note: note ?? null,
      createdBy: actorName,
      items: { create: itemCreates },
    },
  });
  await recordAuditLog('StockCountSession', 'CREATE', userId, null, { id: created.id, no }).catch(() => {});
  return formatCountSessionDto(created.id);
}

export async function updateCountSessionItems(
  sessionId: number,
  updates: Array<{ id?: number; productId: number; countedQtyBase?: number | null; reason?: string | null }>,
  userId: number
) {
  const session = await prisma.stockCountSession.findUnique({
    where: { id: sessionId },
    include: { items: true },
  });
  if (!session) throw new DomainError(404, 'جلسة الجرد غير موجودة');
  if (session.status === 'posted' || session.status === 'cancelled') {
    throw new DomainError(400, 'لا يمكن تعديل جلسة جرد مرحلة أو ملغاة');
  }

  for (const upd of updates) {
    const existingItem =
      (upd.id ? session.items.find((i) => i.id === upd.id) : null) ??
      session.items.find((i) => i.productId === upd.productId);
    if (!existingItem) continue;

    const product = await prisma.product.findUnique({ where: { id: existingItem.productId } });
    const counted = upd.countedQtyBase;
    const countedDec = counted !== null && counted !== undefined
      ? product
        ? validateQuantityPrecision(counted, product.unitPrecision, 'الكمية المعدودة')
        : dec(counted).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP)
      : null;
    const varianceDec = countedDec !== null
      ? countedDec.sub(dec(existingItem.snapshotQtyBase)).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP)
      : new Prisma.Decimal(0);
    const varValDec = varianceDec.mul(dec(existingItem.unitCostBase)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

    await prisma.stockCountItem.update({
      where: { id: existingItem.id },
      data: {
        countedQtyBase: countedDec,
        varianceQtyBase: varianceDec,
        varianceValue: varValDec,
        reason: upd.reason ?? existingItem.reason,
      },
    });
  }

  if (session.status === 'draft') {
    await prisma.stockCountSession.update({
      where: { id: sessionId },
      data: { status: 'in_progress' },
    });
  }
  await recordAuditLog('StockCountSession', 'UPDATE', userId, null, { id: sessionId }).catch(() => {});
  return formatCountSessionDto(sessionId);
}

export async function scanBarcodeInCountSession(
  sessionId: number,
  req: { barcode: string; incrementBy: number; setExactQty?: number | null },
  userId: number
) {
  const session = await prisma.stockCountSession.findUnique({
    where: { id: sessionId },
    include: { items: true },
  });
  if (!session) throw new DomainError(404, 'جلسة الجرد غير موجودة');
  if (session.status === 'posted' || session.status === 'cancelled') {
    throw new DomainError(400, 'الجلسة غير قابلة للمسح لأنها مرحلة أو ملغاة');
  }

  const lookup = await lookupProductByBarcode(req.barcode, null);
  if (!lookup.found || !lookup.product) {
    throw new DomainError(404, `لم يتم العثور على صنف بالباركود (${req.barcode.trim()})`);
  }

  const product = lookup.product;
  let item = session.items.find((i) => i.productId === product.id);
  if (!item) {
    const stock = await ensureStockWithUnits(product.id, session.warehouseId);
    const avgDec = await effectiveAvgCostForStockDec(stock);
    item = await prisma.stockCountItem.create({
      data: {
        sessionId: session.id,
        productId: product.id,
        snapshotQtyBase: stock.quantity,
        unitCostBase: avgDec,
      },
    });
  }

  const currentCountedDec = item.countedQtyBase != null ? dec(item.countedQtyBase) : new Prisma.Decimal(0);
  const rawNewCountedDec = req.setExactQty != null
    ? dec(req.setExactQty).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP)
    : currentCountedDec.add(dec(req.incrementBy)).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
  const newCountedDec = validateQuantityPrecision(rawNewCountedDec, product.unitPrecision, 'الكمية الممسوحة');
  const varianceDec = newCountedDec.sub(dec(item.snapshotQtyBase)).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

  await prisma.stockCountItem.update({
    where: { id: item.id },
    data: {
      countedQtyBase: newCountedDec,
      varianceQtyBase: varianceDec,
      varianceValue: varianceDec.mul(dec(item.unitCostBase)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
    },
  });
  if (session.status === 'draft') {
    await prisma.stockCountSession.update({
      where: { id: sessionId },
      data: { status: 'in_progress' },
    });
  }
  await recordAuditLog('StockCountSession', 'SCAN', userId, null, { id: sessionId, barcode: req.barcode }).catch(() => {});
  return formatCountSessionDto(sessionId);
}

export async function refreshCountSnapshot(sessionId: number, userId: number) {
  const session = await prisma.stockCountSession.findUnique({
    where: { id: sessionId },
    include: { items: true },
  });
  if (!session) throw new DomainError(404, 'جلسة الجرد غير موجودة');
  if (session.status === 'posted' || session.status === 'cancelled') {
    throw new DomainError(400, 'لا يمكن تحديث اللقطة لجلسة مرحلة أو ملغاة');
  }

  const maxMov = await prisma.stockMovement.aggregate({
    where: { warehouseId: session.warehouseId },
    _max: { id: true },
  });

  for (const item of session.items) {
    const stock = await ensureStockWithUnits(item.productId, session.warehouseId);
    const avgDec = await effectiveAvgCostForStockDec(stock);
    const countedDec = item.countedQtyBase != null ? dec(item.countedQtyBase) : null;
    const varianceDec = countedDec != null
      ? countedDec.sub(dec(stock.quantity)).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP)
      : new Prisma.Decimal(0);
    await prisma.stockCountItem.update({
      where: { id: item.id },
      data: {
        snapshotQtyBase: stock.quantity,
        unitCostBase: avgDec,
        varianceQtyBase: varianceDec,
        varianceValue: varianceDec.mul(avgDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP),
        hasMovementConflict: false,
      },
    });
  }

  await prisma.stockCountSession.update({
    where: { id: sessionId },
    data: {
      snapshotAt: new Date(),
      lastMovementIdAtSnapshot: maxMov._max.id ?? 0,
    },
  });
  await recordAuditLog('StockCountSession', 'REFRESH_SNAPSHOT', userId, null, { id: sessionId }).catch(() => {});
  return formatCountSessionDto(sessionId);
}

export async function postCountSession(
  sessionId: number,
  allowConflicts: boolean,
  userId: number,
  actorName: string
) {
  const dto = await formatCountSessionDto(sessionId);
  if (dto.status === 'posted' || dto.status === 'cancelled') {
    throw new DomainError(400, 'الجلسة مرحلة أو ملغاة مسبقاً');
  }
  if (dto.hasPostSnapshotMovements && !allowConflicts) {
    throw new DomainError(
      400,
      `توجد ${dto.postSnapshotMovementCount} حركة مخزنية تمت بعد أخذ لقطة الجرد؛ يرجى تحديث اللقطة أولاً أو تأكيد الترحيل`
    );
  }
  const countedItems = dto.items.filter((i) => i.countedQtyBase !== null);
  if (countedItems.length === 0) {
    throw new DomainError(400, 'يرجى إدخال الكمية الفعلية لصنف واحد على الأقل قبل الترحيل');
  }

  const claim = await prisma.stockCountSession.updateMany({
    where: { id: sessionId, status: { notIn: ['posted', 'cancelled', 'posting'] } },
    data: { status: 'posting' },
  });
  if (claim.count === 0) {
    throw new DomainError(409, 'تم ترحيل جلسة الجرد أو إلغاؤها بالفعل');
  }

  try {
    const adjDraft = await saveAdjustmentDraft(
      null,
      {
        date: dto.date,
        warehouseId: dto.warehouseId,
        adjustmentType: 'COUNT_SESSION',
        countSessionId: sessionId,
        note: `تسوية تلقائية من جلسة الجرد #${dto.no}`,
        items: countedItems.map((i) => ({
          productId: i.productId,
          actualQty: i.countedQtyBase!,
          unitCost: i.unitCostBase,
          batchId: i.batchId,
          batchNo: i.batchNo,
          reason: i.reason ?? `جرد #${dto.no}`,
        })),
      },
      userId,
      actorName
    );

    const postedAdj = await postAdjustment(adjDraft.id, userId, actorName);
    await prisma.stockCountSession.update({
      where: { id: sessionId },
      data: { status: 'posted', adjustmentId: postedAdj.id, postedAt: new Date() },
    });
    return formatCountSessionDto(sessionId);
  } catch (err) {
    await prisma.stockCountSession
      .updateMany({
        where: { id: sessionId, status: 'posting' },
        data: { status: 'draft' },
      })
      .catch(() => {});
    throw err;
  }
}

export async function cancelCountSession(sessionId: number, userId: number) {
  const session = await prisma.stockCountSession.findUnique({ where: { id: sessionId } });
  if (!session) throw new DomainError(404, 'جلسة الجرد غير موجودة');
  if (session.status === 'posted') throw new DomainError(400, 'لا يمكن إلغاء جلسة جرد مرحلة');
  await prisma.stockCountSession.update({ where: { id: sessionId }, data: { status: 'cancelled' } });
  await recordAuditLog('StockCountSession', 'CANCEL', userId, null, { id: sessionId }).catch(() => {});
  return formatCountSessionDto(sessionId);
}

// ==================== Sales & Purchase Returns Posting (Perpetual Inventory Parity) ====================

export async function postSalesReturn(
  returnId: number,
  userId?: number | null,
  actorName?: string | null
) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.salesReturn.updateMany({
      where: { id: returnId, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.salesReturn.findUnique({ where: { id: returnId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'مردود المبيعات غير موجود');
      throw new DomainError(409, 'مردود المبيعات مرحّل أو قيد المعالجة مسبقاً');
    }
    const sr = await tx.salesReturn.findUnique({
      where: { id: returnId },
      include: { items: { include: { product: true } }, customer: true },
    });
    if (!sr) throw new DomainError(404, 'مردود المبيعات غير موجود');

    const wh = await requireActiveWarehouse(sr.warehouseId, tx);
    const refSale = await tx.invoiceSales.findUnique({
      where: { id: sr.saleId },
      select: { id: true, branchId: true, warehouseId: true },
    });
    if (!refSale) throw new DomainError(404, 'فاتورة المبيعات المرجعية غير موجودة');
    const saleWh = await tx.warehouse.findUnique({
      where: { id: refSale.warehouseId },
      select: { branchId: true },
    });
    const effectiveSrBranchId = resolveRequiredBranchId([
      sr.branchId,
      wh.branchId,
      refSale.branchId,
      saleWh?.branchId,
    ]);
    const invDate = sr.date ?? new Date();
    const period = await requireOpenPeriod(invDate, tx);
    const { currency, exchangeRateDec: fxRateDecResolved } = await resolveCurrencyAndRate(
      sr.currencyId ?? 1,
      dec(sr.exchangeRate).gt(0) ? sr.exchangeRate : null,
      tx
    );

    const cashId = await getSystemAccountId(SystemAccountKey.CASH, tx);
    const bankId = await getSystemAccountId(SystemAccountKey.BANK, tx);
    const arId = await getSystemAccountId(SystemAccountKey.AR, tx);
    const salesReturnAccId = await getSystemAccountId(SystemAccountKey.SALES_RETURN, tx);
    const taxOutputId = await getSystemAccountId(SystemAccountKey.TAX_OUTPUT, tx);
    const inventoryId = await getSystemAccountId(SystemAccountKey.INVENTORY, tx);
    const cogsId = await getSystemAccountId(SystemAccountKey.COGS, tx);

    const origSaleMoves = await tx.stockMovement.findMany({
      where: { referenceType: 'INVOICE_SALES', referenceId: sr.saleId, movementType: 'SALE_OUT' },
    });

    let totalRestoredCost = new Prisma.Decimal(0);

    for (const item of sr.items) {
      let factorDec = new Prisma.Decimal(1);
      let unitName = 'حبة';
      if (item.productUnitId) {
        const pu = await tx.productUnit.findUnique({
          where: { id: item.productUnitId },
          include: { unit: true },
        });
        if (pu) {
          factorDec = dec(pu.factor);
          unitName = pu.unit?.name ?? 'حبة';
        }
      }
      const qtyDec = validateQuantityPrecision(dec(item.quantity), item.product.unitPrecision);
      const baseQtyDec = qtyDec.mul(factorDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const stock = await ensureStockWithUnits(item.productId, sr.warehouseId, tx);

      const origMove = origSaleMoves.find((m) => m.productId === item.productId);
      const returnCostUnitDec =
        origMove && dec(origMove.unitCostBase ?? 0).gt(0)
          ? dec(origMove.unitCostBase).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
          : await effectiveAvgCostForStockDec(stock, tx);
      const lineCostDec = returnCostUnitDec.mul(baseQtyDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      totalRestoredCost = totalRestoredCost.add(lineCostDec);

      const beforeQtyDec = dec(stock.quantity);
      const nextAvgDec = computeWacDec(beforeQtyDec, await effectiveAvgCostForStockDec(stock, tx), baseQtyDec, returnCostUnitDec);
      const afterQtyDec = beforeQtyDec.add(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);

      await tx.productStock.update({
        where: { id: stock.id },
        data: { quantity: afterQtyDec, avgCostBase: nextAvgDec },
      });
      await syncBaseCostToUnits(stock.id, nextAvgDec, tx);

      let batchId = item.batchId;
      if (item.batchNo?.trim()) {
        const b = await receiveIntoBatch(
          {
            productId: item.productId,
            warehouseId: sr.warehouseId,
            batchNo: item.batchNo.trim(),
            expiryDate: item.expiryDate,
            qtyBase: baseQtyDec,
            unitCostBase: returnCostUnitDec,
            sourceType: 'SALES_RETURN',
            sourceId: sr.id,
          },
          tx
        );
        batchId = b.id;
      }

      await tx.stockMovement.create({
        data: {
          productId: item.productId,
          warehouseId: sr.warehouseId,
          productUnitId: item.productUnitId,
          movementType: 'RETURN_IN',
          referenceType: 'SALES_RETURN',
          referenceId: sr.id,
          userId: userId ?? null,
          branchId: effectiveSrBranchId,
          quantity: baseQtyDec,
          quantityBaseIn: baseQtyDec,
          beforeQtyBase: beforeQtyDec,
          afterQtyBase: afterQtyDec,
          unitCostBase: returnCostUnitDec,
          totalCost: lineCostDec,
          unitName,
          factor: factorDec,
          batchId,
          batchNo: item.batchNo,
          createdBy: actorName ?? null,
          note: `مردود مبيعات #${sr.invoiceNo ?? sr.id}`,
        },
      });
    }

    const totalCostDec = totalRestoredCost.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const creditAccountId = sr.paymentType === 'cash' ? cashId : sr.paymentType === 'transfer' ? bankId : arId;
    const fxRateDec = dec(sr.exchangeRate).gt(0) && !currency.isDefault ? dec(sr.exchangeRate) : fxRateDecResolved;
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const baseNetDec = toBaseDec(sr.netAmount, fxRateDec, 2);
    const baseTaxDec = toBaseDec(sr.taxAmount, fxRateDec, 2);
    const taxableForeignDec =
      dec(sr.taxableAmount ?? 0).gt(0) || sr.isTaxInclusive
        ? Prisma.Decimal.max(0, dec(sr.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP))
        : Prisma.Decimal.max(0, dec(sr.total).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP));
    let baseSubDec = toBaseDec(taxableForeignDec, fxRateDec, 2);
    const diffDec = baseNetDec.sub(baseSubDec.add(baseTaxDec)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (!diffDec.isZero()) baseSubDec = baseSubDec.add(diffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

    if (sr.paymentType === 'credit') {
      await tx.customer.update({
        where: { id: sr.customerId },
        data: { currentBalance: { decrement: baseNetDec } },
      });
    }

    const lines: any[] = [
      {
        accountId: salesReturnAccId,
        debit: baseSubDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        invoiceNo: sr.invoiceNo,
        note: `مردود مبيعات #${sr.invoiceNo ?? sr.id}`,
      },
      {
        accountId: creditAccountId,
        debit: 0,
        credit: baseNetDec,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        customerId: sr.customerId,
        invoiceNo: sr.invoiceNo,
        note: `تسوية عميل مردود #${sr.invoiceNo ?? sr.id}`,
      },
    ];
    if (baseTaxDec.gt(0)) {
      const groupedTax = new Map<number, Prisma.Decimal>();
      const resolveOutAcc = async (tcId: number | null | undefined) => {
        if (tcId) {
          const tc = await tx.taxConfig.findUnique({ where: { id: tcId } });
          if (tc?.salesAccountId) {
            const acc = await tx.account.findUnique({ where: { id: tc.salesAccountId } });
            if (acc && acc.isActive && acc.isLeaf) return acc.id;
          }
        }
        return taxOutputId;
      };
      if (sr.items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
        for (const it of sr.items) {
          const tAmt = dec(it.taxAmount ?? 0);
          if (tAmt.lte(0)) continue;
          const accId = await resolveOutAcc(it.taxConfigId ?? sr.taxConfigId);
          groupedTax.set(accId, (groupedTax.get(accId) ?? new Prisma.Decimal(0)).add(tAmt.mul(fxRateDec)));
        }
      }
      const roundedTax = new Map<number, Prisma.Decimal>();
      if (groupedTax.size === 0) {
        roundedTax.set(await resolveOutAcc(sr.taxConfigId), baseTaxDec);
      } else {
        let sumG = new Prisma.Decimal(0);
        for (const [accId, raw] of groupedTax.entries()) {
          const rounded = raw.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
          sumG = sumG.add(rounded);
          roundedTax.set(accId, rounded);
        }
        const tDiff = baseTaxDec.sub(sumG).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        if (!tDiff.isZero()) {
          const k = roundedTax.keys().next().value as number;
          roundedTax.set(k, (roundedTax.get(k) ?? new Prisma.Decimal(0)).add(tDiff).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP));
        }
      }
      for (const [accId, amt] of roundedTax.entries()) {
        if (amt.lte(0)) continue;
        lines.push({
          accountId: accId,
          debit: amt,
          credit: 0,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          invoiceNo: sr.invoiceNo,
          note: `عكس ضريبة مبيعات (${sr.taxName || ''})`.trim(),
        });
      }
    }
    if (totalCostDec.gt(0)) {
      lines.push(
        {
          accountId: inventoryId,
          debit: totalCostDec,
          credit: 0,
          invoiceNo: sr.invoiceNo,
          note: 'إعادة تكلفة بضاعة مرتجعة للمخزون',
        },
        {
          accountId: cogsId,
          debit: 0,
          credit: totalCostDec,
          invoiceNo: sr.invoiceNo,
          note: 'تخفيض تكلفة البضاعة المباعة',
        }
      );
    }

    await createBalancedJournalEntry(
      {
        date: invDate,
        description: `ترحيل مردود مبيعات #${sr.invoiceNo ?? sr.id}`,
        sourceType: 'SALES_RETURN',
        sourceId: sr.id,
        branchId: effectiveSrBranchId,
        userId,
        createdBy: actorName ?? undefined,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines,
      },
      tx
    );

    const updated = await tx.salesReturn.update({
      where: { id: sr.id },
      data: { status: 'posted', baseNetAmount: baseNetDec, financialPeriodId: period.id },
      include: { items: true, customer: true, currency: true },
    });
    await recordAuditLog('SalesReturn', 'POST', userId, sr, updated, tx);
    return updated;
  });
}

export async function postPurchaseReturn(
  returnId: number,
  userId?: number | null,
  actorName?: string | null
) {
  return prisma.$transaction(async (tx) => {
    const claimed = await tx.purchaseReturn.updateMany({
      where: { id: returnId, status: 'draft' },
      data: { status: 'posting' },
    });
    if (claimed.count === 0) {
      const exists = await tx.purchaseReturn.findUnique({ where: { id: returnId }, select: { id: true } });
      if (!exists) throw new DomainError(404, 'مردود المشتريات غير موجود');
      throw new DomainError(409, 'مردود المشتريات مرحّل أو قيد المعالجة مسبقاً');
    }
    const pr = await tx.purchaseReturn.findUnique({
      where: { id: returnId },
      include: { items: { include: { product: true } }, supplier: true },
    });
    if (!pr) throw new DomainError(404, 'مردود المشتريات غير موجود');

    const wh = await requireActiveWarehouse(pr.warehouseId, tx);
    const refPurchase = await tx.invoicePurchase.findUnique({
      where: { id: pr.purchaseId },
      select: { id: true, branchId: true, warehouseId: true },
    });
    if (!refPurchase) throw new DomainError(404, 'فاتورة المشتريات المرجعية غير موجودة');
    const purchaseWh = await tx.warehouse.findUnique({
      where: { id: refPurchase.warehouseId },
      select: { branchId: true },
    });
    const effectivePrBranchId = resolveRequiredBranchId([
      pr.branchId,
      wh.branchId,
      refPurchase.branchId,
      purchaseWh?.branchId,
    ]);
    const invDate = pr.date ?? new Date();
    const period = await requireOpenPeriod(invDate, tx);
    const policy = await ensureInventoryPolicy(tx);
    const { currency, exchangeRateDec: fxRateDecResolved } = await resolveCurrencyAndRate(
      pr.currencyId ?? 1,
      dec(pr.exchangeRate).gt(0) ? pr.exchangeRate : null,
      tx
    );

    const cashId = await getSystemAccountId(SystemAccountKey.CASH, tx);
    const bankId = await getSystemAccountId(SystemAccountKey.BANK, tx);
    const apId = await getSystemAccountId(SystemAccountKey.AP, tx);
    const inventoryId = await getSystemAccountId(SystemAccountKey.INVENTORY, tx);
    const purchaseReturnAccId = await getSystemAccountId(SystemAccountKey.PURCHASE_RETURN, tx);
    const taxInputId = await getSystemAccountId(SystemAccountKey.TAX_INPUT, tx);

    let totalCreditInventoryCost = new Prisma.Decimal(0);

    for (const item of pr.items) {
      let factorDec = new Prisma.Decimal(1);
      let unitName = 'حبة';
      if (item.productUnitId) {
        const pu = await tx.productUnit.findUnique({
          where: { id: item.productUnitId },
          include: { unit: true },
        });
        if (pu) {
          factorDec = dec(pu.factor);
          unitName = pu.unit?.name ?? 'حبة';
        }
      }
      const qtyDec = validateQuantityPrecision(dec(item.quantity), item.product.unitPrecision);
      const baseQtyDec = qtyDec.mul(factorDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      const stock = await ensureStockWithUnits(item.productId, pr.warehouseId, tx);

      const allowNeg = resolveAllowNegative(policy.allowNegativeStock, item.product.allowNegativeStock);
      assertStockAvailable({
        productName: item.product.name,
        warehouseName: wh.name,
        availableBase: dec(stock.quantity),
        requestedBase: baseQtyDec,
        allowNegative: allowNeg,
      });

      const chunks = await consumeFromBatches(
        {
          productId: item.productId,
          productName: item.product.name,
          trackBatch: item.product.trackBatch,
          trackExpiry: item.product.trackExpiry,
          warehouseId: pr.warehouseId,
          requestedQtyBase: baseQtyDec,
          preferredBatchId: item.batchId,
          preferredBatchNo: item.batchNo,
        },
        tx
      );

      const wacCostDec = await effectiveAvgCostForStockDec(stock, tx);
      const unitCostDec = wacCostDec.gt(0)
        ? wacCostDec
        : toBaseDec(item.price, fxRateDecResolved, 4).div(factorDec.gt(0) ? factorDec : new Prisma.Decimal(1)).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);

      const beforeQtyDec = dec(stock.quantity);
      const afterQtyDec = beforeQtyDec.sub(baseQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
      await tx.productStock.update({
        where: { id: stock.id },
        data: { quantity: afterQtyDec },
      });

      const effectiveBranchId = effectivePrBranchId;
      const validChunks = chunks.filter((ch) => ch.qtyBase.gt(0));
      if (validChunks.length > 0) {
        let runningQtyDec = beforeQtyDec;
        for (const ch of validChunks) {
          const chQtyDec = ch.qtyBase.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
          const chBeforeQtyDec = runningQtyDec;
          const chAfterQtyDec = chBeforeQtyDec.sub(chQtyDec).toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP);
          const chLineCostDec = unitCostDec.mul(chQtyDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
          totalCreditInventoryCost = totalCreditInventoryCost.add(chLineCostDec);

          await tx.stockMovement.create({
            data: {
              productId: item.productId,
              warehouseId: pr.warehouseId,
              productUnitId: item.productUnitId,
              movementType: 'RETURN_OUT',
              referenceType: 'PURCHASE_RETURN',
              referenceId: pr.id,
              userId: userId ?? null,
              branchId: effectiveBranchId,
              quantity: chQtyDec,
              quantityBaseOut: chQtyDec,
              beforeQtyBase: chBeforeQtyDec,
              afterQtyBase: chAfterQtyDec,
              unitCostBase: unitCostDec,
              totalCost: chLineCostDec,
              unitName,
              factor: factorDec,
              batchId: ch.batchId,
              batchNo: ch.batchNo,
              createdBy: actorName ?? null,
              note: `مردود مشتريات #${pr.invoiceNo ?? pr.id}`,
            },
          });
          runningQtyDec = chAfterQtyDec;
        }
      } else {
        const lineCostDec = unitCostDec.mul(baseQtyDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        totalCreditInventoryCost = totalCreditInventoryCost.add(lineCostDec);

        await tx.stockMovement.create({
          data: {
            productId: item.productId,
            warehouseId: pr.warehouseId,
            productUnitId: item.productUnitId,
            movementType: 'RETURN_OUT',
            referenceType: 'PURCHASE_RETURN',
            referenceId: pr.id,
            userId: userId ?? null,
            branchId: effectiveBranchId,
            quantity: baseQtyDec,
            quantityBaseOut: baseQtyDec,
            beforeQtyBase: beforeQtyDec,
            afterQtyBase: afterQtyDec,
            unitCostBase: unitCostDec,
            totalCost: lineCostDec,
            unitName,
            factor: factorDec,
            batchId: null,
            batchNo: null,
            createdBy: actorName ?? null,
            note: `مردود مشتريات #${pr.invoiceNo ?? pr.id}`,
          },
        });
      }
    }

    const invCostDec = totalCreditInventoryCost.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const debitAccountId = pr.paymentType === 'cash' ? cashId : pr.paymentType === 'transfer' ? bankId : apId;
    const fxRateDec = dec(pr.exchangeRate).gt(0) && !currency.isDefault ? dec(pr.exchangeRate) : fxRateDecResolved;
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    const baseNetDec = toBaseDec(pr.netAmount, fxRateDec, 2);
    const baseTaxDec = toBaseDec(pr.taxAmount, fxRateDec, 2);
    const taxableForeignDec =
      dec(pr.taxableAmount ?? 0).gt(0) || pr.isTaxInclusive
        ? Prisma.Decimal.max(0, dec(pr.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP))
        : Prisma.Decimal.max(0, dec(pr.total).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP));
    let baseSubDec = toBaseDec(taxableForeignDec, fxRateDec, 2);
    const diffDec = baseNetDec.sub(baseSubDec.add(baseTaxDec)).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (!diffDec.isZero()) baseSubDec = baseSubDec.add(diffDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);

    if (pr.paymentType === 'credit') {
      await tx.supplier.update({
        where: { id: pr.supplierId },
        data: { currentBalance: { decrement: baseNetDec } },
      });
    }

    const lines: any[] = [
      {
        accountId: debitAccountId,
        debit: baseNetDec,
        credit: 0,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        supplierId: pr.supplierId,
        invoiceNo: pr.invoiceNo,
        note: `مردود مشتريات #${pr.invoiceNo ?? pr.id}`,
      },
    ];
    if (invCostDec.gt(0)) {
      lines.push({
        accountId: inventoryId,
        debit: 0,
        credit: invCostDec,
        invoiceNo: pr.invoiceNo,
        note: 'تخفيض المخزون بالمتوسط المرجح',
      });
    }
    const varianceDec = baseSubDec.sub(invCostDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    if (varianceDec.gt(new Prisma.Decimal('0.009'))) {
      lines.push({
        accountId: purchaseReturnAccId,
        debit: 0,
        credit: varianceDec,
        invoiceNo: pr.invoiceNo,
        note: 'فارق تكلفة مردود مشتريات',
      });
    } else if (varianceDec.lt(new Prisma.Decimal('-0.009'))) {
      lines.push({
        accountId: purchaseReturnAccId,
        debit: varianceDec.abs(),
        credit: 0,
        invoiceNo: pr.invoiceNo,
        note: 'فارق تكلفة مردود مشتريات',
      });
    }
    if (baseTaxDec.gt(0)) {
      const groupedTax = new Map<number, Prisma.Decimal>();
      const resolveInAcc = async (tcId: number | null | undefined) => {
        if (tcId) {
          const tc = await tx.taxConfig.findUnique({ where: { id: tcId } });
          if (tc?.purchaseAccountId) {
            const acc = await tx.account.findUnique({ where: { id: tc.purchaseAccountId } });
            if (acc && acc.isActive && acc.isLeaf) return acc.id;
          }
        }
        return taxInputId;
      };
      if (pr.items.some((i) => dec(i.taxAmount ?? 0).gt(0))) {
        for (const it of pr.items) {
          const tAmt = dec(it.taxAmount ?? 0);
          if (tAmt.lte(0)) continue;
          const accId = await resolveInAcc(it.taxConfigId ?? pr.taxConfigId);
          groupedTax.set(accId, (groupedTax.get(accId) ?? new Prisma.Decimal(0)).add(tAmt.mul(fxRateDec)));
        }
      }
      const roundedTax = new Map<number, Prisma.Decimal>();
      if (groupedTax.size === 0) {
        roundedTax.set(await resolveInAcc(pr.taxConfigId), baseTaxDec);
      } else {
        let sumG = new Prisma.Decimal(0);
        for (const [accId, raw] of groupedTax.entries()) {
          const rounded = raw.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
          sumG = sumG.add(rounded);
          roundedTax.set(accId, rounded);
        }
        const tDiff = baseTaxDec.sub(sumG).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        if (!tDiff.isZero()) {
          const k = roundedTax.keys().next().value as number;
          roundedTax.set(k, (roundedTax.get(k) ?? new Prisma.Decimal(0)).add(tDiff).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP));
        }
      }
      for (const [accId, amt] of roundedTax.entries()) {
        if (amt.lte(0)) continue;
        lines.push({
          accountId: accId,
          debit: 0,
          credit: amt,
          currencyId: currency.id,
          exchangeRate: fxRateDec,
          invoiceNo: pr.invoiceNo,
          note: `عكس ضريبة مدخلات (${pr.taxName || ''})`.trim(),
        });
      }
    }

    await createBalancedJournalEntry(
      {
        date: invDate,
        description: `ترحيل مردود مشتريات #${pr.invoiceNo ?? pr.id}`,
        sourceType: 'PURCHASE_RETURN',
        sourceId: pr.id,
        branchId: effectivePrBranchId,
        userId,
        createdBy: actorName ?? undefined,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period.id,
        lines,
      },
      tx
    );

    const updated = await tx.purchaseReturn.update({
      where: { id: pr.id },
      data: { status: 'posted', baseNetAmount: baseNetDec, financialPeriodId: period.id },
      include: { items: true, supplier: true, currency: true },
    });
    await recordAuditLog('PurchaseReturn', 'POST', userId, pr, updated, tx);
    return updated;
  });
}

// ==================== Valuation & GL Reconciliation ====================

export async function getInventoryReconciliationReport(allowedBranchId: number | null) {
  const policy = await ensureInventoryPolicy();
  const stocks = await prisma.productStock.findMany({
    where: allowedBranchId ? { warehouse: { branchId: allowedBranchId } } : {},
    include: { product: true, warehouse: true, productUnits: true },
  });
  const moves = await prisma.stockMovement.findMany({
    where: allowedBranchId ? { warehouse: { branchId: allowedBranchId } } : {},
    select: { productId: true, warehouseId: true, quantityBaseIn: true, quantityBaseOut: true },
  });

  const netMoveMap = new Map<string, Prisma.Decimal>();
  for (const m of moves) {
    const key = `${m.productId}:${m.warehouseId}`;
    const prev = netMoveMap.get(key) ?? new Prisma.Decimal(0);
    netMoveMap.set(key, prev.add(dec(m.quantityBaseIn)).sub(dec(m.quantityBaseOut)));
  }

  let totalQty = new Prisma.Decimal(0);
  let totalVal = new Prisma.Decimal(0);
  let negativeCount = 0;
  let discrepancyCount = 0;
  let zeroCostCount = 0;

  const rows = [];
  for (const st of stocks) {
    const base = st.productUnits.find((u) => u.isBaseUnit) ?? st.productUnits[0];
    const avgDec = dec(st.avgCostBase).gt(0)
      ? dec(st.avgCostBase).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP)
      : dec(base?.costPrice ?? 0).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    const qtyDec = dec(st.quantity);
    const valDec = qtyDec.mul(avgDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const moveNetDec = (netMoveMap.get(`${st.productId}:${st.warehouseId}`) ?? new Prisma.Decimal(0)).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    const qtyDiscDec = qtyDec.sub(moveNetDec).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    const isNeg = qtyDec.lt(new Prisma.Decimal('-0.0001'));
    const isZeroCost = qtyDec.gt(new Prisma.Decimal('0.0001')) && avgDec.lte(0);

    if (isNeg) negativeCount++;
    if (qtyDiscDec.abs().gt(new Prisma.Decimal('0.01'))) discrepancyCount++;
    if (isZeroCost) zeroCostCount++;

    totalQty = totalQty.add(qtyDec);
    totalVal = totalVal.add(valDec);

    rows.push({
      productId: st.productId,
      productNo: st.product.no,
      productName: st.product.name,
      warehouseId: st.warehouseId,
      warehouseName: st.warehouse.name,
      quantityBase: qtyDec.toDecimalPlaces(Math.max(0, Math.min(6, st.product.unitPrecision)), Prisma.Decimal.ROUND_HALF_UP).toNumber(),
      avgCostBase: avgDec.toNumber(),
      totalValue: valDec.toNumber(),
      movementNetQty: moveNetDec.toNumber(),
      qtyDiscrepancy: qtyDiscDec.toNumber(),
      isNegative: isNeg,
      isZeroCostWithQty: isZeroCost,
    });
  }

  let inventoryGlBalanceDec = new Prisma.Decimal(0);
  let glCode = '1104';
  const invAccId = await getSystemAccountId(SystemAccountKey.INVENTORY).catch(() => null);
  if (invAccId) {
    const acc = await prisma.account.findUnique({ where: { id: invAccId } });
    if (acc) glCode = acc.code;
    const lines = await prisma.journalLine.findMany({
      where: {
        accountId: invAccId,
        ...(allowedBranchId ? { branchId: allowedBranchId } : {}),
        journalEntry: { status: { in: ['posted', 'reversed'] } },
      },
      select: { debit: true, credit: true },
    });
    inventoryGlBalanceDec = lines
      .reduce((s, l) => s.add(dec(l.debit)).sub(dec(l.credit)), new Prisma.Decimal(0))
      .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  }

  const totalPhysValDec = totalVal.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const glVarianceDec = inventoryGlBalanceDec.sub(totalPhysValDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const totalPhysVal = totalPhysValDec.toNumber();
  const inventoryGlBalance = inventoryGlBalanceDec.toNumber();
  const glVariance = glVarianceDec.toNumber();
  const expiredActiveBatchCount = (await getExpiryAlertsDto(allowedBranchId)).expiredCount;

  const alerts: string[] = [];
  if (negativeCount > 0) alerts.push(`توجد أرصدة تاريخية/حالية سالبة لعدد ${negativeCount} سجل مخزني`);
  if (discrepancyCount > 0) alerts.push(`يوجد تفاوت بين الرصيد الفعلي وصافي سجل الحركات في ${discrepancyCount} سجل`);
  if (zeroCostCount > 0) alerts.push(`توجد كميات موجبة بتكلفة متوسط مرجح صفرية في ${zeroCostCount} سجل`);
  if (expiredActiveBatchCount > 0) alerts.push(`توجد ${expiredActiveBatchCount} تشغيلة منتهية الصلاحية ما زال بها رصيد متبقٍ`);
  if (glVarianceDec.abs().gt(new Prisma.Decimal('0.05'))) alerts.push(`فارق بين رصيد حساب المخزون (${glCode}) والتقييم الفعلي بمقدار ${glVariance}`);

  return {
    costingMethod: policy.costingMethod,
    totalPhysicalQuantity: totalQty.toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    totalPhysicalValuation: totalPhysVal,
    inventoryGlAccountCode: glCode,
    inventoryGlBalance,
    glValuationVariance: glVariance,
    isGlReconciled: glVarianceDec.abs().lte(new Prisma.Decimal('0.05')),
    negativeStockCount: negativeCount,
    movementDiscrepancyCount: discrepancyCount,
    zeroCostIssueCount: zeroCostCount,
    expiredActiveBatchCount,
    rows,
    alerts,
  };
}
