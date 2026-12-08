# نظام البسيط المحاسبي والمخزني (ERP System Mobile)

نظام محاسبي ومخزني متكامل للأندرويد (**Kotlin + Jetpack Compose + Material 3**) يعمل في وضعين متكاملين:
1. **الوضع المحلي المدمج (`local`)**: خادم REST API مدمج يعمل على الجهاز (`LocalAccountingApiServer` عبر `ServerSocket` على `127.0.0.1:18080`) مع قاعدة بيانات **Room / SQLite** تضم **44 جدولاً** (`almizan_erp.db` - الإصدار `6`).
2. **الوضع الشبكي الخارجي (`external`)**: خادم **Node.js + TypeScript + Express + Prisma ORM + PostgreSQL** (`/backend`) متوافق بالكامل مع نفس عقود REST API (`/api/v1`) مع توثيق **OpenAPI 3.0.3** وفحص الجاهزية وحماية الإنتاج.

> **ملاحظة حول التسمية الداخلية:** اسم التطبيق الظاهر للمستخدم هو **«نظام البسيط المحاسبي والمخزني»** (في `strings.xml` و`metadata.json` والواجهات)، بينما تحتفظ بعض المعرفات التقنية الداخلية باسم النواة الأولى (`com.aistudio.almizan.erpkmx`، `almizan_erp.db`، `almizan_settings`، `AlMizanTheme`، `almizan-accounting-backend`).

---

## فهرس ملفات التوثيق

- **[دليل المطور (`README_DEVELOPER.md`)](./README_DEVELOPER.md)**: المرجع الهندسي الكامل لكل ملف في التطبيق والخادم الخارجي، هيكلية قاعدة البيانات (44 جدول Room و5 هجرات Prisma)، الأمان والصلاحيات، المعادلات المحاسبية والمخزنية والضريبية، آلية النسخ الاحتياطي المشفر، ومرجع كامل لنقاط النهاية (REST API Endpoints).
- **[النواقص والاقتراحات (`SYSTEM_GAPS_AND_SUGGESTIONS.md`)](./SYSTEM_GAPS_AND_SUGGESTIONS.md)**: تقييم فني محدّث يوضح ما تم إنجازه فعلياً في المراحل (1–5)، والفجوات البرمجية والتشغيلية الفعلية المتبقية حالياً مع اقتراحات التحسين ذات الأولوية.
- **[دليل المستخدم (`README_USER.md`)](./README_USER.md)**: شرح شاشات التطبيق والعمليات اليومية للمستخدم النهائي.
- **[توثيق الخادم الخارجي (`backend/README.md`)](./backend/README.md)**: إرشادات نشر وتشغيل `/backend` مع PostgreSQL وReverse Proxy (Caddy/Nginx).

---

## المميزات والوحدات المكتملة عبر المراحل الخمس (Phases 1–5)

### المرحلة 1 — الأمان والمصادقة وعزل الفروع (`Security & RBAC`)
- تجزئة كلمات المرور محلياً بـ **PBKDF2-HMAC-SHA256** (100,000 تكرار، `PasswordHasher.kt`) وعلى الخادم الخارجي بـ **bcryptjs** (مع ترقية تلقائية لكلمات المرور التراثية).
- مصادقة **JWT HS256** (`LocalJwtService.kt` / `jsonwebtoken`) مع معرّف فريد `jti`، جدول `revoked_tokens` لإبطال الجلسات عند الخروج، وعداد `tokenVersion` لإبطال الجلسات السابقة عند تغيير كلمة المرور أو الصلاحيات.
- حفظ الجلسات محلياً عبر `EncryptedSharedPreferences` (`EncryptedSessionStore.kt`) باستخدام AES-256-GCM/SIV ومفاتيح Android Keystore.
- فرض الصلاحيات الدقيقة (**RBAC**) عبر **38 قسماً** (`AppSection`) و6 عمليات (`VIEW`, `ADD`, `EDIT`, `DELETE`, `POST`, `PRINT`) على مستوى الواجهات والخادمين المحلي والخارجي مع عزل الفروع (`branchId`).
- تعقيم سجلات المراجعة (`AuditSanitizer.kt`) ومنع حقن السطور في `audit_logs`، وحماية الخادم الخارجي بـ CORS، ترويسات أمان HTTP، ومحدد المعدل (`rateLimit.ts`)، ومنع تكرار العمليات (`Idempotency-Key`).

### المرحلة 2 — المحاسبة المتقدمة وتعدد العملات والفترات المالية
- **شجرة حسابات هرمية (`accounts`)** قابلة للتوسيع والتعديل والتفعيل مع ربط الحسابات النظامية (`SystemAccountMap`: `1101` الصندوق، `1102` البنك، `1103` العملاء، `1104` المخزون، `2101` الموردين، `2102` مصاريف مستحقة، `3101` المبيعات، `3102` مردود المبيعات، `3201` أرباح فروق عملة، `4101` تكلفة المبيعات، `4102` فروق مردود مشتريات، `4104` فروق تكلفة مردود مبيعات، `4105` تسويات المخزون، `4201` خسائر فروق عملة، `5102` الأرباح المحتجزة، `5103` رصيد افتتاحي، `6101` ضريبة المخرجات، `6102` ضريبة المدخلات).
- **دفتر اليومية والقيود اليدوية (`journal_entries` / `journal_lines`)**: إنشاء/تعديل المسودات، الترحيل المتوازن بـ `BigDecimal`، وعكس القيود المرحّلة.
- **سندات القبض والصرف والمصاريف**:
  - سندات قبض العملاء (`receipt_vouchers`) مع توزيع السداد على الفواتير الآجلة (`receipt_voucher_allocations`) واحتساب أرباح/خسائر فروق العملة المحققة (FX Gain/Loss).
  - سندات الصرف (`payment_vouchers`) لأنواع `SUPPLIER` و`EXPENSE` و`OTHER` مع ربطها بالمصاريف المستحقة غير المدفوعة.
  - المصاريف التشغيلية (`expenses`) بالنمط المدفوع (`PAID`) أو المستحق (`UNPAID`) مع دعم الضريبة الشاملة وغير الشاملة.
- **الأرصدة الافتتاحية (`opening_balance_batches`)** للحسابات والعملاء والموردين مع قيد موازنة تلقائي على `5103`.
- **السنوات والفترات المالية (`fiscal_years` / `financial_periods`)**: إنشاء سنة مالية بفترات شهرية أو ربع سنوية، معاينة الإغلاق، إغلاق وإعادة فتح الفترات مع تسجيل السبب، وإقفال السنة المالية تلقائياً إلى الأرباح المحتجزة (`5102`).
- تقارير **أعمار الديون (`Aging`)** و**ملخص النقدية والبنوك (`Cash & Bank`)**.

### المرحلة 3 — الرقابة المخزنية، الدفعات، التحويلات والجرد الفعلي
- **سياسات المخزون (`inventory_policies`)**: التحكم في السماح/منع المخزون السالب، سياسة الصرف (`FEFO` / `FIFO`)، أيام التنبيه قبل انتهاء الصلاحية، منع صرف الدفعات المنتهية أو المحظورة، وإلزامية التشغيلة للأصناف المتتبعة.
- **التقييم بالمتوسط المرجح (`WAC`)** لكل `(productId, warehouseId)` بدقة `BigDecimal` (`InventoryMath.kt`).
- **تتبع الدفعات والصلاحية (`product_batches`)**: تتبع التواريخ والكميات المتبقية وتصنيفها (`ACTIVE` / `EXPIRING_SOON` / `EXPIRED` / `DEPLETED` / `BLOCKED`).
- **التحويلات المخزنية (`warehouse_transfers`)**: مسودة ← ترحيل ← عكس ذري بين المستودعات مع الحفاظ على التكلفة والدفعة بدون قيود أرباح/خسائر وهمية.
- **جلسات الجرد الفعلي والتسويات (`stock_count_sessions`, `inventory_adjustments`)**: لقطة رصيد النظام مع `lastMovementIdAtSnapshot` لكشف الحركات المتعارضة أثناء الجرد، مسح الباركود بالكاميرا (CameraX + ML Kit) أو يدوياً، تحديث اللقطة، والترحيل لتوليد تسوية مخزنية وقيد محاسبي تلقائي.
- **تقرير التقييم ومطابقة الأستاذ العام** (`/inventory/reconciliation`) مقارنةً بحساب `1104`.

### المرحلة 4 — الضرائب القابلة للتكوين والتقارير الشاملة والتصدير
- **إدارة الضرائب (`tax_configs`)**: ضرائب متعددة (`VAT`, `SALES`, `WITHHOLDING`, `ZERO_RATED`, `EXEMPT`)، غير شامل (`EXCLUSIVE`) وشامل (`INCLUSIVE`)، فترات سريان (`effectiveFrom` / `effectiveTo`)، حسابات ضريبية مخصصة للمبيعات والمشتريات، وإعفاء على مستوى العميل/المورد أو الصنف.
- **ثبات اللقطة التاريخية (`Tax Snapshot Immutability`)**: حفظ تفاصيل الضريبة في رؤوس وسطور الفواتير والمرتجعات والمصاريف وقت الترحيل مع احتساب المردودات نسبياً وفق لقطة الفاتورة الأصلية.
- **منظومة التقارير المتقدمة (`11` تقريراً متخصصاً + ملخص لوحة التحكم + المطابقة الضريبية الرباعية)**:
  - التقارير المالية: ميزان المراجعة، الأستاذ العام (مع ترقيم الصفحات)، قائمة الدخل (مع مقارنة فترتين)، الميزانية العمومية، التدفقات النقدية.
  - التقارير التشغيلية: المبيعات، المشتريات، كشف حساب العميل/المورد، المصروفات، المخزون.
  - التقارير الضريبية: الإقرار الضريبي التفصيلي، والمطابقة الضريبية الرباعية (`tax-reconciliation`).
- **محرك التصدير والطباعة (`ExportManager.kt` & `PrintHelper.kt`)**: PDF عربي RTL متعدد الصفحات (`PdfDocument`)، Excel SpreadsheetML (`.xls`) متعدد الأوراق، CSV بترميز UTF-8 BOM مع حماية ضد حقن الصيغ، والطباعة عبر `PrintManager`.

### المرحلة 5 — التكامل الخارجي والنسخ الاحتياطي الإنتاجي
- **تبديل وضع الخادم من شاشة الدخول أو الإعدادات** مع التحقق من `HTTPS` خارج بيئة التطوير، فحص `/api/v1/health`، تدوير الجلسات (`/auth/refresh`) وتغيير كلمة المرور (`/auth/change-password`)، وعزل الجلسات والنسخ الاحتياطي بين الوضعين.
- **نسخ احتياطي واستعادة متكاملة (`BackupRestoreScreen` / `BackupRestoreRepository`)**:
  - وضع **SQLite المدمج** (للاستعادة السريعة والكاملة مع `WAL checkpoint` وتنظيف ملفات `-wal`/`-shm` والتحقق من سلامة الجداول عبر `PRAGMA integrity_check`).
  - وضع **JSON المرجعي** (يصدر الـ **44 جدولاً** كاملة مع التجزئة `SHA-256` وخيار إزالة كلمات المرور الحساسة).
  - **تشفير اختياري AES-256-GCM** (`BackupEncryptionHelper.kt`) بمشتق مفتاح PBKDF2-HMAC-SHA256.
  - **أوضاع الاستعادة**: استعادة كاملة (`FULL_RESTORE`) أو دمج آمن (`MERGE`) مع أخذ نسخة أمان تلقائية (`pre_restore_safety`) والتراجع الفوري (`rollback`) عند أي فشل.

---

## التقنيات والإصدارات المستخدمة

| المكون | التقنيات والإصدارات |
| :--- | :--- |
| **تطبيق الأندرويد** | Kotlin `2.4.21` • AGP `9.1.1` • KSP `2.3.5` • `minSdk 24` • `compileSdk 36.1` • `targetSdk 36` • Java 11 |
| **واجهة المستخدم** | Jetpack Compose BOM `2024.09.00` • Material 3 • Navigation Compose `2.8.9` • Lifecycle `2.8.7` |
| **التخزين المحلي** | Room `2.7.0` (`44` جدولاً، إصدار `6`) • DataStore Preferences `1.1.7` |
| **الشبكة والماسح** | Retrofit `2.12.0` • OkHttp `4.10.0` • Moshi `1.15.2` • Coroutines `1.10.2` • CameraX `1.5.0` • ML Kit Barcode `17.3.0` |
| **الخادم المحلي المدمج** | `LocalAccountingApiServer` (`ServerSocket` HTTP/1.1 على `127.0.0.1:18080`) |
| **الخادم الخارجي (`/backend`)** | Node.js • TypeScript `5.6.3` • Express `4.21.1` • Prisma ORM `5.22.0` • PostgreSQL • Zod `3.23.8` • `jsonwebtoken 9.0.2` • `bcryptjs 2.4.3` |
| **الاختبارات** | JUnit `4.13.2` • Robolectric `4.16.1` • Coroutines Test `1.10.2` • Node/tsx Test Runner (`backend/tests`) |

---

## هيكلة المستودع

```text
/
├── README.md                              # النظرة العامة (هذا الملف)
├── README_DEVELOPER.md                    # الدليل الهندسي الكامل للمطورين
├── README_USER.md                         # دليل المستخدم النهائي
├── SYSTEM_GAPS_AND_SUGGESTIONS.md         # مراجعة النواقص الفعلية واقتراحات التحسين
├── metadata.json                          # بيانات تعريف التطبيق لمنصة AI Studio
├── .env.example                           # قوالب متغيرات البيئة (CORS_ORIGINS, DATABASE_URL, JWT_SECRET)
├── build.gradle.kts / settings.gradle.kts # تهيئة Gradle الجذرية
├── gradle/libs.versions.toml              # كتالوج التبعيات والإصدارات
├── .github/workflows/android-apk.yml      # سير عمل GitHub Actions لبناء Debug APK
├── app/
│   ├── build.gradle.kts                   # إعدادات التطبيق، التوقيع، SDK، والتبعيات
│   ├── proguard-rules.pro                 # قواعد ProGuard
│   └── src/
│       ├── main/AndroidManifest.xml       # أذونات INTERNET, ACCESS_NETWORK_STATE, CAMERA
│       ├── main/res/                      # الموارد، الخطوط (cairo, jetbrains_mono)، شبكة debug/release، النصوص
│       ├── main/java/com/example/
│       │   ├── MainActivity.kt            # نقطة الدخول، الثيم المتكيف، التوجيه، القائمة الجانبية
│       │   ├── security/                  # PasswordHasher, LocalJwtService, EncryptedSessionStore, AuthInterceptor, AuditSanitizer
│       │   ├── data/local/                # Entities (44), AppDatabase (v6), AccountingDao, BackupManager, SqliteBackupManager, JsonBackupManager, BackupEncryptionHelper, BackupRestoreRepository, BackupModels
│       │   ├── data/network/              # ApiModels, AccountingApiService, AccountingRepository
│       │   ├── data/server/               # LocalAccountingApiServer, LocalInventoryRoutes, LocalPhase4Routes, AccountingEngine, AccountingPhase2Engine, AccountingVoucherExpenseEngine, InventoryEngine, InventoryControlEngine, TaxEngine, ReportingEngine
│       │   ├── ui/                        # AppDestinations (38), AccountingViewModel, BackupRestoreViewModel, components/ (4), theme/ (3), screens/ (19)
│       │   └── util/                      # MoneyMath, InventoryMath, TaxMath, ExportManager, PrintHelper, CsvHelper
│       ├── test/java/com/example/         # 11 ملف اختبارات وحدة وRobolectric
│       └── androidTest/java/com/example/  # ExampleInstrumentedTest.kt
└── backend/
    ├── README.md                          # توثيق النشر والتشغيل للخادم الخارجي
    ├── package.json / tsconfig.json       # حزم وإعدادات TypeScript
    ├── prisma/
    │   ├── schema.prisma                  # مخطط PostgreSQL الكامل
    │   ├── seed.ts                        # بذور التأسيس الأولية المتكررة بأمان (Idempotent)
    │   └── migrations/                    # 5 هجرات SQL غير تدميرية (Phase 1 -> Phase 5)
    ├── src/
    │   ├── app.ts / server.ts             # تطبيق Express وتهيئة الأمان وOpenAPI
    │   ├── docs/openapi.ts                # مواصفة OpenAPI 3.0.3 وصفحة /api/v1/docs
    │   ├── middleware/                    # auth, rbac, rateLimit, idempotency, errorHandler
    │   ├── validation/schemas.ts          # مخططات Zod للتحقق من جميع المدخلات
    │   ├── mappers/dtoMappers.ts          # محولات نماذج Prisma إلى DTOs مطابقة لتطبيق الأندرويد
    │   ├── routes/                        # api.ts, phase2Routes.ts, phase3Routes.ts, phase4Routes.ts
    │   ├── services/                      # accountingService, accountingPhase2Service, voucherExpenseService, inventoryPhase3Service, taxPhase4Service, reportingPhase4Service
    │   └── utils/password.ts              # تجزئة bcryptjs والتحقق الزمني الثابت
    └── tests/phase5Backend.test.ts        # اختبارات تكاملية ومنطقية للخادم الخارجي (بمحاكاة Prisma في الذاكرة)
```

---

## التشغيل السريع والاختبار

### 1) تطبيق الأندرويد
```bash
# تجهيز ملف البيئة عند البناء الأول
cp .env.example .env

# بناء APK التجريبي
./gradlew :app:assembleDebug

# تشغيل جميع اختبارات الوحدة وRobolectric (11 ملف اختبار)
./gradlew :app:testDebugUnitTest
```

### 2) الخادم الخارجي (`/backend`)
```bash
# تهيئة المتغيرات (DATABASE_URL, JWT_SECRET, CORS_ORIGINS)
cp .env.example backend/.env

npm --prefix backend install
npm --prefix backend run prisma:generate
npx --prefix backend prisma migrate deploy --schema=backend/prisma/schema.prisma
npm --prefix backend run prisma:seed
npm --prefix backend run build
npm --prefix backend test
npm --prefix backend start
```
- **رابط المحاكي في Debug APK**: `http://10.0.2.2:3000/api/v1/`
- **توثيق API التفاعلي**: `http://localhost:3000/api/v1/docs` و`http://localhost:3000/api/v1/docs.json`

### بيانات الدخول الافتراضية (Seeded Users)
| الدور | اسم المستخدم | كلمة المرور الافتراضية |
| :--- | :--- | :--- |
| مدير النظام | `admin` | `admin123` |
| محاسب | `accountant` | `123456` |

> **تنبيه أمني:** في بيئة الإنتاج، يجب تغيير كلمات المرور الافتراضية فور التثبيت، وضبط `JWT_SECRET` عشوائياً قوياً، وتشغيل `/backend` خلف HTTPS Reverse Proxy.
