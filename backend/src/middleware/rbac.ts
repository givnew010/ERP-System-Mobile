import { Request, Response, NextFunction } from 'express';
import { AuthUserContext } from './auth';
import { prisma, recordAuditLog } from '../services/accountingService';

export type RbacAction = 'view' | 'add' | 'edit' | 'delete' | 'post' | 'print';

function hasSectionAction(
  auth: AuthUserContext,
  section: string,
  action: RbacAction
): boolean {
  if (auth.isAdmin) return true;
  const entry = auth.permissionsDto.find((p) => p.sectionRoute === section);
  if (!entry || !entry.canView) return false;
  switch (action) {
    case 'view':
      return entry.canView;
    case 'add':
      return entry.canAdd;
    case 'edit':
      return entry.canEdit;
    case 'delete':
      return entry.canDelete;
    case 'post':
      return entry.canPost;
    case 'print':
      return entry.canPrint;
    default:
      return false;
  }
}

export function requirePermission(section: string, action: RbacAction) {
  return async (req: Request, res: Response, next: NextFunction) => {
    const auth = req.auth;
    if (!auth) {
      return res.status(401).json({ error: 'يرجى تسجيل الدخول للمتابعة' });
    }
    if (!hasSectionAction(auth, section, action)) {
      await recordAuditLog('Auth', 'AUTH_FORBIDDEN', auth.id, null, {
        method: req.method,
        path: req.path,
        section,
        action,
      }).catch(() => {});
      return res
        .status(403)
        .json({ error: 'ليس لديك صلاحية تنفيذ هذا الإجراء' });
    }
    return next();
  };
}

export function requireAnyView(sections: string[]) {
  return async (req: Request, res: Response, next: NextFunction) => {
    const auth = req.auth;
    if (!auth) {
      return res.status(401).json({ error: 'يرجى تسجيل الدخول للمتابعة' });
    }
    const allowed = sections.some((s) => hasSectionAction(auth, s, 'view'));
    if (!allowed) {
      await recordAuditLog('Auth', 'AUTH_FORBIDDEN', auth.id, null, {
        method: req.method,
        path: req.path,
        sections,
        action: 'view',
      }).catch(() => {});
      return res
        .status(403)
        .json({ error: 'ليس لديك صلاحية الوصول إلى هذه البيانات' });
    }
    return next();
  };
}

export function canManageAllBranches(auth: AuthUserContext): boolean {
  return (
    auth.isAdmin ||
    hasSectionAction(auth, 'settings_branches', 'edit') ||
    hasSectionAction(auth, 'settings_branches', 'add')
  );
}

export function canAccessAllBranches(auth: AuthUserContext): boolean {
  return auth.branchId == null || canManageAllBranches(auth);
}

export function isBranchAllowed(
  auth: AuthUserContext,
  targetBranchId: number | null | undefined
): boolean {
  if (canAccessAllBranches(auth)) return true;
  if (targetBranchId == null) return false;
  return auth.branchId != null && targetBranchId === auth.branchId;
}

export async function enforceBranchAccess(
  req: Request,
  res: Response,
  targetBranchId: number | null | undefined
): Promise<boolean> {
  const auth = req.auth;
  if (!auth) {
    res.status(401).json({ error: 'يرجى تسجيل الدخول للمتابعة' });
    return false;
  }
  if (!isBranchAllowed(auth, targetBranchId)) {
    await recordAuditLog('Auth', 'AUTH_FORBIDDEN', auth.id, null, {
      method: req.method,
      path: req.path,
      targetBranchId,
      userBranchId: auth.branchId,
    }).catch(() => {});
    res
      .status(403)
      .json({ error: 'غير مصرح لك بالوصول إلى سجلات فرع آخر' });
    return false;
  }
  return true;
}

export async function resolveWarehouseBranchId(
  warehouseId: number
): Promise<number | null> {
  const wh = await prisma.warehouse.findUnique({
    where: { id: warehouseId },
    select: { branchId: true },
  });
  return wh?.branchId ?? null;
}
