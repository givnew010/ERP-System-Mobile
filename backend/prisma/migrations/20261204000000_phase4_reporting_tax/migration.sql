-- Phase 4: Advanced Reporting & Configurable Tax Migration (Non-destructive, Additive)

CREATE TABLE IF NOT EXISTS "TaxConfig" (
    "id" SERIAL NOT NULL,
    "code" TEXT NOT NULL,
    "name" TEXT NOT NULL,
    "rate" DECIMAL(10,6) NOT NULL DEFAULT 0.15,
    "taxType" TEXT NOT NULL DEFAULT 'VAT',
    "calculationMode" TEXT NOT NULL DEFAULT 'EXCLUSIVE',
    "isDefault" BOOLEAN NOT NULL DEFAULT false,
    "isActive" BOOLEAN NOT NULL DEFAULT true,
    "effectiveFrom" DATE,
    "effectiveTo" DATE,
    "salesAccountId" INTEGER,
    "purchaseAccountId" INTEGER,
    "description" TEXT,
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "TaxConfig_pkey" PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX IF NOT EXISTS "TaxConfig_code_key" ON "TaxConfig"("code");
CREATE INDEX IF NOT EXISTS "TaxConfig_isActive_isDefault_idx" ON "TaxConfig"("isActive", "isDefault");

DO $$ BEGIN
    ALTER TABLE "TaxConfig" ADD CONSTRAINT "TaxConfig_salesAccountId_fkey"
        FOREIGN KEY ("salesAccountId") REFERENCES "Account"("id") ON DELETE SET NULL ON UPDATE CASCADE;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
    ALTER TABLE "TaxConfig" ADD CONSTRAINT "TaxConfig_purchaseAccountId_fkey"
        FOREIGN KEY ("purchaseAccountId") REFERENCES "Account"("id") ON DELETE SET NULL ON UPDATE CASCADE;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

INSERT INTO "TaxConfig" ("code", "name", "rate", "taxType", "calculationMode", "isDefault", "isActive", "salesAccountId", "purchaseAccountId", "description")
SELECT 'VAT15', 'ضريبة القيمة المضافة', 0.15, 'VAT', 'EXCLUSIVE', true, true,
       (SELECT id FROM "Account" WHERE code = '6101' LIMIT 1),
       (SELECT id FROM "Account" WHERE code = '6102' LIMIT 1),
       'الضريبة القياسية الافتراضية 15% (غير شاملة للضريبة)'
WHERE NOT EXISTS (SELECT 1 FROM "TaxConfig" WHERE code = 'VAT15');

INSERT INTO "TaxConfig" ("code", "name", "rate", "taxType", "calculationMode", "isDefault", "isActive", "salesAccountId", "purchaseAccountId", "description")
SELECT 'ZERO', 'خاضع بنسبة صفرية (0%)', 0.0, 'ZERO_RATED', 'EXCLUSIVE', false, true,
       (SELECT id FROM "Account" WHERE code = '6101' LIMIT 1),
       (SELECT id FROM "Account" WHERE code = '6102' LIMIT 1),
       'معاملات خاضعة للضريبة بنسبة 0%'
WHERE NOT EXISTS (SELECT 1 FROM "TaxConfig" WHERE code = 'ZERO');

INSERT INTO "TaxConfig" ("code", "name", "rate", "taxType", "calculationMode", "isDefault", "isActive", "salesAccountId", "purchaseAccountId", "description")
SELECT 'EXEMPT', 'معفى من الضريبة', 0.0, 'EXEMPT', 'EXCLUSIVE', false, true,
       (SELECT id FROM "Account" WHERE code = '6101' LIMIT 1),
       (SELECT id FROM "Account" WHERE code = '6102' LIMIT 1),
       'معاملات وأصناف معفاة من الضريبة'
WHERE NOT EXISTS (SELECT 1 FROM "TaxConfig" WHERE code = 'EXEMPT');

-- Master entity tax settings
ALTER TABLE "Product" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "Product" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "Customer" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "Customer" ADD COLUMN IF NOT EXISTS "taxExemptionReason" TEXT;
ALTER TABLE "Supplier" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "Supplier" ADD COLUMN IF NOT EXISTS "taxExemptionReason" TEXT;

-- Document header tax snapshots
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxName" TEXT NOT NULL DEFAULT 'ضريبة القيمة المضافة';
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxCalculationMode" TEXT NOT NULL DEFAULT 'EXCLUSIVE';
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoiceSales" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxName" TEXT NOT NULL DEFAULT 'ضريبة القيمة المضافة';
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxCalculationMode" TEXT NOT NULL DEFAULT 'EXCLUSIVE';
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoicePurchase" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxName" TEXT NOT NULL DEFAULT 'ضريبة القيمة المضافة';
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxCalculationMode" TEXT NOT NULL DEFAULT 'EXCLUSIVE';
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "SalesReturn" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxName" TEXT NOT NULL DEFAULT 'ضريبة القيمة المضافة';
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxCalculationMode" TEXT NOT NULL DEFAULT 'EXCLUSIVE';
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "PurchaseReturn" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'ZERO';
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxName" TEXT NOT NULL DEFAULT 'بدون ضريبة';
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0;
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'ZERO_RATED';
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxCalculationMode" TEXT NOT NULL DEFAULT 'EXCLUSIVE';
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "Expense" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

-- Document line tax snapshots
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;
ALTER TABLE "InvoiceSalesItem" ADD COLUMN IF NOT EXISTS "taxAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;
ALTER TABLE "InvoicePurchaseItem" ADD COLUMN IF NOT EXISTS "taxAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;
ALTER TABLE "SalesReturnItem" ADD COLUMN IF NOT EXISTS "taxAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "taxConfigId" INTEGER;
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "taxCode" TEXT NOT NULL DEFAULT 'VAT15';
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "taxRate" DECIMAL(10,6) NOT NULL DEFAULT 0.15;
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "taxType" TEXT NOT NULL DEFAULT 'VAT';
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "isTaxInclusive" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "isTaxExempt" BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "taxableAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;
ALTER TABLE "PurchaseReturnItem" ADD COLUMN IF NOT EXISTS "taxAmount" DECIMAL(18,2) NOT NULL DEFAULT 0;

-- Reporting performance indexes
CREATE INDEX IF NOT EXISTS "InvoiceSales_status_date_branchId_idx" ON "InvoiceSales"("status", "date", "branchId");
CREATE INDEX IF NOT EXISTS "InvoicePurchase_status_date_branchId_idx" ON "InvoicePurchase"("status", "date", "branchId");
CREATE INDEX IF NOT EXISTS "Expense_status_date_branchId_idx" ON "Expense"("status", "date", "branchId");
