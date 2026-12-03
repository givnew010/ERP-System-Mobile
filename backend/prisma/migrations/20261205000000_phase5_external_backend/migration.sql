-- Phase 5 Non-Destructive External Backend Migration
-- Safe additive migration: converts remaining Float financial/quantity columns to DECIMAL
-- and adds IdempotencyRecord + performance indexes without dropping or clearing any rows.
-- IMPORTANT: Always run pg_dump backup before applying in production.

ALTER TABLE "Currency"
  ALTER COLUMN "exchangeRate" TYPE DECIMAL(18,6) USING "exchangeRate"::DECIMAL(18,6);

ALTER TABLE "Product"
  ALTER COLUMN "minStockLevel" TYPE DECIMAL(18,6) USING "minStockLevel"::DECIMAL(18,6);

ALTER TABLE "ProductUnit"
  ALTER COLUMN "factor" TYPE DECIMAL(18,6) USING "factor"::DECIMAL(18,6),
  ALTER COLUMN "salePrice" TYPE DECIMAL(18,4) USING "salePrice"::DECIMAL(18,4),
  ALTER COLUMN "purchasePrice" TYPE DECIMAL(18,4) USING "purchasePrice"::DECIMAL(18,4),
  ALTER COLUMN "costPrice" TYPE DECIMAL(18,4) USING "costPrice"::DECIMAL(18,4);

ALTER TABLE "Customer"
  ALTER COLUMN "openingBalance" TYPE DECIMAL(18,2) USING "openingBalance"::DECIMAL(18,2),
  ALTER COLUMN "currentBalance" TYPE DECIMAL(18,2) USING "currentBalance"::DECIMAL(18,2);

ALTER TABLE "Supplier"
  ALTER COLUMN "openingBalance" TYPE DECIMAL(18,2) USING "openingBalance"::DECIMAL(18,2),
  ALTER COLUMN "currentBalance" TYPE DECIMAL(18,2) USING "currentBalance"::DECIMAL(18,2);

ALTER TABLE "ProductStock"
  ALTER COLUMN "quantity" TYPE DECIMAL(18,6) USING "quantity"::DECIMAL(18,6),
  ALTER COLUMN "avgCostBase" TYPE DECIMAL(18,6) USING "avgCostBase"::DECIMAL(18,6);

ALTER TABLE "StockMovement"
  ALTER COLUMN "factor" TYPE DECIMAL(18,6) USING "factor"::DECIMAL(18,6);

ALTER TABLE "InventoryAdjustmentItem"
  ALTER COLUMN "factor" TYPE DECIMAL(18,6) USING "factor"::DECIMAL(18,6),
  ALTER COLUMN "unitCost" TYPE DECIMAL(18,6) USING "unitCost"::DECIMAL(18,6),
  ALTER COLUMN "totalCost" TYPE DECIMAL(18,2) USING "totalCost"::DECIMAL(18,2);

ALTER TABLE "WarehouseTransferItem"
  ALTER COLUMN "factor" TYPE DECIMAL(18,6) USING "factor"::DECIMAL(18,6);

ALTER TABLE "InvoiceSales"
  ALTER COLUMN "totalAmount" TYPE DECIMAL(18,2) USING "totalAmount"::DECIMAL(18,2),
  ALTER COLUMN "discountTotal" TYPE DECIMAL(18,2) USING "discountTotal"::DECIMAL(18,2),
  ALTER COLUMN "taxAmount" TYPE DECIMAL(18,2) USING "taxAmount"::DECIMAL(18,2),
  ALTER COLUMN "netAmount" TYPE DECIMAL(18,2) USING "netAmount"::DECIMAL(18,2);

ALTER TABLE "InvoiceSalesItem"
  ALTER COLUMN "factor" TYPE DECIMAL(18,6) USING "factor"::DECIMAL(18,6),
  ALTER COLUMN "quantity" TYPE DECIMAL(18,6) USING "quantity"::DECIMAL(18,6),
  ALTER COLUMN "price" TYPE DECIMAL(18,4) USING "price"::DECIMAL(18,4),
  ALTER COLUMN "discount" TYPE DECIMAL(18,2) USING "discount"::DECIMAL(18,2);

ALTER TABLE "InvoicePurchase"
  ALTER COLUMN "totalAmount" TYPE DECIMAL(18,2) USING "totalAmount"::DECIMAL(18,2),
  ALTER COLUMN "discountTotal" TYPE DECIMAL(18,2) USING "discountTotal"::DECIMAL(18,2),
  ALTER COLUMN "netAmount" TYPE DECIMAL(18,2) USING "netAmount"::DECIMAL(18,2),
  ALTER COLUMN "taxAmount" TYPE DECIMAL(18,2) USING "taxAmount"::DECIMAL(18,2);

ALTER TABLE "InvoicePurchaseItem"
  ALTER COLUMN "discount" TYPE DECIMAL(18,2) USING "discount"::DECIMAL(18,2),
  ALTER COLUMN "totalLineAmount" TYPE DECIMAL(18,2) USING "totalLineAmount"::DECIMAL(18,2);

ALTER TABLE "PurchaseReturn"
  ALTER COLUMN "taxAmount" TYPE DECIMAL(18,2) USING "taxAmount"::DECIMAL(18,2),
  ALTER COLUMN "netAmount" TYPE DECIMAL(18,2) USING "netAmount"::DECIMAL(18,2);

ALTER TABLE "SalesReturn"
  ALTER COLUMN "taxAmount" TYPE DECIMAL(18,2) USING "taxAmount"::DECIMAL(18,2),
  ALTER COLUMN "netAmount" TYPE DECIMAL(18,2) USING "netAmount"::DECIMAL(18,2);

CREATE TABLE IF NOT EXISTS "IdempotencyRecord" (
  "id" SERIAL NOT NULL,
  "userId" INTEGER NOT NULL,
  "method" TEXT NOT NULL,
  "path" TEXT NOT NULL,
  "idempotencyKey" TEXT NOT NULL,
  "requestHash" TEXT NOT NULL,
  "statusCode" INTEGER NOT NULL,
  "responseBody" JSONB,
  "expiresAt" TIMESTAMP(3) NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "IdempotencyRecord_pkey" PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX IF NOT EXISTS "IdempotencyRecord_userId_method_path_idempotencyKey_key"
  ON "IdempotencyRecord"("userId", "method", "path", "idempotencyKey");
CREATE INDEX IF NOT EXISTS "IdempotencyRecord_expiresAt_idx" ON "IdempotencyRecord"("expiresAt");

CREATE INDEX IF NOT EXISTS "InvoiceSales_customerId_idx" ON "InvoiceSales"("customerId");
CREATE INDEX IF NOT EXISTS "InvoicePurchase_supplierId_idx" ON "InvoicePurchase"("supplierId");
CREATE INDEX IF NOT EXISTS "SalesReturn_saleId_idx" ON "SalesReturn"("saleId");
CREATE INDEX IF NOT EXISTS "SalesReturn_customerId_idx" ON "SalesReturn"("customerId");
CREATE INDEX IF NOT EXISTS "PurchaseReturn_purchaseId_idx" ON "PurchaseReturn"("purchaseId");
CREATE INDEX IF NOT EXISTS "PurchaseReturn_supplierId_idx" ON "PurchaseReturn"("supplierId");
CREATE INDEX IF NOT EXISTS "JournalLine_accountId_idx" ON "JournalLine"("accountId");
CREATE INDEX IF NOT EXISTS "JournalLine_customerId_idx" ON "JournalLine"("customerId");
CREATE INDEX IF NOT EXISTS "JournalLine_supplierId_idx" ON "JournalLine"("supplierId");
CREATE INDEX IF NOT EXISTS "AuditLog_createdAt_idx" ON "AuditLog"("createdAt");
