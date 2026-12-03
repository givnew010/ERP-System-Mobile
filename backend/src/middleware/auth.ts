import crypto from 'crypto';
import { Request, Response, NextFunction } from 'express';
import jwt from 'jsonwebtoken';
import { prisma } from '../services/accountingService';

export const JWT_ISSUER = 'almizan-erp-api';
export const JWT_AUDIENCE = 'almizan-erp-mobile';
export const TOKEN_TTL_SECONDS = 12 * 60 * 60; // 12 hours

let ephemeralDevSecret: string | null = null;

export function resolveJwtSecret(): string {
  const configured = process.env.JWT_SECRET?.trim() ?? '';
  const isPlaceholder =
    configured.length < 32 ||
    configured === 'almizan-dev-secret-change-me' ||
    configured.startsWith('replace-with-');

  if (process.env.NODE_ENV === 'production') {
    if (isPlaceholder) {
      throw new Error(
        'CRITICAL: JWT_SECRET environment variable must be at least 32 characters in production.'
      );
    }
    return configured;
  }

  if (!isPlaceholder) {
    return configured;
  }

  if (!ephemeralDevSecret) {
    ephemeralDevSecret = crypto.randomBytes(32).toString('hex');
    console.warn(
      '[security] JWT_SECRET missing or too short; using ephemeral runtime signing key for non-production mode.'
    );
  }
  return ephemeralDevSecret;
}

export interface SectionPermissionDto {
  sectionRoute: string;
  canView: boolean;
  canAdd: boolean;
  canEdit: boolean;
  canDelete: boolean;
  canPost: boolean;
  canPrint: boolean;
}

const ALL_SECTION_ROUTES = [
  'dashboard',
  'customers',
  'sales_invoice',
  'sales_return',
  'receipt_vouchers',
  'suppliers',
  'purchase_invoice',
  'purchase_return',
  'payment_vouchers',
  'categories',
  'units',
  'products',
  'product_batches',
  'warehouse_transfers',
  'stock_movements',
  'inventory_count',
  'inventory_valuation',
  'chart_of_accounts',
  'journal_entries',
  'expenses',
  'opening_balances',
  'fiscal_periods',
  'reports_sales',
  'reports_purchases',
  'reports_products',
  'reports_suppliers',
  'reports_customers',
  'reports_expenses',
  'reports_financial',
  'reports_tax',
  'reports_aging',
  'settings_users',
  'settings_currencies',
  'settings_branches',
  'settings_warehouses',
  'tax_management',
  'settings_general',
  'settings_backup',
] as const;

const FALLBACK_PARENT_ROUTE: Partial<Record<string, string>> = {
  receipt_vouchers: 'sales_invoice',
  payment_vouchers: 'purchase_invoice',
  expenses: 'journal_entries',
  opening_balances: 'journal_entries',
  fiscal_periods: 'journal_entries',
  reports_aging: 'reports_financial',
  reports_expenses: 'reports_financial',
  reports_tax: 'reports_financial',
  reports_purchases: 'reports_suppliers',
  settings_backup: 'settings_general',
  tax_management: 'settings_general',
  product_batches: 'products',
  warehouse_transfers: 'inventory_count',
  stock_movements: 'inventory_count',
  inventory_valuation: 'reports_products',
};

export interface AuthUserContext {
  id: number;
  no: number | null;
  username: string;
  name: string;
  email: string;
  role: string;
  isActive: boolean;
  branchId: number | null;
  branchName: string;
  tokenVersion: number;
  isAdmin: boolean;
  permissionCodes: Set<string>;
  permissionsDto: SectionPermissionDto[];
  jti: string;
  expEpochSec: number;
}

declare global {
  namespace Express {
    interface Request {
      auth?: AuthUserContext;
    }
  }
}

export function buildSectionPermissionsDto(
  roleName: string,
  codes: Set<string>
): { isAdmin: boolean; permissionsDto: SectionPermissionDto[] } {
  const isAdmin = roleName === 'مدير النظام' || codes.has('*:*');
  if (isAdmin) {
    return {
      isAdmin: true,
      permissionsDto: ALL_SECTION_ROUTES.map((route) => ({
        sectionRoute: route,
        canView: true,
        canAdd: true,
        canEdit: true,
        canDelete: true,
        canPost: true,
        canPrint: true,
      })),
    };
  }

  // If DB RolePermission table has no explicit permission entries assigned for a non-admin role,
  // grant balanced accountant defaults (excluding sensitive admin settings).
  const hasExplicitCodes = codes.size > 0;
  const routeActions = (r: string) => ({
    canView: codes.has(`${r}:view`),
    canAdd: codes.has(`${r}:add`),
    canEdit: codes.has(`${r}:edit`),
    canDelete: codes.has(`${r}:delete`),
    canPost: codes.has(`${r}:post`),
    canPrint: codes.has(`${r}:print`),
  });

  const permissionsDto: SectionPermissionDto[] = ALL_SECTION_ROUTES.map((route) => {
    if (!hasExplicitCodes) {
      const restricted =
        route === 'settings_users' ||
        route === 'settings_general' ||
        route === 'settings_backup' ||
        route === 'tax_management';
      return {
        sectionRoute: route,
        canView: !restricted,
        canAdd: !restricted,
        canEdit: !restricted,
        canDelete: !restricted,
        canPost: !restricted,
        canPrint: !restricted,
      };
    }
    const hasExact = Array.from(codes).some((c) => c.startsWith(`${route}:`));
    const effectiveRoute =
      hasExact || !FALLBACK_PARENT_ROUTE[route] ? route : FALLBACK_PARENT_ROUTE[route]!;
    const acts = routeActions(effectiveRoute);
    return {
      sectionRoute: route,
      canView: acts.canView,
      canAdd: acts.canView && acts.canAdd,
      canEdit: acts.canView && acts.canEdit,
      canDelete: acts.canView && acts.canDelete,
      canPost: acts.canView && acts.canPost,
      canPrint: acts.canView && acts.canPrint,
    };
  });

  return { isAdmin: false, permissionsDto };
}

export function issueJwt(params: {
  id: number;
  username: string;
  role: string;
  branchId: number | null;
  tokenVersion: number;
}): { token: string; jti: string; expiresAt: number } {
  const jti = crypto.randomUUID();
  const nowSec = Math.floor(Date.now() / 1000);
  const expiresAt = nowSec + TOKEN_TTL_SECONDS;
  const token = jwt.sign(
    {
      sub: String(params.id),
      username: params.username,
      role: params.role,
      branchId: params.branchId,
      ver: params.tokenVersion,
      jti,
    },
    resolveJwtSecret(),
    {
      algorithm: 'HS256',
      expiresIn: TOKEN_TTL_SECONDS,
      issuer: JWT_ISSUER,
      audience: JWT_AUDIENCE,
    }
  );
  return { token, jti, expiresAt };
}

export async function requireAuth(
  req: Request,
  res: Response,
  next: NextFunction
) {
  try {
    const header = req.headers.authorization;
    if (!header || !header.startsWith('Bearer ')) {
      return res.status(401).json({ error: 'يرجى تسجيل الدخول للمتابعة' });
    }
    const rawToken = header.slice(7).trim();
    if (!rawToken) {
      return res.status(401).json({ error: 'رمز المصادقة مفقود' });
    }

    let decoded: jwt.JwtPayload;
    try {
      const verified = jwt.verify(rawToken, resolveJwtSecret(), {
        algorithms: ['HS256'],
        issuer: JWT_ISSUER,
        audience: JWT_AUDIENCE,
      });
      if (typeof verified === 'string') {
        return res.status(401).json({ error: 'صيغة رمز المصادقة غير صالحة' });
      }
      decoded = verified;
    } catch {
      return res
        .status(401)
        .json({ error: 'رمز المصادقة غير صالح أو منتهي الصلاحية' });
    }

    const userId = Number(decoded.sub);
    const jti = typeof decoded.jti === 'string' ? decoded.jti : '';
    const ver = typeof decoded.ver === 'number' ? decoded.ver : -1;
    const expEpochSec =
      typeof decoded.exp === 'number'
        ? decoded.exp
        : Math.floor(Date.now() / 1000) + TOKEN_TTL_SECONDS;

    if (!Number.isInteger(userId) || userId <= 0 || !jti) {
      return res.status(401).json({ error: 'بيانات رمز المصادقة غير مكتملة' });
    }

    const revoked = await prisma.revokedToken.findUnique({ where: { jti } });
    if (revoked) {
      return res
        .status(401)
        .json({ error: 'تم إبطال الجلسة، يرجى تسجيل الدخول مجدداً' });
    }

    const user = await prisma.user.findUnique({
      where: { id: userId },
      include: {
        userRoles: {
          include: {
            role: {
              include: {
                rolePermissions: {
                  include: { permission: true },
                },
              },
            },
          },
        },
        branch: true,
      },
    });

    if (!user || !user.isActive) {
      return res
        .status(401)
        .json({ error: 'المستخدم غير موجود أو الحساب موقوف' });
    }

    if (user.tokenVersion !== ver) {
      return res
        .status(401)
        .json({ error: 'انتهت صلاحية الجلسة بعد تحديث بيانات الأمان' });
    }

    const primaryRole = user.userRoles[0]?.role.name ?? 'محاسب';
    const codes = new Set<string>();
    for (const ur of user.userRoles) {
      for (const rp of ur.role.rolePermissions) {
        codes.add(rp.permission.code);
      }
    }
    const { isAdmin, permissionsDto } = buildSectionPermissionsDto(
      primaryRole,
      codes
    );

    req.auth = {
      id: user.id,
      no: user.no,
      username: user.username,
      name: user.name,
      email: user.email,
      role: primaryRole,
      isActive: user.isActive,
      branchId: user.branchId,
      branchName: user.branch?.name ?? 'الفرع الرئيسي',
      tokenVersion: user.tokenVersion,
      isAdmin,
      permissionCodes: codes,
      permissionsDto,
      jti,
      expEpochSec,
    };

    return next();
  } catch {
    return res.status(500).json({ error: 'تعذر التحقق من جلسة الدخول' });
  }
}
