import test, { beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { Prisma } from '@prisma/client';
import { createApp } from '../src/app';
import {
  areBalanced,
  computeTaxAndNet,
  dec,
  prisma,
  roundMoney,
  toBaseAmount,
} from '../src/services/accountingService';
import { postCountSession } from '../src/services/inventoryPhase3Service';
import { hashPassword } from '../src/utils/password';
import { clearRateLimitStores } from '../src/middleware/rateLimit';
import {
  mapAuditLogDto,
  mapCurrencyDto,
  mapCustomerDto,
  mapProductDto,
  mapSupplierDto,
} from '../src/mappers/dtoMappers';

process.env.NODE_ENV = 'test';
process.env.JWT_SECRET =
  'test-only-ephemeral-jwt-signing-key-at-least-64-characters-long-123456';

interface MockState {
  healthDbOk: boolean;
  users: Array<{
    id: number;
    no: number | null;
    username: string;
    name: string;
    email: string;
    password: string;
    isActive: boolean;
    branchId: number | null;
    tokenVersion: number;
    roleName: string;
    permCodes: string[];
  }>;
  revokedTokens: Map<string, { jti: string; userId: number; expiresAt: Date }>;
  idempotencyRecords: Map<
    string,
    {
      key: string;
      method: string;
      path: string;
      userId: number | null;
      requestHash: string;
      statusCode: number;
      responseBody: string;
      expiresAt: Date;
    }
  >;
  branches: Array<{ id: number; no: number; name: string; address: string | null; phone: string | null; managerName: string | null }>;
  customers: Array<{
    id: number;
    no: number;
    name: string;
    email: string | null;
    phone: string | null;
    address: string | null;
    taxNumber: string | null;
    commercialReg: string | null;
    customerType: string | null;
    isActive: boolean;
    openingBalance: Prisma.Decimal;
    balanceType: string;
    currentBalance: Prisma.Decimal;
    isTaxExempt: boolean;
    taxExemptionReason: string | null;
  }>;
  auditLogs: Array<{
    id: number;
    tableName: string;
    action: string;
    recordId: number | null;
    payloadJson: string | null;
    createdAt: Date;
    userId: number | null;
  }>;
  nextCustomerSeq: number;
  nextIdempotencyId: number;
  countSessionClaimCount: number;
}

const mockState: MockState = {
  healthDbOk: true,
  users: [],
  revokedTokens: new Map(),
  idempotencyRecords: new Map(),
  branches: [],
  customers: [],
  auditLogs: [],
  nextCustomerSeq: 1,
  nextIdempotencyId: 1,
  countSessionClaimCount: 1,
};

function buildRichUser(u: MockState['users'][number]) {
  return {
    id: u.id,
    no: u.no,
    username: u.username,
    name: u.name,
    email: u.email,
    password: u.password,
    isActive: u.isActive,
    branchId: u.branchId,
    tokenVersion: u.tokenVersion,
    branch: mockState.branches.find((b) => b.id === u.branchId) ?? null,
    userRoles: [
      {
        role: {
          name: u.roleName,
          rolePermissions: u.permCodes.map((code) => ({
            permission: { code, name: code },
          })),
        },
      },
    ],
  };
}

// Install stateful in-memory stubs on the Prisma singleton for isolated HTTP integration tests
function installPrismaMock() {
  const p = prisma as any;

  p.$queryRaw = async () => {
    if (!mockState.healthDbOk) throw new Error('Database unreachable');
    return [{ '?column?': 1 }];
  };

  p.$transaction = async (fn: (tx: any) => Promise<any>) => fn(p);

  p.user = {
    findUnique: async ({ where }: any) => {
      const found = mockState.users.find((u) =>
        where.id !== undefined ? u.id === where.id : u.username === where.username
      );
      return found ? buildRichUser(found) : null;
    },
    update: async ({ where, data }: any) => {
      const idx = mockState.users.findIndex((u) => u.id === where.id);
      if (idx < 0) throw Object.assign(new Error('Not found'), { code: 'P2025' });
      const cur = mockState.users[idx];
      const next = {
        ...cur,
        ...(data.password !== undefined ? { password: data.password } : {}),
        ...(data.tokenVersion !== undefined ? { tokenVersion: data.tokenVersion } : {}),
        ...(data.isActive !== undefined ? { isActive: data.isActive } : {}),
        ...(data.name !== undefined ? { name: data.name } : {}),
      };
      mockState.users[idx] = next;
      return buildRichUser(next);
    },
  };

  p.revokedToken = {
    findUnique: async ({ where }: any) => mockState.revokedTokens.get(where.jti) ?? null,
    upsert: async ({ where, create }: any) => {
      if (!mockState.revokedTokens.has(where.jti)) {
        mockState.revokedTokens.set(where.jti, { ...create });
      }
      return mockState.revokedTokens.get(where.jti);
    },
    deleteMany: async () => ({ count: 0 }),
  };

  p.idempotencyRecord = {
    findUnique: async ({ where }: any) => {
      const comp = where?.userId_method_path_idempotencyKey;
      const k = comp
        ? `${comp.userId}:${comp.method}:${comp.path}:${comp.idempotencyKey}`
        : where?.key;
      return (k ? mockState.idempotencyRecords.get(k) : null) ?? null;
    },
    upsert: async ({ where, create, update }: any) => {
      const comp = where?.userId_method_path_idempotencyKey;
      const k = comp
        ? `${comp.userId}:${comp.method}:${comp.path}:${comp.idempotencyKey}`
        : `${create.userId}:${create.method}:${create.path}:${create.idempotencyKey}`;
      const existing = mockState.idempotencyRecords.get(k);
      const next = existing ? { ...existing, ...update } : { id: mockState.nextIdempotencyId++, ...create };
      mockState.idempotencyRecords.set(k, next);
      return next;
    },
    deleteMany: async () => ({ count: 0 }),
  };

  p.auditLog = {
    create: async ({ data }: any) => {
      const row = {
        id: mockState.auditLogs.length + 1,
        tableName: data.tableName,
        action: data.action,
        recordId: data.recordId ?? null,
        oldData: data.oldData ?? null,
        newData: data.newData ?? null,
        createdAt: new Date(),
        userId: data.userId ?? null,
      };
      mockState.auditLogs.push(row);
      return row;
    },
    findMany: async () =>
      mockState.auditLogs
        .slice()
        .reverse()
        .map((a) => ({
          ...a,
          user: mockState.users.find((u) => u.id === a.userId) ?? null,
        })),
  };

  p.branch = {
    findMany: async (args?: any) => {
      const idFilter = args?.where?.id;
      if (idFilter !== undefined) {
        return mockState.branches.filter((b) => b.id === idFilter);
      }
      return mockState.branches.slice();
    },
    findUnique: async ({ where }: any) => mockState.branches.find((b) => b.id === where.id) ?? null,
  };

  p.customer = {
    findMany: async () => mockState.customers.slice().sort((a, b) => b.id - a.id),
    findUnique: async ({ where }: any) => mockState.customers.find((c) => c.id === where.id) ?? null,
    create: async ({ data }: any) => {
      const id = mockState.customers.length + 1;
      const row = {
        id,
        no: data.no ?? id,
        name: data.name,
        email: data.email ?? null,
        phone: data.phone ?? null,
        address: data.address ?? null,
        taxNumber: data.taxNumber ?? null,
        commercialReg: data.commercialReg ?? null,
        customerType: data.customerType ?? null,
        isActive: data.isActive ?? true,
        openingBalance: dec(data.openingBalance ?? 0),
        balanceType: data.balanceType ?? 'debit',
        currentBalance: dec(data.currentBalance ?? 0),
        isTaxExempt: Boolean(data.isTaxExempt),
        taxExemptionReason: data.taxExemptionReason ?? null,
      };
      mockState.customers.push(row);
      return row;
    },
  };

  p.sequence = {
    upsert: async () => ({ id: 1, name: 'customer', currentNo: mockState.nextCustomerSeq++ }),
  };

  p.stockCountSession = {
    findUnique: async () => ({
      id: 77,
      no: 1,
      date: new Date('2026-12-01'),
      snapshotAt: new Date('2026-12-01'),
      warehouseId: 1,
      warehouse: { id: 1, name: 'المستودع الرئيسي', branchId: 1 },
      status: 'draft',
      note: null,
      lastMovementIdAtSnapshot: 0,
      createdBy: 'admin',
      postedAt: null,
      adjustmentId: null,
      items: [
        {
          id: 1,
          productId: 1,
          product: { id: 1, name: 'صنف 1', barcode: '111', unitPrecision: 2 },
          snapshotQtyBase: dec(4),
          countedQtyBase: dec(5),
          varianceQtyBase: dec(1),
          unitCostBase: dec(10),
          varianceValue: dec(10),
          hasMovementConflict: false,
          note: null,
        },
      ],
    }),
    updateMany: async () => ({ count: mockState.countSessionClaimCount }),
  };

  p.stockMovement = {
    findFirst: async () => null,
    findMany: async () => [],
  };
}

installPrismaMock();

let server: http.Server;
let baseUrl = '';

async function startTestServer() {
  if (server) return;
  const app = createApp();
  await new Promise<void>((resolve) => {
    server = app.listen(0, '127.0.0.1', () => {
      const addr = server.address() as { port: number };
      baseUrl = `http://127.0.0.1:${addr.port}`;
      resolve();
    });
  });
}

after(async () => {
  if (server) {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
});

beforeEach(async () => {
  await startTestServer();
  clearRateLimitStores();
  mockState.healthDbOk = true;
  mockState.revokedTokens.clear();
  mockState.idempotencyRecords.clear();
  mockState.auditLogs = [];
  mockState.customers = [];
  mockState.nextCustomerSeq = 1;
  mockState.nextIdempotencyId = 1;
  mockState.countSessionClaimCount = 1;

  mockState.branches = [
    { id: 1, no: 1, name: 'الفرع الرئيسي', address: 'الرياض', phone: null, managerName: null },
    { id: 2, no: 2, name: 'فرع جدة', address: 'جدة', phone: null, managerName: null },
  ];

  const adminHash = await hashPassword('admin123');
  const staffHash = await hashPassword('staff123');

  mockState.users = [
    {
      id: 1,
      no: 1,
      username: 'admin',
      name: 'مدير النظام',
      email: 'admin@almizan.local',
      password: adminHash,
      isActive: true,
      branchId: 1,
      tokenVersion: 1,
      roleName: 'مدير النظام',
      permCodes: ['*:*'],
    },
    {
      id: 2,
      no: 2,
      username: 'cashier_b1',
      name: 'أمين صندوق فرع 1',
      email: 'cashier@almizan.local',
      password: staffHash,
      isActive: true,
      branchId: 1,
      tokenVersion: 1,
      roleName: 'مبيعات',
      permCodes: ['dashboard:view', 'settings_branches:view'],
    },
    {
      id: 3,
      no: 3,
      username: 'suspended',
      name: 'حساب موقوف',
      email: 'suspended@almizan.local',
      password: staffHash,
      isActive: false,
      branchId: 1,
      tokenVersion: 1,
      roleName: 'مبيعات',
      permCodes: ['dashboard:view'],
    },
  ];
});

async function apiFetch(
  path: string,
  init: { method?: string; headers?: Record<string, string>; body?: string } = {}
) {
  const res = await fetch(`${baseUrl}${path}`, init);
  const text = await res.text();
  let json: any = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = text;
  }
  return { status: res.status, headers: res.headers, json, text };
}

test('health endpoints report 200 when DB ready and 503 when DB fails', async () => {
  const r1 = await apiFetch('/health');
  assert.equal(r1.status, 200);
  assert.equal(r1.json.ok, true);
  assert.equal(r1.json.database, 'connected');
  assert.equal(r1.headers.get('x-content-type-options'), 'nosniff');
  assert.equal(r1.headers.get('x-frame-options'), 'DENY');
  assert.equal(r1.headers.get('x-powered-by'), null);

  const r2 = await apiFetch('/api/v1/health');
  assert.equal(r2.status, 200);
  assert.equal(r2.headers.get('cache-control'), 'no-store');

  mockState.healthDbOk = false;
  const r3 = await apiFetch('/api/v1/health');
  assert.equal(r3.status, 503);
  assert.equal(r3.json.ok, false);
  assert.equal(r3.json.database, 'disconnected');
});

test('OpenAPI docs.json and error handler handle invalid JSON and 404', async () => {
  const spec = await apiFetch('/api/v1/docs.json');
  assert.equal(spec.status, 200);
  assert.equal(spec.json.openapi, '3.0.3');
  assert.ok(spec.json.paths['/health']);
  assert.ok(spec.json.paths['/auth/change-password']);

  const badJson = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{broken-json',
  });
  assert.equal(badJson.status, 400);
  assert.equal(badJson.json.code, 'INVALID_JSON');

  const notFound = await apiFetch('/api/v1/nonexistent-endpoint');
  assert.equal(notFound.status, 401); // unauthenticated route blocked by requireAuth
});

test('authentication, token refresh, logout revocation, and change-password tokenVersion invalidation', async () => {
  // Invalid login
  const badLogin = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'wrong' }),
  });
  assert.equal(badLogin.status, 401);

  // Inactive account
  const inactiveLogin = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'suspended', password: 'staff123' }),
  });
  assert.equal(inactiveLogin.status, 401);

  // Valid admin login
  const loginRes = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'admin123' }),
  });
  assert.equal(loginRes.status, 200);
  assert.ok(loginRes.json.token);
  assert.equal(loginRes.json.user.username, 'admin');
  const token1 = loginRes.json.token as string;

  // Protected /auth/me succeeds with token1
  const me1 = await apiFetch('/api/v1/auth/me', {
    headers: { Authorization: `Bearer ${token1}` },
  });
  assert.equal(me1.status, 200);
  assert.equal(me1.json.username, 'admin');

  // Tampered JWT fails
  const tampered = await apiFetch('/api/v1/auth/me', {
    headers: { Authorization: `Bearer ${token1}tamper` },
  });
  assert.equal(tampered.status, 401);

  // Refresh rotates token and revokes token1 jti
  const refreshRes = await apiFetch('/api/v1/auth/refresh', {
    method: 'POST',
    headers: { Authorization: `Bearer ${token1}` },
  });
  assert.equal(refreshRes.status, 200);
  const token2 = refreshRes.json.token as string;
  assert.notEqual(token2, token1);

  const oldTokenUse = await apiFetch('/api/v1/auth/me', {
    headers: { Authorization: `Bearer ${token1}` },
  });
  assert.equal(oldTokenUse.status, 401);

  // Self-service change-password bumps tokenVersion, revokes token2, issues token3
  const wrongCur = await apiFetch('/api/v1/auth/change-password', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token2}`,
    },
    body: JSON.stringify({ currentPassword: 'wrong', newPassword: 'newPassword123' }),
  });
  assert.equal(wrongCur.status, 400);

  const chgRes = await apiFetch('/api/v1/auth/change-password', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token2}`,
    },
    body: JSON.stringify({ currentPassword: 'admin123', newPassword: 'newPassword123' }),
  });
  assert.equal(chgRes.status, 200);
  const token3 = chgRes.json.token as string;
  assert.ok(token3);

  // token2 rejected
  const afterChgOld = await apiFetch('/api/v1/auth/me', {
    headers: { Authorization: `Bearer ${token2}` },
  });
  assert.equal(afterChgOld.status, 401);

  // token3 works & logout revokes token3
  const me3 = await apiFetch('/api/v1/auth/me', {
    headers: { Authorization: `Bearer ${token3}` },
  });
  assert.equal(me3.status, 200);

  const logoutRes = await apiFetch('/api/v1/auth/logout', {
    method: 'POST',
    headers: { Authorization: `Bearer ${token3}` },
  });
  assert.equal(logoutRes.status, 200);

  const afterLogout = await apiFetch('/api/v1/auth/me', {
    headers: { Authorization: `Bearer ${token3}` },
  });
  assert.equal(afterLogout.status, 401);

  // New password works for fresh login
  const relogin = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'newPassword123' }),
  });
  assert.equal(relogin.status, 200);
});

test('login rate limiter returns 429 with Retry-After after excessive attempts', async () => {
  for (let i = 0; i < 12; i++) {
    const r = await apiFetch('/api/v1/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'wrong' }),
    });
    assert.equal(r.status, 401);
  }
  const blocked = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'wrong' }),
  });
  assert.equal(blocked.status, 429);
  assert.equal(blocked.json.code, 'RATE_LIMIT_EXCEEDED');
  assert.ok(blocked.headers.get('retry-after'));
});

test('RBAC and branch isolation enforce 403 and filter branch data', async () => {
  const loginRes = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'cashier_b1', password: 'staff123' }),
  });
  assert.equal(loginRes.status, 200);
  const token = loginRes.json.token as string;

  // Missing customers:view -> 403
  const customersDenied = await apiFetch('/api/v1/customers', {
    headers: { Authorization: `Bearer ${token}` },
  });
  assert.equal(customersDenied.status, 403);

  // Branch filter: cashier_b1 only sees branch 1
  const branchesRes = await apiFetch('/api/v1/branches', {
    headers: { Authorization: `Bearer ${token}` },
  });
  assert.equal(branchesRes.status, 200);
  assert.equal(branchesRes.json.length, 1);
  assert.equal(branchesRes.json[0].id, 1);
});

test('Idempotency-Key safely replays identical requests and rejects payload conflicts with 409', async () => {
  const loginRes = await apiFetch('/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'admin123' }),
  });
  const token = loginRes.json.token as string;

  const key = 'idem-customer-001';
  const payloadA = JSON.stringify({ name: 'شركة المدار', phone: '0500000001' });

  const first = await apiFetch('/api/v1/customers', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
      'Idempotency-Key': key,
    },
    body: payloadA,
  });
  assert.equal(first.status, 201);
  assert.equal(mockState.customers.length, 1);

  await new Promise((resolve) => setTimeout(resolve, 25));

  const replay = await apiFetch('/api/v1/customers', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
      'Idempotency-Key': key,
    },
    body: payloadA,
  });
  assert.equal(replay.status, 201);
  assert.equal(replay.headers.get('x-idempotent-replayed'), 'true');
  assert.equal(replay.json.id, first.json.id);
  assert.equal(mockState.customers.length, 1);

  const mismatch = await apiFetch('/api/v1/customers', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
      'Idempotency-Key': key,
    },
    body: JSON.stringify({ name: 'شركة مختلفة', phone: '0500000002' }),
  });
  assert.equal(mismatch.status, 409);
  assert.equal(mismatch.json.code, 'IDEMPOTENCY_CONFLICT');
});

test('DTO mappers emit Android Moshi-compatible numeric types and exact field names', () => {
  const cur = mapCurrencyDto({
    id: 1,
    no: 1,
    code: 'SAR',
    name: 'ريال سعودي',
    symbol: 'ر.س',
    decimal: 2,
    exchangeRate: new Prisma.Decimal('3.750000'),
    isDefault: true,
  });
  assert.equal(cur.decimalPlaces, 2);
  assert.equal(typeof cur.exchangeRate, 'number');
  assert.equal(cur.exchangeRate, 3.75);

  const cust = mapCustomerDto({
    id: 5,
    no: 5,
    name: 'عميل 1',
    openingBalance: new Prisma.Decimal('150.25'),
    currentBalance: new Prisma.Decimal('200.50'),
    balanceType: 'debit',
    isActive: true,
    isTaxExempt: false,
  });
  assert.equal(typeof cust.openingBalance, 'number');
  assert.equal(cust.currentBalance, 200.5);

  const sup = mapSupplierDto({
    id: 6,
    no: 6,
    name: 'مورد 1',
    openingBalance: new Prisma.Decimal('500.00'),
    currentBalance: new Prisma.Decimal('500.00'),
    balanceType: 'credit',
    isActive: true,
    isTaxExempt: false,
  });
  assert.equal(typeof sup.currentBalance, 'number');

  const prod = mapProductDto({
    id: 10,
    no: 10,
    name: 'صنف اختبار',
    barcode: '628100001',
    categoryId: 1,
    category: { name: 'عام' },
    unitPrecision: 2,
    minStockLevel: new Prisma.Decimal('5'),
    productStock: [
      {
        id: 21,
        warehouseId: 1,
        warehouse: { code: 'WH-001', name: 'المستودع الرئيسي', isActive: true },
        quantity: new Prisma.Decimal('12.50'),
        avgCostBase: new Prisma.Decimal('40.2500'),
        productUnits: [
          {
            id: 31,
            productStockId: 21,
            unitId: 1,
            unit: { name: 'حبة' },
            isBaseUnit: true,
            factor: new Prisma.Decimal('1'),
            salePrice: new Prisma.Decimal('55.00'),
            purchasePrice: new Prisma.Decimal('40.00'),
            costPrice: new Prisma.Decimal('40.25'),
          },
        ],
      },
    ],
    batches: [],
  });
  assert.equal(prod.currentQuantity, 12.5);
  assert.equal(prod.units[0].salePrice, 55);
  assert.equal(prod.warehouseStocks[0].valuation, 503.13);

  const audit = mapAuditLogDto({
    id: 99,
    tableName: 'SalesInvoice',
    action: 'POST',
    newData: { invoiceNo: 1001, total: 115 },
    createdAt: new Date('2026-12-01T10:00:00.000Z'),
    user: { username: 'admin' },
  });
  assert.equal(audit.userName, 'admin');
  assert.ok(audit.summary.includes('1001'));
});

test('Decimal precision helpers and atomic count-session concurrency guard behave strictly', async () => {
  assert.equal(roundMoney(dec('0.1').add(dec('0.2')), 2), 0.3);
  assert.equal(toBaseAmount('100.00', '3.75', 2), 375);
  assert.equal(areBalanced(dec('115.00'), dec('100.00').add(dec('15.00'))), true);
  assert.deepEqual(computeTaxAndNet(100, 0.15, 2), { taxAmount: 15, netAmount: 115 });

  // Duplicate concurrent postCountSession claim must fail with 409 DomainError
  mockState.countSessionClaimCount = 0;
  await assert.rejects(
    () => postCountSession(77, false, 1, 'admin'),
    (err: any) => err?.statusCode === 409
  );
});
