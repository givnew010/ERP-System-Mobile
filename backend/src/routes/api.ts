import { Router, Request, Response } from 'express';
import { AccountType, Prisma } from '@prisma/client';
import {
  prisma,
  DomainError,
  dec,
  findFinancialPeriodForDate,
  formatDateIso,
  nextSequence,
  postSalesInvoice,
  postPurchaseInvoice,
  recordAuditLog,
  resolveCurrencyAndRate,
  resolveDecInput,
  roundMoney,
  toBaseAmount,
  toBaseDec,
  toUtcDateOnly,
} from '../services/accountingService';
import {
  computeInvoiceLinesTax,
  resolveHeaderTaxProfile,
} from '../services/taxPhase4Service';
import { getDashboardSummary } from '../services/reportingPhase4Service';
import { getAccountsTree } from '../services/accountingPhase2Service';
import {
  assertUniqueBarcode,
  ensureStockWithUnits,
} from '../services/inventoryPhase3Service';
import {
  formatExactDec,
  resolveConsistentOptionalBranchId,
} from '../services/branchResolution';
import phase2Routes from './phase2Routes';
import phase3Routes from './phase3Routes';
import phase4Routes from './phase4Routes';
import {
  buildSectionPermissionsDto,
  issueJwt,
  requireAuth,
  SectionPermissionDto,
} from '../middleware/auth';
import { asyncHandler } from '../middleware/errorHandler';
import { idempotencyGuard } from '../middleware/idempotency';
import {
  apiRateLimiter,
  loginRateLimiter,
  passwordChangeRateLimiter,
} from '../middleware/rateLimit';
import {
  canAccessAllBranches,
  canManageAllBranches,
  enforceBranchAccess,
  requireAnyView,
  requirePermission,
  resolveWarehouseBranchId,
} from '../middleware/rbac';
import {
  mapAuditLogDto,
  mapCurrencyDto,
  mapCustomerDto,
  mapProductDto,
  mapPurchaseInvoiceDto,
  mapSalesInvoiceDto,
  mapSupplierDto,
  num,
} from '../mappers/dtoMappers';
import {
  computeInvoiceBalanceDec,
  getPostedPurchaseReturnCreditForInvoice,
  getPostedSalesReturnCreditForInvoice,
  loadPostedPurchaseReturnCreditMap,
  loadPostedSalesReturnCreditMap,
} from '../services/invoiceBalanceService';
import {
  hashPassword,
  validateNewPassword,
  verifyPasswordWithMigration,
} from '../utils/password';
import {
  applyListFilterAndPage,
  branchSchema,
  categorySchema,
  changePasswordSchema,
  currencySchema,
  customerSchema,
  importCustomersSchema,
  importProductsSchema,
  importSuppliersSchema,
  loginSchema,
  parseBody,
  parseListQuery,
  parsePositiveId,
  parseStrictOptionalPositiveId,
  productSchema,
  purchaseInvoiceSchema,
  salesInvoiceSchema,
  supplierSchema,
  unitSchema,
  userCreateSchema,
  userUpdateSchema,
} from '../validation/schemas';

const router = Router();

function buildPermissionCodesFromDto(permissions: SectionPermissionDto[]): string[] {
  const codes: string[] = [];
  for (const p of permissions) {
    if (!p.canView) continue;
    codes.push(`${p.sectionRoute}:view`);
    if (p.canAdd) codes.push(`${p.sectionRoute}:add`);
    if (p.canEdit) codes.push(`${p.sectionRoute}:edit`);
    if (p.canDelete) codes.push(`${p.sectionRoute}:delete`);
    if (p.canPost) codes.push(`${p.sectionRoute}:post`);
    if (p.canPrint) codes.push(`${p.sectionRoute}:print`);
  }
  return codes;
}

async function syncUserRoleAndPermissions(
  userId: number,
  roleNameInput: string,
  permissions: SectionPermissionDto[]
) {
  const cleanRole = roleNameInput.trim() || `user_role_${userId}`;
  const isCustomRole = permissions.length > 0 && cleanRole !== 'مدير النظام';
  const roleKeyName = isCustomRole ? `${cleanRole}#u${userId}` : cleanRole;

  const roleRecord = await prisma.role.upsert({
    where: { name: roleKeyName },
    update: {},
    create: { name: roleKeyName },
  });

  await prisma.userRole.deleteMany({ where: { userId } });
  await prisma.userRole.create({
    data: { userId, roleId: roleRecord.id },
  });

  if (permissions.length > 0) {
    const codes = buildPermissionCodesFromDto(permissions);
    await prisma.rolePermission.deleteMany({ where: { roleId: roleRecord.id } });
    for (const code of codes) {
      const perm = await prisma.permission.upsert({
        where: { code },
        update: {},
        create: { code, name: code },
      });
      await prisma.rolePermission.create({
        data: { roleId: roleRecord.id, permissionId: perm.id },
      });
    }
  }
}

function formatSafeUserDto(user: {
  id: number;
  no: number | null;
  username: string;
  name: string;
  email: string;
  isActive: boolean;
  branchId: number | null;
  branch?: { name: string } | null;
  userRoles?: Array<{
    role: {
      name: string;
      rolePermissions?: Array<{ permission: { code: string } }>;
    };
  }>;
}) {
  const rawRole = user.userRoles?.[0]?.role.name ?? 'محاسب';
  const displayRole = rawRole.includes('#u') ? rawRole.split('#u')[0] : rawRole;
  const codes = new Set<string>();
  for (const ur of user.userRoles ?? []) {
    for (const rp of ur.role.rolePermissions ?? []) {
      codes.add(rp.permission.code);
    }
  }
  const { permissionsDto } = buildSectionPermissionsDto(displayRole, codes);
  return {
    id: user.id,
    no: user.no ?? user.id,
    username: user.username,
    name: user.name,
    email: user.email,
    role: displayRole,
    isActive: user.isActive,
    branchId: user.branchId,
    branchName: user.branch?.name ?? 'الفرع الرئيسي',
    permissions: permissionsDto,
  };
}

// ==================== Public Auth Routes ====================
router.post(
  '/auth/login',
  loginRateLimiter,
  asyncHandler(async (req, res) => {
    const body = parseBody(loginSchema, req, res);
    if (!body) return;

    const user = await prisma.user.findUnique({
      where: { username: body.username },
      include: {
        userRoles: {
          include: {
            role: {
              include: { rolePermissions: { include: { permission: true } } },
            },
          },
        },
        branch: true,
      },
    });

    if (!user) {
      await recordAuditLog('Auth', 'AUTH_LOGIN_FAILED', null, null, {
        username: body.username,
        reason: 'unknown_user',
      }).catch(() => {});
      return res.status(401).json({ error: 'بيانات الدخول غير صحيحة' });
    }

    const verify = await verifyPasswordWithMigration(body.password, user.password);
    if (!verify.valid) {
      await recordAuditLog('Auth', 'AUTH_LOGIN_FAILED', user.id, null, {
        username: user.username,
        reason: 'invalid_password',
      }).catch(() => {});
      return res.status(401).json({ error: 'بيانات الدخول غير صحيحة' });
    }

    if (!user.isActive) {
      await recordAuditLog('Auth', 'AUTH_LOGIN_FAILED', user.id, null, {
        username: user.username,
        reason: 'inactive_account',
      }).catch(() => {});
      return res.status(401).json({ error: 'الحساب موقوف، يرجى التواصل مع الإدارة' });
    }

    if (verify.needsRehash) {
      const rehashed = await hashPassword(body.password);
      await prisma.user.update({
        where: { id: user.id },
        data: { password: rehashed },
      });
      await recordAuditLog('User', 'LEGACY_PASSWORD_MIGRATED', user.id, null, {
        username: user.username,
      }).catch(() => {});
    }

    await prisma.revokedToken
      .deleteMany({ where: { expiresAt: { lt: new Date() } } })
      .catch(() => {});

    const safeUser = formatSafeUserDto(user);
    const { token, expiresAt } = issueJwt({
      id: user.id,
      username: user.username,
      role: safeUser.role,
      branchId: user.branchId,
      tokenVersion: user.tokenVersion,
    });

    await recordAuditLog('Auth', 'AUTH_LOGIN_SUCCESS', user.id, null, {
      username: user.username,
    }).catch(() => {});

    return res.json({
      token,
      expiresAt,
      user: safeUser,
    });
  })
);

// ==================== Protected Auth Routes ====================
router.use(requireAuth);
router.use(apiRateLimiter);
router.use(idempotencyGuard());
router.use(phase3Routes);

router.post(
  '/auth/logout',
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    await prisma.revokedToken.upsert({
      where: { jti: auth.jti },
      update: {},
      create: {
        jti: auth.jti,
        userId: auth.id,
        expiresAt: new Date(auth.expEpochSec * 1000),
      },
    });
    await prisma.revokedToken
      .deleteMany({ where: { expiresAt: { lt: new Date() } } })
      .catch(() => {});
    await recordAuditLog('Auth', 'AUTH_LOGOUT', auth.id, null, {
      username: auth.username,
    }).catch(() => {});
    res.json({ ok: true, message: 'تم تسجيل الخروج بنجاح' });
  })
);

router.post(
  '/auth/refresh',
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const user = await prisma.user.findUnique({
      where: { id: auth.id },
      include: {
        userRoles: {
          include: {
            role: { include: { rolePermissions: { include: { permission: true } } } },
          },
        },
        branch: true,
      },
    });
    if (!user || !user.isActive || user.tokenVersion !== auth.tokenVersion) {
      return res.status(401).json({ error: 'تعذر تجديد الجلسة؛ يرجى إعادة تسجيل الدخول' });
    }

    await prisma.revokedToken.upsert({
      where: { jti: auth.jti },
      update: {},
      create: {
        jti: auth.jti,
        userId: auth.id,
        expiresAt: new Date(auth.expEpochSec * 1000),
      },
    });

    const safeUser = formatSafeUserDto(user);
    const { token, expiresAt } = issueJwt({
      id: user.id,
      username: user.username,
      role: safeUser.role,
      branchId: user.branchId,
      tokenVersion: user.tokenVersion,
    });
    res.json({ token, expiresAt, user: safeUser });
  })
);

router.post(
  '/auth/change-password',
  passwordChangeRateLimiter,
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(changePasswordSchema, req, res);
    if (!body) return;

    const user = await prisma.user.findUnique({
      where: { id: auth.id },
      include: {
        userRoles: {
          include: {
            role: { include: { rolePermissions: { include: { permission: true } } } },
          },
        },
        branch: true,
      },
    });
    if (!user || !user.isActive) {
      return res.status(401).json({ error: 'الحساب غير موجود أو موقوف' });
    }

    const verify = await verifyPasswordWithMigration(body.currentPassword, user.password);
    if (!verify.valid) {
      return res.status(400).json({ error: 'كلمة المرور الحالية غير صحيحة' });
    }

    const strengthErr = validateNewPassword(body.newPassword);
    if (strengthErr) {
      return res.status(400).json({ error: strengthErr });
    }

    const newHash = await hashPassword(body.newPassword);
    const updatedUser = await prisma.user.update({
      where: { id: user.id },
      data: {
        password: newHash,
        tokenVersion: user.tokenVersion + 1,
      },
      include: {
        userRoles: {
          include: {
            role: { include: { rolePermissions: { include: { permission: true } } } },
          },
        },
        branch: true,
      },
    });

    await prisma.revokedToken.upsert({
      where: { jti: auth.jti },
      update: {},
      create: {
        jti: auth.jti,
        userId: auth.id,
        expiresAt: new Date(auth.expEpochSec * 1000),
      },
    });

    await recordAuditLog('User', 'PASSWORD_CHANGE', auth.id, null, {
      targetUser: updatedUser.username,
      selfService: true,
    }).catch(() => {});

    const safeUser = formatSafeUserDto(updatedUser);
    const { token, expiresAt } = issueJwt({
      id: updatedUser.id,
      username: updatedUser.username,
      role: safeUser.role,
      branchId: updatedUser.branchId,
      tokenVersion: updatedUser.tokenVersion,
    });
    res.json({ token, expiresAt, user: safeUser });
  })
);

router.get('/auth/me', (req, res) => {
  const auth = req.auth!;
  res.json({
    id: auth.id,
    no: auth.no ?? auth.id,
    username: auth.username,
    name: auth.name,
    email: auth.email,
    role: auth.role,
    isActive: auth.isActive,
    branchId: auth.branchId,
    branchName: auth.branchName,
    permissions: auth.permissionsDto,
  });
});

// ==================== Dashboard Summary ====================
router.get(
  '/dashboard/summary',
  requirePermission('dashboard', 'view'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const qBranchId = parseStrictOptionalPositiveId(req.query.branchId, 'الفرع');
    if (qBranchId && !(await enforceBranchAccess(req, res, qBranchId))) return;
    const effectiveBranchId = canAccessAllBranches(auth) ? qBranchId : auth.branchId;
    const qWarehouseId = parseStrictOptionalPositiveId(req.query.warehouseId, 'المستودع');
    if (qWarehouseId) {
      const whBranch = await resolveWarehouseBranchId(qWarehouseId);
      if (!(await enforceBranchAccess(req, res, whBranch))) return;
    }

    const summary = await getDashboardSummary({
      fromDate: typeof req.query.fromDate === 'string' ? req.query.fromDate : undefined,
      toDate: typeof req.query.toDate === 'string' ? req.query.toDate : undefined,
      branchId: effectiveBranchId,
      warehouseId: qWarehouseId,
    });
    res.json(summary);
  })
);

// ==================== Sequences ====================
router.get(
  '/sequences/next',
  asyncHandler(async (_req, res) => {
    const [
      branch,
      warehouse,
      category,
      unit,
      currency,
      user,
      customer,
      supplier,
      product,
      salesInvoice,
      salesReturn,
      purchaseInvoice,
      purchaseReturn,
      adjustment,
      journalEntry,
      receiptVoucher,
      paymentVoucher,
      expense,
      openingBatch,
      warehouseTransfer,
      stockCount,
    ] = await Promise.all([
      prisma.branch.aggregate({ _max: { no: true } }),
      prisma.warehouse.aggregate({ _max: { no: true } }),
      prisma.category.aggregate({ _max: { no: true } }),
      prisma.unit.aggregate({ _max: { no: true } }),
      prisma.currency.aggregate({ _max: { id: true } }),
      prisma.user.aggregate({ _max: { id: true } }),
      prisma.customer.aggregate({ _max: { no: true } }),
      prisma.supplier.aggregate({ _max: { no: true } }),
      prisma.product.aggregate({ _max: { no: true } }),
      prisma.invoiceSales.aggregate({ _max: { no: true } }),
      prisma.salesReturn.aggregate({ _max: { invoiceNo: true } }),
      prisma.invoicePurchase.aggregate({ _max: { invoiceNo: true } }),
      prisma.purchaseReturn.aggregate({ _max: { invoiceNo: true } }),
      prisma.inventoryAdjustment.aggregate({ _max: { id: true } }),
      prisma.journalEntry.aggregate({ _max: { entryNo: true, id: true } }),
      prisma.receiptVoucher.aggregate({ _max: { no: true } }),
      prisma.paymentVoucher.aggregate({ _max: { no: true } }),
      prisma.expense.aggregate({ _max: { no: true } }),
      prisma.openingBalanceBatch.aggregate({ _max: { no: true } }),
      prisma.warehouseTransfer.aggregate({ _max: { no: true } }),
      prisma.stockCountSession.aggregate({ _max: { no: true } }),
    ]);
    res.json({
      branch: (branch._max.no ?? 0) + 1,
      warehouse: (warehouse._max.no ?? 0) + 1,
      category: (category._max.no ?? 0) + 1,
      unit: (unit._max.no ?? 0) + 1,
      currency: (currency._max.id ?? 0) + 1,
      user: (user._max.id ?? 0) + 1,
      customer: (customer._max.no ?? 0) + 1,
      supplier: (supplier._max.no ?? 0) + 1,
      product: (product._max.no ?? 1000) + 1,
      salesInvoice: (salesInvoice._max.no ?? 100) + 1,
      salesReturn: (salesReturn._max.invoiceNo ?? 100) + 1,
      purchaseInvoice: (purchaseInvoice._max.invoiceNo ?? 100) + 1,
      purchaseReturn: (purchaseReturn._max.invoiceNo ?? 100) + 1,
      adjustment: (adjustment._max.id ?? 100) + 1,
      journalEntry: Math.max(journalEntry._max.entryNo ?? 0, journalEntry._max.id ?? 0) + 1,
      receiptVoucher: (receiptVoucher._max.no ?? 0) + 1,
      paymentVoucher: (paymentVoucher._max.no ?? 0) + 1,
      expense: (expense._max.no ?? 0) + 1,
      openingBatch: (openingBatch._max.no ?? 0) + 1,
      warehouseTransfer: (warehouseTransfer._max.no ?? 0) + 1,
      stockCount: (stockCount._max.no ?? 0) + 1,
    });
  })
);

// ==================== Branches ====================
router.get(
  '/branches',
  requireAnyView([
    'settings_branches',
    'settings_warehouses',
    'settings_general',
    'settings_users',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const branches = await prisma.branch.findMany({
      where: canAccessAllBranches(auth) ? {} : { id: auth.branchId ?? undefined },
      orderBy: { id: 'desc' },
    });
    res.json(branches);
  })
);
router.post(
  '/branches',
  requirePermission('settings_branches', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(branchSchema, req, res);
    if (!body) return;
    const no = await nextSequence('branch');
    const created = await prisma.branch.create({
      data: {
        no,
        name: body.name,
        address: body.address ?? null,
        phone: body.phone ?? null,
        managerName: body.managerName ?? null,
      },
    });
    await recordAuditLog('Branch', 'CREATE', req.auth!.id, null, created).catch(() => {});
    res.status(201).json(created);
  })
);
router.put(
  '/branches/:id',
  requirePermission('settings_branches', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفرع غير صالح' });
    const body = parseBody(branchSchema, req, res);
    if (!body) return;
    const updated = await prisma.branch.update({
      where: { id },
      data: {
        name: body.name,
        address: body.address ?? null,
        phone: body.phone ?? null,
        managerName: body.managerName ?? null,
      },
    });
    await recordAuditLog('Branch', 'UPDATE', req.auth!.id, null, updated).catch(() => {});
    res.json(updated);
  })
);
router.delete(
  '/branches/:id',
  requirePermission('settings_branches', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفرع غير صالح' });
    const [whCount, userCount, jeCount, salesCount, purchCount] = await Promise.all([
      prisma.warehouse.count({ where: { branchId: id } }),
      prisma.user.count({ where: { branchId: id } }),
      prisma.journalEntry.count({ where: { branchId: id } }),
      prisma.invoiceSales.count({ where: { branchId: id } }),
      prisma.invoicePurchase.count({ where: { branchId: id } }),
    ]);
    if (whCount + userCount + jeCount + salesCount + purchCount > 0) {
      return res
        .status(400)
        .json({ error: 'لا يمكن حذف فرع مرتبط بمستودعات أو مستخدمين أو حركات مالية' });
    }
    await prisma.branch.delete({ where: { id } });
    await recordAuditLog('Branch', 'DELETE', req.auth!.id, { id }, null).catch(() => {});
    res.json({ ok: true, message: 'تم حذف الفرع بنجاح' });
  })
);

// ==================== Categories ====================
router.get(
  '/categories',
  requireAnyView(['categories', 'products', 'reports_products']),
  asyncHandler(async (_req, res) => {
    res.json(await prisma.category.findMany({ orderBy: { id: 'desc' } }));
  })
);
router.post(
  '/categories',
  requirePermission('categories', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(categorySchema, req, res);
    if (!body) return;
    const no = await nextSequence('category');
    res.status(201).json(
      await prisma.category.create({
        data: {
          no,
          name: body.name,
          description: body.description ?? null,
          parentId: body.parentId ?? null,
        },
      })
    );
  })
);
router.put(
  '/categories/:id',
  requirePermission('categories', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التصنيف غير صالح' });
    const body = parseBody(categorySchema, req, res);
    if (!body) return;
    res.json(
      await prisma.category.update({
        where: { id },
        data: {
          name: body.name,
          description: body.description ?? null,
          parentId: body.parentId ?? null,
        },
      })
    );
  })
);
router.delete(
  '/categories/:id',
  requirePermission('categories', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف التصنيف غير صالح' });
    const count = await prisma.product.count({ where: { categoryId: id } });
    if (count > 0) return res.status(400).json({ error: 'لا يمكن حذف تصنيف مرتبط بمنتجات' });
    await prisma.category.delete({ where: { id } });
    res.json({ ok: true });
  })
);

// ==================== Units ====================
router.get(
  '/units',
  requireAnyView(['units', 'products']),
  asyncHandler(async (_req, res) => {
    res.json(await prisma.unit.findMany({ orderBy: { id: 'desc' } }));
  })
);
router.post(
  '/units',
  requirePermission('units', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(unitSchema, req, res);
    if (!body) return;
    const no = await nextSequence('unit');
    res.status(201).json(
      await prisma.unit.create({
        data: { no, name: body.name, description: body.description ?? null },
      })
    );
  })
);
router.put(
  '/units/:id',
  requirePermission('units', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الوحدة غير صالح' });
    const body = parseBody(unitSchema, req, res);
    if (!body) return;
    res.json(
      await prisma.unit.update({
        where: { id },
        data: { name: body.name, description: body.description ?? null },
      })
    );
  })
);
router.delete(
  '/units/:id',
  requirePermission('units', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الوحدة غير صالح' });
    const count = await prisma.productUnit.count({ where: { unitId: id } });
    if (count > 0) return res.status(400).json({ error: 'لا يمكن حذف وحدة مستخدمة في منتجات' });
    await prisma.unit.delete({ where: { id } });
    res.json({ ok: true });
  })
);

// ==================== Currencies ====================
router.get(
  '/currencies',
  requireAnyView([
    'settings_currencies',
    'sales_invoice',
    'purchase_invoice',
    'sales_return',
    'purchase_return',
    'settings_general',
    'journal_entries',
    'receipt_vouchers',
    'payment_vouchers',
    'expenses',
    'opening_balances',
  ]),
  asyncHandler(async (_req, res) => {
    const list = await prisma.currency.findMany({ orderBy: { id: 'desc' } });
    res.json(list.map(mapCurrencyDto));
  })
);
router.post(
  '/currencies',
  requirePermission('settings_currencies', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(currencySchema, req, res);
    if (!body) return;
    const no = await nextSequence('currency');
    const decimalScale = body.decimal ?? body.decimalPlaces ?? 2;
    const exRateDec = resolveDecInput(body.exchangeRate, (body as any).exchangeRateDecimal, 1).toDecimalPlaces(
      6,
      Prisma.Decimal.ROUND_HALF_UP
    );
    const created = await prisma.currency.create({
      data: {
        no,
        code: body.code.toUpperCase(),
        name: body.name,
        symbol: body.symbol ?? null,
        decimal: decimalScale,
        exchangeRate: exRateDec,
        isDefault: body.isDefault,
      },
    });
    res.status(201).json(mapCurrencyDto(created));
  })
);
router.put(
  '/currencies/:id',
  requirePermission('settings_currencies', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف العملة غير صالح' });
    const body = parseBody(currencySchema, req, res);
    if (!body) return;
    const existingCurr = await prisma.currency.findUnique({ where: { id } });
    if (!existingCurr) return res.status(404).json({ error: 'العملة غير موجودة' });
    const decimalScale = body.decimal ?? body.decimalPlaces ?? existingCurr.decimal ?? 2;
    const exRateDec = resolveDecInput(body.exchangeRate, (body as any).exchangeRateDecimal, 1).toDecimalPlaces(
      6,
      Prisma.Decimal.ROUND_HALF_UP
    );
    const updated = await prisma.currency.update({
      where: { id },
      data: {
        code: body.code.toUpperCase(),
        name: body.name,
        symbol: body.symbol ?? null,
        decimal: decimalScale,
        exchangeRate: exRateDec,
        isDefault: body.isDefault,
      },
    });
    res.json(mapCurrencyDto(updated));
  })
);
router.delete(
  '/currencies/:id',
  requirePermission('settings_currencies', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف العملة غير صالح' });
    const existing = await prisma.currency.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'العملة غير موجودة' });
    if (existing.isDefault) {
      return res.status(400).json({ error: 'لا يمكن حذف العملة الافتراضية للنظام' });
    }
    const [salesCount, purchCount, jeCount, recCount, payCount, expCount] = await Promise.all([
      prisma.invoiceSales.count({ where: { currencyId: id } }),
      prisma.invoicePurchase.count({ where: { currencyId: id } }),
      prisma.journalEntry.count({ where: { currencyId: id } }),
      prisma.receiptVoucher.count({ where: { currencyId: id } }),
      prisma.paymentVoucher.count({ where: { currencyId: id } }),
      prisma.expense.count({ where: { currencyId: id } }),
    ]);
    if (salesCount + purchCount + jeCount + recCount + payCount + expCount > 0) {
      return res.status(400).json({ error: 'لا يمكن حذف عملة مستخدمة في فواتير أو قيود' });
    }
    await prisma.currency.delete({ where: { id } });
    res.json({ ok: true, message: 'تم حذف العملة بنجاح' });
  })
);

// ==================== Users & Permissions ====================
router.get(
  '/users',
  requirePermission('settings_users', 'view'),
  asyncHandler(async (_req, res) => {
    const users = await prisma.user.findMany({
      include: {
        userRoles: {
          include: {
            role: {
              include: { rolePermissions: { include: { permission: true } } },
            },
          },
        },
        branch: true,
      },
      orderBy: { id: 'desc' },
    });
    res.json(users.map((u) => formatSafeUserDto(u)));
  })
);
router.post(
  '/users',
  requirePermission('settings_users', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(userCreateSchema, req, res);
    if (!body) return;
    const strengthErr = validateNewPassword(body.password);
    if (strengthErr) return res.status(400).json({ error: strengthErr });

    const rawReqBody = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<string, unknown>;
    const hasBranchIdField = Object.prototype.hasOwnProperty.call(rawReqBody, 'branchId');
    let effectiveBranchId: number | null;
    if (!hasBranchIdField) {
      if (req.auth!.branchId == null) {
        return res
          .status(400)
          .json({ error: 'يجب تحديد الفرع صراحةً عند إنشاء مستخدم جديد' });
      }
      effectiveBranchId = req.auth!.branchId;
    } else if (body.branchId == null) {
      if (!canManageAllBranches(req.auth!)) {
        return res
          .status(403)
          .json({ error: 'يتطلب إنشاء مستخدم شامل الفروع صلاحية إدارة الفروع' });
      }
      effectiveBranchId = null;
    } else {
      if (!canAccessAllBranches(req.auth!) && req.auth!.branchId !== body.branchId) {
        return res
          .status(403)
          .json({ error: 'غير مصرح لك بتعيين المستخدم لفرع آخر' });
      }
      effectiveBranchId = body.branchId;
    }

    const passwordHash = await hashPassword(body.password);
    const no = await nextSequence('user');
    const created = await prisma.user.create({
      data: {
        no,
        username: body.username,
        name: body.name,
        email: body.email,
        password: passwordHash,
        isActive: body.isActive,
        branchId: effectiveBranchId,
        tokenVersion: 1,
      },
    });
    await syncUserRoleAndPermissions(created.id, body.role, body.permissions);

    const full = await prisma.user.findUniqueOrThrow({
      where: { id: created.id },
      include: {
        userRoles: {
          include: {
            role: {
              include: { rolePermissions: { include: { permission: true } } },
            },
          },
        },
        branch: true,
      },
    });
    await recordAuditLog('User', 'CREATE', req.auth!.id, null, {
      id: full.id,
      username: full.username,
    }).catch(() => {});
    await recordAuditLog('User', 'PERMISSION_CHANGE', req.auth!.id, null, {
      targetUser: full.username,
    }).catch(() => {});
    res.status(201).json(formatSafeUserDto(full));
  })
);
router.put(
  '/users/:id',
  requirePermission('settings_users', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المستخدم غير صالح' });
    const existing = await prisma.user.findUnique({ where: { id } });
    if (!existing) return res.status(404).json({ error: 'المستخدم غير موجود' });

    const body = parseBody(userUpdateSchema, req, res);
    if (!body) return;

    const passwordChanged = body.password.trim().length > 0;
    let passwordHash = existing.password;
    if (passwordChanged) {
      const strengthErr = validateNewPassword(body.password);
      if (strengthErr) return res.status(400).json({ error: strengthErr });
      passwordHash = await hashPassword(body.password);
    }

    const effectiveActive = id === 1 ? true : body.isActive;
    const deactivated = existing.isActive && !effectiveActive;
    const permissionsProvided = body.permissions.length > 0;
    const bumpTokenVersion =
      passwordChanged || deactivated || (permissionsProvided && id !== req.auth!.id);

    await prisma.user.update({
      where: { id },
      data: {
        username: body.username,
        name: body.name,
        email: body.email,
        password: passwordHash,
        isActive: effectiveActive,
        branchId: body.branchId ?? existing.branchId,
        tokenVersion: bumpTokenVersion
          ? existing.tokenVersion + 1
          : existing.tokenVersion,
      },
    });

    if (body.role || permissionsProvided) {
      await syncUserRoleAndPermissions(id, body.role, body.permissions);
    }

    const full = await prisma.user.findUniqueOrThrow({
      where: { id },
      include: {
        userRoles: {
          include: {
            role: {
              include: { rolePermissions: { include: { permission: true } } },
            },
          },
        },
        branch: true,
      },
    });

    if (passwordChanged) {
      await recordAuditLog('User', 'PASSWORD_CHANGE', req.auth!.id, null, {
        targetUser: full.username,
      }).catch(() => {});
    }
    if (permissionsProvided) {
      await recordAuditLog('User', 'PERMISSION_CHANGE', req.auth!.id, null, {
        targetUser: full.username,
      }).catch(() => {});
    }
    if (deactivated) {
      await recordAuditLog('User', 'ACCOUNT_DEACTIVATED', req.auth!.id, null, {
        targetUser: full.username,
      }).catch(() => {});
    }
    res.json(formatSafeUserDto(full));
  })
);
router.delete(
  '/users/:id',
  requirePermission('settings_users', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المستخدم غير صالح' });
    if (id === 1 || id === req.auth!.id) {
      return res
        .status(400)
        .json({ error: 'لا يمكن حذف مدير النظام الرئيسي أو الحساب النشط حالياً' });
    }
    await prisma.user.delete({ where: { id } });
    await recordAuditLog('User', 'DELETE', req.auth!.id, { id }, null).catch(() => {});
    res.json({ ok: true });
  })
);

// ==================== Customers ====================
router.get(
  '/customers',
  requireAnyView([
    'customers',
    'sales_invoice',
    'sales_return',
    'reports_customers',
    'reports_sales',
    'receipt_vouchers',
    'opening_balances',
    'reports_aging',
  ]),
  asyncHandler(async (req, res) => {
    const q = parseListQuery(req);
    const list = await prisma.customer.findMany({ orderBy: { id: q.sortDir } });
    const mapped = list.map(mapCustomerDto);
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (c, s) =>
          c.name.toLowerCase().includes(s) ||
          (c.phone ?? '').toLowerCase().includes(s) ||
          String(c.no).includes(s)
      )
    );
  })
);
router.get(
  '/customers/:id',
  requireAnyView(['customers', 'sales_invoice', 'reports_customers', 'receipt_vouchers']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف العميل غير صالح' });
    const customer = await prisma.customer.findUnique({ where: { id } });
    if (!customer) return res.status(404).json({ error: 'العميل غير موجود' });
    res.json(mapCustomerDto(customer));
  })
);
router.get(
  '/customers/:id/statement',
  requireAnyView(['customers', 'reports_customers', 'reports_financial', 'receipt_vouchers']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف العميل غير صالح' });
    const customer = await prisma.customer.findUnique({ where: { id } });
    if (!customer) return res.status(404).json({ error: 'العميل غير موجود' });
    const auth = req.auth!;
    const lines = await prisma.journalLine.findMany({
      where: {
        customerId: id,
        journalEntry: {
          status: { in: ['posted', 'reversed'] },
          ...(canAccessAllBranches(auth) ? {} : { branchId: auth.branchId }),
        },
      },
      include: { account: true, journalEntry: true },
      orderBy: { id: 'asc' },
    });
    res.json(
      lines.map((l) => {
        const debitDec = dec(l.debit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const creditDec = dec(l.credit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const fxDec = dec(l.exchangeRate ?? 1);
        const fDebitDec = dec(l.foreignDebit ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const fCreditDec = dec(l.foreignCredit ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        return {
          id: l.id,
          accountId: l.accountId,
          accountCode: l.account.code,
          accountName: l.account.name,
          debit: debitDec.toNumber(),
          debitDecimal: formatExactDec(debitDec),
          credit: creditDec.toNumber(),
          creditDecimal: formatExactDec(creditDec),
          currencyId: l.currencyId,
          exchangeRate: fxDec.toNumber(),
          exchangeRateDecimal: formatExactDec(fxDec),
          foreignDebit: fDebitDec.toNumber(),
          foreignDebitDecimal: formatExactDec(fDebitDec),
          foreignCredit: fCreditDec.toNumber(),
          foreignCreditDecimal: formatExactDec(fCreditDec),
          customerId: l.customerId,
          supplierId: l.supplierId,
          invoiceNo: l.invoiceNo,
          note: l.note ?? l.journalEntry.description,
        };
      })
    );
  })
);
router.post(
  '/customers',
  requirePermission('customers', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(customerSchema, req, res);
    if (!body) return;
    const no = await nextSequence('customer');
    const openingBalanceDec = resolveDecInput(
      body.openingBalance,
      (body as any).openingBalanceDecimal,
      0
    ).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const created = await prisma.customer.create({
      data: {
        no,
        name: body.name,
        email: body.email ?? null,
        phone: body.phone ?? null,
        address: body.address ?? null,
        taxNumber: body.taxNumber ?? null,
        commercialReg: body.commercialReg ?? null,
        customerType: body.customerType ?? null,
        isActive: body.isActive,
        openingBalance: openingBalanceDec,
        balanceType: body.balanceType,
        currentBalance: openingBalanceDec,
        isTaxExempt: body.isTaxExempt,
        taxExemptionReason: body.isTaxExempt ? (body.taxExemptionReason ?? null) : null,
      },
    });
    await recordAuditLog('Customer', 'CREATE', req.auth!.id, null, created).catch(() => {});
    res.status(201).json(mapCustomerDto(created));
  })
);
router.post(
  '/customers/import',
  requirePermission('customers', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(importCustomersSchema, req, res);
    if (!body) return;
    const created = [];
    for (const row of body.rows) {
      const no = await nextSequence('customer');
      created.push(
        await prisma.customer.create({
          data: {
            no,
            name: row.name,
            email: row.email ?? null,
            phone: row.phone ?? null,
            address: row.address ?? null,
            taxNumber: row.taxNumber ?? null,
            commercialReg: row.commercialReg ?? null,
            customerType: row.customerType ?? null,
            isActive: row.isActive,
            openingBalance: row.openingBalance,
            currentBalance: row.openingBalance,
            balanceType: row.balanceType,
            isTaxExempt: row.isTaxExempt,
            taxExemptionReason: row.isTaxExempt ? (row.taxExemptionReason ?? null) : null,
          },
        })
      );
    }
    await recordAuditLog('Customer', 'IMPORT', req.auth!.id, null, {
      importedCount: created.length,
    }).catch(() => {});
    res.status(201).json({
      importedCount: created.length,
      message: `تم استيراد ${created.length} عميل بنجاح`,
    });
  })
);
router.put(
  '/customers/:id',
  requirePermission('customers', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف العميل غير صالح' });
    const body = parseBody(customerSchema, req, res);
    if (!body) return;

    const updated = await prisma.$transaction(async (tx) => {
      const existing = await tx.customer.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'العميل غير موجود');

      const oldOpeningDec = dec(existing.openingBalance);
      const newOpeningDec = resolveDecInput(
        body.openingBalance,
        (body as any).openingBalanceDecimal,
        0
      ).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const openingChanged =
        oldOpeningDec.sub(newOpeningDec).abs().gt(new Prisma.Decimal('0.005')) ||
        existing.balanceType !== body.balanceType;

      let nextCurrentBalanceDec = dec(existing.currentBalance);
      if (openingChanged) {
        const [postedSales, postedReturns, postedReceipts, postedOpening] = await Promise.all([
          tx.invoiceSales.count({ where: { customerId: id, status: 'posted' } }),
          tx.salesReturn.count({ where: { customerId: id, status: 'posted' } }),
          tx.receiptVoucher.count({ where: { customerId: id, status: 'posted' } }),
          tx.openingBalanceLine.count({ where: { customerId: id, batch: { status: 'posted' } } }),
        ]);
        if (postedSales + postedReturns + postedReceipts + postedOpening > 0) {
          throw new DomainError(
            400,
            'لا يمكن تعديل الرصيد الافتتاحي لعميل لديه عمليات أو أرصدة مرحلة'
          );
        }
        nextCurrentBalanceDec = nextCurrentBalanceDec
          .add(newOpeningDec.sub(oldOpeningDec))
          .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      }

      return tx.customer.update({
        where: { id },
        data: {
          name: body.name,
          email: body.email ?? null,
          phone: body.phone ?? null,
          address: body.address ?? null,
          taxNumber: body.taxNumber ?? null,
          commercialReg: body.commercialReg ?? null,
          customerType: body.customerType ?? null,
          isActive: body.isActive,
          openingBalance: newOpeningDec,
          balanceType: body.balanceType,
          currentBalance: nextCurrentBalanceDec,
          isTaxExempt: body.isTaxExempt,
          taxExemptionReason: body.isTaxExempt ? (body.taxExemptionReason ?? null) : null,
        },
      });
    });

    res.json(mapCustomerDto(updated));
  })
);
router.delete(
  '/customers/:id',
  requirePermission('customers', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف العميل غير صالح' });
    const [invCount, retCount, voucherCount] = await Promise.all([
      prisma.invoiceSales.count({ where: { customerId: id } }),
      prisma.salesReturn.count({ where: { customerId: id } }),
      prisma.receiptVoucher.count({ where: { customerId: id } }),
    ]);
    if (invCount + retCount + voucherCount > 0) {
      return res.status(400).json({ error: 'لا يمكن حذف عميل مرتبط بفواتير أو سندات' });
    }
    await prisma.customer.delete({ where: { id } });
    res.json({ ok: true, message: 'تم حذف العميل بنجاح' });
  })
);

// ==================== Suppliers ====================
router.get(
  '/suppliers',
  requireAnyView([
    'suppliers',
    'purchase_invoice',
    'purchase_return',
    'reports_suppliers',
    'payment_vouchers',
    'opening_balances',
    'reports_aging',
  ]),
  asyncHandler(async (req, res) => {
    const q = parseListQuery(req);
    const list = await prisma.supplier.findMany({ orderBy: { id: q.sortDir } });
    const mapped = list.map(mapSupplierDto);
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (sup, s) =>
          sup.name.toLowerCase().includes(s) ||
          (sup.phone ?? '').toLowerCase().includes(s) ||
          String(sup.no).includes(s)
      )
    );
  })
);
router.get(
  '/suppliers/:id',
  requireAnyView(['suppliers', 'purchase_invoice', 'reports_suppliers', 'payment_vouchers']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المورد غير صالح' });
    const supplier = await prisma.supplier.findUnique({ where: { id } });
    if (!supplier) return res.status(404).json({ error: 'المورد غير موجود' });
    res.json(mapSupplierDto(supplier));
  })
);
router.get(
  '/suppliers/:id/statement',
  requireAnyView(['suppliers', 'reports_suppliers', 'reports_financial', 'payment_vouchers']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المورد غير صالح' });
    const supplier = await prisma.supplier.findUnique({ where: { id } });
    if (!supplier) return res.status(404).json({ error: 'المورد غير موجود' });
    const auth = req.auth!;
    const lines = await prisma.journalLine.findMany({
      where: {
        supplierId: id,
        journalEntry: {
          status: { in: ['posted', 'reversed'] },
          ...(canAccessAllBranches(auth) ? {} : { branchId: auth.branchId }),
        },
      },
      include: { account: true, journalEntry: true },
      orderBy: { id: 'asc' },
    });
    res.json(
      lines.map((l) => {
        const debitDec = dec(l.debit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const creditDec = dec(l.credit).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const fxDec = dec(l.exchangeRate ?? 1);
        const fDebitDec = dec(l.foreignDebit ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        const fCreditDec = dec(l.foreignCredit ?? 0).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
        return {
          id: l.id,
          accountId: l.accountId,
          accountCode: l.account.code,
          accountName: l.account.name,
          debit: debitDec.toNumber(),
          debitDecimal: formatExactDec(debitDec),
          credit: creditDec.toNumber(),
          creditDecimal: formatExactDec(creditDec),
          currencyId: l.currencyId,
          exchangeRate: fxDec.toNumber(),
          exchangeRateDecimal: formatExactDec(fxDec),
          foreignDebit: fDebitDec.toNumber(),
          foreignDebitDecimal: formatExactDec(fDebitDec),
          foreignCredit: fCreditDec.toNumber(),
          foreignCreditDecimal: formatExactDec(fCreditDec),
          customerId: l.customerId,
          supplierId: l.supplierId,
          invoiceNo: l.invoiceNo,
          note: l.note ?? l.journalEntry.description,
        };
      })
    );
  })
);
router.post(
  '/suppliers',
  requirePermission('suppliers', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(supplierSchema, req, res);
    if (!body) return;
    const no = await nextSequence('supplier');
    const openingBalanceDec = resolveDecInput(
      body.openingBalance,
      (body as any).openingBalanceDecimal,
      0
    ).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
    const created = await prisma.supplier.create({
      data: {
        no,
        name: body.name,
        email: body.email ?? null,
        phone: body.phone ?? null,
        address: body.address ?? null,
        commercialReg: body.commercialReg ?? null,
        supplierType: body.supplierType ?? null,
        isActive: body.isActive,
        openingBalance: openingBalanceDec,
        balanceType: body.balanceType,
        currentBalance: openingBalanceDec,
        isTaxExempt: body.isTaxExempt,
        taxExemptionReason: body.isTaxExempt ? (body.taxExemptionReason ?? null) : null,
      },
    });
    res.status(201).json(mapSupplierDto(created));
  })
);
router.post(
  '/suppliers/import',
  requirePermission('suppliers', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(importSuppliersSchema, req, res);
    if (!body) return;
    const created = [];
    for (const row of body.rows) {
      const no = await nextSequence('supplier');
      created.push(
        await prisma.supplier.create({
          data: {
            no,
            name: row.name,
            email: row.email ?? null,
            phone: row.phone ?? null,
            address: row.address ?? null,
            commercialReg: row.commercialReg ?? null,
            supplierType: row.supplierType ?? null,
            isActive: row.isActive,
            openingBalance: row.openingBalance,
            currentBalance: row.openingBalance,
            balanceType: row.balanceType,
            isTaxExempt: row.isTaxExempt,
            taxExemptionReason: row.isTaxExempt ? (row.taxExemptionReason ?? null) : null,
          },
        })
      );
    }
    await recordAuditLog('Supplier', 'IMPORT', req.auth!.id, null, {
      importedCount: created.length,
    }).catch(() => {});
    res.status(201).json({
      importedCount: created.length,
      message: `تم استيراد ${created.length} مورد بنجاح`,
    });
  })
);
router.put(
  '/suppliers/:id',
  requirePermission('suppliers', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المورد غير صالح' });
    const body = parseBody(supplierSchema, req, res);
    if (!body) return;

    const updated = await prisma.$transaction(async (tx) => {
      const existing = await tx.supplier.findUnique({ where: { id } });
      if (!existing) throw new DomainError(404, 'المورد غير موجود');

      const oldOpeningDec = dec(existing.openingBalance);
      const newOpeningDec = resolveDecInput(
        body.openingBalance,
        (body as any).openingBalanceDecimal,
        0
      ).toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      const openingChanged =
        oldOpeningDec.sub(newOpeningDec).abs().gt(new Prisma.Decimal('0.005')) ||
        existing.balanceType !== body.balanceType;

      let nextCurrentBalanceDec = dec(existing.currentBalance);
      if (openingChanged) {
        const [postedPurchases, postedReturns, postedPayments, postedOpening] = await Promise.all([
          tx.invoicePurchase.count({ where: { supplierId: id, status: 'posted' } }),
          tx.purchaseReturn.count({ where: { supplierId: id, status: 'posted' } }),
          tx.paymentVoucher.count({ where: { supplierId: id, status: 'posted' } }),
          tx.openingBalanceLine.count({ where: { supplierId: id, batch: { status: 'posted' } } }),
        ]);
        if (postedPurchases + postedReturns + postedPayments + postedOpening > 0) {
          throw new DomainError(
            400,
            'لا يمكن تعديل الرصيد الافتتاحي لمورد لديه عمليات أو أرصدة مرحلة'
          );
        }
        nextCurrentBalanceDec = nextCurrentBalanceDec
          .add(newOpeningDec.sub(oldOpeningDec))
          .toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP);
      }

      return tx.supplier.update({
        where: { id },
        data: {
          name: body.name,
          email: body.email ?? null,
          phone: body.phone ?? null,
          address: body.address ?? null,
          commercialReg: body.commercialReg ?? null,
          supplierType: body.supplierType ?? null,
          isActive: body.isActive,
          openingBalance: newOpeningDec,
          balanceType: body.balanceType,
          currentBalance: nextCurrentBalanceDec,
          isTaxExempt: body.isTaxExempt,
          taxExemptionReason: body.isTaxExempt ? (body.taxExemptionReason ?? null) : null,
        },
      });
    });

    res.json(mapSupplierDto(updated));
  })
);
router.delete(
  '/suppliers/:id',
  requirePermission('suppliers', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المورد غير صالح' });
    const [invCount, retCount, voucherCount] = await Promise.all([
      prisma.invoicePurchase.count({ where: { supplierId: id } }),
      prisma.purchaseReturn.count({ where: { supplierId: id } }),
      prisma.paymentVoucher.count({ where: { supplierId: id } }),
    ]);
    if (invCount + retCount + voucherCount > 0) {
      return res.status(400).json({ error: 'لا يمكن حذف مورد مرتبط بفواتير أو سندات' });
    }
    await prisma.supplier.delete({ where: { id } });
    res.json({ ok: true, message: 'تم حذف المورد بنجاح' });
  })
);

// ==================== Products ====================
router.get(
  '/products',
  requireAnyView([
    'products',
    'sales_invoice',
    'sales_return',
    'purchase_invoice',
    'purchase_return',
    'inventory_count',
    'reports_products',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const products = await prisma.product.findMany({
      include: {
        category: true,
        productStock: {
          where: canAccessAllBranches(auth) ? {} : { warehouse: { branchId: auth.branchId } },
          include: {
            warehouse: true,
            productUnits: { include: { unit: true } },
          },
        },
        batches: true,
      },
      orderBy: { id: q.sortDir },
    });
    const mapped = products.map(mapProductDto);
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (p, s) =>
          p.name.toLowerCase().includes(s) ||
          (p.barcode ?? '').toLowerCase().includes(s) ||
          String(p.no).includes(s)
      )
    );
  })
);
router.get(
  '/products/:id',
  requireAnyView(['products', 'sales_invoice', 'purchase_invoice', 'inventory_count', 'reports_products']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المنتج غير صالح' });
    const auth = req.auth!;
    const product = await prisma.product.findUnique({
      where: { id },
      include: {
        category: true,
        productStock: {
          where: canAccessAllBranches(auth) ? {} : { warehouse: { branchId: auth.branchId } },
          include: {
            warehouse: true,
            productUnits: { include: { unit: true } },
          },
        },
        batches: true,
      },
    });
    if (!product) return res.status(404).json({ error: 'الصنف غير موجود' });
    res.json(mapProductDto(product));
  })
);
router.post(
  '/products',
  requirePermission('products', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(productSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;

    const cleanBarcode = await assertUniqueBarcode(body.barcode, null);
    const no = await nextSequence('product');
    const createdId = await prisma.$transaction(async (tx) => {
      const product = await tx.product.create({
        data: {
          no,
          name: body.name,
          barcode: cleanBarcode,
          categoryId: body.categoryId,
          isStopped: body.isStopped,
          notes: body.notes ?? null,
          unitPrecision: body.unitPrecision,
          trackBatch: body.trackBatch,
          trackExpiry: body.trackExpiry,
          allowNegativeStock: body.allowNegativeStock ?? null,
          minStockLevel: resolveDecInput(body.minStockLevel, (body as any).minStockLevelDecimal, 0),
          taxConfigId: body.taxConfigId ?? null,
          isTaxExempt: body.isTaxExempt,
        },
      });
      const baseUnit = body.units.find((u) => u.isBaseUnit) ?? body.units[0];
      const initQtyDec = resolveDecInput(
        body.currentQuantity ?? body.initialQuantity,
        (body as any).currentQuantityDecimal ?? (body as any).initialQuantityDecimal,
        0
      );
      const baseCostDec = baseUnit
        ? resolveDecInput(
            baseUnit.costPrice ?? baseUnit.purchasePrice,
            (baseUnit as any).costPriceDecimal ?? (baseUnit as any).purchasePriceDecimal,
            0
          )
        : new Prisma.Decimal(0);
      const stock = await tx.productStock.create({
        data: {
          productId: product.id,
          warehouseId: body.warehouseId,
          quantity: initQtyDec,
          avgCostBase: baseCostDec,
        },
      });
      for (const u of body.units) {
        await tx.productUnit.create({
          data: {
            productStockId: stock.id,
            unitId: u.unitId,
            isBaseUnit: u.isBaseUnit,
            factor: resolveDecInput(u.factor, (u as any).factorDecimal, 1),
            salePrice: resolveDecInput(u.salePrice, (u as any).salePriceDecimal, 0),
            purchasePrice: resolveDecInput(u.purchasePrice, (u as any).purchasePriceDecimal, 0),
            costPrice: resolveDecInput(u.costPrice, (u as any).costPriceDecimal, 0),
          },
        });
      }
      return product.id;
    });
    const full = await prisma.product.findUniqueOrThrow({
      where: { id: createdId },
      include: {
        category: true,
        productStock: {
          include: { warehouse: true, productUnits: { include: { unit: true } } },
        },
        batches: true,
      },
    });
    res.status(201).json(mapProductDto(full));
  })
);
router.post(
  '/products/import',
  requirePermission('products', 'add'),
  asyncHandler(async (req, res) => {
    const body = parseBody(importProductsSchema, req, res);
    if (!body) return;
    let count = 0;
    for (const row of body.rows) {
      const whBranchId = await resolveWarehouseBranchId(row.warehouseId);
      if (!(await enforceBranchAccess(req, res, whBranchId))) return;
      const cleanBarcode = await assertUniqueBarcode(row.barcode, null);
      const no = await nextSequence('product');
      await prisma.$transaction(async (tx) => {
        const product = await tx.product.create({
          data: {
            no,
            name: row.name,
            barcode: cleanBarcode,
            categoryId: row.categoryId,
            isStopped: row.isStopped,
            notes: row.notes ?? null,
            unitPrecision: row.unitPrecision,
            trackBatch: row.trackBatch,
            trackExpiry: row.trackExpiry,
            allowNegativeStock: row.allowNegativeStock ?? null,
            minStockLevel: resolveDecInput(row.minStockLevel, (row as any).minStockLevelDecimal, 0),
            taxConfigId: row.taxConfigId ?? null,
            isTaxExempt: row.isTaxExempt,
          },
        });
        const baseUnit = row.units.find((u) => u.isBaseUnit) ?? row.units[0];
        const initQtyDec = resolveDecInput(
          row.currentQuantity ?? row.initialQuantity,
          (row as any).currentQuantityDecimal ?? (row as any).initialQuantityDecimal,
          0
        );
        const baseCostDec = baseUnit
          ? resolveDecInput(
              baseUnit.costPrice ?? baseUnit.purchasePrice,
              (baseUnit as any).costPriceDecimal ?? (baseUnit as any).purchasePriceDecimal,
              0
            )
          : new Prisma.Decimal(0);
        const stock = await tx.productStock.create({
          data: {
            productId: product.id,
            warehouseId: row.warehouseId,
            quantity: initQtyDec,
            avgCostBase: baseCostDec,
          },
        });
        for (const u of row.units) {
          await tx.productUnit.create({
            data: {
              productStockId: stock.id,
              unitId: u.unitId,
              isBaseUnit: u.isBaseUnit,
              factor: resolveDecInput(u.factor, (u as any).factorDecimal, 1),
              salePrice: resolveDecInput(u.salePrice, (u as any).salePriceDecimal, 0),
              purchasePrice: resolveDecInput(u.purchasePrice, (u as any).purchasePriceDecimal, 0),
              costPrice: resolveDecInput(u.costPrice, (u as any).costPriceDecimal, 0),
            },
          });
        }
      });
      count += 1;
    }
    await recordAuditLog('Product', 'IMPORT', req.auth!.id, null, { importedCount: count }).catch(
      () => {}
    );
    res.status(201).json({
      importedCount: count,
      message: `تم استيراد ${count} صنف بنجاح`,
    });
  })
);
router.delete(
  '/products/:id',
  requirePermission('products', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف المنتج غير صالح' });
    const stocks = await prisma.productStock.findMany({
      where: { productId: id },
      include: { warehouse: true },
    });
    for (const st of stocks) {
      if (!(await enforceBranchAccess(req, res, st.warehouse.branchId))) return;
    }
    const movCount = await prisma.stockMovement.count({ where: { productId: id } });
    if (movCount > 0) return res.status(400).json({ error: 'لا يمكن حذف منتج له حركات مخزنية' });
    await prisma.productStock.deleteMany({ where: { productId: id } });
    await prisma.product.delete({ where: { id } });
    res.json({ ok: true, message: 'تم حذف الصنف بنجاح' });
  })
);

// ==================== Sales Invoices ====================
router.get(
  '/sales-invoices',
  requireAnyView(['sales_invoice', 'sales_return', 'reports_sales']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const list = await prisma.invoiceSales.findMany({
      where: {
        ...(q.status ? { status: q.status } : {}),
        ...(q.from || q.to
          ? {
              date: {
                ...(q.from ? { gte: toUtcDateOnly(q.from) } : {}),
                ...(q.to ? { lte: toUtcDateOnly(q.to) } : {}),
              },
            }
          : {}),
      },
      include: {
        customer: true,
        currency: true,
        warehouse: { select: { branchId: true } },
        items: { include: { productStock: { include: { product: true } } } },
      },
      orderBy: { id: q.sortDir },
    });
    const visibleList = canAccessAllBranches(auth)
      ? list
      : list.filter(
          (inv) =>
            resolveConsistentOptionalBranchId([inv.branchId, inv.warehouse?.branchId]) === auth.branchId
        );
    const returnCreditMap = await loadPostedSalesReturnCreditMap(visibleList);
    const mapped = visibleList.map((inv) => mapSalesInvoiceDto(inv, returnCreditMap.get(inv.id)));
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (inv, s) =>
          String(inv.no).includes(s) ||
          inv.customerName.toLowerCase().includes(s) ||
          (inv.note ?? '').toLowerCase().includes(s)
      )
    );
  })
);
router.get(
  '/sales-invoices/:id',
  requireAnyView(['sales_invoice', 'sales_return', 'reports_sales']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const inv = await prisma.invoiceSales.findUnique({
      where: { id },
      include: {
        customer: true,
        currency: true,
        warehouse: { select: { branchId: true } },
        items: { include: { productStock: { include: { product: true } } } },
      },
    });
    if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([inv.branchId, inv.warehouse?.branchId]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    const returnCredit = await getPostedSalesReturnCreditForInvoice(inv);
    res.json(mapSalesInvoiceDto(inv, returnCredit));
  })
);
router.post(
  '/sales-invoices',
  requirePermission('sales_invoice', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(salesInvoiceSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const effectiveBranchId = canAccessAllBranches(auth)
      ? whBranchId ?? auth.branchId
      : auth.branchId;

    const invDate = body.date ? toUtcDateOnly(body.date) : toUtcDateOnly(new Date());
    const dateStr = formatDateIso(invDate);
    const reqFx = (body as any).exchangeRateDecimal ?? body.exchangeRate ?? null;
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(body.currencyId, reqFx);
    const period = await findFinancialPeriodForDate(invDate);
    const no = await nextSequence('sales_invoice');
    const cust = body.customerId ? await prisma.customer.findUnique({ where: { id: body.customerId } }) : null;
    const partnerIsTaxExempt = Boolean(cust?.isTaxExempt);

    const headerProfile = await resolveHeaderTaxProfile({
      documentDate: dateStr,
      taxConfigId: body.taxConfigId ?? null,
      taxCode: body.taxCode ?? null,
      taxRate: body.taxRate ?? null,
      taxRateDecimal: (body as any).taxRateDecimal ?? null,
      isTaxInclusive: body.isTaxInclusive ?? null,
      isTaxExempt: body.isTaxExempt ?? null,
      partnerIsTaxExempt,
    });

    const resolvedStocks = await Promise.all(
      body.items.map(async (i) => {
        let stock = i.productStockId
          ? await prisma.productStock.findUnique({ where: { id: i.productStockId } })
          : null;
        if (!stock && i.productId) {
          stock = await ensureStockWithUnits(i.productId, body.warehouseId);
        }
        if (!stock) throw new DomainError(400, 'معرف مخزون الصنف مطلوب');
        return { item: i, stock };
      })
    );

    const { aggregate, lineProfiles } = await computeInvoiceLinesTax({
      documentDate: dateStr,
      headerProfile,
      partnerIsTaxExempt,
      decimals: currency.decimal,
      items: resolvedStocks.map(({ item, stock }) => ({
        productId: stock.productId,
        quantity: item.quantity,
        quantityDecimal: (item as any).quantityDecimal ?? null,
        price: item.price,
        priceDecimal: (item as any).priceDecimal ?? null,
        discount: item.discount,
        discountDecimal: (item as any).discountDecimal ?? null,
        taxConfigId: item.taxConfigId ?? null,
        taxRate: item.taxRate ?? null,
        taxRateDecimal: (item as any).taxRateDecimal ?? null,
        isTaxInclusive: item.isTaxInclusive ?? null,
        isTaxExempt: item.isTaxExempt ?? null,
      })),
    });

    const baseNetAmountDec = toBaseDec(dec(aggregate.netAmountDecimal), fxRateDec, 2);
    const salesItemsData = resolvedStocks.map(({ item, stock }, idx) => {
      const lr = aggregate.lines[idx];
      const lp = lineProfiles[idx];
      return {
        productStockId: stock.id,
        unitName: item.unitName,
        factor: resolveDecInput(item.factor, (item as any).factorDecimal, 1),
        quantity: resolveDecInput(item.quantity, (item as any).quantityDecimal, 0),
        price: resolveDecInput(item.price, (item as any).priceDecimal, 0),
        discount: resolveDecInput(item.discount, (item as any).discountDecimal, 0),
        taxConfigId: lp.taxConfigId,
        taxCode: lp.code,
        taxRate: dec(lr.effectiveRateDecimal),
        taxType: lr.taxType,
        isTaxInclusive: lr.isInclusive,
        isTaxExempt: lr.isExempt,
        taxableAmount: dec(lr.taxableAmountDecimal),
        taxAmount: dec(lr.taxAmountDecimal),
        batchId: item.batchId ?? null,
        batchNo: item.batchNo ?? null,
        expiryDate: item.expiryDate ? toUtcDateOnly(item.expiryDate) : null,
      };
    });

    const created = await prisma.invoiceSales.create({
      data: {
        no,
        date: invDate,
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
        isCash: body.paymentType === 'cash',
        paymentType: body.paymentType,
        status: 'draft',
        customerId: body.customerId ?? null,
        warehouseId: body.warehouseId,
        branchId: effectiveBranchId,
        userId: auth.id,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period?.id ?? null,
        totalAmount: dec(aggregate.totalAmountDecimal),
        discountTotal: dec(aggregate.discountTotalDecimal),
        taxConfigId: headerProfile.taxConfigId,
        taxCode: headerProfile.code,
        taxName: headerProfile.name,
        taxRate: dec(headerProfile.rateDecimal),
        taxType: headerProfile.taxType,
        taxCalculationMode: headerProfile.calculationMode,
        isTaxInclusive: headerProfile.isInclusive,
        isTaxExempt: headerProfile.isExempt,
        taxableAmount: dec(aggregate.taxableAmountDecimal),
        taxAmount: dec(aggregate.taxAmountDecimal),
        netAmount: dec(aggregate.netAmountDecimal),
        baseNetAmount: baseNetAmountDec,
        paidAmount: Prisma.Decimal.max(
          0,
          Prisma.Decimal.min(
            dec(aggregate.netAmountDecimal),
            resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
          )
        ).toDecimalPlaces(Math.max(0, Math.min(6, Number(currency.decimal ?? 2))), Prisma.Decimal.ROUND_HALF_UP),
        note: body.note ?? null,
        items: {
          create: salesItemsData,
        },
      },
      include: {
        items: { include: { productStock: { include: { product: true } } } },
        customer: true,
        currency: true,
      },
    });
    const dto = mapSalesInvoiceDto(created);
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    if (scale > 2) {
      const exactPaidDec = Prisma.Decimal.max(
        0,
        Prisma.Decimal.min(
          dec(aggregate.netAmountDecimal),
          resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
        )
      ).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const exactBal = computeInvoiceBalanceDec({
        invoiceId: created.id,
        partnerId: created.customerId ?? null,
        expectedBranchId: created.branchId ?? null,
        status: created.status,
        paymentType: body.paymentType,
        currencyId: created.currencyId ?? null,
        exchangeRate: created.exchangeRate ?? 1,
        netAmount: aggregate.netAmountDecimal,
        paidAmount: exactPaidDec,
        scale,
        postedReturnCredit: 0,
      });
      const exactRemDec = exactBal.outstandingDec;
      const exactCreditBalDec = exactBal.creditBalanceDec;
      dto.totalAmount = dec(aggregate.totalAmountDecimal).toNumber();
      dto.totalAmountDecimal = aggregate.totalAmountDecimal;
      dto.discountTotal = dec(aggregate.discountTotalDecimal).toNumber();
      dto.discountTotalDecimal = aggregate.discountTotalDecimal;
      dto.taxableAmount = dec(aggregate.taxableAmountDecimal).toNumber();
      dto.taxableAmountDecimal = aggregate.taxableAmountDecimal;
      dto.taxAmount = dec(aggregate.taxAmountDecimal).toNumber();
      dto.taxAmountDecimal = aggregate.taxAmountDecimal;
      dto.netAmount = dec(aggregate.netAmountDecimal).toNumber();
      dto.netAmountDecimal = aggregate.netAmountDecimal;
      dto.baseNetAmount = baseNetAmountDec.toNumber();
      dto.baseNetAmountDecimal = baseNetAmountDec.toFixed(2);
      dto.paidAmount = exactPaidDec.toNumber();
      dto.paidAmountDecimal = exactPaidDec.toFixed(scale);
      dto.remainingAmount = exactRemDec.toNumber();
      dto.remainingAmountDecimal = exactRemDec.toFixed(scale);
      dto.creditBalance = exactCreditBalDec.toNumber();
      dto.creditBalanceDecimal = exactCreditBalDec.toFixed(scale);
      dto.items = dto.items.map((itDto: any, idx: number) => {
        const lr = aggregate.lines[idx];
        const reqItem = resolvedStocks[idx]?.item as any;
        const pDec = reqItem ? resolveDecInput(reqItem.price, reqItem.priceDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.price);
        const dDec = reqItem ? resolveDecInput(reqItem.discount, reqItem.discountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.discount);
        return lr
          ? {
              ...itDto,
              price: pDec.toNumber(),
              priceDecimal: pDec.toFixed(scale),
              discount: dDec.toNumber(),
              discountDecimal: dDec.toFixed(scale),
              taxableAmount: dec(lr.taxableAmountDecimal).toNumber(),
              taxableAmountDecimal: lr.taxableAmountDecimal,
              taxAmount: dec(lr.taxAmountDecimal).toNumber(),
              taxAmountDecimal: lr.taxAmountDecimal,
            }
          : itDto;
      });
    }
    res.status(201).json(dto);
  })
);
router.put(
  '/sales-invoices/:id',
  requirePermission('sales_invoice', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const existing = await prisma.invoiceSales.findUnique({
      where: { id },
      include: { warehouse: { select: { branchId: true } } },
    });
    if (!existing) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    if (existing.status !== 'draft') {
      return res.status(400).json({ error: 'لا يمكن تعديل فاتورة مبيعات مرحلة' });
    }
    const body = parseBody(salesInvoiceSchema, req, res);
    if (!body) return;
    const invDate = body.date ? toUtcDateOnly(body.date) : existing.date ?? toUtcDateOnly(new Date());
    const dateStr = formatDateIso(invDate);
    const reqFx = (body as any).exchangeRateDecimal ?? body.exchangeRate ?? null;
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(body.currencyId, reqFx);
    const period = await findFinancialPeriodForDate(invDate);
    const cust = body.customerId ? await prisma.customer.findUnique({ where: { id: body.customerId } }) : null;
    const partnerIsTaxExempt = Boolean(cust?.isTaxExempt);

    const headerProfile = await resolveHeaderTaxProfile({
      documentDate: dateStr,
      taxConfigId: body.taxConfigId ?? null,
      taxCode: body.taxCode ?? null,
      taxRate: body.taxRate ?? null,
      taxRateDecimal: (body as any).taxRateDecimal ?? null,
      isTaxInclusive: body.isTaxInclusive ?? null,
      isTaxExempt: body.isTaxExempt ?? null,
      partnerIsTaxExempt,
    });

    const resolvedStocks = await Promise.all(
      body.items.map(async (i) => {
        let stock = i.productStockId
          ? await prisma.productStock.findUnique({ where: { id: i.productStockId } })
          : null;
        if (!stock && i.productId) {
          stock = await ensureStockWithUnits(i.productId, body.warehouseId);
        }
        if (!stock) throw new DomainError(400, 'معرف مخزون الصنف مطلوب');
        return { item: i, stock };
      })
    );

    const { aggregate, lineProfiles } = await computeInvoiceLinesTax({
      documentDate: dateStr,
      headerProfile,
      partnerIsTaxExempt,
      decimals: currency.decimal,
      items: resolvedStocks.map(({ item, stock }) => ({
        productId: stock.productId,
        quantity: item.quantity,
        quantityDecimal: (item as any).quantityDecimal ?? null,
        price: item.price,
        priceDecimal: (item as any).priceDecimal ?? null,
        discount: item.discount,
        discountDecimal: (item as any).discountDecimal ?? null,
        taxConfigId: item.taxConfigId ?? null,
        taxRate: item.taxRate ?? null,
        taxRateDecimal: (item as any).taxRateDecimal ?? null,
        isTaxInclusive: item.isTaxInclusive ?? null,
        isTaxExempt: item.isTaxExempt ?? null,
      })),
    });

    const baseNetAmountDec = toBaseDec(dec(aggregate.netAmountDecimal), fxRateDec, 2);
    const updatedSalesItems = resolvedStocks.map(({ item, stock }, idx) => {
      const lr = aggregate.lines[idx];
      const lp = lineProfiles[idx];
      return {
        productStockId: stock.id,
        unitName: item.unitName,
        factor: resolveDecInput(item.factor, (item as any).factorDecimal, 1),
        quantity: resolveDecInput(item.quantity, (item as any).quantityDecimal, 0),
        price: resolveDecInput(item.price, (item as any).priceDecimal, 0),
        discount: resolveDecInput(item.discount, (item as any).discountDecimal, 0),
        taxConfigId: lp.taxConfigId,
        taxCode: lp.code,
        taxRate: dec(lr.effectiveRateDecimal),
        taxType: lr.taxType,
        isTaxInclusive: lr.isInclusive,
        isTaxExempt: lr.isExempt,
        taxableAmount: dec(lr.taxableAmountDecimal),
        taxAmount: dec(lr.taxAmountDecimal),
        batchId: item.batchId ?? null,
        batchNo: item.batchNo ?? null,
        expiryDate: item.expiryDate ? toUtcDateOnly(item.expiryDate) : null,
      };
    });

    await prisma.invoiceSalesItem.deleteMany({ where: { invoiceId: id } });
    const updated = await prisma.invoiceSales.update({
      where: { id },
      data: {
        date: invDate,
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
        isCash: body.paymentType === 'cash',
        paymentType: body.paymentType,
        customerId: body.customerId ?? null,
        warehouseId: body.warehouseId,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period?.id ?? null,
        totalAmount: dec(aggregate.totalAmountDecimal),
        discountTotal: dec(aggregate.discountTotalDecimal),
        taxConfigId: headerProfile.taxConfigId,
        taxCode: headerProfile.code,
        taxName: headerProfile.name,
        taxRate: dec(headerProfile.rateDecimal),
        taxType: headerProfile.taxType,
        taxCalculationMode: headerProfile.calculationMode,
        isTaxInclusive: headerProfile.isInclusive,
        isTaxExempt: headerProfile.isExempt,
        taxableAmount: dec(aggregate.taxableAmountDecimal),
        taxAmount: dec(aggregate.taxAmountDecimal),
        netAmount: dec(aggregate.netAmountDecimal),
        baseNetAmount: baseNetAmountDec,
        paidAmount: Prisma.Decimal.max(
          0,
          Prisma.Decimal.min(
            dec(aggregate.netAmountDecimal),
            body.paidAmount !== undefined || (body as any).paidAmountDecimal !== undefined
              ? resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
              : dec(existing.paidAmount ?? 0)
          )
        ).toDecimalPlaces(Math.max(0, Math.min(6, Number(currency.decimal ?? 2))), Prisma.Decimal.ROUND_HALF_UP),
        note: body.note ?? null,
        items: {
          create: updatedSalesItems,
        },
      },
      include: {
        items: { include: { productStock: { include: { product: true } } } },
        customer: true,
        currency: true,
      },
    });
    const updatedReturnCredit = await getPostedSalesReturnCreditForInvoice(updated);
    const dto = mapSalesInvoiceDto(updated, updatedReturnCredit);
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    if (scale > 2) {
      const exactPaidDec = Prisma.Decimal.max(
        0,
        Prisma.Decimal.min(
          dec(aggregate.netAmountDecimal),
          body.paidAmount !== undefined || (body as any).paidAmountDecimal !== undefined
            ? resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
            : dec(existing.paidAmount ?? 0)
        )
      ).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const exactBal = computeInvoiceBalanceDec({
        invoiceId: updated.id,
        partnerId: updated.customerId ?? null,
        expectedBranchId: updated.branchId ?? null,
        status: updated.status,
        paymentType: body.paymentType,
        currencyId: updated.currencyId ?? null,
        exchangeRate: updated.exchangeRate ?? 1,
        netAmount: aggregate.netAmountDecimal,
        paidAmount: exactPaidDec,
        scale,
        postedReturnCredit: updatedReturnCredit,
      });
      const exactRemDec = exactBal.outstandingDec;
      const exactCreditBalDec = exactBal.creditBalanceDec;
      dto.totalAmount = dec(aggregate.totalAmountDecimal).toNumber();
      dto.totalAmountDecimal = aggregate.totalAmountDecimal;
      dto.discountTotal = dec(aggregate.discountTotalDecimal).toNumber();
      dto.discountTotalDecimal = aggregate.discountTotalDecimal;
      dto.taxableAmount = dec(aggregate.taxableAmountDecimal).toNumber();
      dto.taxableAmountDecimal = aggregate.taxableAmountDecimal;
      dto.taxAmount = dec(aggregate.taxAmountDecimal).toNumber();
      dto.taxAmountDecimal = aggregate.taxAmountDecimal;
      dto.netAmount = dec(aggregate.netAmountDecimal).toNumber();
      dto.netAmountDecimal = aggregate.netAmountDecimal;
      dto.baseNetAmount = baseNetAmountDec.toNumber();
      dto.baseNetAmountDecimal = baseNetAmountDec.toFixed(2);
      dto.paidAmount = exactPaidDec.toNumber();
      dto.paidAmountDecimal = exactPaidDec.toFixed(scale);
      dto.remainingAmount = exactRemDec.toNumber();
      dto.remainingAmountDecimal = exactRemDec.toFixed(scale);
      dto.creditBalance = exactCreditBalDec.toNumber();
      dto.creditBalanceDecimal = exactCreditBalDec.toFixed(scale);
      dto.items = dto.items.map((itDto: any, idx: number) => {
        const lr = aggregate.lines[idx];
        const reqItem = resolvedStocks[idx]?.item as any;
        const pDec = reqItem ? resolveDecInput(reqItem.price, reqItem.priceDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.price);
        const dDec = reqItem ? resolveDecInput(reqItem.discount, reqItem.discountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.discount);
        return lr
          ? {
              ...itDto,
              price: pDec.toNumber(),
              priceDecimal: pDec.toFixed(scale),
              discount: dDec.toNumber(),
              discountDecimal: dDec.toFixed(scale),
              taxableAmount: dec(lr.taxableAmountDecimal).toNumber(),
              taxableAmountDecimal: lr.taxableAmountDecimal,
              taxAmount: dec(lr.taxAmountDecimal).toNumber(),
              taxAmountDecimal: lr.taxAmountDecimal,
            }
          : itDto;
      });
    }
    res.json(dto);
  })
);
router.post(
  '/sales-invoices/:id/post',
  requirePermission('sales_invoice', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const inv = await prisma.invoiceSales.findUnique({
      where: { id },
      include: { warehouse: { select: { branchId: true } } },
    });
    if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      inv.branchId,
      inv.warehouse?.branchId,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;

    await postSalesInvoice(id, req.auth!.id, req.auth!.username);
    const full = await prisma.invoiceSales.findUniqueOrThrow({
      where: { id },
      include: {
        customer: true,
        currency: true,
        items: { include: { productStock: { include: { product: true } } } },
      },
    });
    const postedReturnCredit = await getPostedSalesReturnCreditForInvoice(full);
    res.json(mapSalesInvoiceDto(full, postedReturnCredit));
  })
);
router.delete(
  '/sales-invoices/:id',
  requirePermission('sales_invoice', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const inv = await prisma.invoiceSales.findUnique({
      where: { id },
      include: { warehouse: { select: { branchId: true } } },
    });
    if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      inv.branchId,
      inv.warehouse?.branchId,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    if (inv.status === 'posted') return res.status(400).json({ error: 'لا يمكن حذف فاتورة مرحلة' });
    await prisma.invoiceSales.delete({ where: { id: inv.id } });
    res.json({ ok: true, message: 'تم حذف مسودة فاتورة المبيعات' });
  })
);

// ==================== Purchase Invoices ====================
router.get(
  '/purchase-invoices',
  requireAnyView(['purchase_invoice', 'purchase_return']),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const q = parseListQuery(req);
    const list = await prisma.invoicePurchase.findMany({
      where: {
        ...(q.status ? { status: q.status } : {}),
        ...(q.from || q.to
          ? {
              date: {
                ...(q.from ? { gte: toUtcDateOnly(q.from) } : {}),
                ...(q.to ? { lte: toUtcDateOnly(q.to) } : {}),
              },
            }
          : {}),
      },
      include: {
        supplier: true,
        currency: true,
        warehouse: { select: { branchId: true } },
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
      orderBy: { id: q.sortDir },
    });
    const visibleList = canAccessAllBranches(auth)
      ? list
      : list.filter(
          (inv) =>
            resolveConsistentOptionalBranchId([inv.branchId, inv.warehouse?.branchId]) === auth.branchId
        );
    const returnCreditMap = await loadPostedPurchaseReturnCreditMap(visibleList);
    const mapped = visibleList.map((inv) => mapPurchaseInvoiceDto(inv, returnCreditMap.get(inv.id)));
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (inv, s) =>
          String(inv.invoiceNo).includes(s) ||
          inv.supplierName.toLowerCase().includes(s) ||
          (inv.note ?? '').toLowerCase().includes(s)
      )
    );
  })
);
router.get(
  '/purchase-invoices/:id',
  requireAnyView(['purchase_invoice', 'purchase_return']),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const inv = await prisma.invoicePurchase.findUnique({
      where: { id },
      include: {
        supplier: true,
        currency: true,
        warehouse: { select: { branchId: true } },
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
    });
    if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([inv.branchId, inv.warehouse?.branchId]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    const returnCredit = await getPostedPurchaseReturnCreditForInvoice(inv);
    res.json(mapPurchaseInvoiceDto(inv, returnCredit));
  })
);
router.post(
  '/purchase-invoices',
  requirePermission('purchase_invoice', 'add'),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const body = parseBody(purchaseInvoiceSchema, req, res);
    if (!body) return;
    const whBranchId = await resolveWarehouseBranchId(body.warehouseId);
    if (!(await enforceBranchAccess(req, res, whBranchId))) return;
    const effectiveBranchId = canAccessAllBranches(auth)
      ? whBranchId ?? auth.branchId
      : auth.branchId;

    const invDate = body.date ? toUtcDateOnly(body.date) : toUtcDateOnly(new Date());
    const dateStr = formatDateIso(invDate);
    const reqFx = (body as any).exchangeRateDecimal ?? body.exchangeRate ?? null;
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(body.currencyId, reqFx);
    const period = await findFinancialPeriodForDate(invDate);
    const invoiceNo = await nextSequence('purchase_invoice');
    const sup = await prisma.supplier.findUnique({ where: { id: body.supplierId } });
    const partnerIsTaxExempt = Boolean(sup?.isTaxExempt);

    const headerProfile = await resolveHeaderTaxProfile({
      documentDate: dateStr,
      taxConfigId: body.taxConfigId ?? null,
      taxCode: body.taxCode ?? null,
      taxRate: body.taxRate ?? null,
      taxRateDecimal: (body as any).taxRateDecimal ?? null,
      isTaxInclusive: body.isTaxInclusive ?? null,
      isTaxExempt: body.isTaxExempt ?? null,
      partnerIsTaxExempt,
    });

    const { aggregate, lineProfiles } = await computeInvoiceLinesTax({
      documentDate: dateStr,
      headerProfile,
      partnerIsTaxExempt,
      decimals: currency.decimal,
      items: body.items.map((i) => ({
        productId: i.productId,
        quantity: i.quantity,
        quantityDecimal: (i as any).quantityDecimal ?? null,
        price: i.price,
        priceDecimal: (i as any).priceDecimal ?? null,
        discount: i.discount,
        discountDecimal: (i as any).discountDecimal ?? null,
        taxConfigId: i.taxConfigId ?? null,
        taxRate: i.taxRate ?? null,
        taxRateDecimal: (i as any).taxRateDecimal ?? null,
        isTaxInclusive: i.isTaxInclusive ?? null,
        isTaxExempt: i.isTaxExempt ?? null,
      })),
    });

    const baseNetAmountDec = toBaseDec(dec(aggregate.netAmountDecimal), fxRateDec, 2);

    const created = await prisma.invoicePurchase.create({
      data: {
        invoiceNo,
        date: invDate,
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
        supplierId: body.supplierId,
        warehouseId: body.warehouseId,
        branchId: effectiveBranchId,
        userId: auth.id,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period?.id ?? null,
        paymentType: body.paymentType,
        total: dec(aggregate.netAmountDecimal),
        totalAmount: dec(aggregate.totalAmountDecimal),
        discountTotal: dec(aggregate.discountTotalDecimal),
        taxConfigId: headerProfile.taxConfigId,
        taxCode: headerProfile.code,
        taxName: headerProfile.name,
        taxRate: dec(headerProfile.rateDecimal),
        taxType: headerProfile.taxType,
        taxCalculationMode: headerProfile.calculationMode,
        isTaxInclusive: headerProfile.isInclusive,
        isTaxExempt: headerProfile.isExempt,
        taxableAmount: dec(aggregate.taxableAmountDecimal),
        taxAmount: dec(aggregate.taxAmountDecimal),
        netAmount: dec(aggregate.netAmountDecimal),
        baseNetAmount: baseNetAmountDec,
        paidAmount: Prisma.Decimal.max(
          0,
          Prisma.Decimal.min(
            dec(aggregate.netAmountDecimal),
            resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
          )
        ).toDecimalPlaces(Math.max(0, Math.min(6, Number(currency.decimal ?? 2))), Prisma.Decimal.ROUND_HALF_UP),
        note: body.note ?? null,
        status: 'draft',
        items: {
          create: body.items.map((i, idx) => {
            const lr = aggregate.lines[idx];
            const lp = lineProfiles[idx];
            return {
              productId: i.productId,
              unitId: i.unitId ?? null,
              productUnitId: i.productUnitId ?? null,
              quantity: resolveDecInput(i.quantity, (i as any).quantityDecimal, 0),
              price: resolveDecInput(i.price, (i as any).priceDecimal, 0),
              discount: resolveDecInput(i.discount, (i as any).discountDecimal, 0),
              total: dec(lr.taxableAmountDecimal),
              totalLineAmount: dec(lr.taxableAmountDecimal),
              taxConfigId: lp.taxConfigId,
              taxCode: lp.code,
              taxRate: dec(lr.effectiveRateDecimal),
              taxType: lr.taxType,
              isTaxInclusive: lr.isInclusive,
              isTaxExempt: lr.isExempt,
              taxableAmount: dec(lr.taxableAmountDecimal),
              taxAmount: dec(lr.taxAmountDecimal),
              batchNo: i.batchNo ?? null,
              manufacturingDate: i.manufacturingDate ? toUtcDateOnly(i.manufacturingDate) : null,
              expiryDate: i.expiryDate ? toUtcDateOnly(i.expiryDate) : null,
            };
          }),
        },
      },
      include: {
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
        supplier: true,
        currency: true,
      },
    });
    const dto = mapPurchaseInvoiceDto(created);
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    if (scale > 2) {
      const exactPaidDec = Prisma.Decimal.max(
        0,
        Prisma.Decimal.min(
          dec(aggregate.netAmountDecimal),
          resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
        )
      ).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const exactBal = computeInvoiceBalanceDec({
        invoiceId: created.id,
        partnerId: created.supplierId ?? null,
        expectedBranchId: created.branchId ?? null,
        status: created.status,
        paymentType: body.paymentType,
        currencyId: created.currencyId ?? null,
        exchangeRate: created.exchangeRate ?? 1,
        netAmount: aggregate.netAmountDecimal,
        paidAmount: exactPaidDec,
        scale,
        postedReturnCredit: 0,
      });
      const exactRemDec = exactBal.outstandingDec;
      const exactCreditBalDec = exactBal.creditBalanceDec;
      dto.totalAmount = dec(aggregate.totalAmountDecimal).toNumber();
      dto.totalAmountDecimal = aggregate.totalAmountDecimal;
      dto.discountTotal = dec(aggregate.discountTotalDecimal).toNumber();
      dto.discountTotalDecimal = aggregate.discountTotalDecimal;
      dto.taxableAmount = dec(aggregate.taxableAmountDecimal).toNumber();
      dto.taxableAmountDecimal = aggregate.taxableAmountDecimal;
      dto.taxAmount = dec(aggregate.taxAmountDecimal).toNumber();
      dto.taxAmountDecimal = aggregate.taxAmountDecimal;
      dto.netAmount = dec(aggregate.netAmountDecimal).toNumber();
      dto.netAmountDecimal = aggregate.netAmountDecimal;
      dto.baseNetAmount = baseNetAmountDec.toNumber();
      dto.baseNetAmountDecimal = baseNetAmountDec.toFixed(2);
      dto.paidAmount = exactPaidDec.toNumber();
      dto.paidAmountDecimal = exactPaidDec.toFixed(scale);
      dto.remainingAmount = exactRemDec.toNumber();
      dto.remainingAmountDecimal = exactRemDec.toFixed(scale);
      dto.creditBalance = exactCreditBalDec.toNumber();
      dto.creditBalanceDecimal = exactCreditBalDec.toFixed(scale);
      dto.items = dto.items.map((itDto: any, idx: number) => {
        const lr = aggregate.lines[idx];
        const reqItem = body.items[idx] as any;
        const pDec = reqItem ? resolveDecInput(reqItem.price, reqItem.priceDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.price);
        const dDec = reqItem ? resolveDecInput(reqItem.discount, reqItem.discountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.discount);
        return lr
          ? {
              ...itDto,
              price: pDec.toNumber(),
              priceDecimal: pDec.toFixed(scale),
              discount: dDec.toNumber(),
              discountDecimal: dDec.toFixed(scale),
              taxableAmount: dec(lr.taxableAmountDecimal).toNumber(),
              taxableAmountDecimal: lr.taxableAmountDecimal,
              taxAmount: dec(lr.taxAmountDecimal).toNumber(),
              taxAmountDecimal: lr.taxAmountDecimal,
            }
          : itDto;
      });
    }
    res.status(201).json(dto);
  })
);
router.put(
  '/purchase-invoices/:id',
  requirePermission('purchase_invoice', 'edit'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const existing = await prisma.invoicePurchase.findUnique({
      where: { id },
      include: { warehouse: { select: { branchId: true } } },
    });
    if (!existing) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      existing.branchId,
      existing.warehouse?.branchId,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    if (existing.status !== 'draft') {
      return res.status(400).json({ error: 'لا يمكن تعديل فاتورة مشتريات مرحلة' });
    }
    const body = parseBody(purchaseInvoiceSchema, req, res);
    if (!body) return;
    const invDate = body.date ? toUtcDateOnly(body.date) : existing.date ?? toUtcDateOnly(new Date());
    const dateStr = formatDateIso(invDate);
    const reqFx = (body as any).exchangeRateDecimal ?? body.exchangeRate ?? null;
    const { currency, exchangeRateDec: fxRateDec } = await resolveCurrencyAndRate(body.currencyId, reqFx);
    const period = await findFinancialPeriodForDate(invDate);
    const sup = await prisma.supplier.findUnique({ where: { id: body.supplierId } });
    const partnerIsTaxExempt = Boolean(sup?.isTaxExempt);

    const headerProfile = await resolveHeaderTaxProfile({
      documentDate: dateStr,
      taxConfigId: body.taxConfigId ?? null,
      taxCode: body.taxCode ?? null,
      taxRate: body.taxRate ?? null,
      taxRateDecimal: (body as any).taxRateDecimal ?? null,
      isTaxInclusive: body.isTaxInclusive ?? null,
      isTaxExempt: body.isTaxExempt ?? null,
      partnerIsTaxExempt,
    });

    const { aggregate, lineProfiles } = await computeInvoiceLinesTax({
      documentDate: dateStr,
      headerProfile,
      partnerIsTaxExempt,
      decimals: currency.decimal,
      items: body.items.map((i) => ({
        productId: i.productId,
        quantity: i.quantity,
        quantityDecimal: (i as any).quantityDecimal ?? null,
        price: i.price,
        priceDecimal: (i as any).priceDecimal ?? null,
        discount: i.discount,
        discountDecimal: (i as any).discountDecimal ?? null,
        taxConfigId: i.taxConfigId ?? null,
        taxRate: i.taxRate ?? null,
        taxRateDecimal: (i as any).taxRateDecimal ?? null,
        isTaxInclusive: i.isTaxInclusive ?? null,
        isTaxExempt: i.isTaxExempt ?? null,
      })),
    });

    const baseNetAmountDec = toBaseDec(dec(aggregate.netAmountDecimal), fxRateDec, 2);

    await prisma.invoicePurchaseItem.deleteMany({ where: { invoiceId: id } });
    const updated = await prisma.invoicePurchase.update({
      where: { id },
      data: {
        date: invDate,
        dueDate:
          body.paymentType === 'credit'
            ? body.dueDate?.trim()
              ? toUtcDateOnly(body.dueDate)
              : invDate
            : null,
        supplierId: body.supplierId,
        warehouseId: body.warehouseId,
        currencyId: currency.id,
        exchangeRate: fxRateDec,
        financialPeriodId: period?.id ?? null,
        paymentType: body.paymentType,
        total: dec(aggregate.netAmountDecimal),
        totalAmount: dec(aggregate.totalAmountDecimal),
        discountTotal: dec(aggregate.discountTotalDecimal),
        taxConfigId: headerProfile.taxConfigId,
        taxCode: headerProfile.code,
        taxName: headerProfile.name,
        taxRate: dec(headerProfile.rateDecimal),
        taxType: headerProfile.taxType,
        taxCalculationMode: headerProfile.calculationMode,
        isTaxInclusive: headerProfile.isInclusive,
        isTaxExempt: headerProfile.isExempt,
        taxableAmount: dec(aggregate.taxableAmountDecimal),
        taxAmount: dec(aggregate.taxAmountDecimal),
        netAmount: dec(aggregate.netAmountDecimal),
        baseNetAmount: baseNetAmountDec,
        paidAmount: Prisma.Decimal.max(
          0,
          Prisma.Decimal.min(
            dec(aggregate.netAmountDecimal),
            body.paidAmount !== undefined || (body as any).paidAmountDecimal !== undefined
              ? resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
              : dec(existing.paidAmount ?? 0)
          )
        ).toDecimalPlaces(Math.max(0, Math.min(6, Number(currency.decimal ?? 2))), Prisma.Decimal.ROUND_HALF_UP),
        note: body.note ?? null,
        items: {
          create: body.items.map((i, idx) => {
            const lr = aggregate.lines[idx];
            const lp = lineProfiles[idx];
            return {
              productId: i.productId,
              unitId: i.unitId ?? null,
              productUnitId: i.productUnitId ?? null,
              quantity: resolveDecInput(i.quantity, (i as any).quantityDecimal, 0),
              price: resolveDecInput(i.price, (i as any).priceDecimal, 0),
              discount: resolveDecInput(i.discount, (i as any).discountDecimal, 0),
              total: dec(lr.taxableAmountDecimal),
              totalLineAmount: dec(lr.taxableAmountDecimal),
              taxConfigId: lp.taxConfigId,
              taxCode: lp.code,
              taxRate: dec(lr.effectiveRateDecimal),
              taxType: lr.taxType,
              isTaxInclusive: lr.isInclusive,
              isTaxExempt: lr.isExempt,
              taxableAmount: dec(lr.taxableAmountDecimal),
              taxAmount: dec(lr.taxAmountDecimal),
              batchNo: i.batchNo ?? null,
              manufacturingDate: i.manufacturingDate ? toUtcDateOnly(i.manufacturingDate) : null,
              expiryDate: i.expiryDate ? toUtcDateOnly(i.expiryDate) : null,
            };
          }),
        },
      },
      include: {
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
        supplier: true,
        currency: true,
      },
    });
    const updatedReturnCredit = await getPostedPurchaseReturnCreditForInvoice(updated);
    const dto = mapPurchaseInvoiceDto(updated, updatedReturnCredit);
    const scale = Math.max(0, Math.min(6, Number(currency.decimal ?? 2)));
    if (scale > 2) {
      const exactPaidDec = Prisma.Decimal.max(
        0,
        Prisma.Decimal.min(
          dec(aggregate.netAmountDecimal),
          body.paidAmount !== undefined || (body as any).paidAmountDecimal !== undefined
            ? resolveDecInput(body.paidAmount ?? 0, (body as any).paidAmountDecimal, 0)
            : dec(existing.paidAmount ?? 0)
        )
      ).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP);
      const exactBal = computeInvoiceBalanceDec({
        invoiceId: updated.id,
        partnerId: updated.supplierId ?? null,
        expectedBranchId: updated.branchId ?? null,
        status: updated.status,
        paymentType: body.paymentType,
        currencyId: updated.currencyId ?? null,
        exchangeRate: updated.exchangeRate ?? 1,
        netAmount: aggregate.netAmountDecimal,
        paidAmount: exactPaidDec,
        scale,
        postedReturnCredit: updatedReturnCredit,
      });
      const exactRemDec = exactBal.outstandingDec;
      const exactCreditBalDec = exactBal.creditBalanceDec;
      dto.totalAmount = dec(aggregate.totalAmountDecimal).toNumber();
      dto.totalAmountDecimal = aggregate.totalAmountDecimal;
      dto.discountTotal = dec(aggregate.discountTotalDecimal).toNumber();
      dto.discountTotalDecimal = aggregate.discountTotalDecimal;
      dto.taxableAmount = dec(aggregate.taxableAmountDecimal).toNumber();
      dto.taxableAmountDecimal = aggregate.taxableAmountDecimal;
      dto.taxAmount = dec(aggregate.taxAmountDecimal).toNumber();
      dto.taxAmountDecimal = aggregate.taxAmountDecimal;
      dto.netAmount = dec(aggregate.netAmountDecimal).toNumber();
      dto.netAmountDecimal = aggregate.netAmountDecimal;
      dto.baseNetAmount = baseNetAmountDec.toNumber();
      dto.baseNetAmountDecimal = baseNetAmountDec.toFixed(2);
      dto.paidAmount = exactPaidDec.toNumber();
      dto.paidAmountDecimal = exactPaidDec.toFixed(scale);
      dto.remainingAmount = exactRemDec.toNumber();
      dto.remainingAmountDecimal = exactRemDec.toFixed(scale);
      dto.creditBalance = exactCreditBalDec.toNumber();
      dto.creditBalanceDecimal = exactCreditBalDec.toFixed(scale);
      dto.items = dto.items.map((itDto: any, idx: number) => {
        const lr = aggregate.lines[idx];
        const reqItem = body.items[idx] as any;
        const pDec = reqItem ? resolveDecInput(reqItem.price, reqItem.priceDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.price);
        const dDec = reqItem ? resolveDecInput(reqItem.discount, reqItem.discountDecimal, 0).toDecimalPlaces(scale, Prisma.Decimal.ROUND_HALF_UP) : dec(itDto.discount);
        return lr
          ? {
              ...itDto,
              price: pDec.toNumber(),
              priceDecimal: pDec.toFixed(scale),
              discount: dDec.toNumber(),
              discountDecimal: dDec.toFixed(scale),
              taxableAmount: dec(lr.taxableAmountDecimal).toNumber(),
              taxableAmountDecimal: lr.taxableAmountDecimal,
              taxAmount: dec(lr.taxAmountDecimal).toNumber(),
              taxAmountDecimal: lr.taxAmountDecimal,
            }
          : itDto;
      });
    }
    res.json(dto);
  })
);
router.post(
  '/purchase-invoices/:id/post',
  requirePermission('purchase_invoice', 'post'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const inv = await prisma.invoicePurchase.findUnique({
      where: { id },
      include: { warehouse: { select: { branchId: true } } },
    });
    if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      inv.branchId,
      inv.warehouse?.branchId,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;

    await postPurchaseInvoice(id, req.auth!.id, req.auth!.username);
    const full = await prisma.invoicePurchase.findUniqueOrThrow({
      where: { id },
      include: {
        supplier: true,
        currency: true,
        items: { include: { product: true, productUnit: { include: { unit: true } } } },
      },
    });
    const postedReturnCredit = await getPostedPurchaseReturnCreditForInvoice(full);
    res.json(mapPurchaseInvoiceDto(full, postedReturnCredit));
  })
);
router.delete(
  '/purchase-invoices/:id',
  requirePermission('purchase_invoice', 'delete'),
  asyncHandler(async (req, res) => {
    const id = parsePositiveId(req.params.id);
    if (!id) return res.status(400).json({ error: 'معرف الفاتورة غير صالح' });
    const inv = await prisma.invoicePurchase.findUnique({
      where: { id },
      include: { warehouse: { select: { branchId: true } } },
    });
    if (!inv) return res.status(404).json({ error: 'الفاتورة غير موجودة' });
    const resolvedBranchId = resolveConsistentOptionalBranchId([
      inv.branchId,
      inv.warehouse?.branchId,
    ]);
    if (!(await enforceBranchAccess(req, res, resolvedBranchId))) return;
    if (inv.status === 'posted') return res.status(400).json({ error: 'لا يمكن حذف فاتورة مشتريات مرحلة' });
    await prisma.invoicePurchase.delete({ where: { id: inv.id } });
    res.json({ ok: true, message: 'تم حذف مسودة فاتورة المشتريات' });
  })
);

// ==================== Phase 2 Routes (COA, Manual JEs, Vouchers, Expenses, Opening Balances, Periods, Aging/Cash Reports) ====================
router.use(phase2Routes);
router.use(phase4Routes);

// ==================== Financial Reports & Audit Logs ====================
router.get(
  '/reports/financial',
  requireAnyView([
    'reports_financial',
    'reports_sales',
    'reports_customers',
    'reports_suppliers',
    'reports_products',
    'reports_aging',
  ]),
  asyncHandler(async (req, res) => {
    const auth = req.auth!;
    const qBranchId = parseStrictOptionalPositiveId(req.query.branchId, 'الفرع');
    if (qBranchId && !(await enforceBranchAccess(req, res, qBranchId))) return;
    const branchId = canAccessAllBranches(auth) ? qBranchId : auth.branchId;
    const trialBalance = await getAccountsTree(branchId);

    const leafSumDec = (type: AccountType, creditFirst: boolean) =>
      trialBalance
        .filter((a) => a.type === type && a.isLeaf)
        .reduce(
          (s, a) =>
            s.add(creditFirst ? dec(a.creditTotal).sub(dec(a.debitTotal)) : dec(a.debitTotal).sub(dec(a.creditTotal))),
          new Prisma.Decimal(0)
        );

    const totalRevenueDec = leafSumDec(AccountType.REVENUE, true);
    const totalExpenseDec = leafSumDec(AccountType.EXPENSE, false);
    const netProfitDec = totalRevenueDec.sub(totalExpenseDec);
    const totalAssetsDec = leafSumDec(AccountType.ASSET, false);
    const totalLiabilitiesDec = leafSumDec(AccountType.LIABILITY, true);
    const totalEquityDec = leafSumDec(AccountType.EQUITY, true);

    const fmtExact = (v: Prisma.Decimal) =>
      v.toDecimalPlaces(2, Prisma.Decimal.ROUND_HALF_UP).toFixed(2);

    res.json({
      trialBalance,
      totalRevenue: roundMoney(totalRevenueDec),
      totalExpense: roundMoney(totalExpenseDec),
      netProfit: roundMoney(netProfitDec),
      totalAssets: roundMoney(totalAssetsDec),
      totalLiabilities: roundMoney(totalLiabilitiesDec),
      totalEquity: roundMoney(totalEquityDec),
      totalRevenueDecimal: fmtExact(totalRevenueDec),
      totalExpenseDecimal: fmtExact(totalExpenseDec),
      netProfitDecimal: fmtExact(netProfitDec),
      totalAssetsDecimal: fmtExact(totalAssetsDec),
      totalLiabilitiesDecimal: fmtExact(totalLiabilitiesDec),
      totalEquityDecimal: fmtExact(totalEquityDec),
    });
  })
);
router.get(
  '/audit-logs',
  requireAnyView(['settings_users', 'settings_general']),
  asyncHandler(async (req, res) => {
    const q = parseListQuery(req);
    const logs = await prisma.auditLog.findMany({
      include: { user: { select: { username: true, name: true } } },
      orderBy: { id: q.sortDir },
      take: q.paginated ? 500 : 100,
    });
    const mapped = logs.map(mapAuditLogDto);
    res.json(
      applyListFilterAndPage(
        mapped,
        q,
        (a, s) =>
          a.tableName.toLowerCase().includes(s) ||
          a.action.toLowerCase().includes(s) ||
          a.userName.toLowerCase().includes(s) ||
          a.summary.toLowerCase().includes(s)
      )
    );
  })
);

export default router;

