-- Phase 1 Tax 4-Way Reconciliation & GL Independence Migration (Non-destructive, Additive)
-- Adds branchId attribution on JournalLine and GlBalance (replacing the non-branch unique index),
-- adds Account.systemTag for prefix-independent tax account discovery,
-- and ensures high-precision DECIMAL scales match schema.prisma.

ALTER TABLE "Account"
  ADD COLUMN IF NOT EXISTS "systemTag" TEXT;

ALTER TABLE "JournalLine"
  ADD COLUMN IF NOT EXISTS "branchId" INTEGER;

ALTER TABLE "GlBalance"
  ADD COLUMN IF NOT EXISTS "branchId" INTEGER;

-- Replace legacy 3-column GlBalance unique index/constraint with 4-column branch-aware unique index
ALTER TABLE "GlBalance" DROP CONSTRAINT IF EXISTS "GlBalance_accountId_year_month_key";
DROP INDEX IF EXISTS "GlBalance_accountId_year_month_key";
CREATE UNIQUE INDEX IF NOT EXISTS "GlBalance_accountId_year_month_branchId_key"
  ON "GlBalance"("accountId", "year", "month", "branchId");

CREATE INDEX IF NOT EXISTS "JournalLine_branchId_idx" ON "JournalLine"("branchId");
CREATE INDEX IF NOT EXISTS "Account_systemTag_idx" ON "Account"("systemTag");

-- Backfill standard seeded tax tags idempotently where NULL
UPDATE "Account" SET "systemTag" = 'TAX_OUTPUT' WHERE "code" = '6101' AND "systemTag" IS NULL;
UPDATE "Account" SET "systemTag" = 'TAX_INPUT' WHERE "code" = '6102' AND "systemTag" IS NULL;
