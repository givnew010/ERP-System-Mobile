export function buildOpenApiSpec(serverUrl = '/api/v1') {
  return {
    openapi: '3.0.3',
    info: {
      title: 'AlMizan Accounting & ERP API',
      version: '1.5.0',
      description:
        'External REST API for AlMizan ERP Mobile (Phase 1-5: Auth/RBAC, Double-Entry Accounting, Multi-Warehouse Inventory, Taxes & Reporting).',
    },
    servers: [{ url: serverUrl }],
    components: {
      securitySchemes: {
        bearerAuth: {
          type: 'http',
          scheme: 'bearer',
          bearerFormat: 'JWT',
        },
      },
    },
    security: [{ bearerAuth: [] }],
    paths: {
      '/health': {
        get: {
          tags: ['Health'],
          security: [],
          summary: 'Public service and database readiness probe',
          responses: { '200': { description: 'Healthy' }, '503': { description: 'Database unavailable' } },
        },
      },
      '/auth/login': {
        post: {
          tags: ['Auth'],
          security: [],
          summary: 'Authenticate user and issue JWT',
          responses: { '200': { description: 'LoginResponse' }, '401': { description: 'Invalid credentials' } },
        },
      },
      '/auth/logout': {
        post: { tags: ['Auth'], summary: 'Revoke current JWT token' },
      },
      '/auth/refresh': {
        post: { tags: ['Auth'], summary: 'Rotate JWT for active user session' },
      },
      '/auth/change-password': {
        post: { tags: ['Auth'], summary: 'Change authenticated user password and rotate tokenVersion' },
      },
      '/auth/me': {
        get: { tags: ['Auth'], summary: 'Get authenticated user profile and RBAC matrix' },
      },
      '/dashboard/summary': {
        get: { tags: ['Dashboard'], summary: 'KPIs, cash/bank balances, VAT net & charts' },
      },
      '/sequences/next': {
        get: { tags: ['System'], summary: 'Next document sequence numbers' },
      },
      '/branches': {
        get: { tags: ['Master Data'], summary: 'List branches' },
        post: { tags: ['Master Data'], summary: 'Create branch' },
      },
      '/warehouses': {
        get: { tags: ['Inventory'], summary: 'List warehouses' },
        post: { tags: ['Inventory'], summary: 'Create warehouse' },
      },
      '/categories': {
        get: { tags: ['Master Data'], summary: 'List categories' },
        post: { tags: ['Master Data'], summary: 'Create category' },
      },
      '/units': {
        get: { tags: ['Master Data'], summary: 'List measurement units' },
        post: { tags: ['Master Data'], summary: 'Create unit' },
      },
      '/currencies': {
        get: { tags: ['Master Data'], summary: 'List currencies & FX rates' },
        post: { tags: ['Master Data'], summary: 'Create currency' },
      },
      '/users': {
        get: { tags: ['Security'], summary: 'List users with RBAC permissions' },
        post: { tags: ['Security'], summary: 'Create user with hashed password and role permissions' },
      },
      '/customers': {
        get: { tags: ['Partners'], summary: 'List customers (supports optional ?paginated=true)' },
        post: { tags: ['Partners'], summary: 'Create customer' },
      },
      '/customers/{id}': {
        get: { tags: ['Partners'], summary: 'Get customer details' },
        put: { tags: ['Partners'], summary: 'Update customer' },
        delete: { tags: ['Partners'], summary: 'Delete customer (if no linked invoices)' },
      },
      '/customers/{id}/statement': {
        get: { tags: ['Partners'], summary: 'Customer ledger statement lines' },
      },
      '/customers/import': {
        post: { tags: ['Partners'], summary: 'Bulk import customers' },
      },
      '/suppliers': {
        get: { tags: ['Partners'], summary: 'List suppliers (supports optional ?paginated=true)' },
        post: { tags: ['Partners'], summary: 'Create supplier' },
      },
      '/suppliers/{id}': {
        get: { tags: ['Partners'], summary: 'Get supplier details' },
        put: { tags: ['Partners'], summary: 'Update supplier' },
        delete: { tags: ['Partners'], summary: 'Delete supplier (if no linked invoices)' },
      },
      '/suppliers/{id}/statement': {
        get: { tags: ['Partners'], summary: 'Supplier ledger statement lines' },
      },
      '/suppliers/import': {
        post: { tags: ['Partners'], summary: 'Bulk import suppliers' },
      },
      '/products': {
        get: { tags: ['Inventory'], summary: 'List products with warehouse stock & units' },
        post: { tags: ['Inventory'], summary: 'Create product & initial stock' },
      },
      '/products/{id}': {
        get: { tags: ['Inventory'], summary: 'Get product details' },
        put: { tags: ['Inventory'], summary: 'Update product & units' },
        delete: { tags: ['Inventory'], summary: 'Delete product (if no stock movements)' },
      },
      '/products/import': {
        post: { tags: ['Inventory'], summary: 'Bulk import products' },
      },
      '/products/barcode/{code}': {
        get: { tags: ['Inventory'], summary: 'Lookup product by barcode' },
      },
      '/sales-invoices': {
        get: { tags: ['Sales'], summary: 'List sales invoices' },
        post: { tags: ['Sales'], summary: 'Create draft sales invoice' },
      },
      '/sales-invoices/{id}/post': {
        post: { tags: ['Sales'], summary: 'Atomically post sales invoice (GL + stock + batch + partner balance)' },
      },
      '/purchase-invoices': {
        get: { tags: ['Purchases'], summary: 'List purchase invoices' },
        post: { tags: ['Purchases'], summary: 'Create draft purchase invoice' },
      },
      '/purchase-invoices/{id}/post': {
        post: { tags: ['Purchases'], summary: 'Atomically post purchase invoice (GL + WAC + batch + partner balance)' },
      },
      '/sales-returns': {
        get: { tags: ['Returns'], summary: 'List sales returns' },
        post: { tags: ['Returns'], summary: 'Create draft sales return' },
      },
      '/purchase-returns': {
        get: { tags: ['Returns'], summary: 'List purchase returns' },
        post: { tags: ['Returns'], summary: 'Create draft purchase return' },
      },
      '/accounts': {
        get: { tags: ['Accounting'], summary: 'Chart of accounts with balances' },
        post: { tags: ['Accounting'], summary: 'Create account' },
      },
      '/journal-entries': {
        get: { tags: ['Accounting'], summary: 'List journal entries' },
        post: { tags: ['Accounting'], summary: 'Create balanced draft journal entry' },
      },
      '/journal-entries/{id}/post': {
        post: { tags: ['Accounting'], summary: 'Post journal entry atomically' },
      },
      '/journal-entries/{id}/reverse': {
        post: { tags: ['Accounting'], summary: 'Reverse posted journal entry with offsetting entry' },
      },
      '/receipt-vouchers': { get: { tags: ['Vouchers'], summary: 'List receipt vouchers' } },
      '/payment-vouchers': { get: { tags: ['Vouchers'], summary: 'List payment vouchers' } },
      '/expenses': { get: { tags: ['Accounting'], summary: 'List expenses' } },
      '/opening-balances': { get: { tags: ['Accounting'], summary: 'List opening balance batches' } },
      '/fiscal-years': { get: { tags: ['Accounting'], summary: 'List fiscal years and periods' } },
      '/tax-configs': { get: { tags: ['Tax'], summary: 'List tax configurations' } },
      '/reports/trial-balance': { get: { tags: ['Reports'], summary: 'Trial balance report' } },
      '/reports/general-ledger': { get: { tags: ['Reports'], summary: 'Paginated general ledger report' } },
      '/reports/profit-loss': { get: { tags: ['Reports'], summary: 'Income statement (P&L)' } },
      '/reports/balance-sheet': { get: { tags: ['Reports'], summary: 'Balance sheet' } },
      '/reports/cash-flow': { get: { tags: ['Reports'], summary: 'Cash flow statement' } },
      '/reports/tax': { get: { tags: ['Reports'], summary: 'VAT & tax summary report' } },
      '/reports/tax-reconciliation': { get: { tags: ['Reports'], summary: '4-way tax reconciliation check' } },
      '/audit-logs': { get: { tags: ['Security'], summary: 'Audit trail log entries' } },
    },
  };
}

export function renderDocsHtml(): string {
  return `<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
  <meta charset="utf-8" />
  <title>AlMizan API Documentation</title>
  <style>
    body { font-family: system-ui, sans-serif; margin: 2rem auto; max-width: 960px; background: #f8fafc; color: #0f172a; padding: 0 1rem; }
    .card { background: #fff; border: 1px solid #e2e8f0; border-radius: 10px; padding: 1.25rem; margin-bottom: 1rem; }
    code { background: #f1f5f9; padding: 0.15rem 0.4rem; border-radius: 4px; font-size: 0.9em; }
    a { color: #0369a1; }
  </style>
</head>
<body>
  <div class="card">
    <h1>نظام الميزان المحاسبي — AlMizan ERP REST API (v1.5.0)</h1>
    <p>مواصفة OpenAPI 3.0 الكاملة متوفرة بصيغة JSON عبر: <a href="/api/v1/docs.json"><code>/api/v1/docs.json</code></a></p>
    <p>فحص الجاهزية: <a href="/api/v1/health"><code>/api/v1/health</code></a></p>
  </div>
</body>
</html>`;
}
