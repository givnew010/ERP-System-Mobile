-- Phase 3 Inventory Management & Stock Control Migration
-- Additive, non-destructive PostgreSQL migration preserving all Phase 1 & Phase 2 records.

ALTER TABLE "Warehouse"
    ADD COLUMN IF NOT EXISTS "code" TEXT,
    ADD COLUMN IF NOT EXISTS "description" TEXT,
    ADD COLUMN IF NOT EXISTS "isActive" BOOLEAN NOT NULL DEFAULT true;

UPDATE "Warehouse"
SET "code" = 'WH-' || LPAD("no"::TEXT, 3, '0')
WHERE "code" IS NULL OR TRIM("code") = '';

CREATE UNIQUE INDEX IF NOT EXISTS "Warehouse_code_key" ON "Warehouse"("code");

ALTER TABLE "Product"
    ADD COLUMN IF NOT EXISTS "unitPrecision" INTEGER NOT NULL DEFAULT 2,
    ADD COLUMN IF NOT EXISTS "trackBatch" BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS "trackExpiry" BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS "allowNegativeStock" BOOLEAN,
    ADD COLUMN IF NOT EXISTS "minStockLevel" DOUBLE PRECISION NOT NULL DEFAULT 5;

ALTER TABLE "ProductStock"
    ADD COLUMN IF NOT EXISTS "avgCostBase" DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP;

UPDATE "ProductStock" ps
SET "avgCostBase" = COALESCE(
    (SELECT pu."costPrice"
     FROM "ProductUnit" pu
     WHERE pu."productStockId" = ps."id" AND pu."isBaseUnit" = true
     LIMIT 1),
    0
)
WHERE ps."avgCostBase" = 0;

ALTER TABLE "InvoiceSalesItem"
    ADD COLUMN IF NOT EXISTS "batchId" INTEGER,
    ADD COLUMN IF NOT EXISTS "batchNo" TEXT,
    ADD COLUMN IF NOT EXISTS "expiryDate" DATE;

ALTER TABLE "SalesReturnItem"
    ADD COLUMN IF NOT EXISTS "batchId" INTEGER,
    ADD COLUMN IF NOT EXISTS "batchNo" TEXT,
    ADD COLUMN IF NOT EXISTS "expiryDate" DATE;

ALTER TABLE "InvoicePurchaseItem"
    ADD COLUMN IF NOT EXISTS "batchNo" TEXT,
    ADD COLUMN IF NOT EXISTS "manufacturingDate" DATE,
    ADD COLUMN IF NOT EXISTS "expiryDate" DATE;

ALTER TABLE "PurchaseReturnItem"
    ADD COLUMN IF NOT EXISTS "batchId" INTEGER,
    ADD COLUMN IF NOT EXISTS "batchNo" TEXT,
    ADD COLUMN IF NOT EXISTS "expiryDate" DATE;

ALTER TABLE "StockMovement"
    ADD COLUMN IF NOT EXISTS "unitName" TEXT,
    ADD COLUMN IF NOT EXISTS "factor" DOUBLE PRECISION NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "batchId" INTEGER,
    ADD COLUMN IF NOT EXISTS "batchNo" TEXT,
    ADD COLUMN IF NOT EXISTS "createdBy" TEXT,
    ADD COLUMN IF NOT EXISTS "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN IF NOT EXISTS "isReversal" BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS "reversalOfId" INTEGER;

ALTER TABLE "InventoryAdjustment"
    ADD COLUMN IF NOT EXISTS "adjustmentType" TEXT NOT NULL DEFAULT 'MANUAL',
    ADD COLUMN IF NOT EXISTS "countSessionId" INTEGER,
    ADD COLUMN IF NOT EXISTS "journalEntryId" INTEGER,
    ADD COLUMN IF NOT EXISTS "reversalOfId" INTEGER,
    ADD COLUMN IF NOT EXISTS "createdBy" TEXT,
    ADD COLUMN IF NOT EXISTS "postedAt" TIMESTAMP(3),
    ADD COLUMN IF NOT EXISTS "reversedAt" TIMESTAMP(3);

ALTER TABLE "InventoryAdjustmentItem"
    ADD COLUMN IF NOT EXISTS "unitName" TEXT NOT NULL DEFAULT 'حبة',
    ADD COLUMN IF NOT EXISTS "factor" DOUBLE PRECISION NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "unitCost" DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "totalCost" DOUBLE PRECISION NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "batchId" INTEGER,
    ADD COLUMN IF NOT EXISTS "batchNo" TEXT,
    ADD COLUMN IF NOT EXISTS "expiryDate" DATE;

CREATE TABLE IF NOT EXISTS "InventoryPolicy" (
    "id" INTEGER NOT NULL DEFAULT 1,
    "allowNegativeStock" BOOLEAN NOT NULL DEFAULT false,
    "costingMethod" TEXT NOT NULL DEFAULT 'WAC',
    "expiryWarningDays" INTEGER NOT NULL DEFAULT 30,
    "blockExpiredIssue" BOOLEAN NOT NULL DEFAULT true,
    "allocationPolicy" TEXT NOT NULL DEFAULT 'FEFO',
    "enforceBatchOnTracked" BOOLEAN NOT NULL DEFAULT true,
    "updatedBy" TEXT,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "InventoryPolicy_pkey" PRIMARY KEY ("id")
);

INSERT INTO "InventoryPolicy" ("id", "allowNegativeStock", "costingMethod", "expiryWarningDays", "blockExpiredIssue", "allocationPolicy", "enforceBatchOnTracked")
VALUES (1, false, 'WAC', 30, true, 'FEFO', true)
ON CONFLICT ("id") DO NOTHING;

CREATE TABLE IF NOT EXISTS "WarehouseTransfer" (
    "id" SERIAL NOT NULL,
    "no" INTEGER NOT NULL,
    "date" DATE NOT NULL,
    "fromWarehouseId" INTEGER NOT NULL,
    "toWarehouseId" INTEGER NOT NULL,
    "branchId" INTEGER DEFAULT 1,
    "status" TEXT NOT NULL DEFAULT 'draft',
    "note" TEXT,
    "createdBy" TEXT,
    "postedAt" TIMESTAMP(3),
    "reversedAt" TIMESTAMP(3),
    "reversalOfId" INTEGER,
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "WarehouseTransfer_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "WarehouseTransfer_fromWarehouseId_fkey" FOREIGN KEY ("fromWarehouseId") REFERENCES "Warehouse"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "WarehouseTransfer_toWarehouseId_fkey" FOREIGN KEY ("toWarehouseId") REFERENCES "Warehouse"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "WarehouseTransfer_branchId_fkey" FOREIGN KEY ("branchId") REFERENCES "Branch"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "WarehouseTransfer_no_key" ON "WarehouseTransfer"("no");
CREATE INDEX IF NOT EXISTS "WarehouseTransfer_fromWarehouseId_toWarehouseId_idx" ON "WarehouseTransfer"("fromWarehouseId", "toWarehouseId");
CREATE INDEX IF NOT EXISTS "WarehouseTransfer_status_idx" ON "WarehouseTransfer"("status");

CREATE TABLE IF NOT EXISTS "WarehouseTransferItem" (
    "id" SERIAL NOT NULL,
    "transferId" INTEGER NOT NULL,
    "productId" INTEGER NOT NULL,
    "unitName" TEXT NOT NULL DEFAULT 'حبة',
    "factor" DOUBLE PRECISION NOT NULL DEFAULT 1,
    "quantity" DECIMAL(18,6) NOT NULL,
    "baseQuantity" DECIMAL(18,6) NOT NULL,
    "unitCostBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "totalCost" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "batchId" INTEGER,
    "batchNo" TEXT,
    "expiryDate" DATE,
    "note" TEXT,

    CONSTRAINT "WarehouseTransferItem_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "WarehouseTransferItem_transferId_fkey" FOREIGN KEY ("transferId") REFERENCES "WarehouseTransfer"("id") ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT "WarehouseTransferItem_productId_fkey" FOREIGN KEY ("productId") REFERENCES "Product"("id") ON DELETE RESTRICT ON UPDATE CASCADE
);
CREATE INDEX IF NOT EXISTS "WarehouseTransferItem_transferId_idx" ON "WarehouseTransferItem"("transferId");

CREATE TABLE IF NOT EXISTS "ProductBatch" (
    "id" SERIAL NOT NULL,
    "productId" INTEGER NOT NULL,
    "warehouseId" INTEGER NOT NULL,
    "batchNo" TEXT NOT NULL,
    "manufacturingDate" DATE,
    "expiryDate" DATE,
    "receivedQtyBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "remainingQtyBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "unitCostBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "sourceType" TEXT NOT NULL DEFAULT 'MANUAL',
    "sourceId" INTEGER,
    "status" TEXT NOT NULL DEFAULT 'ACTIVE',
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "ProductBatch_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "ProductBatch_productId_fkey" FOREIGN KEY ("productId") REFERENCES "Product"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "ProductBatch_warehouseId_fkey" FOREIGN KEY ("warehouseId") REFERENCES "Warehouse"("id") ON DELETE RESTRICT ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "ProductBatch_productId_warehouseId_batchNo_key" ON "ProductBatch"("productId", "warehouseId", "batchNo");
CREATE INDEX IF NOT EXISTS "ProductBatch_expiryDate_idx" ON "ProductBatch"("expiryDate");

CREATE TABLE IF NOT EXISTS "StockCountSession" (
    "id" SERIAL NOT NULL,
    "no" INTEGER NOT NULL,
    "date" DATE NOT NULL,
    "warehouseId" INTEGER NOT NULL,
    "branchId" INTEGER DEFAULT 1,
    "status" TEXT NOT NULL DEFAULT 'draft',
    "snapshotAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "lastMovementIdAtSnapshot" INTEGER NOT NULL DEFAULT 0,
    "adjustmentId" INTEGER,
    "note" TEXT,
    "createdBy" TEXT,
    "postedAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "StockCountSession_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "StockCountSession_warehouseId_fkey" FOREIGN KEY ("warehouseId") REFERENCES "Warehouse"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "StockCountSession_branchId_fkey" FOREIGN KEY ("branchId") REFERENCES "Branch"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "StockCountSession_no_key" ON "StockCountSession"("no");
CREATE INDEX IF NOT EXISTS "StockCountSession_warehouseId_status_idx" ON "StockCountSession"("warehouseId", "status");

CREATE TABLE IF NOT EXISTS "StockCountItem" (
    "id" SERIAL NOT NULL,
    "sessionId" INTEGER NOT NULL,
    "productId" INTEGER NOT NULL,
    "batchId" INTEGER,
    "batchNo" TEXT,
    "snapshotQtyBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "countedQtyBase" DECIMAL(18,6),
    "varianceQtyBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "unitCostBase" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "varianceValue" DECIMAL(18,6) NOT NULL DEFAULT 0,
    "reason" TEXT,
    "hasMovementConflict" BOOLEAN NOT NULL DEFAULT false,

    CONSTRAINT "StockCountItem_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "StockCountItem_sessionId_fkey" FOREIGN KEY ("sessionId") REFERENCES "StockCountSession"("id") ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT "StockCountItem_productId_fkey" FOREIGN KEY ("productId") REFERENCES "Product"("id") ON DELETE RESTRICT ON UPDATE CASCADE
);
CREATE INDEX IF NOT EXISTS "StockCountItem_sessionId_idx" ON "StockCountItem"("sessionId");
