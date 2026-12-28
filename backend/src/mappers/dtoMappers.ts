import { Prisma } from '@prisma/client';
import { dec, formatDateIso, roundMoney } from '../services/accountingService';
import { formatExactDec } from '../services/branchResolution';
import { computeInvoiceBalanceDec } from '../services/invoiceBalanceService';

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

function clampScale(raw: unknown, fallback = 2): number {
  if (raw === null || raw === undefined) return fallback;
  if (typeof raw === 'string' && raw.trim() === '') return fallback;
  const n = Number(raw);
  if (!Number.isFinite(n)) return fallback;
  return Math.max(0, Math.min(6, Math.trunc(n)));
}

function fmtScale(v: unknown, scale: number, fallback = 0): string {
  const d = v === null || v === undefined ? dec(fallback) : dec(v as any);
  return d.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP).toFixed(scale);
}

const DB_2DP_ROUNDING_TOL = new Prisma.Decimal('0.0051');

function computeLineDecimalsAtScale(it: any, scale: number) {
  const qDec = dec(it.quantity ?? 0);
  const pDec = dec(it.price ?? 0);
  const dDec = dec(it.discount ?? 0);
  const grossRaw = qDec.mul(pDec);
  const netAfterDiscRaw = Prisma.Decimal.max(0, grossRaw.sub(dDec));
  const trDec = it.taxRate !== undefined && it.taxRate !== null ? dec(it.taxRate) : dec('0.15');
  const taxType = String(it.taxType ?? 'VAT').toUpperCase();
  const isIncl = Boolean(it.isTaxInclusive);
  const isEx = Boolean(it.isTaxExempt);
  const effRate = isEx || taxType === 'EXEMPT' || taxType === 'ZERO_RATED' ? new Prisma.Decimal(0) : trDec;

  let taxable: Prisma.Decimal;
  let tax: Prisma.Decimal;
  let net: Prisma.Decimal;
  if (effRate.lte(0)) {
    taxable = netAfterDiscRaw.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    tax = new Prisma.Decimal(0);
    net = taxable;
  } else if (isIncl) {
    net = netAfterDiscRaw.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    taxable = net.div(new Prisma.Decimal(1).add(effRate)).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    tax = net.sub(taxable).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  } else {
    taxable = netAfterDiscRaw.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    tax = taxable.mul(effRate).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    net = taxable.add(tax).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  }
  return {
    gross: grossRaw.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP),
    disc: dDec.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP),
    taxable,
    tax,
    net,
  };
}

function recoverHighScaleInvoice(inv: any, scale: number, hasItemDiscount = true) {
  const items: any[] = Array.isArray(inv.items) ? inv.items : [];
  if (scale <= 2 || items.length === 0) return null;

  let sumGross = new Prisma.Decimal(0);
  let sumDisc = new Prisma.Decimal(0);
  let sumTaxable = new Prisma.Decimal(0);
  let sumTax = new Prisma.Decimal(0);
  let sumNet = new Prisma.Decimal(0);
  const recoveredItems: Array<{ taxable: Prisma.Decimal; tax: Prisma.Decimal; matched: boolean }> = [];
  let allItemsMatched = true;

  for (const it of items) {
    const comp = computeLineDecimalsAtScale(
      hasItemDiscount ? it : { ...it, discount: 0 },
      scale
    );
    const storedTa = dec(it.taxableAmount ?? 0);
    const storedTx = dec(it.taxAmount ?? 0);
    const taMatched = storedTa.sub(comp.taxable.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(DB_2DP_ROUNDING_TOL);
    const txMatched = storedTx.sub(comp.tax.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(DB_2DP_ROUNDING_TOL);
    const matched = taMatched && txMatched;
    if (!matched) allItemsMatched = false;

    const effTa = matched ? comp.taxable : storedTa.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    const effTx = matched ? comp.tax : storedTx.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    recoveredItems.push({ taxable: effTa, tax: effTx, matched });

    sumGross = sumGross.add(comp.gross).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    sumDisc = sumDisc.add(comp.disc).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    sumTaxable = sumTaxable.add(effTa).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    sumTax = sumTax.add(effTx).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
    sumNet = sumNet.add(matched ? comp.net : effTa.add(effTx)).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  }

  const headerTol = DB_2DP_ROUNDING_TOL.mul(items.length).add(new Prisma.Decimal('0.005'));
  const storedTaxable = dec(inv.taxableAmount ?? 0);
  const storedTax = dec(inv.taxAmount ?? 0);
  const storedNet = dec(inv.netAmount ?? 0);
  const headerMatches =
    allItemsMatched &&
    storedTaxable.sub(sumTaxable.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(headerTol) &&
    storedTax.sub(sumTax.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(headerTol) &&
    storedNet.sub(sumNet.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP)).abs().lte(headerTol);

  return {
    headerMatches,
    totalAmount: sumGross,
    discountTotal: sumDisc,
    taxableAmount: sumTaxable,
    taxAmount: sumTax,
    netAmount: sumNet,
    items: recoveredItems,
  };
}

export function mapCurrencyDto(c: any) {
  const rateDec = dec(c.exchangeRate ?? 1);
  const decimalScale = clampScale(c.decimal ?? c.decimalPlaces, 2);
  return {
    id: c.id,
    no: c.no ?? c.id,
    code: c.code,
    name: c.name,
    symbol: c.symbol ?? c.code,
    decimal: decimalScale,
    decimalPlaces: decimalScale,
    exchangeRate: rateDec.toDecimalPlaces(6, Prisma.Decimal.ROUND_HALF_UP).toNumber(),
    exchangeRateDecimal: formatExactDec(rateDec),
    isDefault: Boolean(c.isDefault),
  };
}

export function mapCustomerDto(c: any) {
  const openDec = dec(c.openingBalance ?? 0);
  const curDec = dec(c.currentBalance ?? 0);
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
    openingBalance: roundMoney(openDec),
    openingBalanceDecimal: formatExactDec(openDec),
    balanceType: c.balanceType ?? 'debit',
    currentBalance: roundMoney(curDec),
    currentBalanceDecimal: formatExactDec(curDec),
    isTaxExempt: Boolean(c.isTaxExempt),
    taxExemptionReason: c.taxExemptionReason ?? null,
  };
}

export function mapSupplierDto(s: any) {
  const openDec = dec(s.openingBalance ?? 0);
  const curDec = dec(s.currentBalance ?? 0);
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
    openingBalance: roundMoney(openDec),
    openingBalanceDecimal: formatExactDec(openDec),
    balanceType: s.balanceType ?? 'credit',
    currentBalance: roundMoney(curDec),
    currentBalanceDecimal: formatExactDec(curDec),
    isTaxExempt: Boolean(s.isTaxExempt),
    taxExemptionReason: s.taxExemptionReason ?? null,
  };
}

export function mapProductDto(p: any) {
  const stocks: any[] = p.productStock ?? [];
  const primaryStock = stocks[0] ?? null;
  const qtyScale = clampScale(p.unitPrecision, 2);
  const totalQtyDec = stocks.reduce((sum, st) => sum.add(dec(st.quantity ?? 0)), new Prisma.Decimal(0));
  const totalQtyAllWarehouses = roundMoney(totalQtyDec, qtyScale);
  const units = (primaryStock?.productUnits ?? []).map((u: any) => {
    const factorDec = dec(u.factor ?? 1);
    const saleDec = dec(u.salePrice ?? 0);
    const purchDec = dec(u.purchasePrice ?? 0);
    const costDec = dec(u.costPrice ?? 0);
    return {
      id: u.id,
      productStockId: u.productStockId,
      unitId: u.unitId,
      unitName: u.unit?.name ?? '',
      isBaseUnit: Boolean(u.isBaseUnit),
      factor: factorDec.toNumber(),
      factorDecimal: formatExactDec(factorDec),
      salePrice: roundMoney(saleDec),
      salePriceDecimal: formatExactDec(saleDec),
      purchasePrice: roundMoney(purchDec),
      purchasePriceDecimal: formatExactDec(purchDec),
      costPrice: roundMoney(costDec, 4),
      costPriceDecimal: formatExactDec(costDec),
    };
  });
  const batches: any[] = p.batches ?? [];
  const activeBatches = batches.filter(
    (b) => b.status === 'ACTIVE' && dec(b.remainingQtyBase ?? 0).gt(new Prisma.Decimal('0.000001'))
  );
  const earliestExpiry = activeBatches
    .map((b) => (b.expiryDate ? formatDateIso(b.expiryDate) : null))
    .filter((d): d is string => Boolean(d))
    .sort()[0] ?? null;

  const warehouseStocks = stocks.map((st) => {
    const qtyDec = dec(st.quantity ?? 0).toDecimalPlaces(qtyScale, Prisma.Decimal.ROUND_HALF_UP);
    const avgDec = dec(st.avgCostBase ?? 0).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
    const valDec = qtyDec.mul(avgDec).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const stBatches = activeBatches.filter((b) => b.warehouseId === st.warehouseId);
    return {
      productStockId: st.id,
      warehouseId: st.warehouseId,
      warehouseCode: st.warehouse?.code ?? `WH-${String(st.warehouseId).padStart(3, '0')}`,
      warehouseName: st.warehouse?.name ?? '',
      isWarehouseActive: st.warehouse?.isActive ?? true,
      quantity: qtyDec.toNumber(),
      quantityDecimal: formatExactDec(qtyDec),
      avgCostBase: avgDec.toNumber(),
      avgCostBaseDecimal: formatExactDec(avgDec),
      valuation: valDec.toNumber(),
      valuationDecimal: formatExactDec(valDec),
      activeBatchesCount: stBatches.length,
    };
  });

  const curQtyDec = dec(primaryStock?.quantity ?? 0).toDecimalPlaces(qtyScale, Prisma.Decimal.ROUND_HALF_UP);
  const avgCostDec = dec(primaryStock?.avgCostBase ?? 0).toDecimalPlaces(4, Prisma.Decimal.ROUND_HALF_UP);
  const minStockDec = dec(p.minStockLevel ?? 5);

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
    currentQuantity: curQtyDec.toNumber(),
    currentQuantityDecimal: formatExactDec(curQtyDec),
    totalQuantityAllWarehouses: totalQtyAllWarehouses,
    totalQuantityAllWarehousesDecimal: formatExactDec(totalQtyDec),
    avgCostBase: avgCostDec.toNumber(),
    avgCostBaseDecimal: formatExactDec(avgCostDec),
    unitPrecision: qtyScale,
    trackBatch: Boolean(p.trackBatch),
    trackExpiry: Boolean(p.trackExpiry),
    allowNegativeStock: p.allowNegativeStock ?? null,
    minStockLevel: minStockDec.toNumber(),
    minStockLevelDecimal: formatExactDec(minStockDec),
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

export function mapSalesInvoiceDto(
  inv: any,
  postedReturnCredit?: Prisma.Decimal | number | string | null
) {
  const scale = clampScale(inv.currency?.decimal ?? inv.currency?.decimalPlaces, 2);
  const recovered = recoverHighScaleInvoice(inv, scale, true);
  const useRecoveredHeader = Boolean(recovered?.headerMatches);
  const netDec = useRecoveredHeader
    ? recovered!.netAmount
    : dec(inv.netAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const rawPaid = dec(inv.paidAmount ?? 0);
  const paidMatchesNet =
    useRecoveredHeader &&
    rawPaid.sub(dec(inv.netAmount ?? 0)).abs().lte(DB_2DP_ROUNDING_TOL) &&
    rawPaid.gt(0);
  const paidDec = paidMatchesNet
    ? netDec
    : rawPaid.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const bal = computeInvoiceBalanceDec({
    invoiceId: inv.id,
    partnerId: inv.customerId ?? null,
    expectedBranchId: inv.branchId ?? inv.warehouse?.branchId ?? null,
    status: inv.status,
    paymentType: inv.paymentType,
    currencyId: inv.currencyId ?? null,
    exchangeRate: inv.exchangeRate ?? 1,
    netAmount: netDec,
    paidAmount: paidDec,
    scale,
    postedReturnCredit,
    returns: inv.salesReturns ?? null,
  });
  const remDec = bal.outstandingDec;
  const creditBalDec = bal.creditBalanceDec;
  const fxDec = dec(inv.exchangeRate ?? 1);
  const totDec = useRecoveredHeader
    ? recovered!.totalAmount
    : dec(inv.totalAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const discDec = useRecoveredHeader
    ? recovered!.discountTotal
    : dec(inv.discountTotal ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const taxDec = useRecoveredHeader
    ? recovered!.taxAmount
    : dec(inv.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseNetDec = dec(inv.baseNetAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const taxRateDec = inv.taxRate !== undefined && inv.taxRate !== null ? dec(inv.taxRate) : dec('0.15');
  const taxableDec = useRecoveredHeader
    ? recovered!.taxableAmount
    : dec(inv.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

  return {
    id: inv.id,
    no: inv.no ?? inv.id,
    date: formatDateIso(inv.date ?? new Date()),
    dueDate:
      String(inv.paymentType ?? '').trim().toLowerCase() === 'credit'
        ? formatDateIso(inv.dueDate ?? inv.date)
        : formatDateIso(inv.date),
    paymentType: inv.paymentType ?? 'cash',
    status: inv.status ?? 'draft',
    customerId: inv.customerId ?? null,
    customerName: inv.customer?.name ?? 'عميل نقدي',
    warehouseId: inv.warehouseId ?? 1,
    currencyId: inv.currencyId ?? 1,
    currencyCode: inv.currency?.code ?? 'SAR',
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    totalAmount: totDec.toNumber(),
    totalAmountDecimal: fmtScale(totDec, scale),
    discountTotal: discDec.toNumber(),
    discountTotalDecimal: fmtScale(discDec, scale),
    taxAmount: taxDec.toNumber(),
    taxAmountDecimal: fmtScale(taxDec, scale),
    netAmount: netDec.toNumber(),
    netAmountDecimal: fmtScale(netDec, scale),
    baseNetAmount: baseNetDec.toNumber(),
    baseNetAmountDecimal: fmtScale(baseNetDec, 2),
    paidAmount: paidDec.toNumber(),
    paidAmountDecimal: fmtScale(paidDec, scale),
    remainingAmount: remDec.toNumber(),
    remainingAmountDecimal: fmtScale(remDec, scale),
    creditBalance: creditBalDec.toNumber(),
    creditBalanceDecimal: fmtScale(creditBalDec, scale),
    financialPeriodId: inv.financialPeriodId ?? null,
    note: inv.note ?? null,
    branchId: inv.branchId ?? null,
    taxConfigId: inv.taxConfigId ?? null,
    taxCode: inv.taxCode ?? 'VAT15',
    taxName: inv.taxName ?? null,
    taxRate: taxRateDec.toNumber(),
    taxRateDecimal: formatExactDec(taxRateDec),
    taxType: inv.taxType ?? 'VAT',
    taxCalculationMode: inv.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(inv.isTaxInclusive),
    isTaxExempt: Boolean(inv.isTaxExempt),
    taxableAmount: taxableDec.toNumber(),
    taxableAmountDecimal: fmtScale(taxableDec, scale),
    items: (inv.items ?? []).map((it: any, idx: number) => {
      const fDec = dec(it.factor ?? 1);
      const qDec = dec(it.quantity ?? 0);
      const pDec = dec(it.price ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const dDec = dec(it.discount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const trDec = it.taxRate !== undefined && it.taxRate !== null ? dec(it.taxRate) : dec('0.15');
      const recItem = recovered?.items[idx];
      const taDec = recItem
        ? recItem.taxable
        : dec(it.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const txDec = recItem
        ? recItem.tax
        : dec(it.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      return {
        id: it.id,
        productStockId: it.productStockId,
        productId: it.productStock?.productId ?? it.productId ?? 0,
        productUnitId: null,
        productName: it.productStock?.product?.name ?? '',
        unitName: it.unitName ?? 'حبة',
        factor: fDec.toNumber(),
        factorDecimal: formatExactDec(fDec),
        quantity: qDec.toNumber(),
        quantityDecimal: formatExactDec(qDec),
        price: pDec.toNumber(),
        priceDecimal: fmtScale(pDec, scale),
        discount: dDec.toNumber(),
        discountDecimal: fmtScale(dDec, scale),
        batchId: it.batchId ?? null,
        batchNo: it.batchNo ?? null,
        manufacturingDate: null,
        expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
        taxConfigId: it.taxConfigId ?? null,
        taxCode: it.taxCode ?? 'VAT15',
        taxRate: trDec.toNumber(),
        taxRateDecimal: formatExactDec(trDec),
        taxType: it.taxType ?? 'VAT',
        isTaxInclusive: Boolean(it.isTaxInclusive),
        isTaxExempt: Boolean(it.isTaxExempt),
        taxableAmount: taDec.toNumber(),
        taxableAmountDecimal: fmtScale(taDec, scale),
        taxAmount: txDec.toNumber(),
        taxAmountDecimal: fmtScale(txDec, scale),
      };
    }),
  };
}

export function mapPurchaseInvoiceDto(
  inv: any,
  postedReturnCredit?: Prisma.Decimal | number | string | null
) {
  const scale = clampScale(inv.currency?.decimal ?? inv.currency?.decimalPlaces, 2);
  const recovered = recoverHighScaleInvoice(inv, scale, true);
  const useRecoveredHeader = Boolean(recovered?.headerMatches);
  const netDec = useRecoveredHeader
    ? recovered!.netAmount
    : dec(inv.netAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const rawPaid = dec(inv.paidAmount ?? 0);
  const paidMatchesNet =
    useRecoveredHeader &&
    rawPaid.sub(dec(inv.netAmount ?? 0)).abs().lte(DB_2DP_ROUNDING_TOL) &&
    rawPaid.gt(0);
  const paidDec = paidMatchesNet
    ? netDec
    : rawPaid.toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const paymentType = inv.paymentType ?? 'cash';
  const bal = computeInvoiceBalanceDec({
    invoiceId: inv.id,
    partnerId: inv.supplierId ?? null,
    expectedBranchId: inv.branchId ?? inv.warehouse?.branchId ?? null,
    status: inv.status,
    paymentType,
    currencyId: inv.currencyId ?? null,
    exchangeRate: inv.exchangeRate ?? 1,
    netAmount: netDec,
    paidAmount: paidDec,
    scale,
    postedReturnCredit,
    returns: inv.purchaseReturns ?? null,
  });
  const remDec = bal.outstandingDec;
  const creditBalDec = bal.creditBalanceDec;
  const fxDec = dec(inv.exchangeRate ?? 1);
  const totDec = useRecoveredHeader
    ? recovered!.totalAmount
    : dec(inv.totalAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const discDec = useRecoveredHeader
    ? recovered!.discountTotal
    : dec(inv.discountTotal ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const taxDec = useRecoveredHeader
    ? recovered!.taxAmount
    : dec(inv.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseNetDec = dec(inv.baseNetAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const taxRateDec = inv.taxRate !== undefined && inv.taxRate !== null ? dec(inv.taxRate) : dec('0.15');
  const taxableDec = useRecoveredHeader
    ? recovered!.taxableAmount
    : dec(inv.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

  return {
    id: inv.id,
    invoiceNo: inv.invoiceNo ?? inv.id,
    date: formatDateIso(inv.date ?? new Date()),
    dueDate:
      String(paymentType).trim().toLowerCase() === 'credit'
        ? formatDateIso(inv.dueDate ?? inv.date)
        : formatDateIso(inv.date),
    supplierId: inv.supplierId,
    supplierName: inv.supplier?.name ?? '',
    warehouseId: inv.warehouseId,
    currencyId: inv.currencyId ?? 1,
    currencyCode: inv.currency?.code ?? 'SAR',
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    paymentType,
    status: inv.status ?? 'draft',
    totalAmount: totDec.toNumber(),
    totalAmountDecimal: fmtScale(totDec, scale),
    discountTotal: discDec.toNumber(),
    discountTotalDecimal: fmtScale(discDec, scale),
    taxAmount: taxDec.toNumber(),
    taxAmountDecimal: fmtScale(taxDec, scale),
    netAmount: netDec.toNumber(),
    netAmountDecimal: fmtScale(netDec, scale),
    baseNetAmount: baseNetDec.toNumber(),
    baseNetAmountDecimal: fmtScale(baseNetDec, 2),
    paidAmount: paidDec.toNumber(),
    paidAmountDecimal: fmtScale(paidDec, scale),
    remainingAmount: remDec.toNumber(),
    remainingAmountDecimal: fmtScale(remDec, scale),
    creditBalance: creditBalDec.toNumber(),
    creditBalanceDecimal: fmtScale(creditBalDec, scale),
    financialPeriodId: inv.financialPeriodId ?? null,
    note: inv.note ?? null,
    branchId: inv.branchId ?? null,
    taxConfigId: inv.taxConfigId ?? null,
    taxCode: inv.taxCode ?? 'VAT15',
    taxName: inv.taxName ?? null,
    taxRate: taxRateDec.toNumber(),
    taxRateDecimal: formatExactDec(taxRateDec),
    taxType: inv.taxType ?? 'VAT',
    taxCalculationMode: inv.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(inv.isTaxInclusive),
    isTaxExempt: Boolean(inv.isTaxExempt),
    taxableAmount: taxableDec.toNumber(),
    taxableAmountDecimal: fmtScale(taxableDec, scale),
    items: (inv.items ?? []).map((it: any, idx: number) => {
      const fDec = dec(it.productUnit?.factor ?? 1);
      const qDec = dec(it.quantity ?? 0);
      const pDec = dec(it.price ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const dDec = dec(it.discount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const trDec = it.taxRate !== undefined && it.taxRate !== null ? dec(it.taxRate) : dec('0.15');
      const recItem = recovered?.items[idx];
      const taDec = recItem
        ? recItem.taxable
        : dec(it.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const txDec = recItem
        ? recItem.tax
        : dec(it.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      return {
        id: it.id,
        productStockId: 0,
        productId: it.productId,
        productUnitId: it.productUnitId ?? null,
        productName: it.product?.name ?? '',
        unitName: it.unit?.name ?? it.productUnit?.unit?.name ?? 'حبة',
        factor: fDec.toNumber(),
        factorDecimal: formatExactDec(fDec),
        quantity: qDec.toNumber(),
        quantityDecimal: formatExactDec(qDec),
        price: pDec.toNumber(),
        priceDecimal: fmtScale(pDec, scale),
        discount: dDec.toNumber(),
        discountDecimal: fmtScale(dDec, scale),
        batchId: null,
        batchNo: it.batchNo ?? null,
        manufacturingDate: it.manufacturingDate ? formatDateIso(it.manufacturingDate) : null,
        expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
        taxConfigId: it.taxConfigId ?? null,
        taxCode: it.taxCode ?? 'VAT15',
        taxRate: trDec.toNumber(),
        taxRateDecimal: formatExactDec(trDec),
        taxType: it.taxType ?? 'VAT',
        isTaxInclusive: Boolean(it.isTaxInclusive),
        isTaxExempt: Boolean(it.isTaxExempt),
        taxableAmount: taDec.toNumber(),
        taxableAmountDecimal: fmtScale(taDec, scale),
        taxAmount: txDec.toNumber(),
        taxAmountDecimal: fmtScale(txDec, scale),
      };
    }),
  };
}

export function mapSalesReturnDto(ret: any) {
  const scale = clampScale(ret.currency?.decimal ?? ret.currency?.decimalPlaces, 2);
  const recovered = recoverHighScaleInvoice(ret, scale, false);
  const useRecoveredHeader = Boolean(recovered?.headerMatches);
  const fxDec = dec(ret.exchangeRate ?? 1);
  const totDec = useRecoveredHeader
    ? recovered!.taxableAmount
    : dec(ret.total ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const taxDec = useRecoveredHeader
    ? recovered!.taxAmount
    : dec(ret.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const netDec = useRecoveredHeader
    ? recovered!.netAmount
    : dec(ret.netAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseNetDec = dec(ret.baseNetAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const taxRateDec = ret.taxRate !== undefined && ret.taxRate !== null ? dec(ret.taxRate) : dec('0.15');
  const taxableDec = useRecoveredHeader
    ? recovered!.taxableAmount
    : dec(ret.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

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
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    paymentType: ret.paymentType ?? 'cash',
    status: ret.status ?? 'draft',
    totalAmount: totDec.toNumber(),
    totalAmountDecimal: fmtScale(totDec, scale),
    taxAmount: taxDec.toNumber(),
    taxAmountDecimal: fmtScale(taxDec, scale),
    netAmount: netDec.toNumber(),
    netAmountDecimal: fmtScale(netDec, scale),
    baseNetAmount: baseNetDec.toNumber(),
    baseNetAmountDecimal: fmtScale(baseNetDec, 2),
    financialPeriodId: ret.financialPeriodId ?? null,
    note: ret.note ?? null,
    branchId: ret.branchId ?? null,
    taxConfigId: ret.taxConfigId ?? null,
    taxCode: ret.taxCode ?? 'VAT15',
    taxName: ret.taxName ?? null,
    taxRate: taxRateDec.toNumber(),
    taxRateDecimal: formatExactDec(taxRateDec),
    taxType: ret.taxType ?? 'VAT',
    taxCalculationMode: ret.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(ret.isTaxInclusive),
    isTaxExempt: Boolean(ret.isTaxExempt),
    taxableAmount: taxableDec.toNumber(),
    taxableAmountDecimal: fmtScale(taxableDec, scale),
    items: (ret.items ?? []).map((it: any, idx: number) => {
      const fDec = dec(it.productUnit?.factor ?? 1);
      const qDec = dec(it.quantity ?? 0);
      const pDec = dec(it.price ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const trDec = it.taxRate !== undefined && it.taxRate !== null ? dec(it.taxRate) : dec('0.15');
      const recItem = recovered?.items[idx];
      const taDec = recItem
        ? recItem.taxable
        : dec(it.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const txDec = recItem
        ? recItem.tax
        : dec(it.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      return {
        id: it.id,
        productStockId: 0,
        productId: it.productId,
        productUnitId: it.productUnitId ?? null,
        productName: it.product?.name ?? '',
        unitName: it.productUnit?.unit?.name ?? 'حبة',
        factor: fDec.toNumber(),
        factorDecimal: formatExactDec(fDec),
        quantity: qDec.toNumber(),
        quantityDecimal: formatExactDec(qDec),
        price: pDec.toNumber(),
        priceDecimal: fmtScale(pDec, scale),
        discount: 0,
        discountDecimal: fmtScale(0, scale),
        batchId: it.batchId ?? null,
        batchNo: it.batchNo ?? null,
        manufacturingDate: null,
        expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
        taxConfigId: it.taxConfigId ?? null,
        taxCode: it.taxCode ?? 'VAT15',
        taxRate: trDec.toNumber(),
        taxRateDecimal: formatExactDec(trDec),
        taxType: it.taxType ?? 'VAT',
        isTaxInclusive: Boolean(it.isTaxInclusive),
        isTaxExempt: Boolean(it.isTaxExempt),
        taxableAmount: taDec.toNumber(),
        taxableAmountDecimal: fmtScale(taDec, scale),
        taxAmount: txDec.toNumber(),
        taxAmountDecimal: fmtScale(txDec, scale),
      };
    }),
  };
}

export function mapPurchaseReturnDto(ret: any) {
  const scale = clampScale(ret.currency?.decimal ?? ret.currency?.decimalPlaces, 2);
  const recovered = recoverHighScaleInvoice(ret, scale, false);
  const useRecoveredHeader = Boolean(recovered?.headerMatches);
  const fxDec = dec(ret.exchangeRate ?? 1);
  const totDec = useRecoveredHeader
    ? recovered!.taxableAmount
    : dec(ret.total ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const taxDec = useRecoveredHeader
    ? recovered!.taxAmount
    : dec(ret.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const netDec = useRecoveredHeader
    ? recovered!.netAmount
    : dec(ret.netAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
  const baseNetDec = dec(ret.baseNetAmount ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
  const taxRateDec = ret.taxRate !== undefined && ret.taxRate !== null ? dec(ret.taxRate) : dec('0.15');
  const taxableDec = useRecoveredHeader
    ? recovered!.taxableAmount
    : dec(ret.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);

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
    currencyDecimalPlaces: scale,
    exchangeRate: fxDec.toNumber(),
    exchangeRateDecimal: formatExactDec(fxDec),
    paymentType: ret.paymentType ?? 'cash',
    status: ret.status ?? 'draft',
    totalAmount: totDec.toNumber(),
    totalAmountDecimal: fmtScale(totDec, scale),
    taxAmount: taxDec.toNumber(),
    taxAmountDecimal: fmtScale(taxDec, scale),
    netAmount: netDec.toNumber(),
    netAmountDecimal: fmtScale(netDec, scale),
    baseNetAmount: baseNetDec.toNumber(),
    baseNetAmountDecimal: fmtScale(baseNetDec, 2),
    financialPeriodId: ret.financialPeriodId ?? null,
    note: ret.note ?? null,
    branchId: ret.branchId ?? null,
    taxConfigId: ret.taxConfigId ?? null,
    taxCode: ret.taxCode ?? 'VAT15',
    taxName: ret.taxName ?? null,
    taxRate: taxRateDec.toNumber(),
    taxRateDecimal: formatExactDec(taxRateDec),
    taxType: ret.taxType ?? 'VAT',
    taxCalculationMode: ret.taxCalculationMode ?? 'EXCLUSIVE',
    isTaxInclusive: Boolean(ret.isTaxInclusive),
    isTaxExempt: Boolean(ret.isTaxExempt),
    taxableAmount: taxableDec.toNumber(),
    taxableAmountDecimal: fmtScale(taxableDec, scale),
    items: (ret.items ?? []).map((it: any, idx: number) => {
      const fDec = dec(it.productUnit?.factor ?? 1);
      const qDec = dec(it.quantity ?? 0);
      const pDec = dec(it.price ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const trDec = it.taxRate !== undefined && it.taxRate !== null ? dec(it.taxRate) : dec('0.15');
      const recItem = recovered?.items[idx];
      const taDec = recItem
        ? recItem.taxable
        : dec(it.taxableAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const txDec = recItem
        ? recItem.tax
        : dec(it.taxAmount ?? 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      return {
        id: it.id,
        productStockId: 0,
        productId: it.productId,
        productUnitId: it.productUnitId ?? null,
        productName: it.product?.name ?? '',
        unitName: it.productUnit?.unit?.name ?? 'حبة',
        factor: fDec.toNumber(),
        factorDecimal: formatExactDec(fDec),
        quantity: qDec.toNumber(),
        quantityDecimal: formatExactDec(qDec),
        price: pDec.toNumber(),
        priceDecimal: fmtScale(pDec, scale),
        discount: 0,
        discountDecimal: fmtScale(0, scale),
        batchId: it.batchId ?? null,
        batchNo: it.batchNo ?? null,
        manufacturingDate: null,
        expiryDate: it.expiryDate ? formatDateIso(it.expiryDate) : null,
        taxConfigId: it.taxConfigId ?? null,
        taxCode: it.taxCode ?? 'VAT15',
        taxRate: trDec.toNumber(),
        taxRateDecimal: formatExactDec(trDec),
        taxType: it.taxType ?? 'VAT',
        isTaxInclusive: Boolean(it.isTaxInclusive),
        isTaxExempt: Boolean(it.isTaxExempt),
        taxableAmount: taDec.toNumber(),
        taxableAmountDecimal: fmtScale(taDec, scale),
        taxAmount: txDec.toNumber(),
        taxAmountDecimal: fmtScale(txDec, scale),
      };
    }),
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
