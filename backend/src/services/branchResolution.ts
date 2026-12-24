import { Prisma } from '@prisma/client';
import { DomainError, dec, prisma } from './accountingService';

/**
 * Exact BigDecimal / Prisma.Decimal formatting and strict branch resolution
 * shared across Backend Phase 2 & Phase 4 services (mirrors Android MoneyMath & BranchResolver).
 */

export const BranchIssueCode = {
  UNRESOLVABLE_BRANCH: 'UNRESOLVABLE_BRANCH',
  BRANCH_CONFLICT: 'BRANCH_CONFLICT',
  DEPTH_EXCEEDED: 'DEPTH_EXCEEDED',
  DIRECT_CYCLE: 'DIRECT_CYCLE',
  INDIRECT_CYCLE: 'INDIRECT_CYCLE',
  DANGLING_TARGET: 'DANGLING_TARGET',
  DRAFT_IN_CHAIN: 'DRAFT_IN_CHAIN',
} as const;

export type BranchIssueCodeType = (typeof BranchIssueCode)[keyof typeof BranchIssueCode];

export function formatExactDec(
  value: number | string | Prisma.Decimal | null | undefined
): string {
  const d = dec(value);
  if (d.isZero()) return '0.00';
  return d.decimalPlaces() < 2 ? d.toFixed(2) : d.toFixed();
}

export function round2Dec(value: Prisma.Decimal): number {
  return value.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toNumber();
}

export function isExactZeroDec(value: Prisma.Decimal): boolean {
  return value.isZero();
}

export function isZeroRounded2Dec(value: Prisma.Decimal): boolean {
  return value.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).isZero();
}

export function toBaseDecExact(
  foreignAmount: number | string | Prisma.Decimal | null | undefined,
  fxRate: number | string | Prisma.Decimal | null | undefined
): Prisma.Decimal {
  const rate = dec(fxRate ?? 1);
  const effectiveRate = rate.gt(0) ? rate : new Prisma.Decimal(1);
  return dec(foreignAmount ?? 0).mul(effectiveRate);
}

/**
 * Extracts strictly valid positive integer branch IDs from trusted candidates.
 * - Throws 400 when no valid branch ID exists.
 * - Throws 400 when two or more distinct valid branch IDs disagree (even if others are null).
 */
export function resolveRequiredBranchId(
  candidates: Array<number | null | undefined>
): number {
  const unique = new Set<number>();
  for (const id of candidates) {
    if (typeof id === 'number' && Number.isInteger(id) && id > 0) {
      unique.add(id);
    }
  }
  if (unique.size === 0) {
    throw new DomainError(400, 'تعذر تحديد الفرع المرتبط بالمستند');
  }
  if (unique.size > 1) {
    throw new DomainError(400, 'يوجد تعارض بين الفروع المرتبطة بالمستند');
  }
  return Array.from(unique)[0];
}

/**
 * Read-side conflict-nulling helper: returns the single valid positive branch ID
 * shared by all non-null candidates, or null if unknown or conflicting.
 */
export function resolveConsistentOptionalBranchId(
  candidates: Array<number | null | undefined>
): number | null {
  const unique = new Set<number>();
  for (const id of candidates) {
    if (typeof id === 'number' && Number.isInteger(id) && id > 0) {
      unique.add(id);
    }
  }
  if (unique.size !== 1) return null;
  return Array.from(unique)[0];
}

export interface JeBranchResolution {
  journalEntryId: number;
  headerBranchId: number | null;
  docBranchId: number | null;
  effectiveBranchId: number | null;
  hasHeaderVsDocConflict: boolean;
  hasBranchConflict: boolean;
  isUnresolvable: boolean;
  issueCode: BranchIssueCodeType | null;
}

export interface LineBranchResolution {
  effectiveBranchId: number | null;
  hasHeaderVsLineConflict: boolean;
  hasLineVsDocConflict: boolean;
  hasAnyConflict: boolean;
  isUnresolvable: boolean;
  issueCode: BranchIssueCodeType | null;
}

export interface SimpleWarehouse {
  id: number;
  branchId: number | null;
}

export interface SimpleJournalEntryForBranch {
  id: number;
  sourceType: string | null;
  sourceId: number | null;
  branchId: number | null;
  reversalOfId: number | null;
  status?: string | null;
}

export interface SimpleJournalLineForBranch {
  journalEntryId: number;
  branchId?: number | null;
}

async function safeFindMany<T>(delegate: any, args?: any): Promise<T[]> {
  if (!delegate || typeof delegate.findMany !== 'function') return [];
  try {
    const res = await delegate.findMany(args);
    return Array.isArray(res) ? res : [];
  } catch (err: any) {
    if (!process.env.DATABASE_URL && typeof err?.message === 'string' && err.message.includes('DATABASE_URL')) {
      return [];
    }
    throw err;
  }
}

export class BackendBranchResolver {
  readonly warehouses: Map<number, SimpleWarehouse>;
  private readonly salesBranches: Map<number, number | null>;
  private readonly purchaseBranches: Map<number, number | null>;
  private readonly salesReturnBranches: Map<number, number | null>;
  private readonly purchaseReturnBranches: Map<number, number | null>;
  private readonly receiptBranches: Map<number, number | null>;
  private readonly paymentBranches: Map<number, number | null>;
  private readonly expenseBranches: Map<number, number | null>;
  private readonly adjustmentBranches: Map<number, number | null>;
  private readonly transferBranches: Map<number, number | null>;
  private readonly entriesById = new Map<number, SimpleJournalEntryForBranch>();
  private readonly jeCache = new Map<number, JeBranchResolution>();
  private readonly multiBranchJeIds = new Set<number>();

  constructor(params: {
    warehouses: Map<number, SimpleWarehouse>;
    salesBranches: Map<number, number | null>;
    purchaseBranches: Map<number, number | null>;
    salesReturnBranches: Map<number, number | null>;
    purchaseReturnBranches: Map<number, number | null>;
    receiptBranches: Map<number, number | null>;
    paymentBranches: Map<number, number | null>;
    expenseBranches: Map<number, number | null>;
    adjustmentBranches: Map<number, number | null>;
    transferBranches: Map<number, number | null>;
    journalEntries: SimpleJournalEntryForBranch[];
    journalLines?: SimpleJournalLineForBranch[];
  }) {
    this.warehouses = params.warehouses;
    this.salesBranches = params.salesBranches;
    this.purchaseBranches = params.purchaseBranches;
    this.salesReturnBranches = params.salesReturnBranches;
    this.purchaseReturnBranches = params.purchaseReturnBranches;
    this.receiptBranches = params.receiptBranches;
    this.paymentBranches = params.paymentBranches;
    this.expenseBranches = params.expenseBranches;
    this.adjustmentBranches = params.adjustmentBranches;
    this.transferBranches = params.transferBranches;
    for (const je of params.journalEntries) {
      this.entriesById.set(je.id, je);
    }
    const lineBranchesByJe = new Map<number, Set<number>>();
    for (const line of params.journalLines ?? []) {
      if (line.branchId == null) continue;
      let set = lineBranchesByJe.get(line.journalEntryId);
      if (!set) {
        set = new Set<number>();
        lineBranchesByJe.set(line.journalEntryId, set);
      }
      set.add(line.branchId);
    }
    for (const [jeId, set] of lineBranchesByJe.entries()) {
      if (set.size > 1) {
        this.multiBranchJeIds.add(jeId);
      }
    }
  }

  resolveDocumentBranch(
    docBranchId: number | null | undefined,
    docWarehouseId?: number | null
  ): number | null {
    const whBranchId =
      docWarehouseId != null ? this.warehouses.get(docWarehouseId)?.branchId ?? null : null;
    return resolveConsistentOptionalBranchId([docBranchId, whBranchId]);
  }

  getSalesBranch(invoiceId: number | null | undefined): number | null {
    return invoiceId != null ? this.salesBranches.get(invoiceId) ?? null : null;
  }

  getPurchaseBranch(invoiceId: number | null | undefined): number | null {
    return invoiceId != null ? this.purchaseBranches.get(invoiceId) ?? null : null;
  }

  matchesBranchFilter(
    filterBranchId: number | null | undefined,
    filterWarehouseId: number | null | undefined,
    docBranchId: number | null | undefined,
    docWarehouseId?: number | null
  ): boolean {
    if (filterWarehouseId != null && docWarehouseId != null && docWarehouseId !== filterWarehouseId) {
      return false;
    }
    if (filterBranchId == null) return true;
    return this.resolveDocumentBranch(docBranchId, docWarehouseId) === filterBranchId;
  }

  private resolveNonReversalDocBranch(je: SimpleJournalEntryForBranch): number | null {
    const sid = je.sourceId ?? 0;
    switch (je.sourceType) {
      case 'SALES_INVOICE':
      case 'INVOICE_SALES':
        return this.salesBranches.get(sid) ?? null;
      case 'PURCHASE_INVOICE':
      case 'INVOICE_PURCHASE':
        return this.purchaseBranches.get(sid) ?? null;
      case 'SALES_RETURN':
        return this.salesReturnBranches.get(sid) ?? null;
      case 'PURCHASE_RETURN':
        return this.purchaseReturnBranches.get(sid) ?? null;
      case 'RECEIPT_VOUCHER':
        return this.receiptBranches.get(sid) ?? null;
      case 'PAYMENT_VOUCHER':
        return this.paymentBranches.get(sid) ?? null;
      case 'EXPENSE':
        return this.expenseBranches.get(sid) ?? null;
      case 'ADJUSTMENT':
      case 'ADJUSTMENT_REVERSAL':
      case 'INVENTORY_ADJUSTMENT':
      case 'INVENTORY_ADJUSTMENT_REVERSE':
        return this.adjustmentBranches.get(sid) ?? null;
      case 'WAREHOUSE_TRANSFER':
        return this.transferBranches.get(sid) ?? null;
      case 'OPENING_BALANCE':
      case 'YEAR_CLOSING':
        return null;
      default:
        return null;
    }
  }

  private resolveEntryInternal(
    je: SimpleJournalEntryForBranch,
    depth: number,
    visited: Set<number>
  ): JeBranchResolution {
    if (depth === 0) {
      const cached = this.jeCache.get(je.id);
      if (cached) return cached;
    }

    if (!this.entriesById.has(je.id)) {
      this.entriesById.set(je.id, je);
    }

    let res: JeBranchResolution;
    const headerBranch = je.branchId ?? null;

    if (je.sourceType === 'REVERSAL') {
      const targetId = je.reversalOfId ?? null;
      if (targetId == null) {
        res = {
          journalEntryId: je.id,
          headerBranchId: headerBranch,
          docBranchId: null,
          effectiveBranchId: null,
          hasHeaderVsDocConflict: false,
          hasBranchConflict: false,
          isUnresolvable: true,
          issueCode: BranchIssueCode.DANGLING_TARGET,
        };
      } else if (targetId === je.id) {
        res = {
          journalEntryId: je.id,
          headerBranchId: headerBranch,
          docBranchId: null,
          effectiveBranchId: null,
          hasHeaderVsDocConflict: false,
          hasBranchConflict: false,
          isUnresolvable: true,
          issueCode: BranchIssueCode.DIRECT_CYCLE,
        };
      } else if (visited.has(targetId)) {
        res = {
          journalEntryId: je.id,
          headerBranchId: headerBranch,
          docBranchId: null,
          effectiveBranchId: null,
          hasHeaderVsDocConflict: false,
          hasBranchConflict: false,
          isUnresolvable: true,
          issueCode: BranchIssueCode.INDIRECT_CYCLE,
        };
      } else {
        const orig = this.entriesById.get(targetId);
        if (!orig) {
          res = {
            journalEntryId: je.id,
            headerBranchId: headerBranch,
            docBranchId: null,
            effectiveBranchId: null,
            hasHeaderVsDocConflict: false,
            hasBranchConflict: false,
            isUnresolvable: true,
            issueCode: BranchIssueCode.DANGLING_TARGET,
          };
        } else {
          const origStatus = (orig.status ?? 'posted').trim().toLowerCase();
          if (origStatus !== 'posted' && origStatus !== 'reversed') {
            res = {
              journalEntryId: je.id,
              headerBranchId: headerBranch,
              docBranchId: null,
              effectiveBranchId: null,
              hasHeaderVsDocConflict: false,
              hasBranchConflict: false,
              isUnresolvable: true,
              issueCode: BranchIssueCode.DRAFT_IN_CHAIN,
            };
          } else if (depth >= 5) {
            res = {
              journalEntryId: je.id,
              headerBranchId: headerBranch,
              docBranchId: null,
              effectiveBranchId: null,
              hasHeaderVsDocConflict: false,
              hasBranchConflict: false,
              isUnresolvable: true,
              issueCode: BranchIssueCode.DEPTH_EXCEEDED,
            };
          } else {
            visited.add(orig.id);
            const origRes = this.resolveEntryInternal(orig, depth + 1, visited);
            if (origRes.issueCode != null && origRes.issueCode !== BranchIssueCode.UNRESOLVABLE_BRANCH) {
              res = {
                journalEntryId: je.id,
                headerBranchId: headerBranch,
                docBranchId: origRes.effectiveBranchId,
                effectiveBranchId: null,
                hasHeaderVsDocConflict: origRes.hasBranchConflict,
                hasBranchConflict: origRes.hasBranchConflict,
                isUnresolvable: true,
                issueCode: origRes.issueCode,
              };
            } else {
              const isOrigMultiBranchSplit =
                this.multiBranchJeIds.has(orig.id) &&
                origRes.docBranchId == null &&
                !origRes.hasBranchConflict;
              const isMultiBranchPair =
                isOrigMultiBranchSplit && this.multiBranchJeIds.has(je.id);
              const docBranch = isMultiBranchPair ? null : origRes.effectiveBranchId;
              const headerMismatch =
                isMultiBranchPair &&
                headerBranch != null &&
                origRes.headerBranchId != null &&
                headerBranch !== origRes.headerBranchId;
              const conflict =
                headerMismatch ||
                (headerBranch != null && docBranch != null && headerBranch !== docBranch);
              const effective = conflict ? null : headerBranch ?? docBranch;
              const issue: BranchIssueCodeType | null = conflict
                ? BranchIssueCode.BRANCH_CONFLICT
                : effective == null
                ? BranchIssueCode.UNRESOLVABLE_BRANCH
                : null;
              res = {
                journalEntryId: je.id,
                headerBranchId: headerBranch,
                docBranchId: docBranch,
                effectiveBranchId: effective,
                hasHeaderVsDocConflict: conflict,
                hasBranchConflict: conflict,
                isUnresolvable: effective == null,
                issueCode: issue,
              };
            }
          }
        }
      }
    } else {
      const docBranch = this.resolveNonReversalDocBranch(je);
      const conflict = headerBranch != null && docBranch != null && headerBranch !== docBranch;
      const effective = conflict ? null : headerBranch ?? docBranch;
      const issue: BranchIssueCodeType | null = conflict
        ? BranchIssueCode.BRANCH_CONFLICT
        : effective == null
        ? BranchIssueCode.UNRESOLVABLE_BRANCH
        : null;
      res = {
        journalEntryId: je.id,
        headerBranchId: headerBranch,
        docBranchId: docBranch,
        effectiveBranchId: effective,
        hasHeaderVsDocConflict: conflict,
        hasBranchConflict: conflict,
        isUnresolvable: effective == null,
        issueCode: issue,
      };
    }

    if (depth === 0) {
      this.jeCache.set(je.id, res);
    }
    return res;
  }

  resolveJournalEntry(je: SimpleJournalEntryForBranch): JeBranchResolution {
    return this.resolveEntryInternal(je, 0, new Set([je.id]));
  }

  resolveJournalEntries(
    entries: SimpleJournalEntryForBranch[]
  ): Map<number, JeBranchResolution> {
    for (const je of entries) {
      this.entriesById.set(je.id, je);
    }
    const result = new Map<number, JeBranchResolution>();
    for (const je of entries) {
      result.set(je.id, this.resolveJournalEntry(je));
    }
    return result;
  }

  resolveJournalLine(
    line: SimpleJournalLineForBranch,
    je: SimpleJournalEntryForBranch
  ): LineBranchResolution {
    const jeRes = this.resolveJournalEntry(je);
    const headerBranch = jeRes.headerBranchId;
    const lineBranch = line.branchId ?? null;
    const docBranch = jeRes.docBranchId;

    const chainOrHeaderIssue =
      jeRes.issueCode != null && jeRes.issueCode !== BranchIssueCode.UNRESOLVABLE_BRANCH;
    const isMultiBranchSplit =
      this.multiBranchJeIds.has(je.id) &&
      docBranch == null &&
      !jeRes.hasBranchConflict &&
      !chainOrHeaderIssue;
    const hasHeaderVsLineConflict =
      !isMultiBranchSplit &&
      headerBranch != null &&
      lineBranch != null &&
      headerBranch !== lineBranch;
    const hasLineVsDocConflict =
      lineBranch != null && docBranch != null && lineBranch !== docBranch;
    const hasAnyConflict =
      hasHeaderVsLineConflict || hasLineVsDocConflict || jeRes.hasBranchConflict;

    const effectiveBranchId =
      hasAnyConflict || chainOrHeaderIssue
        ? null
        : lineBranch ?? headerBranch ?? docBranch;

    const issueCode: BranchIssueCodeType | null = hasAnyConflict
      ? BranchIssueCode.BRANCH_CONFLICT
      : chainOrHeaderIssue
      ? jeRes.issueCode
      : effectiveBranchId == null
      ? BranchIssueCode.UNRESOLVABLE_BRANCH
      : null;

    return {
      effectiveBranchId,
      hasHeaderVsLineConflict,
      hasLineVsDocConflict,
      hasAnyConflict,
      isUnresolvable: effectiveBranchId == null && !hasAnyConflict && !chainOrHeaderIssue,
      issueCode,
    };
  }

  static async load(db: any = prisma): Promise<BackendBranchResolver> {
    const [
      warehousesRaw,
      salesRaw,
      purchasesRaw,
      salesReturnsRaw,
      purchaseReturnsRaw,
      receiptsRaw,
      paymentsRaw,
      expensesRaw,
      adjustmentsRaw,
      transfersRaw,
      journalEntriesRaw,
      journalLinesRaw,
    ] = await Promise.all([
      safeFindMany<SimpleWarehouse>(db.warehouse, { select: { id: true, branchId: true } }),
      safeFindMany<any>(db.invoiceSales, { select: { id: true, branchId: true, warehouseId: true } }),
      safeFindMany<any>(db.invoicePurchase, { select: { id: true, branchId: true, warehouseId: true } }),
      safeFindMany<any>(db.salesReturn, { select: { id: true, branchId: true, warehouseId: true, saleId: true } }),
      safeFindMany<any>(db.purchaseReturn, { select: { id: true, branchId: true, warehouseId: true, purchaseId: true } }),
      safeFindMany<any>(db.receiptVoucher, { select: { id: true, branchId: true } }),
      safeFindMany<any>(db.paymentVoucher, { select: { id: true, branchId: true } }),
      safeFindMany<any>(db.expense, { select: { id: true, branchId: true } }),
      safeFindMany<any>(db.inventoryAdjustment, { select: { id: true, branchId: true, warehouseId: true } }),
      safeFindMany<any>(db.warehouseTransfer, { select: { id: true, branchId: true, fromWarehouseId: true, toWarehouseId: true } }),
      safeFindMany<SimpleJournalEntryForBranch>(db.journalEntry, {
        select: { id: true, sourceType: true, sourceId: true, branchId: true, reversalOfId: true, status: true },
      }),
      safeFindMany<SimpleJournalLineForBranch>(db.journalLine, {
        select: { journalEntryId: true, branchId: true },
      }),
    ]);

    const warehouses = new Map<number, SimpleWarehouse>();
    for (const w of warehousesRaw) warehouses.set(w.id, { id: w.id, branchId: w.branchId ?? null });

    const salesBranches = new Map<number, number | null>();
    for (const inv of salesRaw) {
      salesBranches.set(
        inv.id,
        resolveConsistentOptionalBranchId([
          inv.branchId,
          inv.warehouseId != null ? warehouses.get(inv.warehouseId)?.branchId ?? null : null,
        ])
      );
    }

    const purchaseBranches = new Map<number, number | null>();
    for (const inv of purchasesRaw) {
      purchaseBranches.set(
        inv.id,
        resolveConsistentOptionalBranchId([
          inv.branchId,
          inv.warehouseId != null ? warehouses.get(inv.warehouseId)?.branchId ?? null : null,
        ])
      );
    }

    const salesReturnBranches = new Map<number, number | null>();
    for (const ret of salesReturnsRaw) {
      salesReturnBranches.set(
        ret.id,
        resolveConsistentOptionalBranchId([
          ret.branchId,
          ret.warehouseId != null ? warehouses.get(ret.warehouseId)?.branchId ?? null : null,
          ret.saleId != null ? salesBranches.get(ret.saleId) ?? null : null,
        ])
      );
    }

    const purchaseReturnBranches = new Map<number, number | null>();
    for (const ret of purchaseReturnsRaw) {
      purchaseReturnBranches.set(
        ret.id,
        resolveConsistentOptionalBranchId([
          ret.branchId,
          ret.warehouseId != null ? warehouses.get(ret.warehouseId)?.branchId ?? null : null,
          ret.purchaseId != null ? purchaseBranches.get(ret.purchaseId) ?? null : null,
        ])
      );
    }

    const receiptBranches = new Map<number, number | null>();
    for (const r of receiptsRaw) receiptBranches.set(r.id, r.branchId ?? null);

    const paymentBranches = new Map<number, number | null>();
    for (const p of paymentsRaw) paymentBranches.set(p.id, p.branchId ?? null);

    const expenseBranches = new Map<number, number | null>();
    for (const e of expensesRaw) expenseBranches.set(e.id, e.branchId ?? null);

    const adjustmentBranches = new Map<number, number | null>();
    for (const a of adjustmentsRaw) {
      adjustmentBranches.set(
        a.id,
        resolveConsistentOptionalBranchId([
          a.branchId,
          a.warehouseId != null ? warehouses.get(a.warehouseId)?.branchId ?? null : null,
        ])
      );
    }

    const transferBranches = new Map<number, number | null>();
    for (const t of transfersRaw) {
      transferBranches.set(
        t.id,
        resolveConsistentOptionalBranchId([
          t.branchId,
          t.fromWarehouseId != null ? warehouses.get(t.fromWarehouseId)?.branchId ?? null : null,
        ])
      );
    }

    return new BackendBranchResolver({
      warehouses,
      salesBranches,
      purchaseBranches,
      salesReturnBranches,
      purchaseReturnBranches,
      receiptBranches,
      paymentBranches,
      expenseBranches,
      adjustmentBranches,
      transferBranches,
      journalEntries: journalEntriesRaw,
      journalLines: journalLinesRaw,
    });
  }
}
