import { formatDateIso, roundMoney } from '../services/accountingService';

export function num(v: unknown, fallback = 0): number {
  if (v === null || v === undefined) return fallback;
  if (typeof v === 'number') return Number.isFinite(v) ? v : fallback;
  if (typeof (v as any).toNumber === 'function') {
    const n = (v as any).toNumber();
    return Number.isFinite(n) ? n : fallback;
  }
  const parsed = Number(v);
  return Number.isFinite(parsed) ? parsed : fallback;
}

export function mapCurrencyDto(c: any) {
  return {
    id: c.id,
    no: c.no ?? c.id,
    code: c.code,
    name: c.name,
    symbol: c.symbol ?? c.code,
    decimalPlaces: c.decimal ?? 2,
    exchangeRate: num(c.exchangeRate, 1),
    isDefault: Boolean(c.isDefault),
  };
}

export function mapCustomerDto(c: any) {
  return {
    id: c.id,
    no: c.no ?? c.id,
    name: c.name,
    email: c.email ?? null,
    phone: c.phone ?? null,
    address: c.address ?? null,
    taxNumber: c.taxNumber ?? null,
    commercialReg: c.commercialReg ?? null,
    customerType: c.customerType ?? null,
    isActive: Boolean(c.isActive),
    openingBalance: roundMoney(num(c.openingBalance, 0)),
    balanceType: c.balanceType ?? 'debit',
    currentBalance: roundMoney(num(c.currentBalance, 0)),
    isTaxExempt: Boolean(c.isTaxExempt),
    taxExemptionReason: c.taxExemptionReason ?? null,
  };
}

export function mapSupplierDto(s: any) {
  return {
    id: s.id,
    no: s.no ?? s.id,
    name: s.name,
    email: s.email ?? null,
    phone: s.phone ?? null,
    address: s.address ?? null,
    commercialReg: s.commercialReg ?? null,
    supplierType: s.supplierType ?? null,
    isActive: Boolean(s.isActive),
    openingBalance: roundMoney(num(s.openingBalance, 0)),
    balanceType: s.balanceType ?? 'credit',
    currentBalance: roundMoney(num(s.currentBalance, 0)),
    isTaxExempt: Boolean(s.isTaxExempt),
    taxExemptionReason: s.taxExemptionReason ?? null,
  };
}

export function mapProductDto(p: any) {
  const stocks: any[] = p.productStock ?? [];
  const primaryStock = stocks[0] ?? null;
  const totalQtyAllWarehouses = roundMoney(
    stocks.reduce((sum, st) => sum + num(st.quantity, 0), 0),
    p.unitPrecision ?? 2
  );
  const units = (primaryStock?.productUnits ?? []).map((u: any) => ({
    id: u.id,
    productStockId: u.productStockId,
    unitId: u.unitId,
    unitName: u.unit?.name ?? '',
    isBaseUnit: Boolean(u.isBaseUnit),
    factor: num(u.factor, 1),
    salePrice: roundMoney(num(u.salePrice, 0)),
    purchasePrice: roundMoney(num(u.purchasePrice, 0)),
    costPrice: roundMoney(num(u.costPrice, 0), 4),
  }));
  const batches: any[] = p.batches ?? [];
  const activeBatches = batches.filter(
    (b) => b.status === 'ACTIVE' && num(b.remainingQtyBase, 0) > 0.000001
  );
  const earliestExpiry = activeBatches
    .map((b) => (b.expiryDate ? formatDateIso(b.expiryDate) : null))
    .filter((d): d is string => Boolean(d))
    .sort()[0] ?? null;

  const warehouseStocks = stocks.map((st) => {
    const qty = roundMoney(num(st.quantity, 0), p.unitPrecision ?? 2);
    const avg = roundMoney(num(st.avgCostBase, 0), 4);
    const stBatches = activeBatches.filter((b) => b.warehouseId === st.warehouseId);
    return {
      productStockId: st.id,
      warehouseId: st.warehouseId,
      warehouseCode: st.warehouse?.code ?? `WH-${String(st.warehouseId).padStart(3, '0')}`,
      warehouseName: st.warehouse?.name ?? '',
      isWarehouseActive: st.warehouse?.isActive ?? true,
      quantity: qty,
      avgCostBase: avg,
      valuation: roundMoney(qty * avg, 2),
      activeBatchesCount: stBatches.length,
    };
  });

  return {
    id: p.id,
    no: p.no,
    name: p.name,
    barcode: p.barcode ?? null,
    categoryId: p.categoryId,
    categoryName: p.category?.name ?? '',
    warehouseId: primaryStock?.warehouseId ?? 1,
    warehouseName: primaryStock?.warehouse?.name ?? '',
    productStockId: primaryStock?.id ?? 0,
    currentQuantity: roundMoney(num(primaryStock?.quantity, 0), p.unitPrecision ?? 2),
    totalQuantityAllWarehouses: totalQtyAllWarehouses,
    avgCostBase: roundMoney(num(primaryStock?.avgCostBase, 0), 4),
    unitPrecision: p.unitPrecision ?? 2,
    trackBatch: Boolean(p.trackBatch),
    trackExpiry: Boolean(p.trackExpiry),
    allowNegativeStock: p.allowNegativeStock ?? null,
    minStockLevel: num(p.minStockLevel, 5),
    isStopped: Boolean(p.isStopped),
    expiryDate: p.expiryDate ? formatDateIso(p.expiryDate) : null,
    notes: p.notes ?? null,
    units,
    warehouseStocks,
    activeBatchesCount: activeBatches.length,
    earliestExpiryDate: earliestExpiry,
    taxConfigId: p.taxConfigId ?? null,
    isTaxExempt: Boolean(p.isTaxExempt),
  };
}

export function mapSalesInvoiceDto(inv: any) {
  const netAmount = roundMoney(num(inv.netAmount, 0));
  const paidAmount = roundMoney(num(inv.paidAmount, 0));
  const remainingAmount =
    inv.paymentType === 'credit'
      ? Math.max(0, roundMoney(netAmount - paidAmount))
      : 0;
  return {
    id: inv.id,
    no: inv.no ?? inv.id,
    date: formatDateIso(inv.date ?? new Date()),
    paymentType: inv.paymentType ?? 'cash',
    status: inv.status ?? 'draft',
    customerId: inv.customerId ?? null,
    customerName: inv.customer?.name ?? 'عميل نقدي',
    warehouseId: inv.warehouseId ?? 1,
    currencyId: inv.currencyId ?? 1,
    currencyCode: inv.currency?.code ?? 'SAR',
    exchangeRate: num(inv.exchangeRate, 1),
    totalAmount: roundMoney(num(inv.totalAmount, 0)),
    discountTotal: roundMoney(num(inv.discountTotal, 0)),
    taxAmount: roundMoney(num(inv.taxAmount, 0)),
    netAmount,
    baseNetAmount: roundMoney(num(inv.baseNetAmount, 0)),
    paidAmount,
    remainingAmount,
    financialPeriodId: inv.financialPeriodId ?? null,
    note: inv.note ?? null,
    branchId: inv.branchId ?? null,
    taxConfigId: inv.taxConfigId ?? null,
    taxCode: inv.taxCode ?? 'VAT15',
    taxName: inv.taxName ?? null,
    taxRate: num(inv.taxRate, 0.15),
    taxType: inv.taxType ?? 'VAT',
    taxCalculationMode: inv.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(inv.isTaxInclusive),
    isTaxExempt: Boolean(inv.isTaxExempt),
    taxableAmount: roundMoney(num(inv.taxableAmount, 0)),
    items: (inv.items ?? []).map((it: any) => ({
      id: it.id,
      productStockId: it.productStockId,
      productId: it.productStock?.productId ?? it.productId ?? 0,
      productUnitId: null,
      productName: it.productStock?.product?.name ?? '',
      unitName: it.unitName ?? 'حبة',
      factor: num(it.factor, 1),
      quantity: num(it.quantity, 0),
      price: roundMoney(num(it.price, 0)),
      discount: roundMoney(num(it.discount, 0)),
      batchId: it.batchId ?? null,
      batchNo: it.batchNo ?? null,
      manufacturingDate: null,
      expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
      taxConfigId: it.taxConfigId ?? null,
      taxCode: it.taxCode ?? 'VAT15',
      taxRate: num(it.taxRate, 0.15),
      taxType: it.taxType ?? 'VAT',
      isTaxInclusive: Boolean(it.isTaxInclusive),
      isTaxExempt: Boolean(it.isTaxExempt),
      taxableAmount: roundMoney(num(it.taxableAmount, 0)),
      taxAmount: roundMoney(num(it.taxAmount, 0)),
    })),
  };
}

export function mapPurchaseInvoiceDto(inv: any) {
  const netAmount = roundMoney(num(inv.netAmount, 0));
  const paidAmount = roundMoney(num(inv.paidAmount, 0));
  const paymentType = inv.paymentType ?? 'cash';
  const remainingAmount =
    paymentType === 'credit' ? Math.max(0, roundMoney(netAmount - paidAmount)) : 0;
  return {
    id: inv.id,
    invoiceNo: inv.invoiceNo ?? inv.id,
    date: formatDateIso(inv.date ?? new Date()),
    supplierId: inv.supplierId,
    supplierName: inv.supplier?.name ?? '',
    warehouseId: inv.warehouseId,
    currencyId: inv.currencyId ?? 1,
    currencyCode: inv.currency?.code ?? 'SAR',
    exchangeRate: num(inv.exchangeRate, 1),
    paymentType,
    status: inv.status ?? 'draft',
    totalAmount: roundMoney(num(inv.totalAmount, 0)),
    discountTotal: roundMoney(num(inv.discountTotal, 0)),
    taxAmount: roundMoney(num(inv.taxAmount, 0)),
    netAmount,
    baseNetAmount: roundMoney(num(inv.baseNetAmount, 0)),
    paidAmount,
    remainingAmount,
    financialPeriodId: inv.financialPeriodId ?? null,
    note: inv.note ?? null,
    branchId: inv.branchId ?? null,
    taxConfigId: inv.taxConfigId ?? null,
    taxCode: inv.taxCode ?? 'VAT15',
    taxName: inv.taxName ?? null,
    taxRate: num(inv.taxRate, 0.15),
    taxType: inv.taxType ?? 'VAT',
    taxCalculationMode: inv.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(inv.isTaxInclusive),
    isTaxExempt: Boolean(inv.isTaxExempt),
    taxableAmount: roundMoney(num(inv.taxableAmount, 0)),
    items: (inv.items ?? []).map((it: any) => ({
      id: it.id,
      productStockId: 0,
      productId: it.productId,
      productUnitId: it.productUnitId ?? null,
      productName: it.product?.name ?? '',
      unitName: it.unit?.name ?? it.productUnit?.unit?.name ?? 'حبة',
      factor: num(it.productUnit?.factor, 1),
      quantity: num(it.quantity, 0),
      price: roundMoney(num(it.price, 0)),
      discount: roundMoney(num(it.discount, 0)),
      batchId: null,
      batchNo: it.batchNo ?? null,
      manufacturingDate: it.manufacturingDate ? formatDateIso(it.manufacturingDate) : null,
      expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
      taxConfigId: it.taxConfigId ?? null,
      taxCode: it.taxCode ?? 'VAT15',
      taxRate: num(it.taxRate, 0.15),
      taxType: it.taxType ?? 'VAT',
      isTaxInclusive: Boolean(it.isTaxInclusive),
      isTaxExempt: Boolean(it.isTaxExempt),
      taxableAmount: roundMoney(num(it.taxableAmount, 0)),
      taxAmount: roundMoney(num(it.taxAmount, 0)),
    })),
  };
}

export function mapSalesReturnDto(ret: any) {
  return {
    id: ret.id,
    invoiceNo: ret.invoiceNo ?? ret.id,
    date: formatDateIso(ret.date ?? new Date()),
    saleId: ret.saleId,
    referenceInvoiceNo: ret.invoiceSales?.no ?? ret.saleId,
    customerId: ret.customerId,
    customerName: ret.customer?.name ?? '',
    warehouseId: ret.warehouseId,
    currencyId: ret.currencyId ?? 1,
    currencyCode: ret.currency?.code ?? 'SAR',
    exchangeRate: num(ret.exchangeRate, 1),
    paymentType: ret.paymentType ?? 'cash',
    status: ret.status ?? 'draft',
    totalAmount: roundMoney(num(ret.total, 0)),
    taxAmount: roundMoney(num(ret.taxAmount, 0)),
    netAmount: roundMoney(num(ret.netAmount, 0)),
    baseNetAmount: roundMoney(num(ret.baseNetAmount, 0)),
    financialPeriodId: ret.financialPeriodId ?? null,
    note: ret.note ?? null,
    taxConfigId: ret.taxConfigId ?? null,
    taxCode: ret.taxCode ?? 'VAT15',
    taxName: ret.taxName ?? null,
    taxRate: num(ret.taxRate, 0.15),
    taxType: ret.taxType ?? 'VAT',
    taxCalculationMode: ret.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(ret.isTaxInclusive),
    isTaxExempt: Boolean(ret.isTaxExempt),
    taxableAmount: roundMoney(num(ret.taxableAmount, 0)),
    items: (ret.items ?? []).map((it: any) => ({
      id: it.id,
      productStockId: 0,
      productId: it.productId,
      productUnitId: it.productUnitId ?? null,
      productName: it.product?.name ?? '',
      unitName: it.productUnit?.unit?.name ?? 'حبة',
      factor: num(it.productUnit?.factor, 1),
      quantity: num(it.quantity, 0),
      price: roundMoney(num(it.price, 0)),
      discount: 0,
      batchId: it.batchId ?? null,
      batchNo: it.batchNo ?? null,
      manufacturingDate: null,
      expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
      taxConfigId: it.taxConfigId ?? null,
      taxCode: it.taxCode ?? 'VAT15',
      taxRate: num(it.taxRate, 0.15),
      taxType: it.taxType ?? 'VAT',
      isTaxInclusive: Boolean(it.isTaxInclusive),
      isTaxExempt: Boolean(it.isTaxExempt),
      taxableAmount: roundMoney(num(it.taxableAmount, 0)),
      taxAmount: roundMoney(num(it.taxAmount, 0)),
    })),
  };
}

export function mapPurchaseReturnDto(ret: any) {
  return {
    id: ret.id,
    invoiceNo: ret.invoiceNo ?? ret.id,
    date: formatDateIso(ret.date ?? new Date()),
    purchaseId: ret.purchaseId,
    referenceInvoiceNo: ret.invoicePurchase?.invoiceNo ?? ret.purchaseId,
    supplierId: ret.supplierId,
    supplierName: ret.supplier?.name ?? '',
    warehouseId: ret.warehouseId,
    currencyId: ret.currencyId ?? 1,
    currencyCode: ret.currency?.code ?? 'SAR',
    exchangeRate: num(ret.exchangeRate, 1),
    paymentType: ret.paymentType ?? 'cash',
    status: ret.status ?? 'draft',
    totalAmount: roundMoney(num(ret.total, 0)),
    taxAmount: roundMoney(num(ret.taxAmount, 0)),
    netAmount: roundMoney(num(ret.netAmount, 0)),
    baseNetAmount: roundMoney(num(ret.baseNetAmount, 0)),
    financialPeriodId: ret.financialPeriodId ?? null,
    note: ret.note ?? null,
    taxConfigId: ret.taxConfigId ?? null,
    taxCode: ret.taxCode ?? 'VAT15',
    taxName: ret.taxName ?? null,
    taxRate: num(ret.taxRate, 0.15),
    taxType: ret.taxType ?? 'VAT',
    taxCalculationMode: ret.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(ret.isTaxInclusive),
    isTaxExempt: Boolean(ret.isTaxExempt),
    taxableAmount: roundMoney(num(ret.taxableAmount, 0)),
    items: (ret.items ?? []).map((it: any) => ({
      id: it.id,
      productStockId: 0,
      productId: it.productId,
      productUnitId: it.productUnitId ?? null,
      productName: it.product?.name ?? '',
      unitName: it.productUnit?.unit?.name ?? 'حبة',
      factor: num(it.productUnit?.factor, 1),
      quantity: num(it.quantity, 0),
      price: roundMoney(num(it.price, 0)),
      discount: 0,
      batchId: it.batchId ?? null,
      batchNo: it.batchNo ?? null,
      manufacturingDate: null,
      expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
      taxConfigId: it.taxConfigId ?? null,
      taxCode: it.taxCode ?? 'VAT15',
      taxRate: num(it.taxRate, 0.15),
      taxType: it.taxType ?? 'VAT',
      isTaxInclusive: Boolean(it.isTaxInclusive),
      isTaxExempt: Boolean(it.isTaxExempt),
      taxableAmount: roundMoney(num(it.taxableAmount, 0)),
      taxAmount: roundMoney(num(it.taxAmount, 0)),
    })),
  };
}

export function mapAuditLogDto(a: any) {
  const userName = a.user?.username ?? a.user?.name ?? 'النظام';
  let summary = `${a.action} على ${a.tableName}`;
  if (a.newData && typeof a.newData === 'object') {
    const d = a.newData as Record<string, unknown>;
    const tag = d.no ?? d.entryNo ?? d.invoiceNo ?? d.username ?? d.name ?? d.id ?? '';
    if (tag) summary = `${a.action} (${a.tableName} #${String(tag)})`;
  }
  return {
    id: a.id,
    tableName: a.tableName,
    action: a.action,
    userName,
    summary,
    createdAt: a.createdAt instanceof Date ? a.createdAt.toISOString() : String(a.createdAt),
  };
}
