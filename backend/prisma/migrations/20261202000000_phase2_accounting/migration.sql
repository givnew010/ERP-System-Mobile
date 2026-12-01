-- Phase 2 Accounting & Financial Corrections Migration
-- Non-destructive migration adding Multi-Currency FX columns, Fiscal Years & Financial Periods,
-- Customer Receipt Vouchers, Supplier & General Payment Vouchers, Expenses, Opening Balance Batches,
-- and extended JournalEntry / JournalLine / SystemAccountKey metadata.

ALTER TYPE "SystemAccountKey" ADD VALUE IF NOT EXISTS 'ACCRUED_EXPENSES';
ALTER TYPE "SystemAccountKey" ADD VALUE IF NOT EXISTS 'FX_GAIN';
ALTER TYPE "SystemAccountKey" ADD VALUE IF NOT EXISTS 'FX_LOSS';
ALTER TYPE "SystemAccountKey" ADD VALUE IF NOT EXISTS 'RETAINED_EARNINGS';
ALTER TYPE "SystemAccountKey" ADD VALUE IF NOT EXISTS 'OPENING_EQUITY';

CREATE TABLE IF NOT EXISTS "FiscalYear" (
    "id" SERIAL NOT NULL,
    "code" TEXT NOT NULL,
    "name" TEXT NOT NULL,
    "startDate" DATE NOT NULL,
    "endDate" DATE NOT NULL,
    "status" TEXT NOT NULL DEFAULT 'open',
    "isDefault" BOOLEAN NOT NULL DEFAULT false,
    "closedAt" TIMESTAMP(3),
    "closedBy" TEXT,
    "closingJournalEntryId" INTEGER,
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "FiscalYear_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX IF NOT EXISTS "FiscalYear_code_key" ON "FiscalYear"("code");

CREATE TABLE IF NOT EXISTS "FinancialPeriod" (
    "id" SERIAL NOT NULL,
    "fiscalYearId" INTEGER NOT NULL,
    "periodNumber" INTEGER NOT NULL,
    "name" TEXT NOT NULL,
    "periodType" TEXT NOT NULL DEFAULT 'MONTHLY',
    "startDate" DATE NOT NULL,
    "endDate" DATE NOT NULL,
    "status" TEXT NOT NULL DEFAULT 'open',
    "closedAt" TIMESTAMP(3),
    "closedBy" TEXT,
    "reopenedAt" TIMESTAMP(3),
    "reopenedBy" TEXT,
    "reopenReason" TEXT,

    CONSTRAINT "FinancialPeriod_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "FinancialPeriod_fiscalYearId_fkey" FOREIGN KEY ("fiscalYearId") REFERENCES "FiscalYear"("id") ON DELETE CASCADE ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "FinancialPeriod_fiscalYearId_periodNumber_key" ON "FinancialPeriod"("fiscalYearId", "periodNumber");
CREATE INDEX IF NOT EXISTS "FinancialPeriod_startDate_endDate_idx" ON "FinancialPeriod"("startDate", "endDate");

ALTER TABLE "InvoiceSales"
    ADD COLUMN IF NOT EXISTS "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "baseNetAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "paidAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "financialPeriodId" INTEGER;

UPDATE "InvoiceSales" SET "baseNetAmount" = "netAmount" WHERE "baseNetAmount" = 0 AND "netAmount" <> 0;
UPDATE "InvoiceSales" SET "paidAmount" = "netAmount" WHERE "status" = 'posted' AND "paymentType" IN ('cash', 'transfer') AND "paidAmount" = 0;

ALTER TABLE "InvoicePurchase"
    ADD COLUMN IF NOT EXISTS "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "baseNetAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "paidAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "financialPeriodId" INTEGER;

UPDATE "InvoicePurchase" SET "baseNetAmount" = "netAmount" WHERE "baseNetAmount" = 0 AND "netAmount" <> 0;
UPDATE "InvoicePurchase" SET "paidAmount" = "netAmount" WHERE "status" = 'posted' AND "paymentType" IN ('cash', 'transfer') AND "paidAmount" = 0;

ALTER TABLE "SalesReturn"
    ADD COLUMN IF NOT EXISTS "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "baseNetAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "financialPeriodId" INTEGER;

UPDATE "SalesReturn" SET "baseNetAmount" = "netAmount" WHERE "baseNetAmount" = 0 AND "netAmount" <> 0;

ALTER TABLE "PurchaseReturn"
    ADD COLUMN IF NOT EXISTS "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "baseNetAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "financialPeriodId" INTEGER;

UPDATE "PurchaseReturn" SET "baseNetAmount" = "netAmount" WHERE "baseNetAmount" = 0 AND "netAmount" <> 0;

ALTER TABLE "JournalEntry"
    ADD COLUMN IF NOT EXISTS "entryNo" INTEGER,
    ADD COLUMN IF NOT EXISTS "referenceNo" TEXT,
    ADD COLUMN IF NOT EXISTS "createdBy" TEXT,
    ADD COLUMN IF NOT EXISTS "financialPeriodId" INTEGER,
    ADD COLUMN IF NOT EXISTS "currencyId" INTEGER,
    ADD COLUMN IF NOT EXISTS "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "reversalOfId" INTEGER,
    ADD COLUMN IF NOT EXISTS "reversedById" INTEGER;

UPDATE "JournalEntry" SET "entryNo" = "id" WHERE "entryNo" IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS "JournalEntry_entryNo_key" ON "JournalEntry"("entryNo");
CREATE INDEX IF NOT EXISTS "JournalEntry_status_idx" ON "JournalEntry"("status");

ALTER TABLE "JournalLine"
    ADD COLUMN IF NOT EXISTS "currencyId" INTEGER,
    ADD COLUMN IF NOT EXISTS "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS "foreignDebit" DECIMAL(18,4) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS "foreignCredit" DECIMAL(18,4) NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS "ReceiptVoucher" (
    "id" SERIAL NOT NULL,
    "no" INTEGER NOT NULL,
    "date" DATE NOT NULL,
    "customerId" INTEGER NOT NULL,
    "cashAccountId" INTEGER NOT NULL,
    "paymentMethod" TEXT NOT NULL DEFAULT 'cash',
    "currencyId" INTEGER NOT NULL,
    "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    "amount" DECIMAL(18,2) NOT NULL,
    "baseAmount" DECIMAL(18,2) NOT NULL,
    "isAdvance" BOOLEAN NOT NULL DEFAULT false,
    "referenceNo" TEXT,
    "note" TEXT,
    "status" TEXT NOT NULL DEFAULT 'draft',
    "branchId" INTEGER DEFAULT 1,
    "financialPeriodId" INTEGER,
    "journalEntryId" INTEGER,
    "reversalJournalEntryId" INTEGER,
    "createdBy" TEXT,
    "postedAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "ReceiptVoucher_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "ReceiptVoucher_customerId_fkey" FOREIGN KEY ("customerId") REFERENCES "Customer"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "ReceiptVoucher_cashAccountId_fkey" FOREIGN KEY ("cashAccountId") REFERENCES "Account"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "ReceiptVoucher_currencyId_fkey" FOREIGN KEY ("currencyId") REFERENCES "Currency"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "ReceiptVoucher_financialPeriodId_fkey" FOREIGN KEY ("financialPeriodId") REFERENCES "FinancialPeriod"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "ReceiptVoucher_no_key" ON "ReceiptVoucher"("no");
CREATE INDEX IF NOT EXISTS "ReceiptVoucher_customerId_date_idx" ON "ReceiptVoucher"("customerId", "date");
CREATE INDEX IF NOT EXISTS "ReceiptVoucher_status_idx" ON "ReceiptVoucher"("status");

CREATE TABLE IF NOT EXISTS "ReceiptVoucherAllocation" (
    "id" SERIAL NOT NULL,
    "voucherId" INTEGER NOT NULL,
    "salesInvoiceId" INTEGER NOT NULL,
    "allocatedAmount" DECIMAL(18,2) NOT NULL,
    "allocatedBaseAmount" DECIMAL(18,2) NOT NULL,

    CONSTRAINT "ReceiptVoucherAllocation_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "ReceiptVoucherAllocation_voucherId_fkey" FOREIGN KEY ("voucherId") REFERENCES "ReceiptVoucher"("id") ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT "ReceiptVoucherAllocation_salesInvoiceId_fkey" FOREIGN KEY ("salesInvoiceId") REFERENCES "InvoiceSales"("id") ON DELETE RESTRICT ON UPDATE CASCADE
);
CREATE INDEX IF NOT EXISTS "ReceiptVoucherAllocation_voucherId_idx" ON "ReceiptVoucherAllocation"("voucherId");
CREATE INDEX IF NOT EXISTS "ReceiptVoucherAllocation_salesInvoiceId_idx" ON "ReceiptVoucherAllocation"("salesInvoiceId");

CREATE TABLE IF NOT EXISTS "Expense" (
    "id" SERIAL NOT NULL,
    "no" INTEGER NOT NULL,
    "date" DATE NOT NULL,
    "expenseAccountId" INTEGER NOT NULL,
    "categoryName" TEXT NOT NULL DEFAULT '',
    "payeeName" TEXT,
    "paymentMode" TEXT NOT NULL DEFAULT 'PAID',
    "cashAccountId" INTEGER,
    "currencyId" INTEGER NOT NULL,
    "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    "amount" DECIMAL(18,2) NOT NULL,
    "taxAmount" DECIMAL(18,2) NOT NULL DEFAULT 0,
    "netAmount" DECIMAL(18,2) NOT NULL,
    "baseNetAmount" DECIMAL(18,2) NOT NULL,
    "referenceNo" TEXT,
    "note" TEXT,
    "status" TEXT NOT NULL DEFAULT 'draft',
    "branchId" INTEGER DEFAULT 1,
    "financialPeriodId" INTEGER,
    "journalEntryId" INTEGER,
    "reversalJournalEntryId" INTEGER,
    "createdBy" TEXT,
    "postedAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "Expense_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "Expense_expenseAccountId_fkey" FOREIGN KEY ("expenseAccountId") REFERENCES "Account"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "Expense_cashAccountId_fkey" FOREIGN KEY ("cashAccountId") REFERENCES "Account"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "Expense_currencyId_fkey" FOREIGN KEY ("currencyId") REFERENCES "Currency"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "Expense_financialPeriodId_fkey" FOREIGN KEY ("financialPeriodId") REFERENCES "FinancialPeriod"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "Expense_no_key" ON "Expense"("no");
CREATE INDEX IF NOT EXISTS "Expense_date_idx" ON "Expense"("date");
CREATE INDEX IF NOT EXISTS "Expense_status_idx" ON "Expense"("status");

CREATE TABLE IF NOT EXISTS "PaymentVoucher" (
    "id" SERIAL NOT NULL,
    "no" INTEGER NOT NULL,
    "date" DATE NOT NULL,
    "voucherType" TEXT NOT NULL DEFAULT 'SUPPLIER',
    "supplierId" INTEGER,
    "payeeName" TEXT,
    "cashAccountId" INTEGER NOT NULL,
    "targetAccountId" INTEGER,
    "expenseId" INTEGER,
    "paymentMethod" TEXT NOT NULL DEFAULT 'cash',
    "currencyId" INTEGER NOT NULL,
    "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    "amount" DECIMAL(18,2) NOT NULL,
    "baseAmount" DECIMAL(18,2) NOT NULL,
    "isAdvance" BOOLEAN NOT NULL DEFAULT false,
    "referenceNo" TEXT,
    "note" TEXT,
    "status" TEXT NOT NULL DEFAULT 'draft',
    "branchId" INTEGER DEFAULT 1,
    "financialPeriodId" INTEGER,
    "journalEntryId" INTEGER,
    "reversalJournalEntryId" INTEGER,
    "createdBy" TEXT,
    "postedAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "PaymentVoucher_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "PaymentVoucher_supplierId_fkey" FOREIGN KEY ("supplierId") REFERENCES "Supplier"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "PaymentVoucher_cashAccountId_fkey" FOREIGN KEY ("cashAccountId") REFERENCES "Account"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "PaymentVoucher_targetAccountId_fkey" FOREIGN KEY ("targetAccountId") REFERENCES "Account"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "PaymentVoucher_expenseId_fkey" FOREIGN KEY ("expenseId") REFERENCES "Expense"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "PaymentVoucher_currencyId_fkey" FOREIGN KEY ("currencyId") REFERENCES "Currency"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "PaymentVoucher_financialPeriodId_fkey" FOREIGN KEY ("financialPeriodId") REFERENCES "FinancialPeriod"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "PaymentVoucher_no_key" ON "PaymentVoucher"("no");
CREATE INDEX IF NOT EXISTS "PaymentVoucher_supplierId_date_idx" ON "PaymentVoucher"("supplierId", "date");
CREATE INDEX IF NOT EXISTS "PaymentVoucher_expenseId_idx" ON "PaymentVoucher"("expenseId");
CREATE INDEX IF NOT EXISTS "PaymentVoucher_status_idx" ON "PaymentVoucher"("status");

CREATE TABLE IF NOT EXISTS "PaymentVoucherAllocation" (
    "id" SERIAL NOT NULL,
    "voucherId" INTEGER NOT NULL,
    "purchaseInvoiceId" INTEGER NOT NULL,
    "allocatedAmount" DECIMAL(18,2) NOT NULL,
    "allocatedBaseAmount" DECIMAL(18,2) NOT NULL,

    CONSTRAINT "PaymentVoucherAllocation_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "PaymentVoucherAllocation_voucherId_fkey" FOREIGN KEY ("voucherId") REFERENCES "PaymentVoucher"("id") ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT "PaymentVoucherAllocation_purchaseInvoiceId_fkey" FOREIGN KEY ("purchaseInvoiceId") REFERENCES "InvoicePurchase"("id") ON DELETE RESTRICT ON UPDATE CASCADE
);
CREATE INDEX IF NOT EXISTS "PaymentVoucherAllocation_voucherId_idx" ON "PaymentVoucherAllocation"("voucherId");
CREATE INDEX IF NOT EXISTS "PaymentVoucherAllocation_purchaseInvoiceId_idx" ON "PaymentVoucherAllocation"("purchaseInvoiceId");

CREATE TABLE IF NOT EXISTS "OpeningBalanceBatch" (
    "id" SERIAL NOT NULL,
    "no" INTEGER NOT NULL,
    "effectiveDate" DATE NOT NULL,
    "fiscalYearId" INTEGER,
    "financialPeriodId" INTEGER,
    "autoOffsetEquity" BOOLEAN NOT NULL DEFAULT true,
    "note" TEXT,
    "status" TEXT NOT NULL DEFAULT 'draft',
    "journalEntryId" INTEGER,
    "reversalJournalEntryId" INTEGER,
    "createdBy" TEXT,
    "postedAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "OpeningBalanceBatch_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "OpeningBalanceBatch_fiscalYearId_fkey" FOREIGN KEY ("fiscalYearId") REFERENCES "FiscalYear"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "OpeningBalanceBatch_financialPeriodId_fkey" FOREIGN KEY ("financialPeriodId") REFERENCES "FinancialPeriod"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "OpeningBalanceBatch_no_key" ON "OpeningBalanceBatch"("no");
CREATE INDEX IF NOT EXISTS "OpeningBalanceBatch_status_idx" ON "OpeningBalanceBatch"("status");

CREATE TABLE IF NOT EXISTS "OpeningBalanceLine" (
    "id" SERIAL NOT NULL,
    "batchId" INTEGER NOT NULL,
    "targetType" TEXT NOT NULL DEFAULT 'ACCOUNT',
    "accountId" INTEGER NOT NULL,
    "customerId" INTEGER,
    "supplierId" INTEGER,
    "currencyId" INTEGER NOT NULL,
    "exchangeRate" DECIMAL(18,6) NOT NULL DEFAULT 1,
    "debitForeign" DECIMAL(18,2) NOT NULL DEFAULT 0,
    "creditForeign" DECIMAL(18,2) NOT NULL DEFAULT 0,
    "debitBase" DECIMAL(18,2) NOT NULL DEFAULT 0,
    "creditBase" DECIMAL(18,2) NOT NULL DEFAULT 0,
    "note" TEXT,

    CONSTRAINT "OpeningBalanceLine_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "OpeningBalanceLine_batchId_fkey" FOREIGN KEY ("batchId") REFERENCES "OpeningBalanceBatch"("id") ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT "OpeningBalanceLine_accountId_fkey" FOREIGN KEY ("accountId") REFERENCES "Account"("id") ON DELETE RESTRICT ON UPDATE CASCADE,
    CONSTRAINT "OpeningBalanceLine_customerId_fkey" FOREIGN KEY ("customerId") REFERENCES "Customer"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "OpeningBalanceLine_supplierId_fkey" FOREIGN KEY ("supplierId") REFERENCES "Supplier"("id") ON DELETE SET NULL ON UPDATE CASCADE,
    CONSTRAINT "OpeningBalanceLine_currencyId_fkey" FOREIGN KEY ("currencyId") REFERENCES "Currency"("id") ON DELETE RESTRICT ON UPDATE CASCADE
);
CREATE INDEX IF NOT EXISTS "OpeningBalanceLine_batchId_idx" ON "OpeningBalanceLine"("batchId");
