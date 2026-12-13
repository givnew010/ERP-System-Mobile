import { Request, Response } from 'express';
import { z } from 'zod';
import { DomainError } from '../services/accountingService';

export function parsePositiveId(raw: unknown): number | null {
  const val = Array.isArray(raw) ? raw[0] : raw;
  if (typeof val !== 'string' && typeof val !== 'number') return null;
  const trimmed = String(val).trim();
  if (!trimmed) return null;
  const n = Number(trimmed);
  if (!Number.isInteger(n) || n <= 0) return null;
  return n;
}

export function parseStrictOptionalPositiveId(raw: unknown, label = 'المعرف'): number | null {
  if (raw === undefined || raw === null) return null;
  if (Array.isArray(raw)) {
    throw new DomainError(400, `تكرار معامل ${label} غير مسموح به`);
  }
  if (typeof raw !== 'string') {
    throw new DomainError(400, `قيمة ${label} غير صالحة`);
  }
  if (raw === '') return null;
  if (!/^[1-9]\d*$/.test(raw)) {
    throw new DomainError(400, `قيمة ${label} غير صالحة`);
  }
  const n = Number(raw);
  if (!Number.isSafeInteger(n) || n <= 0 || n > 2147483647) {
    throw new DomainError(400, `قيمة ${label} غير صالحة`);
  }
  return n;
}

export interface ListQueryOptions {
  paginated: boolean;
  page: number;
  pageSize: number;
  search: string | null;
  status: string | null;
  from: string | null;
  to: string | null;
  sortDir: 'asc' | 'desc';
}

export function parseListQuery(req: Request): ListQueryOptions {
  const q = req.query;
  const paginated = String(q.paginated ?? '').toLowerCase() === 'true';
  const rawPage = Number(q.page);
  const rawSize = Number(q.pageSize);
  const page = Number.isInteger(rawPage) && rawPage > 0 ? rawPage : 1;
  const pageSize = Number.isInteger(rawSize) && rawSize > 0 ? Math.min(rawSize, 500) : 50;
  const search = typeof q.search === 'string' && q.search.trim() ? q.search.trim() : null;
  const status = typeof q.status === 'string' && q.status.trim() ? q.status.trim() : null;
  const from =
    typeof q.from === 'string' && q.from.trim()
      ? q.from.trim()
      : typeof q.fromDate === 'string' && q.fromDate.trim()
        ? q.fromDate.trim()
        : null;
  const to =
    typeof q.to === 'string' && q.to.trim()
      ? q.to.trim()
      : typeof q.toDate === 'string' && q.toDate.trim()
        ? q.toDate.trim()
        : null;
  const sortDir = String(q.sortDir ?? 'desc').toLowerCase() === 'asc' ? 'asc' : 'desc';
  return { paginated, page, pageSize, search, status, from, to, sortDir };
}

export function applyListFilterAndPage<T>(
  items: T[],
  opts: ListQueryOptions,
  matcher?: (item: T, searchLower: string) => boolean
) {
  let filtered = items;
  if (opts.search && matcher) {
    const s = opts.search.toLowerCase();
    filtered = filtered.filter((it) => matcher(it, s));
  }
  if (!opts.paginated) {
    return filtered;
  }
  const totalCount = filtered.length;
  const totalPages = Math.max(1, Math.ceil(totalCount / opts.pageSize));
  const offset = (opts.page - 1) * opts.pageSize;
  return {
    items: filtered.slice(offset, offset + opts.pageSize),
    page: opts.page,
    pageSize: opts.pageSize,
    totalCount,
    totalPages,
  };
}

export function parseBody<S extends z.ZodTypeAny>(
  schema: S,
  req: Request,
  res: Response
): z.output<S> | null {
  const result = schema.safeParse(req.body);
  if (!result.success) {
    res.status(400).json({
      error: 'بيانات الطلب غير صالحة أو حقول مطلوبة مفقودة',
      code: 'VALIDATION_ERROR',
    });
    return null;
  }
  return result.data;
}

const optText = (max = 255) => z.string().trim().max(max).optional().nullable();

export const loginSchema = z.object({
  username: z.string().trim().min(1).max(100),
  password: z.string().min(1).max(128),
});

export const changePasswordSchema = z.object({
  currentPassword: z.string().min(1).max(128),
  newPassword: z.string().min(6).max(128),
});

export const branchSchema = z.object({
  name: z.string().trim().min(1).max(120),
  address: optText(255),
  phone: optText(50),
  managerName: optText(120),
});

export const warehouseSchema = z.object({
  code: optText(40),
  name: z.string().trim().min(1).max(120),
  address: optText(255),
  phone: optText(50),
  description: optText(500),
  isActive: z.boolean().optional().default(true),
  branchId: z.number().int().positive().optional().nullable(),
});

export const categorySchema = z.object({
  name: z.string().trim().min(1).max(120),
  description: optText(255),
  parentId: z.number().int().positive().optional().nullable(),
});

export const unitSchema = z.object({
  name: z.string().trim().min(1).max(100),
  description: optText(255),
});

export const currencySchema = z.object({
  code: z.string().trim().min(2).max(10),
  name: z.string().trim().min(1).max(100),
  symbol: optText(12),
  decimal: z.number().int().min(0).max(4).default(2),
  exchangeRate: z.number().positive().max(1_000_000).default(1),
  isDefault: z.boolean().default(false),
});

export const sectionPermissionSchema = z.object({
  sectionRoute: z.string().trim().min(1).max(80),
  canView: z.boolean().default(false),
  canAdd: z.boolean().default(false),
  canEdit: z.boolean().default(false),
  canDelete: z.boolean().default(false),
  canPost: z.boolean().default(false),
  canPrint: z.boolean().default(false),
});

export const userCreateSchema = z.object({
  username: z.string().trim().min(3).max(80),
  name: z.string().trim().min(1).max(120),
  email: z.string().trim().email().max(150),
  password: z.string().min(6).max(128),
  role: z.string().trim().max(80).default(''),
  isActive: z.boolean().default(true),
  branchId: z.number().int().positive().optional().nullable(),
  permissions: z.array(sectionPermissionSchema).default([]),
});

export const userUpdateSchema = z.object({
  username: z.string().trim().min(3).max(80),
  name: z.string().trim().min(1).max(120),
  email: z.string().trim().email().max(150),
  password: z.string().max(128).optional().default(''),
  role: z.string().trim().max(80).optional().default(''),
  isActive: z.boolean().default(true),
  branchId: z.number().int().positive().optional().nullable(),
  permissions: z.array(sectionPermissionSchema).default([]),
});

export const customerSchema = z.object({
  name: z.string().trim().min(1).max(150),
  email: optText(150),
  phone: optText(50),
  address: optText(255),
  taxNumber: optText(60),
  commercialReg: optText(60),
  customerType: optText(60),
  isActive: z.boolean().optional().default(true),
  openingBalance: z.number().finite().min(-100_000_000).max(100_000_000).optional().default(0),
  balanceType: z.enum(['debit', 'credit']).optional().default('debit'),
  isTaxExempt: z.boolean().optional().default(false),
  taxExemptionReason: optText(255),
});

export const importCustomersSchema = z.object({
  rows: z.array(customerSchema).min(1).max(1000),
});

export const supplierSchema = z.object({
  name: z.string().trim().min(1).max(150),
  email: optText(150),
  phone: optText(50),
  address: optText(255),
  commercialReg: optText(60),
  supplierType: optText(60),
  isActive: z.boolean().optional().default(true),
  openingBalance: z.number().finite().min(-100_000_000).max(100_000_000).optional().default(0),
  balanceType: z.enum(['debit', 'credit']).optional().default('credit'),
  isTaxExempt: z.boolean().optional().default(false),
  taxExemptionReason: optText(255),
});

export const importSuppliersSchema = z.object({
  rows: z.array(supplierSchema).min(1).max(1000),
});

export const productUnitInputSchema = z.object({
  unitId: z.number().int().positive(),
  isBaseUnit: z.boolean().default(false),
  factor: z.number().positive().max(100_000).default(1),
  salePrice: z.number().nonnegative().max(100_000_000).default(0),
  purchasePrice: z.number().nonnegative().max(100_000_000).default(0),
  costPrice: z.number().nonnegative().max(100_000_000).default(0),
});

export const productSchema = z.object({
  name: z.string().trim().min(1).max(150),
  barcode: optText(80),
  categoryId: z.number().int().positive(),
  warehouseId: z.number().int().positive().default(1),
  isStopped: z.boolean().optional().default(false),
  notes: optText(500),
  unitPrecision: z.number().int().min(0).max(6).optional().default(2),
  trackBatch: z.boolean().optional().default(false),
  trackExpiry: z.boolean().optional().default(false),
  allowNegativeStock: z.boolean().optional().nullable(),
  minStockLevel: z.number().nonnegative().max(100_000_000).optional().default(5),
  initialQuantity: z.number().nonnegative().max(100_000_000).optional().default(0),
  currentQuantity: z.number().nonnegative().max(100_000_000).optional(),
  taxConfigId: z.number().int().positive().optional().nullable(),
  isTaxExempt: z.boolean().optional().default(false),
  units: z.array(productUnitInputSchema).max(20).optional().default([]),
});

export const importProductsSchema = z.object({
  rows: z.array(productSchema).min(1).max(1000),
});

export const salesInvoiceItemSchema = z.object({
  productId: z.number().int().positive().optional(),
  productStockId: z.number().int().positive().optional(),
  unitName: z.string().trim().max(80).optional().default('حبة'),
  factor: z.number().positive().max(100_000).default(1),
  quantity: z.number().positive().max(1_000_000),
  price: z.number().nonnegative().max(100_000_000),
  discount: z.number().nonnegative().max(100_000_000).optional().default(0),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  batchId: z.number().int().positive().optional().nullable(),
  batchNo: optText(80),
  expiryDate: z.string().trim().max(40).optional().nullable(),
});

export const salesInvoiceSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  customerId: z.number().int().positive().optional().nullable(),
  paymentType: z.enum(['cash', 'credit', 'transfer']).default('cash'),
  warehouseId: z.number().int().positive().default(1),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).optional().nullable(),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxCode: optText(30),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  note: optText(500),
  items: z.array(salesInvoiceItemSchema).min(1).max(200),
});

export const purchaseInvoiceItemSchema = z.object({
  productId: z.number().int().positive(),
  unitId: z.number().int().positive().optional().nullable(),
  productUnitId: z.number().int().positive().optional().nullable(),
  unitName: z.string().trim().max(80).optional().default('حبة'),
  factor: z.number().positive().max(100_000).optional().default(1),
  quantity: z.number().positive().max(1_000_000),
  price: z.number().nonnegative().max(100_000_000),
  discount: z.number().nonnegative().max(100_000_000).optional().default(0),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  batchNo: optText(80),
  manufacturingDate: z.string().trim().max(40).optional().nullable(),
  expiryDate: z.string().trim().max(40).optional().nullable(),
});

export const purchaseInvoiceSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  supplierId: z.number().int().positive(),
  paymentType: z.enum(['cash', 'credit', 'transfer']).default('cash'),
  warehouseId: z.number().int().positive().default(1),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).optional().nullable(),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxCode: optText(30),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  note: optText(500),
  items: z.array(purchaseInvoiceItemSchema).min(1).max(200),
});

// ==================== Phase 2 Accounting Schemas ====================

export const accountSaveSchema = z.object({
  code: z.string().trim().min(1).max(30),
  name: z.string().trim().min(1).max(160),
  type: z.enum(['ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE']),
  normalBalance: z.enum(['DEBIT', 'CREDIT']),
  parentId: z.number().int().positive().optional().nullable(),
  isLeaf: z.boolean().default(true),
  isActive: z.boolean().default(true),
});

export const journalLineInputSchema = z.object({
  accountId: z.number().int().positive(),
  debit: z.number().nonnegative().max(1_000_000_000).default(0),
  credit: z.number().nonnegative().max(1_000_000_000).default(0),
  foreignDebit: z.number().nonnegative().max(1_000_000_000).default(0),
  foreignCredit: z.number().nonnegative().max(1_000_000_000).default(0),
  customerId: z.number().int().positive().optional().nullable(),
  supplierId: z.number().int().positive().optional().nullable(),
  invoiceNo: z.number().int().positive().optional().nullable(),
  note: optText(300),
});

export const manualJournalEntrySchema = z.object({
  date: z.string().trim().min(8).max(40),
  description: z.string().trim().min(1).max(300),
  referenceNo: optText(80),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).default(1),
  branchId: z.number().int().positive().optional().nullable(),
  lines: z.array(journalLineInputSchema).min(2).max(200),
});

export const reversalSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  reason: optText(300),
});

export const voucherAllocationInputSchema = z.object({
  invoiceId: z.number().int().positive(),
  allocatedAmount: z.number().positive().max(1_000_000_000),
});

export const receiptVoucherSchema = z.object({
  no: z.number().int().nonnegative().optional().default(0),
  date: z.string().trim().min(8).max(40),
  customerId: z.number().int().positive(),
  cashAccountId: z.number().int().positive(),
  paymentMethod: z.enum(['cash', 'transfer', 'cheque']).default('cash'),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).default(1),
  amount: z.number().positive().max(1_000_000_000),
  isAdvance: z.boolean().optional().default(false),
  referenceNo: optText(80),
  note: optText(500),
  branchId: z.number().int().positive().optional().nullable(),
  allocations: z.array(voucherAllocationInputSchema).max(200).default([]),
});

export const paymentVoucherSchema = z.object({
  no: z.number().int().nonnegative().optional().default(0),
  date: z.string().trim().min(8).max(40),
  voucherType: z.enum(['SUPPLIER', 'EXPENSE', 'OTHER']).default('SUPPLIER'),
  supplierId: z.number().int().positive().optional().nullable(),
  payeeName: optText(160),
  cashAccountId: z.number().int().positive(),
  targetAccountId: z.number().int().positive().optional().nullable(),
  expenseId: z.number().int().positive().optional().nullable(),
  paymentMethod: z.enum(['cash', 'transfer', 'cheque']).default('cash'),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).default(1),
  amount: z.number().positive().max(1_000_000_000),
  isAdvance: z.boolean().optional().default(false),
  referenceNo: optText(80),
  note: optText(500),
  branchId: z.number().int().positive().optional().nullable(),
  allocations: z.array(voucherAllocationInputSchema).max(200).default([]),
});

export const expenseSchema = z.object({
  no: z.number().int().nonnegative().optional().default(0),
  date: z.string().trim().min(8).max(40),
  expenseAccountId: z.number().int().positive(),
  categoryName: optText(160),
  payeeName: optText(160),
  paymentMode: z.enum(['PAID', 'UNPAID']).default('PAID'),
  cashAccountId: z.number().int().positive().optional().nullable(),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).default(1),
  amount: z.number().positive().max(1_000_000_000),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().default(false),
  isTaxExempt: z.boolean().optional().default(false),
  taxAmount: z.number().nonnegative().max(1_000_000_000).optional().default(0),
  referenceNo: optText(80),
  note: optText(500),
  branchId: z.number().int().positive().optional().nullable(),
});

export const openingBalanceLineInputSchema = z.object({
  targetType: z.enum(['ACCOUNT', 'CUSTOMER', 'SUPPLIER', 'CASH_BANK']).default('ACCOUNT'),
  accountId: z.number().int().nonnegative().default(0),
  customerId: z.number().int().positive().optional().nullable(),
  supplierId: z.number().int().positive().optional().nullable(),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).default(1),
  debitForeign: z.number().nonnegative().max(1_000_000_000).default(0),
  creditForeign: z.number().nonnegative().max(1_000_000_000).default(0),
  debitBase: z.number().nonnegative().max(1_000_000_000).default(0),
  creditBase: z.number().nonnegative().max(1_000_000_000).default(0),
  note: optText(300),
});

export const openingBalanceBatchSchema = z.object({
  no: z.number().int().nonnegative().optional().default(0),
  effectiveDate: z.string().trim().min(8).max(40),
  fiscalYearId: z.number().int().positive().optional().nullable(),
  autoOffsetEquity: z.boolean().default(true),
  note: optText(500),
  lines: z.array(openingBalanceLineInputSchema).min(1).max(500),
});

export const fiscalYearCreateSchema = z.object({
  code: z.string().trim().min(1).max(40),
  name: z.string().trim().min(1).max(160),
  startDate: z.string().trim().regex(/^\d{4}-\d{2}-\d{2}$/),
  endDate: z.string().trim().regex(/^\d{4}-\d{2}-\d{2}$/),
  periodType: z.enum(['MONTHLY', 'QUARTERLY', 'NONE']).default('MONTHLY'),
  isDefault: z.boolean().default(false),
});

export const reopenPeriodSchema = z.object({
  reason: z.string().trim().min(3).max(400),
});

// ==================== Phase 3 Inventory Control Schemas ====================

export const inventoryPolicySchema = z.object({
  allowNegativeStock: z.boolean().default(false),
  costingMethod: z.enum(['WAC']).default('WAC'),
  expiryWarningDays: z.number().int().min(0).max(3650).default(30),
  blockExpiredIssue: z.boolean().default(true),
  allocationPolicy: z.enum(['FEFO', 'FIFO']).default('FEFO'),
  enforceBatchOnTracked: z.boolean().default(true),
});

export const warehouseTransferItemSchema = z.object({
  productId: z.number().int().positive(),
  unitName: z.string().trim().max(80).default('حبة'),
  factor: z.number().positive().max(100_000).default(1),
  quantity: z.number().positive().max(1_000_000),
  batchId: z.number().int().positive().optional().nullable(),
  batchNo: optText(80),
  expiryDate: z.string().trim().max(40).optional().nullable(),
  note: optText(300),
});

export const warehouseTransferSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  fromWarehouseId: z.number().int().positive(),
  toWarehouseId: z.number().int().positive(),
  branchId: z.number().int().positive().optional().nullable(),
  status: z.enum(['draft', 'posted', 'reversed']).optional().default('draft'),
  note: optText(500),
  items: z.array(warehouseTransferItemSchema).min(1).max(300),
});

export const productBatchSchema = z.object({
  id: z.number().int().nonnegative().optional().default(0),
  productId: z.number().int().positive(),
  warehouseId: z.number().int().positive(),
  batchNo: z.string().trim().min(1).max(80),
  manufacturingDate: z.string().trim().max(40).optional().nullable(),
  expiryDate: z.string().trim().max(40).optional().nullable(),
  receivedQtyBase: z.number().nonnegative().max(100_000_000).optional().default(0),
  remainingQtyBase: z.number().nonnegative().max(100_000_000).optional().default(0),
  unitCostBase: z.number().nonnegative().max(100_000_000).optional().default(0),
  status: z.enum(['ACTIVE', 'DEPLETED', 'EXPIRED', 'BLOCKED']).optional().default('ACTIVE'),
});

export const inventoryAdjustmentItemSchema = z.object({
  productId: z.number().int().positive(),
  unitName: z.string().trim().max(80).optional().default('حبة'),
  factor: z.number().positive().max(100_000).optional().default(1),
  actualQty: z.number().nonnegative().max(100_000_000),
  unitCost: z.number().nonnegative().max(100_000_000).optional().default(0),
  batchId: z.number().int().positive().optional().nullable(),
  batchNo: optText(80),
  expiryDate: z.string().trim().max(40).optional().nullable(),
  reason: optText(300),
});

export const inventoryAdjustmentSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  warehouseId: z.number().int().positive(),
  status: z.enum(['draft', 'posted', 'reversed']).optional().default('draft'),
  note: optText(500),
  items: z.array(inventoryAdjustmentItemSchema).min(1).max(500),
});

export const stockCountCreateSchema = z.object({
  warehouseId: z.number().int().positive(),
  date: z.string().trim().max(40).optional().nullable(),
  note: optText(500),
});

export const stockCountItemUpdateSchema = z.object({
  id: z.number().int().nonnegative().optional().default(0),
  productId: z.number().int().positive(),
  countedQtyBase: z.number().nonnegative().max(100_000_000).optional().nullable(),
  reason: optText(300),
});

export const stockCountItemsUpdateSchema = z.object({
  items: z.array(stockCountItemUpdateSchema).min(1).max(1000),
});

export const stockCountScanSchema = z.object({
  barcode: z.string().trim().min(1).max(80),
  incrementBy: z.number().positive().max(1_000_000).optional().default(1),
  setExactQty: z.number().nonnegative().max(100_000_000).optional().nullable(),
});

export const salesReturnItemSchema = z.object({
  productId: z.number().int().positive(),
  unitName: z.string().trim().max(80).optional().default('حبة'),
  factor: z.number().positive().max(100_000).optional().default(1),
  quantity: z.number().positive().max(1_000_000),
  price: z.number().nonnegative().max(100_000_000),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  batchId: z.number().int().positive().optional().nullable(),
  batchNo: optText(80),
  expiryDate: z.string().trim().max(40).optional().nullable(),
});

export const salesReturnSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  saleId: z.number().int().positive(),
  customerId: z.number().int().positive(),
  warehouseId: z.number().int().positive().default(1),
  paymentType: z.enum(['cash', 'credit', 'transfer']).default('cash'),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).optional().nullable(),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxCode: optText(30),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  note: optText(500),
  items: z.array(salesReturnItemSchema).min(1).max(200),
});

export const purchaseReturnItemSchema = z.object({
  productId: z.number().int().positive(),
  unitName: z.string().trim().max(80).optional().default('حبة'),
  factor: z.number().positive().max(100_000).optional().default(1),
  quantity: z.number().positive().max(1_000_000),
  price: z.number().nonnegative().max(100_000_000),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  batchId: z.number().int().positive().optional().nullable(),
  batchNo: optText(80),
  expiryDate: z.string().trim().max(40).optional().nullable(),
});

export const purchaseReturnSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  purchaseId: z.number().int().positive(),
  supplierId: z.number().int().positive(),
  warehouseId: z.number().int().positive().default(1),
  paymentType: z.enum(['cash', 'credit', 'transfer']).default('cash'),
  currencyId: z.number().int().positive().default(1),
  exchangeRate: z.number().positive().max(1_000_000).optional().nullable(),
  taxConfigId: z.number().int().positive().optional().nullable(),
  taxCode: optText(30),
  taxRate: z.number().min(0).max(1).optional().nullable(),
  isTaxInclusive: z.boolean().optional().nullable(),
  isTaxExempt: z.boolean().optional().nullable(),
  note: optText(500),
  items: z.array(purchaseReturnItemSchema).min(1).max(200),
});

// ==================== Phase 4 Tax & Reporting Schemas ====================

export const taxConfigSaveSchema = z.object({
  code: z.string().trim().regex(/^[A-Za-z0-9_-]{2,24}$/),
  name: z.string().trim().min(1).max(150),
  rate: z.number().finite().min(0).max(1),
  taxType: z.enum(['VAT', 'SALES', 'WITHHOLDING', 'ZERO_RATED', 'EXEMPT']).default('VAT'),
  calculationMode: z.enum(['EXCLUSIVE', 'INCLUSIVE']).default('EXCLUSIVE'),
  isDefault: z.boolean().optional().default(false),
  isActive: z.boolean().optional().default(true),
  effectiveFrom: z.string().trim().regex(/^\d{4}-\d{2}-\d{2}$/).optional().nullable(),
  effectiveTo: z.string().trim().regex(/^\d{4}-\d{2}-\d{2}$/).optional().nullable(),
  salesAccountId: z.number().int().positive().optional().nullable(),
  purchaseAccountId: z.number().int().positive().optional().nullable(),
  description: optText(500),
});
