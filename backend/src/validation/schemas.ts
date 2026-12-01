import { Request, Response } from 'express';
import { z } from 'zod';

export function parsePositiveId(raw: string): number | null {
  const n = Number(raw);
  if (!Number.isInteger(n) || n <= 0) return null;
  return n;
}

export function parseBody<T>(
  schema: z.ZodType<T>,
  req: Request,
  res: Response
): T | null {
  const result = schema.safeParse(req.body);
  if (!result.success) {
    res.status(400).json({
      error: 'بيانات الطلب غير صالحة أو حقول مطلوبة مفقودة',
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

export const branchSchema = z.object({
  name: z.string().trim().min(1).max(120),
  address: optText(255),
  phone: optText(50),
  managerName: optText(120),
});

export const warehouseSchema = z.object({
  name: z.string().trim().min(1).max(120),
  address: optText(255),
  phone: optText(50),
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
  initialQuantity: z.number().nonnegative().max(100_000_000).optional().default(0),
  units: z.array(productUnitInputSchema).max(20).optional().default([]),
});

export const salesInvoiceItemSchema = z.object({
  productStockId: z.number().int().positive(),
  unitName: z.string().trim().max(80).optional().default('حبة'),
  factor: z.number().positive().max(100_000).default(1),
  quantity: z.number().positive().max(1_000_000),
  price: z.number().nonnegative().max(100_000_000),
  discount: z.number().nonnegative().max(100_000_000).optional().default(0),
});

export const salesInvoiceSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  customerId: z.number().int().positive().optional().nullable(),
  paymentType: z.enum(['cash', 'credit', 'transfer']).default('cash'),
  warehouseId: z.number().int().positive().default(1),
  currencyId: z.number().int().positive().default(1),
  note: optText(500),
  items: z.array(salesInvoiceItemSchema).min(1).max(200),
});

export const purchaseInvoiceItemSchema = z.object({
  productId: z.number().int().positive(),
  unitId: z.number().int().positive().optional().nullable(),
  productUnitId: z.number().int().positive().optional().nullable(),
  quantity: z.number().positive().max(1_000_000),
  price: z.number().nonnegative().max(100_000_000),
  discount: z.number().nonnegative().max(100_000_000).optional().default(0),
});

export const purchaseInvoiceSchema = z.object({
  date: z.string().trim().max(40).optional().nullable(),
  supplierId: z.number().int().positive(),
  paymentType: z.enum(['cash', 'credit', 'transfer']).default('cash'),
  warehouseId: z.number().int().positive().default(1),
  currencyId: z.number().int().positive().default(1),
  note: optText(500),
  items: z.array(purchaseInvoiceItemSchema).min(1).max(200),
});
