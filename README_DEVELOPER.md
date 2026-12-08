# دليل المطور — نظام البسيط المحاسبي والمخزني

يوضح هذا المستند البنية المعمارية والتقنية الكاملة لتطبيق **نظام البسيط المحاسبي والمخزني** (Android Kotlin + Jetpack Compose) والخادم الخارجي المرافق (`/backend` — Node.js + Express + Prisma + PostgreSQL)، شاملاً الأمان (Phase 1)، المحاسبة المتقدمة والفترات المالية (Phase 2)، الرقابة المخزنية والجرد (Phase 3)، الضرائب القابلة للتكوين والتقارير الـ 12 والتصدير (Phase 4)، والتكامل الخارجي والنسخ الاحتياطي الإنتاجي (Phase 5).

---

## الفهرس
1. [نظرة عامة والمعمارية الهندسية](#1-نظرة-عامة-والمعمارية-الهندسية)
2. [التقنيات والمكتبات المستخدمة (Tech Stack)](#2-التقنيات-والمكتبات-المستخدمة-tech-stack)
3. [هيكلة المشروع والملفات الكاملة](#3-هيكلة-المشروع-والملفات-الكاملة)
4. [بنية الواجهات وتدفق الحالة (UI & RBAC Architecture)](#4-بنية-الواجهات-وتدفق-الحالة-ui--rbac-architecture)
5. [الأمان وحماية البيانات (Phase 1 & Hardening)](#5-الأمان-وحماية-البيانات-phase-1--hardening)
6. [طبقة قاعدة البيانات والتخزين المحلي (Room v6 & PostgreSQL)](#6-طبقة-قاعدة-البيانات-والتخزين-المحلي-room-v6--postgresql)
7. [آلية النسخ الاحتياطي والاستعادة الإنتاجية](#7-آلية-النسخ-الاحتياطي-والاستعادة-الإنتاجية)
8. [آلية ربط الواجهات بالباك اند (Dual-Backend Isolation)](#8-آلية-ربط-الواجهات-بالباك-اند-dual-backend-isolation)
9. [مرجع نقاط النهاية (REST API Endpoints)](#9-مرجع-نقاط-النهاية-rest-api-endpoints)
10. [منطق العمليات المحاسبية والمخزنية والضريبية والتقارير](#10-منطق-العمليات-المحاسبية-والمخزنية-والضريبية-والتقارير)
11. [البناء والتشغيل والاختبار وCI](#11-البناء-والتشغيل-والاختبار-وci)

---

## 1. نظرة عامة والمعمارية الهندسية

يتبع التطبيق نمط **MVVM (Model-View-ViewModel)** مع **Repository Pattern** ومصدر حالة مركزي (`StateFlow`):

```text
Jetpack Compose UI (19 Screen files + 4 Shared Components)
        │  Intents / UI Actions + BackHandler
        ▼
AccountingViewModel & BackupRestoreViewModel (StateFlow + DataStore Flows)
        │
        ├──► AccountingRepository (Retrofit + OkHttp + AuthInterceptor + DataStore + EncryptedSessionStore)
        │       │
        │       ├──► [Mode = "local"]  http://127.0.0.1:18080/api/v1/ (fallback ephemeral port 0)
        │       │       └── LocalAccountingApiServer (Embedded HTTP/1.1 ServerSocket)
        │       │              ├── LocalInventoryRoutes / LocalPhase4Routes
        │       │              └── AccountingEngine / Phase2Engine / VoucherExpenseEngine
        │       │                  InventoryEngine / InventoryControlEngine / TaxEngine / ReportingEngine
        │       │                     └── AccountingDao ──► Room SQLite (almizan_erp.db v6, 44 tables)
        │       │
        │       └──► [Mode = "external"] Custom HTTPS Base URL (أو 10.0.2.2 في Debug)
        │               └── /backend (Node.js + TypeScript + Express + OpenAPI + Middleware)
        │                      └── api.ts / phase2Routes.ts / phase3Routes.ts / phase4Routes.ts
        │                             └── Prisma ORM (DECIMAL precision) ──► PostgreSQL
        │
        └──► BackupRestoreRepository (SAF + SqliteBackupManager / JsonBackupManager + BackupEncryptionHelper)
```

---

## 2. التقنيات والمكتبات المستخدمة (Tech Stack)

### تطبيق الأندرويد (`/app` & `gradle/libs.versions.toml`)
| الطبقة | التقنية / المكتبة | الإصدار | الغرض |
| :--- | :--- | :--- | :--- |
| اللغة وأداة البناء | Kotlin / AGP / KSP | Kotlin `2.4.21` • AGP `9.1.1` • KSP `2.3.5` | شيفرة Kotlin وتوليد كود Room وMoshi |
| واجهة المستخدم | Jetpack Compose + Material 3 | Compose BOM `2024.09.00` • Activity Compose `1.10.1` • Navigation `2.8.9` | واجهات RTL كاملة، وضع فاتح/داكن ديناميكي، Material Icons Extended |
| إدارة الحالة | Lifecycle ViewModel & Runtime Compose | `2.8.7` | `AndroidViewModel`, `StateFlow`, `collectAsStateWithLifecycle` |
| قاعدة البيانات المحلية | Room (`room-runtime`, `room-ktx`, `room-compiler`) | `2.7.0` | قاعدة `almizan_erp.db` (إصدار 6، 44 جدولاً، ترقيات 1→6) |
| تفضيلات التطبيق | DataStore Preferences | `1.1.7` | حفظ وضع الـ API ورابط الخادم والإعدادات العامة (`almizan_settings`) |
| الشبكة والتسلسل | Retrofit + OkHttp + Moshi | Retrofit `2.12.0` • OkHttp `4.10.0` • Moshi `1.15.2` | عميل REST API، اعتراض Bearer + كشف 401/403، تحويل JSON ↔ DTO |
| الكاميرا والباركود | CameraX + ML Kit Barcode Scanning | CameraX `1.5.0` • ML Kit `17.3.0` | مسح الباركود الفوري بالكاميرا في `BarcodeScannerDialog.kt` |
| التزامن | Kotlin Coroutines (`core`, `android`) | `1.10.2` | العمليات غير المتزامنة وخادم `LocalAccountingApiServer` |
| الإضافات والأدوات | Secrets Gradle Plugin • Google Services | Secrets `2.0.1` • Google Services `4.5.0` | قراءة `.env`/`.env.example` (إعدادات Firebase معلّقة حالياً في `build.gradle.kts`) |
| الاختبارات | JUnit + Robolectric + Coroutines Test + AndroidX Test | JUnit `4.13.2` • Robolectric `4.16.1` • Coroutines Test `1.10.2` • Core `1.6.1` | 11 ملف اختبار وحدة وRobolectric في `app/src/test` |

- **إعدادات SDK** (`app/build.gradle.kts`): `applicationId = "com.aistudio.almizan.erpkmx"`, `namespace = "com.example"`, `minSdk = 24`, `compileSdk = 36` (`minorApiLevel = 1`), `targetSdk = 36`, `JavaVersion.VERSION_11`.
- **الأذونات (`AndroidManifest.xml`)**: `INTERNET`، `ACCESS_NETWORK_STATE`، `CAMERA` (مع `android.hardware.camera required="false"`).

### الخادم الخارجي (`/backend/package.json`)
| التقنية | الإصدار | الغرض |
| :--- | :--- | :--- |
| Node.js + TypeScript | TS `5.6.3` • tsx `4.19.2` • `@types/node 22.9.0` | بيئة التشغيل والترجمة الصارمة (`tsc`) |
| Express + CORS + dotenv | Express `4.21.1` • CORS `2.8.5` • dotenv `16.4.5` | خادم HTTP/REST API ومعالجة ترويسات الأمان |
| Prisma ORM + PostgreSQL | Prisma `5.22.0` • `@prisma/client 5.22.0` | النماذج (`schema.prisma`)، المعاملات الذرية، 5 هجرات SQL، دقة `DECIMAL(18,x)` |
| التحقق والأمان | Zod `3.23.8` • `jsonwebtoken 9.0.2` • `bcryptjs 2.4.3` | التحقق من الحمولة (Request Validation)، توقيع JWT، تجزئة كلمات المرور |

---

## 3. هيكلة المشروع والملفات الكاملة

```text
/
├── metadata.json / .env.example / .github/workflows/android-apk.yml
├── build.gradle.kts / settings.gradle.kts / gradle.properties / gradle/libs.versions.toml
├── README.md / README_USER.md / README_DEVELOPER.md / SYSTEM_GAPS_AND_SUGGESTIONS.md
├── app/
│   ├── build.gradle.kts / proguard-rules.pro
│   └── src/
│       ├── debug/res/xml/network_security_config.xml      # يسمح بـ HTTP لـ 10.0.2.2 و loopback في Debug
│       ├── main/res/xml/network_security_config.xml       # يمنع HTTP غير المشفر في Release (عدا 127.0.0.1/localhost)
│       ├── main/res/font/{cairo.ttf, jetbrains_mono.ttf}
│       └── main/java/com/example/
│           ├── MainActivity.kt
│           ├── security/
│           │   ├── PasswordHasher.kt                      # PBKDF2WithHmacSHA256 (100k iter) + !LOCKED!
│           │   ├── LocalJwtService.kt                     # JWT HS256 (issuer=almizan-local, jti, tokenVersion)
│           │   ├── EncryptedSessionStore.kt               # AES-256-GCM بمفتاح AndroidKeyStore لحفظ الجلسة وسر JWT
│           │   ├── AuthInterceptor.kt                     # حقن Bearer للتطابق الأصل فقط + قنوات 401/403
│           │   └── AuditSanitizer.kt                      # تعقيم مدخلات سجل المراجعة ضد Log Injection
│           ├── data/local/
│           │   ├── Entities.kt                            # 44 @Entity (Room)
│           │   ├── AccountingDao.kt                       # استعلامات SQL وواجهات الإدراج/المسح بالمعاملات
│           │   ├── AppDatabase.kt                         # almizan_erp.db v6 + MIGRATION_1_2 .. MIGRATION_5_6
│           │   ├── BackupModels.kt                        # FullBackupPayloadV2, SqliteBackupMetadata, BackupManifestSummary
│           │   ├── BackupEncryptionHelper.kt              # تشفير PBKDF2 + AES-256-GCM (almizan_encrypted_backup_v1)
│           │   ├── BackupManager.kt                       # مدير JSON التراثي (albasit_backup_v1 - 27 جدولاً)
│           │   ├── JsonBackupManager.kt                   # مدير JSON الكامل (albasit_backup_v2 - 44 جدولاً + SHA-256 + دمج/استبدال)
│           │   ├── SqliteBackupManager.kt                 # نسخة SQLite الكاملة مع WAL checkpoint + PRAGMA integrity_check
│           │   └── BackupRestoreRepository.kt             # تنسيق التصدير/الاستعادة + نسخة الأمان القبلية + Rollback
│           ├── data/network/
│           │   ├── ApiModels.kt                           # كافة DTOs والطلبات للتقارير الـ 12 والضرائب والمخزون والمحاسبة
│           │   ├── AccountingApiService.kt                # واجهة Retrofit كاملة لكافة نقاط النهاية
│           │   └── AccountingRepository.kt                # DataStore + Retrofit + OkHttp + تفعيل LocalServer + URL Validation
│           ├── data/server/
│           │   ├── LocalAccountingApiServer.kt            # خادم HTTP/1.1 المدمج + المصادقة + RBAC + مسارات المرحلة 1 و2
│           │   ├── LocalInventoryRoutes.kt                # تفريغ مسارات المرحلة 3 (مستودعات، دفعات، تحويلات، جرد، باركود)
│           │   ├── LocalPhase4Routes.kt                   # تفريغ مسارات المرحلة 4 (ضرائب + 11 تقريراً متقدماً)
│           │   ├── AccountingEngine.kt                    # البذر، التسلسل، الفواتير، المردودات، لوحة التحكم، التقرير المالي
│           │   ├── AccountingPhase2Engine.kt              # شجرة الحسابات، القيود اليدوية، الفترات والإقفال، الأرصدة الافتتاحية، أعمار الديون
│           │   ├── AccountingVoucherExpenseEngine.kt      # سندات القبض والصرف والمصاريف وتوزيع السداد وفروق العملة
│           │   ├── InventoryEngine.kt                     # سياسات المخزون، الباركود، الدفعات/الصلاحية (FEFO/FIFO)، تنبيهات الانتهاء
│           │   ├── InventoryControlEngine.kt              # التحويلات المخزنية، التسويات، جلسات الجرد الفعلي، مطابقة 1104
│           │   ├── TaxEngine.kt                           # إدارة tax_configs، التدرج الضريبي، التحقق من عدم التداخل وحماية الافتراضي
│           │   └── ReportingEngine.kt                     # التقارير الـ 11 + المطابقة الضريبية الرباعية + لوحة التحكم
│           ├── ui/
│           │   ├── AppDestinations.kt                     # AppSection (38 قسماً) + PermissionAction (6 عمليات) + Fallback mapping
│           │   ├── AccountingViewModel.kt                 # الحالة المركزية AccountingUiState وتحديث كافة البيانات
│           │   ├── BackupRestoreViewModel.kt              # إدارة حالة النسخ الاحتياطي المشفر والاستعادة
│           │   ├── theme/{Color.kt, Theme.kt, Type.kt}
│           │   ├── components/{FormComponents.kt, BarcodeScannerDialog.kt, CollapsibleSidebar.kt, MasterDetailLayout.kt}
│           │   └── screens/                               # 19 ملف شاشة (تغطي الدخول، الرئيسية، الشركاء، الفواتير، المخزون، المحاسبة، التقارير، الضرائب، الإعدادات، النسخ الاحتياطي)
│           └── util/
│               ├── MoneyMath.kt / InventoryMath.kt / TaxMath.kt  # دوال BigDecimal المالية والمخزنية والضريبية
│               ├── ExportManager.kt                       # PDF RTL متعدد الصفحات + SpreadsheetML (.xls) + CSV BOM
│               ├── PrintHelper.kt                         # توليد HTML الآمن (XSS-escaped) وPrintManager
│               └── CsvHelper.kt                           # قراءة واستيراد ملفات CSV
└── backend/
    ├── prisma/{schema.prisma, seed.ts, migrations/20261201..20261205}
    ├── src/
    │   ├── app.ts / server.ts
    │   ├── docs/openapi.ts
    │   ├── mappers/dtoMappers.ts
    │   ├── middleware/{auth.ts, rbac.ts, rateLimit.ts, idempotency.ts, errorHandler.ts}
    │   ├── routes/{api.ts, phase2Routes.ts, phase3Routes.ts, phase4Routes.ts}
    │   ├── services/{accountingService.ts, accountingPhase2Service.ts, voucherExpenseService.ts, inventoryPhase3Service.ts, taxPhase4Service.ts, reportingPhase4Service.ts}
    │   └── utils/password.ts
    └── tests/phase5Backend.test.ts
```

---

## 4. بنية الواجهات وتدفق الحالة (UI & RBAC Architecture)

### 4.1 التخطيط المتجاوب ودعم RTL (`MainActivity.kt`, `CollapsibleSidebar.kt`)
- يغلف `MainActivity` الشجرة بـ `CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl)`.
- يعتمد التخطيط على `BoxWithConstraints`:
  - **أجهزة لوحية / شاشات عريضة (`maxWidth >= 700.dp`)**: تظهر `CollapsibleSidebar` داخل `Row` مع قابلية الطي (`72.dp` مطوية / `256.dp` موسّعة).
  - **الهواتف (`maxWidth < 700.dp`)**: تختفي القائمة الجانبية تماماً عند إغلاقها، وتنزلق كطبقة علوية عند فتحها، مع دعم `BackHandler` لإغلاقها أو العودة إلى `DASHBOARD`.

### 4.2 قالب العرض والتحرير الموحد (`MasterDetailLayout.kt` & `FormComponents.kt`)
- **`ScreenMode.VIEW`**: شريط بحث وتصفية موحد، وقائمة مرتبة تنازلياً (`ORDER BY id DESC` — أسلوب `FILO`)، مع عرض تفاصيل العنصر داخل `ModalBottomSheet` متكيف الارتفاع وأزرار الإجراءات المشروطة بالصلاحيات.
- **`ScreenMode.NEW` / `ScreenMode.EDIT`**: نموذج الإدخال مع أزرار الحفظ والإلغاء و`BackHandler`.
- **`HandleSelectionDirective`**: يعيد تحديد السجل المضاف أو المعدّل (أو السجل المجاور بعد الحذف) فور إتمام العملية في `AccountingViewModel`.
- **حقول `FormComponents.kt`**: `CompactTextField`, `CompactDateTimeField` (Date/Time Picker), و`SearchableDropdown` للبحث الفوري في القوائم.

### 4.3 منظومة الصلاحيات (`AppDestinations.kt` + `rbac.ts`)
- يحتوي `AppSection` على **38 قسماً** موزعة على 7 مجموعات (`الرئيسية`، `المبيعات`، `المشتريات`، `إدارة المنتجات`، `المحاسبة`، `التقارير`، `الإعدادات`).
- العمليات الست في `PermissionAction`: `VIEW`, `ADD`, `EDIT`, `DELETE`, `POST`, `PRINT`.
- عند تحديث قائمة `AppSection` مستقبلاً دون تعديل سجلات المستخدمين القدامى، توفر الدالة `UserDto.permissionFor(section)` خريطة **وراثة الصلاحية الأبوية (Fallback)** — مثلاً ترث `TAX_MANAGEMENT` و`SETTINGS_BACKUP` من `SETTINGS_GENERAL` إن لم تُضبط صراحةً.
- **ملاحظة:** في الخادم الخارجي (`backend/src/middleware/auth.ts`) تُعرَّف قائمة الأقسام الـ 38 في `ALL_SECTION_ROUTES` وتُقيّم الصلاحيات في `rbac.ts` بنفس القواعد مع عزل الفروع عبر `enforceBranchAccess`.

---

## 5. الأمان وحماية البيانات (Phase 1 & Hardening)

| الجانب | التطبيق المحلي (Android) | الخادم الخارجي (`/backend`) |
| :--- | :--- | :--- |
| **كلمات المرور** | `PasswordHasher.kt`: PBKDF2WithHmacSHA256 بـ `100,000` تكرار + Salt عشوائي 16 بايت + ترقية كلمات المرور التراثية فور أول تسجيل دخول | `utils/password.ts`: `bcryptjs` (work factor 12) + مقارنة زمنية ثابتة (`timingSafeEqual`) للقديم + ترقية تلقائية + حظر كلمات المرور الضعيفة (< 8 أحرف أو الشائعة) |
| **رموز الجلسة (JWT)** | `LocalJwtService.kt`: HMAC-SHA256؛ سر التوقيع 32 بايت يُنشأ ويُحفظ مشفراً عبر Keystore؛ رفض `alg:none`؛ عمر الجلسة الافتراضي 12 ساعة؛ `iss=almizan-local` | `jsonwebtoken`: HS256؛ `JWT_SECRET` إلزامي وقوي في `NODE_ENV=production`؛ `iss=almizan-erp-api`, `aud=almizan-erp-mobile`؛ عمر الجلسة 12 ساعة |
| **إبطال الجلسات** | جدول `revoked_tokens` (بحسب `jti`) + حقل `tokenVersion` في `users` (يرتفع عند تغيير كلمة المرور أو الصلاحيات) | جدول `RevokedToken` + عمود `User.tokenVersion` |
| **حفظ الجلسة بالعميل** | `EncryptedSessionStore.kt`: يخزن `PersistedAuthSession` مشفراً بـ `AES/GCM/NoPadding` بمفتاح `AndroidKeyStore` (`albasit_session_master_key_v1`) داخل `SharedPreferences` (`almizan_secure_session`) | — |
| **عزل الأصل (Origin Pinning)** | `AuthInterceptor.kt`: يرفق ترويسة `Authorization: Bearer` **فقط** عندما يطابق scheme/host/port الرابط الموثوق النشط، ويطلق `sessionExpiredFlow` (401) و`forbiddenFlow` (403) | ترويسات أمان HTTP (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`) + CORS allowlist (`CORS_ORIGINS`) |
| **معدل الطلبات ومنع التكرار** | تعطيل `retryOnConnectionFailure(false)` في `OkHttpClient` | `rateLimit.ts` (تسجيل الدخول، تغيير كلمة المرور، الطلبات العامة → `429 Retry-After`) + `idempotency.ts` (`Idempotency-Key` عبر جدول `IdempotencyRecord`) |
| **تعقيم المراجعة وXSS** | `AuditSanitizer.kt` يمنع حقن السطور `\r\n`؛ `PrintHelper.escapeHtml` يعقم مخرجات HTML | `escapeCsvCell` و`escapeXml` في `phase4Routes.ts`، ومعرّفات SQL وZod لمنع تسرب أي Stack Trace |

---

## 6. طبقة قاعدة البيانات والتخزين المحلي (Room v6 & PostgreSQL)

### 6.1 قاعدة بيانات Room (`almizan_erp.db` — الإصدار 6 — 44 جدولاً)
يُدار المخطط في `Entities.kt` و`AppDatabase.kt` عبر مسار ترقية تراكمي غير تدميري (`MIGRATION_1_2` → `MIGRATION_5_6`):
1. **`CORE_V1_TABLE_NAMES` (27 جدولاً)**: `branches`, `warehouses`, `categories`, `units`, `currencies`, `users`, `products`, `product_stock`, `product_units`, `customers`, `suppliers`, `invoice_sales`, `invoice_sales_items`, `sales_returns`, `sales_return_items`, `invoice_purchases`, `invoice_purchase_items`, `purchase_returns`, `purchase_return_items`, `stock_movements`, `inventory_adjustments`, `inventory_adjustment_items`, `accounts`, `journal_entries`, `journal_lines`, `audit_logs`, `sequences`.
2. **ترقية الأمان (`MIGRATION_1_2` و`MIGRATION_2_3`)**: إضافة `permissionsJson` و`tokenVersion` في `users`، وإنشاء جدول `revoked_tokens`.
3. **`PHASE2_TABLE_NAMES` (9 جداول، `MIGRATION_3_4`)**: `fiscal_years`, `financial_periods`, `receipt_vouchers`, `receipt_voucher_allocations`, `payment_vouchers`, `payment_voucher_allocations`, `expenses`, `opening_balance_batches`, `opening_balance_lines` + أعمدة العملة وسعر الصرف `exchangeRate`/`baseNetAmount`/`paidAmount`/`financialPeriodId` في الفواتير والمردودات والقيود.
4. **`PHASE3_TABLE_NAMES` (6 جداول، `MIGRATION_4_5`)**: `inventory_policies`, `warehouse_transfers`, `warehouse_transfer_items`, `product_batches`, `stock_count_sessions`, `stock_count_items` + أعمدة `unitPrecision`, `trackBatch`, `trackExpiry`, `allowNegativeStock`, `minStockLevel` في `products` و`avgCostBase` في `product_stock` وبيانات التشغيلة في بنود الفواتير والحركات.
5. **`PHASE4_TABLE_NAMES` (جدول `tax_configs`، `MIGRATION_5_6`)**: جدول `tax_configs` (مع بذور `VAT15`, `ZERO`, `EXEMPT`) + حقول الإعفاء الضريبي في الشركاء والمنتجات + أعمدة اللقطات الضريبية التاريخية في رؤوس وسطور الفواتير والمردودات والمصاريف + 5 فهارس للتقارير.

### 6.2 قاعدة بيانات PostgreSQL عبر Prisma (`/backend/prisma/schema.prisma`)
- تتطابق الجداول الـ 45 في Prisma مع جداول Room الـ 44 مضافاً إليها جدول `IdempotencyRecord` لمنع تكرار العمليات في الخادم الخارجي.
- تطبق الهجرات الخمس في `backend/prisma/migrations/`:
  1. `20261201000000_phase1_security`
  2. `20261202000000_phase2_accounting`
  3. `20261203000000_phase3_inventory`
  4. `20261204000000_phase4_reporting_tax`
  5. `20261205000000_phase5_external_backend` (ترقية أنواع `Float` المالية والكميات إلى `DECIMAL(18,2/4/6)` وإضافة `IdempotencyRecord` و10 فهارس أداء).

---

## 7. آلية النسخ الاحتياطي والاستعادة الإنتاجية

تتوافر في التطبيق منظومتا نسخ احتياطي:
1. **المنظومة الإنتاجية الموصى بها (`BackupRestoreScreen` + `BackupRestoreRepository` + `BackupRestoreViewModel`)**:
   - **نسخة SQLite المدمجة (`SqliteBackupManager.kt`)**: تنفذ `PRAGMA wal_checkpoint(TRUNCATE)` قبل النسخ، وتصدّر ملف SQLite داخل حاوية محققة (`SqliteBackupMetadata` + `appVersion` + `schemaVersion = 6` + `sha256` + التحقق عبر `PRAGMA integrity_check`).
   - **نسخة JSON الشاملة (`JsonBackupManager.kt`)**: تصدّر **جميع الـ 44 جدولاً** (`FullBackupPayloadV2`, `albasit_backup_v2`) مع بصمة `SHA-256` وخيار استبعاد بيانات اعتماد المستخدمين الحساسة (`excludePasswords`: تُستبدل بـ `!LOCKED!` مع الحفاظ على هاش المستخدمين الموجودين عند التطابق، أو إعادة استخدام الهاش عند الاستعادة الكاملة).
   - **أوضاع الاستعادة (`BackupRestoreMode`)**:
     - `FULL_RESTORE`: استبدال شامل مع إنشاء نسخة أمان تلقائية (`pre_restore_safety`) والتراجع الفوري (`Rollback`) إن فشل التحقق أو الإدراج.
     - `MERGE`: دمج آمن دون مسح السجلات القائمة (يتجاوز المكرر أو يعيّن معرّفات جديدة بحسب القواعد).
   - **التشفير الاختياري (`BackupEncryptionHelper.kt`)**: تنسيق `almizan_encrypted_backup_v1` باستخدام `PBKDF2WithHmacSHA256` (100,000 تكرار، Salt 16 بايت) + `AES/GCM/NoPadding` (مفتاح 256-بت، IV 12 بايت، Tag 128-بت).
2. **المدير التراثي (`BackupManager.kt` عبر `GeneralSettingsScreen`)**: يصدّر/يستعيد 27 جدولاً فقط بصيغة `albasit_backup_v1` JSON (تُوصى إزالته أو توحيده مع `BackupRestoreRepository` كما هو مفصل في `SYSTEM_GAPS_AND_SUGGESTIONS.md`).

---

## 8. آلية ربط الواجهات بالباك اند (Dual-Backend Isolation)

يدير `AccountingRepository.kt` التبديل والعزل بين الوضعين عبر `DataStore` (`almizan_settings`):
- **الوضع المحلي (`apiMode = "local"`)**: يبدأ `LocalAccountingApiServer` في الخلفية عبر `ServerSocket(18080, 50, 127.0.0.1)` (ومنفذ تلقائي `0` إن كان `18080` مشغولاً)، ويزرع البيانات الافتراضية عبر `AccountingEngine.ensureSeeded()`.
- **الوضع الخارجي (`apiMode = "external"`)**: يتحقق `validateAndNormalizeExternalUrl()` من:
  - فرض `https://` في الإصدارات (`Release`) لأي عنوان غير `127.0.0.1` / `localhost` (مدعوماً بـ `network_security_config.xml`).
  - السماح بـ `http://10.0.2.2` في `BuildConfig.DEBUG` فقط لمحاكي أندرويد.
- **عزل الجلسات والنسخ الاحتياطي**:
  - استدعاء `setApiConfig(...)` يمسح فوراً التوكن من الذاكرة ومن `EncryptedSessionStore` ويمنع استخدام أي جلسة بين الوضعين.
  - استدعاء `exportBackup` / `restoreBackup` يُمنع في وضع `external` لحماية قاعدة PostgreSQL على الخادم.

---

## 9. مرجع نقاط النهاية (REST API Endpoints)

المسار الأساسي: `<BASE_URL>/api/v1/` (محلياً `http://127.0.0.1:<port>/api/v1/`).

### 9.1 الصحة والتوثيق والمصادقة
| Method | Endpoint | الوصف | ملاحظات |
| :--- | :--- | :--- | :--- |
| `GET` | `/health` (و `/api/v1/health`) | فحص جاهزية الخادم وقاعدة البيانات | عام بدون توكن (`200` / `503` في الخارجي) |
| `GET` | `/docs.json`, `/docs` | مواصفة OpenAPI 3.0.3 وعارض HTML | متوفر في `/backend` فقط |
| `POST` | `/auth/login` | تسجيل الدخول | يعيد `LoginResponse(token, user, expiresAt)` |
| `POST` | `/auth/logout` | تسجيل الخروج وإبطال `jti` الحالي | يضيف `jti` إلى `revoked_tokens` |
| `POST` | `/auth/refresh` | تدوير التوكن قبل انتهائه | يبطل `jti` القديم ويصدر توكناً جديداً |
| `POST` | `/auth/change-password` | تغيير كلمة المرور للمستخدم الحالي | يرفع `tokenVersion` ويبطل كل الجلسات السابقة |
| `GET` | `/auth/me` | جلب ملف المستخدم وصلاحياته الحية | يتطلب Bearer Token |
| `GET` | `/sequences/next` | جلب الأرقام التسلسلية التالية (`NextNumbersDto`) | لكافة الفواتير والكيانات |
| `GET` | `/dashboard/summary` | إحصائيات ومخططات لوحة التحكم والتنبيهات | يقبل `fromDate`, `toDate`, `branchId`, `warehouseId` |
| `GET` | `/audit-logs` | سجل المراجعة (آخر 100 عملية) | مقيد بصلاحية المستخدمين/الإعدادات |

### 9.2 البيانات الأساسية والعملاء والموردون والمستخدمون
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET, POST, PUT, DELETE` | `/branches`, `/branches/{id}` | إدارة الفروع |
| `GET, POST, PUT, DELETE` | `/warehouses`, `/warehouses/{id}` | إدارة المستودعات وربطها بالفروع (مع فحص فرادة الكود) |
| `GET` | `/warehouses/{id}/details` | تفاصيل رصيد المستودع وأصنافه وآخر حركاته |
| `GET, POST, PUT, DELETE` | `/categories`, `/categories/{id}` | تصنيفات المنتجات |
| `GET, POST, PUT, DELETE` | `/units`, `/units/{id}` | وحدات القياس |
| `GET, POST, PUT, DELETE` | `/currencies`, `/currencies/{id}` | العملات وأسعار التحويل (العملة الأساسية غير قابلة للحذف) |
| `GET, POST, PUT, DELETE` | `/users`, `/users/{id}` | المستخدمون والصلاحيات (`permissions`)؛ التحديث يرفع `tokenVersion` |
| `GET, POST, PUT, DELETE` | `/customers`, `/customers/{id}` | العملاء (مع `isTaxExempt`, `taxExemptionReason`) |
| `POST` | `/customers/import` | استيراد دفعة عملاء من CSV |
| `GET` | `/customers/{id}/statement` | سطور القيود المرتبطة بالعميل (`List<JournalLineDto>`) |
| `GET, POST, PUT, DELETE` | `/suppliers`, `/suppliers/{id}` | الموردون (مع `isTaxExempt`, `taxExemptionReason`) |
| `POST` | `/suppliers/import` | استيراد دفعة موردين من CSV |
| `GET` | `/suppliers/{id}/statement` | سطور القيود المرتبطة بالمورد (`List<JournalLineDto>`) |

### 9.3 المنتجات والفواتير والمردودات والمخزون (Phases 1 & 3)
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET, POST, PUT, DELETE` | `/products`, `/products/{id}` | إدارة المنتجات والوحدات والتتبع (`trackBatch`, `trackExpiry`, `unitPrecision`, `taxConfigId`, `isTaxExempt`) |
| `GET` | `/products/barcode/{code}` | بحث فوري بالباركود مع الرصيد والوحدات |
| `GET` | `/products/{id}/stock-details` | تفاصيل رصيد الصنف عبر المستودعات والدفعات والحركات |
| `POST` | `/products/import` | استيراد دفعة منتجات |
| `GET, POST, PUT, DELETE` + `POST .../post` | `/sales-invoices`, `/sales-invoices/{id}/post` | فواتير المبيعات (مسودة ← ترحيل) |
| `GET, POST, DELETE` + `POST .../post` | `/sales-returns`, `/sales-returns/{id}/post` | مردودات المبيعات (مسودة ← ترحيل) |
| `GET, POST, PUT, DELETE` + `POST .../post` | `/purchase-invoices`, `/purchase-invoices/{id}/post` | فواتير المشتريات (مسودة ← ترحيل) |
| `GET, POST, DELETE` + `POST .../post` | `/purchase-returns`, `/purchase-returns/{id}/post` | مردودات المشتريات (مسودة ← ترحيل) |
| `GET, PUT` | `/inventory/policy` | سياسات المخزون (`WAC`, `FEFO`/`FIFO`, `allowNegativeStock`, `expiryWarningDays`, `blockExpiredIssue`, `enforceBatchOnTracked`) |
| `GET, POST, PUT, DELETE` + `/post`, `/reverse` | `/warehouse-transfers`, `/warehouse-transfers/{id}/...` | التحويلات المخزنية بين المستودعات |
| `GET, POST` | `/batches`, `/batches/alerts` | إدارة الدفعات/التشغيلات وتنبيهات الصلاحية |
| `GET` | `/stock-movements` | دفتر الحركات المخزنية مع التصفية |
| `GET, POST, PUT, DELETE` + `/post`, `/reverse` | `/inventory-adjustments`, `/inventory-adjustments/{id}/...` | التسويات المخزنية المتحكم بها (`INVENTORY` ↔ `ADJUSTMENT`) |
| `GET, POST` + `PUT .../items`, `POST .../scan`, `.../refresh-snapshot`, `.../post`, `.../cancel` | `/stock-counts`, `/stock-counts/{id}/...` | جلسات الجرد الفعلي ولقطة النظام وكشف الحركات المتعارضة |
| `GET` | `/inventory/reconciliation` (و `/inventory/valuation`) | تقرير التقييم ومطابقة رصيد المخزون `1104` |

### 9.4 المحاسبة المتقدمة والفترات المالية (Phase 2)
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET, POST, PUT, DELETE` + `POST .../toggle-active` | `/accounts`, `/accounts/{id}` | شجرة الحسابات الهرمية والأرصدة |
| `GET` | `/accounts/{id}/ledger` | دفتر الأستاذ السريع للحساب (`from`, `to`) |
| `GET, POST, PUT, DELETE` + `POST .../post`, `/reverse` | `/journal-entries`, `/journal-entries/{id}/...` | القيود المحاسبية اليدوية والمتوازنة |
| `GET, POST, PUT, DELETE` + `POST .../post`, `/reverse` | `/receipt-vouchers`, `/receipt-vouchers/{id}/...` | سندات قبض العملاء وتخصيص الفواتير وفروق العملة |
| `GET, POST, PUT, DELETE` + `POST .../post`, `/reverse` | `/payment-vouchers`, `/payment-vouchers/{id}/...` | سندات الصرف (`SUPPLIER`, `EXPENSE`, `OTHER`) |
| `GET, POST, PUT, DELETE` + `POST .../post`, `/reverse` | `/expenses`, `/expenses/{id}/...` | المصاريف (`PAID` / `UNPAID`) والضريبة المرتبطة |
| `GET, POST, PUT, DELETE` + `POST .../post`, `/reverse` | `/opening-balances`, `/opening-balances/{id}/...` | دفعات الأرصدة الافتتاحية (موازنة تلقائية على `5103`) |
| `GET, POST` + `POST .../close` | `/fiscal-years`, `/fiscal-years/{id}/close` | إنشاء السنوات المالية وإقفالها السنوي في `5102` |
| `GET .../close-preview`, `POST .../close`, `POST .../reopen` | `/financial-periods/{id}/...` | معاينة وإغلاق وإعادة فتح الفترات المالية (مع إلزامية السبب) |
| `GET` | `/reports/aging`, `/reports/cash-bank` | أعمار الديون (`customer` / `supplier`) وملخص النقدية والبنوك |

### 9.5 الضرائب والتقارير المتقدمة والتصدير (Phase 4)
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET, POST, PUT, DELETE` + `POST .../toggle-active` | `/tax-configs`, `/tax-configs/{id}` | إدارة الضرائب متعددة الأنواع والحسابات وفترات السريان |
| `GET` | `/reports/financial` | الملخص المالي العام التأسيسي |
| `GET` | `/reports/trial-balance` | ميزان المراجعة (افتتاحي، حركة، ختامي، تحقق التوازن) |
| `GET` | `/reports/general-ledger` | دفتر الأستاذ العام مع ترقيم الصفحات والرصيد الجاري |
| `GET` | `/reports/profit-loss` | قائمة الدخل مع مقارنة فترتين (`compareFromDate`, `compareToDate`) |
| `GET` | `/reports/balance-sheet` | الميزانية العمومية مع معادلة `الأصول == الخصوم + حقوق الملكية` |
| `GET` | `/reports/cash-flow` | قائمة التدفقات النقدية ومطابقة أرصدة النقدية والبنك |
| `GET` | `/reports/sales`, `/reports/purchases` | تقارير المبيعات والمشتريات التفصيلية والتجميعية |
| `GET` | `/reports/partner-statement` | كشف حساب تفصيلي للعميل أو المورد مع الرصيد الافتتاحي والمتحرك |
| `GET` | `/reports/expenses`, `/reports/inventory` | تقارير المصروفات والمخزون وتنبيهات الصلاحية ونقص الرصيد |
| `GET` | `/reports/tax`, `/reports/tax-reconciliation` | الإقرار الضريبي والمطابقة الضريبية الرباعية |
| `GET` | `/reports/export` *(في `/backend` فقط)* | تصدير مباشر عبر الخادم بصيغ `csv` أو `excel`/`xls` |

---

## 10. منطق العمليات المحاسبية والمخزنية والضريبية والتقارير

- **دقة الحسابات**: تعتمد كافة الحسابات المالية والمخزنية والضريبية على `BigDecimal` في Android (`MoneyMath.kt`, `InventoryMath.kt`, `TaxMath.kt`) و`Prisma.Decimal` في الخادم الخارجي.
- **المتوسط المرجح (`WAC`) والدفعات (`FEFO`/`FIFO`)**:
  - يُحدث `avgCostBase` في `product_stock` عند الشراء أو الاستلام أو التحويل الوارد أو التسوية الموجبة بوزن الكمية الجديدة.
  - عند البيع أو مردود المشتريات أو التحويل الصادر، تُصرف الدفعات حسب `allocationPolicy` (`FEFO` الأقرب انتهاءً أولاً أو `FIFO` الأقدم أولاً) مع منع الدفعات المنتهية (`blockExpiredIssue`) أو المحظورة (`BLOCKED`).
- **التدرج الضريبي (`TaxEngine` / `taxPhase4Service`)**:
  - يُحلّل السطر بالترتيب: **إعفاء الشريك ← إعفاء الصنف ← ضريبة السطر ← ضريبة الصنف ← ضريبة رأس المستند ← الضريبة الافتراضية النشطة ضمن فترة السريان (`effectiveFrom`..`effectiveTo`)**.
  - في الوضع الشامل (`INCLUSIVE`): يتحقق دائماً `taxableAmount + taxAmount == netAmount`.
  - تُحفظ اللقطات في المستندات بحيث لا تتأثر المستندات المرحّلة أو مردوداتها عند تعديل الضريبة لاحقاً.
- **التصدير والطباعة (`ExportManager.kt`, `PrintHelper.kt`)**:
  - PDF عربي RTL متعدد الصفحات عبر `android.graphics.pdf.PdfDocument` و`StaticLayout`.
  - Excel SpreadsheetML (`.xls`) متعدد أوراق العمل.
  - CSV مع `\uFEFF` (UTF-8 BOM) وحماية ضد حقن الصيغ (`=`, `+`, `-`, `@`).

---

## 11. البناء والتشغيل والاختبار وCI

### اختبارات تطبيق الأندرويد (`./gradlew :app:testDebugUnitTest`)
يضم المستودع **11 ملف اختبار** تحت `app/src/test/java/com/example/`:
1. `SecurityPhase1Test.kt` — اختبار PBKDF2، JWT، إبطال `jti` و`tokenVersion`، `AuthInterceptor`، عزل الفروع وRBAC، التشفير `AES-GCM` للنسخ الاحتياطي، `EncryptedSessionStore`، وتعقيم `AuditSanitizer`، وهجرة Room 1→6.
2. `AccountingLogicTest.kt` — اختبار تسلسل Moshi لنموذج `SalesInvoiceDto`.
3. `AccountingPhase2Test.kt` — اختبار `MoneyMath`، شجرة الحسابات، السندات والمصاريف، القيود اليدوية، الأرصدة الافتتاحية، فروق العملة، إقفال الفترات والسنوات المالية.
4. `InventoryPhase3UnitTest.kt` و`InventoryPhase3RobolectricTest.kt` — اختبار `InventoryMath` (WAC/FEFO)، التحويلات المخزنية، جلسات الجرد الفعلي، تعارض اللقطات، التقييم ومطابقة `1104`.
5. `Phase4TaxAndReportingUnitTest.kt` و`Phase4ReportingAndTaxRobolectricTest.kt` — اختبار `TaxMath`، CRUD للضرائب، ثبات اللقطات التاريخية، التقارير الـ 12 والمطابقة الرباعية، `ExportManager`، وعزل الفروع والصلاحيات.
6. `Phase5ExternalIntegrationTest.kt` — اختبار وضع الخادم الخارجي (عبر `com.sun.net.httpserver.HttpServer` محاكى محلياً)، التحقق من HTTPS، فحص `/health` بدون إرسال التوكن، تدوير التوكن عند تغيير كلمة المرور، معالجة `401`/`403`، ومنع النسخ الاحتياطي المحلي في الوضع الخارجي.
7. `BackupRestoreTest.kt` — 12 اختبار Robolectric (`test01`..`test12`) للنسخ الاحتياطي والاستعادة لـ SQLite وJSON والدمج والتشفير والتراجع عند الفشل.
8. `ExampleUnitTest.kt` و`ExampleRobolectricTest.kt` — اختبارات قالبية أساسية (بالإضافة إلى `ExampleInstrumentedTest.kt` في `androidTest`).

### اختبارات الخادم الخارجي (`npm --prefix backend test`)
- يحتوي `backend/tests/phase5Backend.test.ts` على اختبارات التكامل والمنطق باستخدام `tsx --test` ومحاكاة عميل Prisma في الذاكرة (بدون حاجة لاتصال فعلي بـ PostgreSQL أثناء اختبار الوحدة).

### التكامل المستمر (`.github/workflows/android-apk.yml`)
- يُشغّل عند الدفع على فرع `main` أو يدوياً (`workflow_dispatch`) على `ubuntu-latest` مع JDK 17 وAndroid SDK 36.1، ويقوم بإنشاء `debug.keystore` تلقائياً ونسخ `.env.example` إلى `.env` وبناء `./gradlew :app:assembleDebug` ورفع ملف `app-debug.apk` كـ Artifact لمدة 14 يوماً. *(لا يشغل اختبارات `:app:testDebugUnitTest` أو اختبارات `/backend` حالياً.)*
