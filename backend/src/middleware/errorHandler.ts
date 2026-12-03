import { Request, Response, NextFunction } from 'express';
import { DomainError } from '../services/accountingService';

export type AsyncRouteHandler = (
  req: Request,
  res: Response,
  next: NextFunction
) => Promise<any>;

export const asyncHandler =
  (fn: AsyncRouteHandler) =>
  (req: Request, res: Response, next: NextFunction) =>
    Promise.resolve(fn(req, res, next)).catch((err) => handleApiError(res, err));

export function handleApiError(res: Response, err: any) {
  if (res.headersSent) return;

  if (err instanceof DomainError) {
    return res.status(err.statusCode).json({
      error: err.message,
      code: 'DOMAIN_ERROR',
    });
  }

  if (err && typeof err.code === 'string') {
    if (err.code === 'P2002') {
      return res.status(409).json({
        error: 'توجد قيمة مكررة تتعارض مع سجل حالي في النظام',
        code: 'UNIQUE_CONFLICT',
      });
    }
    if (err.code === 'P2025') {
      return res.status(404).json({
        error: 'السجل المطلوب غير موجود',
        code: 'NOT_FOUND',
      });
    }
    if (err.code === 'P2003') {
      return res.status(409).json({
        error: 'لا يمكن إتمام العملية لوجود سجلات مرتبطة أو مرجع غير صالح',
        code: 'FOREIGN_KEY_CONFLICT',
      });
    }
    if (err.code === 'P2034') {
      return res.status(409).json({
        error: 'تعارض تزامن أثناء المعالجة؛ يرجى إعادة المحاولة',
        code: 'TX_CONFLICT',
      });
    }
  }

  if (err && err.type === 'entity.too.large') {
    return res.status(413).json({
      error: 'حجم البيانات المرسلة يتجاوز الحد المسموح به',
      code: 'PAYLOAD_TOO_LARGE',
    });
  }

  if (err instanceof SyntaxError && (err as any).status === 400 && 'body' in err) {
    return res.status(400).json({
      error: 'تنسيق JSON المرسل غير صالح',
      code: 'INVALID_JSON',
    });
  }

  if (err && err.message === 'Origin not allowed by CORS') {
    return res.status(403).json({
      error: 'مصدر الطلب غير مسموح به',
      code: 'CORS_FORBIDDEN',
    });
  }

  if (process.env.NODE_ENV !== 'production') {
    console.error('[API Error]', err?.message ?? err);
  } else {
    console.error('[API Error]', err?.name ?? 'Error', err?.code ?? '');
  }

  return res.status(500).json({
    error: 'حدث خطأ داخلي في الخادم',
    code: 'INTERNAL_ERROR',
  });
}

export function notFoundHandler(_req: Request, res: Response) {
  return res.status(404).json({
    error: 'المسار المطلوب غير موجود',
    code: 'ROUTE_NOT_FOUND',
  });
}

export function expressErrorMiddleware(
  err: any,
  _req: Request,
  res: Response,
  _next: NextFunction
) {
  return handleApiError(res, err);
}
