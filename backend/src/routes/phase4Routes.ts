import { Router, Request, Response } from 'express';
import { DomainError, prisma } from '../services/accountingService';
import {
  canAccessAllBranches,
  enforceBranchAccess,
  requireAnyView,
  requirePermission,
  resolveWarehouseBranchId,
} from '../middleware/rbac';
import {
  deleteTaxConfig,
  getTaxConfigsDto,
  saveTaxConfig,
  toggleTaxConfigActive,
} from '../services/taxPhase4Service';
import {
  getBalanceSheetReport,
  getCashFlowReport,
  getExpenseReport,
  getGeneralLedgerReport,
  getInventoryReport,
  getPartnerStatementReport,
  getProfitAndLossReport,
  getPurchaseReport,
  getSalesReport,
  getTaxReconciliationReport,
  getTaxReport,
  getTrialBalanceReport,
  ReportFilterInput,
} from '../services/reportingPhase4Service';
import { parseBody, parsePositiveId, taxConfigSaveSchema } from '../validation/schemas';

const phase4Routes = Router();

function handleError(res: Response, err: any) {
  if (err instanceof DomainError) {
    return res.status(err.statusCode).json({ error: err.message });
  }
  if (err?.code === 'P2002') {
    return res.status(409).json({ error: 'تعارض: رمز الضريبة أو السجل موجود مسبقاً' });
  }
  console.error('[phase4Routes error]', err);
  return res.status(500).json({ error: 'حدث خطأ داخلي أثناء معالجة الطلب' });
}

function optInt(raw: unknown, label: string): number | null {
  if (raw === undefined || raw === null || String(raw).trim() === '') return null;
  const n = Number(raw);
  if (!Number.isInteger(n) || n <= 0) {
    throw new DomainError(400, `قيمة ${label} غير صالحة`);
  }
  return n;
}

async function buildFilterFromQuery(req: Request, res: Response): Promise<ReportFilterInput | null> {
  const auth = req.auth!;
  const qBranch = optInt(req.query.branchId, 'الفرع');
  if (qBranch && !(await enforceBranchAccess(req, res, qBranch))) {
    return null;
  }
  const effectiveBranch = canAccessAllBranches(auth) ? qBranch : auth.branchId;

  const qWh = optInt(req.query.warehouseId, 'المستودع');
  if (qWh) {
    const whBranch = await resolveWarehouseBranchId(qWh);
    if (!(await enforceBranchAccess(req, res, whBranch))) {
      return null;
    }
  }

  return {
    fromDate: (req.query.fromDate as string) ?? (req.query.from as string) ?? null,
    toDate: (req.query.toDate as string) ?? (req.query.to as string) ?? (req.query.asOf as string) ?? null,
    compareFromDate: (req.query.compareFromDate as string) ?? null,
    compareToDate: (req.query.compareToDate as string) ?? null,
    periodId: optInt(req.query.periodId, 'الفترة المالية'),
    branchId: effectiveBranch,
    warehouseId: qWh,
    customerId: optInt(req.query.customerId, 'العميل'),
    supplierId: optInt(req.query.supplierId, 'المورد'),
    accountId: optInt(req.query.accountId, 'الحساب'),
    productId: optInt(req.query.productId, 'المنتج'),
    paymentMethod: typeof req.query.paymentMethod === 'string' ? req.query.paymentMethod : null,
    status: typeof req.query.status === 'string' ? req.query.status : null,
    taxConfigId: optInt(req.query.taxConfigId, 'إعداد الضريبة'),
    includeZeroBalances: String(req.query.includeZeroBalances ?? '').toLowerCase() === 'true',
    search: typeof req.query.search === 'string' ? req.query.search : null,
    sortBy: typeof req.query.sortBy === 'string' ? req.query.sortBy : null,
    sortDir: typeof req.query.sortDir === 'string' ? req.query.sortDir : 'DESC',
    page: req.query.page ? Math.max(1, Number(req.query.page) || 1) : 1,
    pageSize: req.query.pageSize ? Math.max(1, Math.min(500, Number(req.query.pageSize) || 50)) : 50,
  };
}

// ==================== TAX CONFIG CRUD ====================

phase4Routes.get(
  '/tax-configs',
  requireAnyView([
    'tax_management',
    'settings_general',
    'sales_invoice',
    'sales_return',
    'purchase_invoice',
    'purchase_return',
    'expenses',
    'products',
    'reports_tax',
    'reports_sales',
    'reports_purchases',
  ]),
  async (req, res) => {
    try {
      const list = await getTaxConfigsDto();
      const activeOnly = String(req.query.activeOnly ?? '').toLowerCase() === 'true';
      res.json(activeOnly ? list.filter((t) => t.isActive) : list);
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.post(
  '/tax-configs',
  requirePermission('tax_management', 'add'),
  async (req, res) => {
    try {
      const input = parseBody(taxConfigSaveSchema, req, res);
      if (!input) return;
      const saved = await saveTaxConfig(null, input, req.auth!.id);
      res.status(201).json(saved);
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.put(
  '/tax-configs/:id',
  requirePermission('tax_management', 'edit'),
  async (req, res) => {
    try {
      const id = parsePositiveId(req.params.id);
      if (!id) return res.status(400).json({ error: 'معرف الضريبة غير صالح' });
      const input = parseBody(taxConfigSaveSchema, req, res);
      if (!input) return;
      const saved = await saveTaxConfig(id, input, req.auth!.id);
      res.json(saved);
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.post(
  '/tax-configs/:id/toggle-active',
  requirePermission('tax_management', 'edit'),
  async (req, res) => {
    try {
      const id = parsePositiveId(req.params.id);
      if (!id) return res.status(400).json({ error: 'معرف الضريبة غير صالح' });
      const updated = await toggleTaxConfigActive(id, req.auth!.id);
      res.json(updated);
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.delete(
  '/tax-configs/:id',
  requirePermission('tax_management', 'delete'),
  async (req, res) => {
    try {
      const id = parsePositiveId(req.params.id);
      if (!id) return res.status(400).json({ error: 'معرف الضريبة غير صالح' });
      await deleteTaxConfig(id, req.auth!.id);
      res.json({ ok: true, message: 'تم حذف إعداد الضريبة' });
    } catch (err) {
      handleError(res, err);
    }
  }
);

// ==================== PHASE 4 REPORTS ====================

phase4Routes.get(
  '/reports/trial-balance',
  requireAnyView(['reports_financial', 'chart_of_accounts']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getTrialBalanceReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/general-ledger',
  requireAnyView(['reports_financial', 'chart_of_accounts']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      if (!filter.accountId) {
        return res.status(400).json({ error: 'معرف الحساب (accountId) مطلوب' });
      }
      const acc = await prisma.account.findUnique({ where: { id: filter.accountId } });
      if (!acc) return res.status(404).json({ error: 'الحساب غير موجود' });
      res.json(await getGeneralLedgerReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/profit-loss',
  requireAnyView(['reports_financial', 'dashboard']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getProfitAndLossReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/balance-sheet',
  requirePermission('reports_financial', 'view'),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getBalanceSheetReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/cash-flow',
  requireAnyView(['reports_financial', 'reports_aging']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getCashFlowReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/sales',
  requireAnyView(['reports_sales', 'reports_customers', 'sales_invoice']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getSalesReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/purchases',
  requireAnyView(['reports_purchases', 'reports_suppliers', 'purchase_invoice']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getPurchaseReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/partner-statement',
  requireAnyView([
    'reports_customers',
    'reports_suppliers',
    'reports_sales',
    'reports_purchases',
    'customers',
    'suppliers',
    'reports_aging',
  ]),
  async (req, res) => {
    try {
      const type = String(req.query.partnerType ?? req.query.type ?? '').toLowerCase();
      if (type !== 'customer' && type !== 'supplier') {
        return res.status(400).json({ error: 'نوع الطرف غير صالح (customer أو supplier)' });
      }
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      const pid =
        type === 'supplier'
          ? filter.supplierId ?? optInt(req.query.partnerId, 'المورد')
          : filter.customerId ?? optInt(req.query.partnerId, 'العميل');
      if (!pid) {
        return res.status(400).json({ error: 'معرف العميل أو المورد مطلوب' });
      }
      const nextFilter: ReportFilterInput =
        type === 'supplier'
          ? { ...filter, supplierId: pid, search: 'supplier' }
          : { ...filter, customerId: pid, search: 'customer' };
      res.json(await getPartnerStatementReport(type, pid, nextFilter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/expenses',
  requireAnyView(['reports_expenses', 'reports_financial', 'expenses']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getExpenseReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/inventory',
  requireAnyView(['reports_products', 'inventory_valuation', 'products']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getInventoryReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/tax',
  requireAnyView(['reports_tax', 'reports_financial']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getTaxReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

phase4Routes.get(
  '/reports/tax-reconciliation',
  requireAnyView(['reports_tax', 'reports_financial']),
  async (req, res) => {
    try {
      const filter = await buildFilterFromQuery(req, res);
      if (!filter) return;
      res.json(await getTaxReconciliationReport(filter));
    } catch (err) {
      handleError(res, err);
    }
  }
);

// ==================== EXPORT STREAM (CSV / EXCEL XML) ====================

function escapeCsvCell(val: unknown): string {
  const s = String(val ?? '');
  const safe = /^[=+\-@]/.test(s) && Number.isNaN(Number(s)) ? `'${s}` : s;
  return `"${safe.replace(/"/g, '""')}"`;
}

function escapeXml(val: unknown): string {
  return String(val ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

phase4Routes.get('/reports/export', async (req, res) => {
  try {
    const reportType = String(req.query.reportType ?? '').toLowerCase();
    const format = String(req.query.format ?? 'csv').toLowerCase();
    const permSection =
      reportType === 'sales'
        ? 'reports_sales'
        : reportType === 'purchases'
        ? 'reports_purchases'
        : reportType === 'expenses'
        ? 'reports_expenses'
        : reportType === 'inventory'
        ? 'reports_products'
        : reportType === 'tax' || reportType === 'tax-reconciliation'
        ? 'reports_tax'
        : 'reports_financial';

    await new Promise<void>((resolve, reject) => {
      requirePermission(permSection, 'print')(req, res, (err?: any) => {
        if (err) reject(err);
        else resolve();
      });
    });
    if (res.headersSent) return;

    const filter = await buildFilterFromQuery(req, res);
    if (!filter) return;
    const fullFilter: ReportFilterInput = { ...filter, page: 1, pageSize: 500 };

    let title = 'تقرير';
    let headers: string[] = [];
    let rows: string[][] = [];

    if (reportType === 'trial-balance') {
      const r = await getTrialBalanceReport(fullFilter);
      title = 'ميزان المراجعة';
      headers = ['الرمز', 'الحساب', 'افتتاحي مدين', 'افتتاحي دائن', 'حركة مدين', 'حركة دائن', 'ختامي مدين', 'ختامي دائن'];
      rows = r.rows.map((x: any) => [
        x.code,
        x.name,
        x.openingDebitDecimal ?? String(x.openingDebit),
        x.openingCreditDecimal ?? String(x.openingCredit),
        x.periodDebitDecimal ?? String(x.periodDebit),
        x.periodCreditDecimal ?? String(x.periodCredit),
        x.closingDebitDecimal ?? String(x.closingDebit),
        x.closingCreditDecimal ?? String(x.closingCredit),
      ]);
    } else if (reportType === 'sales') {
      const r = await getSalesReport(fullFilter);
      title = 'تقرير المبيعات';
      headers = ['رقم الفاتورة', 'التاريخ', 'العميل', 'الخاضع للضريبة', 'الضريبة', 'الصافي'];
      rows = r.rows.map((x) => [`#${x.invoiceNo}`, x.date, x.customerName, String(x.taxableAmount), String(x.taxAmount), String(x.netAmount)]);
    } else if (reportType === 'purchases') {
      const r = await getPurchaseReport(fullFilter);
      title = 'تقرير المشتريات';
      headers = ['رقم الفاتورة', 'التاريخ', 'المورد', 'الخاضع للضريبة', 'الضريبة', 'الصافي'];
      rows = r.rows.map((x) => [`#${x.invoiceNo}`, x.date, x.supplierName, String(x.taxableAmount), String(x.taxAmount), String(x.netAmount)]);
    } else if (reportType === 'expenses') {
      const r = await getExpenseReport(fullFilter);
      title = 'تقرير المصروفات';
      headers = ['الرقم', 'التاريخ', 'الحساب', 'المبلغ قبل الضريبة', 'الضريبة', 'الإجمالي'];
      rows = r.rows.map((x) => [`#${x.no}`, x.date, x.expenseAccountName, String(x.taxableAmount), String(x.taxAmount), String(x.netAmount)]);
    } else if (reportType === 'tax') {
      const r = await getTaxReport(fullFilter);
      title = 'التقرير الضريبي';
      headers = ['المستند', 'الرقم', 'التاريخ', 'الطرف', 'رمز الضريبة', 'النسبة %', 'الخاضع', 'الضريبة'];
      rows = r.documents.map((x: any) => [
        x.sourceType,
        `#${x.documentNo}`,
        x.date,
        x.partnerOrPayee,
        x.taxCode,
        String((x.taxRate * 100).toFixed(2)),
        x.taxableAmountDecimal ?? String(x.taxableAmount),
        x.taxAmountDecimal ?? String(x.taxAmount),
      ]);
    } else if (reportType === 'tax-reconciliation') {
      const r = await getTaxReconciliationReport(fullFilter);
      title = 'مطابقة الضريبة الرباعية';
      headers = ['الرمز', 'الحساب', 'الفواتير', 'القيود', 'حركة الأستاذ', 'التقرير', 'افتتاحي الأستاذ', 'ختامي الأستاذ', 'متطابق'];
      rows = r.accountChecks.map((x: any) => [
        x.accountCode,
        x.accountName,
        x.invoiceSnapshotTotalDecimal ?? String(x.invoiceSnapshotTotal),
        x.journalTaxLinesTotalDecimal ?? String(x.journalTaxLinesTotal),
        x.glLedgerBalanceDecimal ?? String(x.glLedgerBalance),
        x.reportTaxTotalDecimal ?? String(x.reportTaxTotal),
        x.glOpeningBalanceDecimal ?? String(x.glOpeningBalance ?? 0),
        x.glClosingBalanceDecimal ?? String(x.glClosingBalance ?? 0),
        x.isReconciled ? 'نعم' : 'لا',
      ]);
    } else if (reportType === 'inventory') {
      const r = await getInventoryReport(fullFilter);
      title = 'تقرير المخزون';
      headers = ['المنتج', 'المستودع', 'الكمية', 'متوسط التكلفة', 'القيمة'];
      rows = r.stockBalances.map((x) => [x.productName, x.warehouseName, String(x.quantityBase), String(x.avgCostBase), String(x.totalValue)]);
    } else {
      return res.status(400).json({ error: 'نوع التقرير غير مدعوم للتصدير المباشر' });
    }

    if (format === 'excel' || format === 'xls') {
      const xml =
        `<?xml version="1.0" encoding="UTF-8"?>\n` +
        `<Workbook xmlns="urn:schemas-microsoft-com:office:spreadsheet" xmlns:ss="urn:schemas-microsoft-com:office:spreadsheet">\n` +
        `<Worksheet ss:Name="التقرير" ss:RightToLeft="1"><Table>\n` +
        `<Row><Cell><Data ss:Type="String">${escapeXml(title)}</Data></Cell></Row>\n` +
        `<Row>${headers.map((h) => `<Cell><Data ss:Type="String">${escapeXml(h)}</Data></Cell>`).join('')}</Row>\n` +
        rows
          .map(
            (r) =>
              `<Row>${r.map((c) => `<Cell><Data ss:Type="String">${escapeXml(c)}</Data></Cell>`).join('')}</Row>`
          )
          .join('\n') +
        `\n</Table></Worksheet></Workbook>`;
      res.setHeader('Content-Type', 'application/vnd.ms-excel; charset=utf-8');
      res.setHeader('Content-Disposition', `attachment; filename="report_${reportType}.xls"`);
      return res.send(xml);
    }

    const csv =
      '\uFEFF' +
      [headers.map(escapeCsvCell).join(','), ...rows.map((r) => r.map(escapeCsvCell).join(','))].join('\r\n');
    res.setHeader('Content-Type', 'text/csv; charset=utf-8');
    res.setHeader('Content-Disposition', `attachment; filename="report_${reportType}.csv"`);
    return res.send(csv);
  } catch (err) {
    handleError(res, err);
  }
});

export default phase4Routes;
