# دليل المطور — نظام البسيط المحاسبي والمخزني

يوضح هذا المستند البنية المعمارية والتقنية لتطبيق **نظام البسيط المحاسبي والمخزني** (Android Kotlin + Jetpack Compose)، وتصميم قاعدة البيانات، وآلية ربط الواجهات بالباك اند (المحلي المدمج والخارجي)، ومرجع نقاط النهاية (REST API Endpoints)، وإجراءات البناء والتطوير.

---

## الفهرس
1. [نظرة عامة والمعمارية الهندسية](#1-نظرة-عامة-والمعمارية-الهندسية)
2. [التقنيات والمكتبات المستخدمة (Tech Stack)](#2-التقنيات-والمكتبات-المستخدمة-tech-stack)
3. [هيكلة المشروع والملفات](#3-هيكلة-المشروع-والملفات)
4. [بنية الواجهات وتدفق الحالة (UI Architecture)](#4-بنية-الواجهات-وتدفق-الحالة-ui-architecture)
5. [طبقة قاعدة البيانات والتخزين المحلي](#5-طبقة-قاعدة-البيانات-والتخزين-المحلي)
6. [آلية ربط الواجهات بالباك اند (Dual-Backend Integration)](#6-آلية-ربط-الواجهات-بالباك-اند-dual-backend-integration)
7. [مرجع نقاط النهاية (REST API Endpoints)](#7-مرجع-نقاط-النهاية-rest-api-endpoints)
8. [منطق العمليات المحاسبية والمخزنية](#8-منطق-العمليات-المحاسبية-والمخزنية)
9. [البناء والتشغيل والاختبار](#9-البناء-والتشغيل-والاختبار)

---

## 1. نظرة عامة والمعمارية الهندسية

يتبع التطبيق نمط **MVVM (Model-View-ViewModel)** مع **Repository Pattern** ومصدر حالة وحيد (`Single Source of Truth`) عبر `StateFlow`:

```text
Jetpack Compose UI (Screens & MasterDetailLayout)
        │  Events / Intents
        ▼
AccountingViewModel (AccountingUiState: StateFlow + generalSettings)
        │  Suspend calls / DataStore Flows
        ▼
AccountingRepository (Retrofit + OkHttp + Moshi + DataStore + BackupManager)
        │
        ├──► [Mode = "local"]  http://127.0.0.1:18080/api/v1/
        │       └── LocalAccountingApiServer (Embedded HTTP/1.1 ServerSocket)
        │              └── AccountingEngine ──► AccountingDao ──► Room (SQLite)
        │
        └──► [Mode = "external"] Custom Base URL (e.g. http://10.0.2.2:3000/api/v1/)
                └── /backend (Node.js + Express + Prisma ORM + PostgreSQL)
```

---

## 2. التقنيات والمكتبات المستخدمة (Tech Stack)

### تطبيق الأندرويد (`/app`)
| الطبقة | التقنية / المكتبة | الإصدار | الغرض |
| :--- | :--- | :--- | :--- |
| اللغة وأداة البناء | Kotlin / AGP / KSP | Kotlin `2.4.21` • AGP `9.1.1` • KSP `2.3.5` | لغة التطبيق ومعالجة الشيفرة التوليدية لـ Room وMoshi |
| واجهة المستخدم | Jetpack Compose + Material 3 | Compose BOM `2024.09.00` • Activity Compose `1.10.1` | واجهات تصريحية كاملة، دعم RTL، الوضع الفاتح/الداكن، Material Icons Extended |
| إدارة الحالة | Lifecycle ViewModel & Runtime Compose | `2.8.7` | `AndroidViewModel`, `StateFlow`, `collectAsStateWithLifecycle` |
| قاعدة البيانات المحلية | Room (`room-runtime`, `room-ktx`, `room-compiler`) | `2.7.0` | تخزين علائقي محلي (`almizan_erp.db`) ودعم المعاملات `withTransaction` |
| تفضيلات التطبيق | DataStore Preferences | `1.1.7` | حفظ وضع الـ API ورابط الخادم وإعدادات النظام (`almizan_settings`) |
| الشبكة والتسلسل | Retrofit + OkHttp + Moshi | Retrofit `2.12.0` • OkHttp `4.10.0` • Moshi `1.15.2` | عميل REST API، اعتراض الطلبات، تحويل JSON ↔ Kotlin DTOs |
| البرمجة غير المتزامنة | Kotlin Coroutines | `1.10.2` | تنفيذ استدعاءات الشبكة وقاعدة البيانات والخادم المدمج |
| الاختبارات | JUnit + Robolectric + Coroutines Test | JUnit `4.13.2` • Robolectric `4.16.1` | اختبارات الوحدة المحلية |

- **إعدادات SDK** (في `app/build.gradle.kts`): `minSdk = 24`, `compileSdk = 36`, `targetSdk = 36`, `JavaVersion.VERSION_11`.

### الخادم الخارجي المرافق (`/backend`)
| التقنية | الإصدار | الغرض |
| :--- | :--- | :--- |
| Node.js + TypeScript | TS `5.6.3` • tsx `4.19.2` | بيئة تشغيل TypeScript |
| Express + CORS | Express `4.21.1` | خادم REST API |
| Prisma ORM + PostgreSQL | Prisma `5.22.0` | تعريف المخطط (`prisma/schema.prisma`) والهجرة والاتصال بـ PostgreSQL |
| Zod + JWT + bcryptjs | Zod `3.23.8` • JWT `9.0.2` | التحقق من المدخلات والمصادقة والتشفير |

---

## 3. هيكلة المشروع والملفات

```text
/
├── README.md                                  # الفهرس التعريفي
├── README_USER.md                             # دليل المستخدم الشامل
├── README_DEVELOPER.md                        # دليل المطور (هذا الملف)
├── metadata.json                              # بيانات تعريف المشروع للمنصة
├── gradle/libs.versions.toml                  # كتالوج إصدارات المكتبات
├── app/src/main/
│   ├── AndroidManifest.xml                    # الأذونات (INTERNET) وتهيئة التطبيق
│   ├── res/                                   # الموارد والأيقونة التكيفية والترجمة
│   └── java/com/example/
│       ├── MainActivity.kt                    # نقطة الدخول، Theme، CompositionLocals، التوجيه، الـ Sidebar المتجاوب
│       ├── data/
│       │   ├── local/
│       │   │   ├── Entities.kt                # تعريف 44 جدول Room (@Entity) شاملة الضرائب والمخزون والمحاسبة
│       │   │   ├── AccountingDao.kt           # استعلامات SQL وإدراج الدفعات للنسخ الاحتياطي
│       │   │   ├── AppDatabase.kt             # مثيل Room (version = 6) والترقيات 1->2->3->4->5->6
│       │   │   └── BackupManager.kt / JsonBackupManager.kt / SqliteBackupManager.kt
│       │   ├── network/
│       │   │   ├── ApiModels.kt               # نماذج DTOs شاملة الضرائب والتقارير الـ12 ولوحة التحكم
│       │   │   ├── AccountingApiService.kt    # واجهة Retrofit لكافة الـ Endpoints
│       │   │   └── AccountingRepository.kt    # إدارة DataStore وRetrofit وLocalServer وBackupManager
│       │   └── server/
│       │       ├── LocalAccountingApiServer.kt# خادم HTTP/1.1 محلي مدمج على 127.0.0.1:18080
│       │       ├── LocalInventoryRoutes.kt    # مسارات المخزون والدفعات والتحويلات والجرد والتقييم
│       │       ├── LocalPhase4Routes.kt       # مسارات الضرائب والتقارير الـ12 والمطابقة الرباعية للضريبة
│       │       ├── AccountingEngine.kt        # محرك الأعمال المحاسبي وتكامل الفواتير والمردودات والضرائب
│       │       ├── AccountingPhase2Engine.kt  # شجرة الحسابات والقيود والفترات والأرصدة الافتتاحية
│       │       ├── AccountingVoucherExpenseEngine.kt # سندات القبض والصرف والمصاريف الضريبية
│       │       ├── InventoryEngine.kt         # سياسات المخزون والمستودعات والباركود والدفعات/الصلاحية
│       │       ├── InventoryControlEngine.kt  # التحويلات المخزنية والتسويات وجلسات الجرد والمطابقة
│       │       ├── TaxEngine.kt               # إدارة الضرائب والتدرج الضريبي واللقطات التاريخية
│       │       └── ReportingEngine.kt         # التقارير المالية والتشغيلية والضريبية الـ12 وتحليلات لوحة التحكم
│       ├── ui/
│       │   ├── AppDestinations.kt             # تعريف AppSection وPermissionAction ودوال فحص الصلاحيات
│       │   ├── AccountingViewModel.kt         # الحالة المركزية AccountingUiState وتنفيذ جميع الأوامر
│       │   ├── theme/                         # Color.kt, Type.kt, Theme.kt
│       │   ├── components/
│       │   │   ├── FormComponents.kt          # حقول الإدخال والبحث والتاريخ
│       │   │   ├── BarcodeScannerDialog.kt    # ماسح الباركود بالكاميرا (CameraX + ML Kit) والإدخال اليدوي
│       │   │   ├── CollapsibleSidebar.kt      # القائمة الجانبية القابلة للطي والمفلترة بالصلاحيات
│       │   │   └── MasterDetailLayout.kt      # قالب الشاشات الموحد + BottomSheet + HandleSelectionDirective
│       │   └── screens/
│       │       ├── LoginScreen.kt             # شاشة الدخول
│       │       ├── DashboardScreen.kt         # الرئيسية والرسوم البيانية وتنبيهات الرقابة المخزنية
│       │       ├── PartnersScreens.kt         # العملاء والموردون وكشف الحساب واستيراد CSV
│       │       ├── InvoicesScreens.kt         # فواتير ومردودات المبيعات والمشتريات (مع اختيار الدفعة/الصلاحية للأصناف المتتبعة)
│       │       ├── InventoryScreens.kt        # المنتجات والوحدات والتصنيفات وتفاصيل الأرصدة بالمستودعات
│       │       ├── InventoryCountScreen.kt    # جلسات الجرد الفعلي والتسويات المخزنية المتحكم بها
│       │       ├── WarehouseTransfersScreen.kt# التحويلات بين المستودعات (مسودة/ترحيل/عكس)
│       │       ├── InventoryControlScreens.kt # إدارة الدفعات والصلاحية، سجل الحركات، والتقييم ومطابقة الأستاذ
│       │       ├── AccountingScreens.kt       # الشجرة المحاسبية ودفتر اليومية والسندات والمصاريف
│       │       ├── ReportsScreen.kt           # بوابة التقارير المتقدمة (4 مجموعات: المالية، التشغيلية، الضريبية، المخزنية)
│       │       ├── FinancialReportsTab.kt     # ميزان المراجعة، الأستاذ العام، قائمة الدخل، الميزانية، التدفقات النقدية
│       │       ├── OperationalReportsTab.kt   # تقارير المبيعات والمشتريات وكشوفات الحساب وتقارير المصروفات والمخزون
│       │       ├── TaxReportsTab.kt           # التقرير الضريبي التفصيلي (الإقرار) والمطابقة الضريبية الرباعية
│       │       ├── TaxManagementScreen.kt     # شاشة إدارة إعدادات الضرائب القابلة للتكوين
│       │       ├── SettingsScreen.kt          # المستخدمين، العملات، الفروع، المستودعات (تفاصيل ومخزون المستودع)
│       │       └── GeneralSettingsScreen.kt   # الإعدادات العامة، سياسات المخزون (WAC/FEFO/السالب)، النسخ الاحتياطي
│       └── util/
│           ├── CsvHelper.kt                   # قارئ ومحول ملفات CSV
│           ├── ExportManager.kt               # تصدير PDF عربي RTL متعدد الصفحات وExcel SpreadsheetML وCSV BOM والطباعة
│           ├── InventoryMath.kt               # حسابات BigDecimal للمتوسط المرجح (WAC) وFEFO/FIFO والدقة والتقييم
│           ├── MoneyMath.kt                   # حسابات BigDecimal المالية والضريبية
│           ├── PrintHelper.kt                 # مولد HTML للطباعة عبر Android PrintManager
│           └── TaxMath.kt                   # حسابات BigDecimal للضريبة الشاملة وغير الشاملة والإعفاءات والمقارنة الدورية
└── backend/                                   # خادم Node.js + Express + Prisma المرافق
    ├── prisma/schema.prisma
    ├── prisma/migrations/
    ├── prisma/seed.ts
    └── src/
        ├── server.ts
        ├── routes/ (api.ts, phase2Routes.ts, phase3Routes.ts, phase4Routes.ts)
        └── services/ (accountingService.ts, accountingPhase2Service.ts, voucherExpenseService.ts, inventoryPhase3Service.ts, taxPhase4Service.ts, reportingPhase4Service.ts)
```

---

## 4. بنية الواجهات وتدفق الحالة (UI Architecture)

### 4.1 التخطيط المتجاوب ودعم RTL (`MainActivity.kt` & `CollapsibleSidebar.kt`)
- يتم تغليف التطبيق بـ `CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl)`.
- يعتمد التخطيط على `BoxWithConstraints`:
  - **شاشة عريضة (`maxWidth >= 700.dp`)**: تعرض `CollapsibleSidebar` بشكل دائم داخل `Row` مع قابلية الطي (`72.dp` / `256.dp`).
  - **شاشة الهاتف (`maxWidth < 700.dp`)**: تختفي القائمة الجانبية تماماً عند إغلاقها، وتُعرض كطبقة علوية منزلقة (`AnimatedVisibility` + `slideInHorizontally`) عند النقر على زر القائمة في الشريط العلوي.
- يدعم `MainActivity` زر الرجوع عبر `BackHandler` لإغلاق القائمة الجانبية على الجوال أو العودة إلى `DASHBOARD` (إن كان للمستخدم صلاحية عرضها).

### 4.2 قالب الشاشات الموحد (`MasterDetailLayout.kt`)
تعتمد معظم شاشات CRUD والفواتير على الدالة المعمّمة `MasterDetailScreen<T>`:
- **`ScreenMode.VIEW`**: يعرض قائمة السجلات (`ListSectionPane`) مع شريط البحث والتصفية في صف واحد. النقر على أي عنصر يفتح `ModalBottomSheet` متكيف الارتفاع (`heightIn(max = maxSheetHeight)` و`weight(1f, fill = false)`).
- **`ScreenMode.NEW` / `ScreenMode.EDIT`**: يعرض نموذج الإدخال (`ContentSectionPane`) مع أزرار الحفظ والإلغاء و`BackHandler` للعودة على الجوال.
- **`HandleSelectionDirective` & `SelectionDirective`**: بعد أي عملية `save` أو `post` أو `import` أو `delete`، يبث `AccountingViewModel` توجيهاً لتحديد العنصر الجديد/المعدّل (أو العنصر التالي عند الحذف) في القائمة مع إزالة التصفية إن لزم الأمر.
- **المكونات المتخصصة في `AccountingComponents.kt`**:
  - `CompactTextField`: حقول إدخال مدمجة ومتجاوبة مع الموبايل.
  - `CompactDateTimeField`: منتقي تاريخ (`DatePickerDialog`) ووقت (`TimePickerDialog`) متكامل بدلاً من الإدخال النصي.
  - `SearchableDropdown`: حقل اختيار يفتح حواراً يحتوي على مربع بحث فوري (مستخدم للعملاء والموردين والمنتجات).

### 4.3 نظام الصلاحيات (`AppDestinations.kt`)
- تُعرّف الواجهات في `enum class AppSection`، والعمليات في `enum class PermissionAction` (`VIEW`, `ADD`, `EDIT`, `DELETE`, `POST`, `PRINT`).
- تحدد الدالة `AppSection.supportedActions()` العمليات المسموح بتكوينها لكل شاشة.
- تُمرر بيانات المستخدم الحالي والشاشة النشطة عبر `LocalCurrentUser` و`LocalActiveSection`، ويتم فرض الصلاحيات في خمسة مواضع:
  1. **`CollapsibleSidebar`**: تصفية `AppSection.entries` حسب `user.canView(section)` وإخفاء المجموعات الفارغة.
  2. **`MainActivity`**: إعادة توجيه المستخدم عند تسجيل الدخول أو تحديث الصلاحيات إلى أول واجهة متاحة إن مُنع عرض الشاشة الحالية، وعرض رسالة قفل إذا لم يملك أي صلاحية عرض.
  3. **`MasterDetailLayout`**: إخفاء أزرار `جديد` / `استيراد` (`canAdd`)، و`تعديل` (`canEdit`)، و`ترحيل` (`canPost`)، و`طباعة` (`canPrint`)، و`حذف` (`canDelete`).
  4. **`DashboardScreen` و`ReportsScreen`**: تصفية أزرار الوصول السريع وحجب زر `طباعة PDF` عند غياب الصلاحية.
  5. **`GeneralSettingsScreen`**: تعطيل الحقول وإخفاء أزرار الحفظ والنسخ الاحتياطي والاتصال عند غياب `PermissionAction.EDIT`.

---

## 5. طبقة قاعدة البيانات والتخزين المحلي

### 5.1 Room Database (`AppDatabase.kt`, `Entities.kt`, `AccountingDao.kt`)
- اسم القاعدة: `almizan_erp.db`، الإصدار الحالي: `version = 6`.
- مسار الترقيات الكامل دون حذف البيانات: `MIGRATION_1_2` → `MIGRATION_2_3` → `MIGRATION_3_4` → `MIGRATION_4_5` → `MIGRATION_5_6`.
- تضيف `MIGRATION_5_6` جدول `tax_configs` (وبذور `VAT15` / `ZERO` / `EXEMPT` المرتبطة بحسابي `6101` و`6102`)، وإعدادات الإعفاء والربط الضريبي في `products` و`customers` و`suppliers`، وأعمدة اللقطات الضريبية التاريخية في رؤوس وسطور الفواتير والمردودات والمصروفات دون المساس بالأرقام المرحّلة سابقاً، مع 5 فهارس لتحسين أداء التقارير.
- جميع استعلامات القوائم الرئيسية مرتبة تنازلياً (`ORDER BY id DESC`) لتحقيق ترتيب المكدس `FILO`.
- تتألف القاعدة من **44 جدولاً** (27 أساسياً + 2 أمان/جلسات + 9 المرحلة الثانية محاسبة + 6 المرحلة الثالثة مخزون + `tax_configs` للمرحلة الرابعة).

### 5.2 DataStore Preferences (`AccountingRepository.kt`)
تُخزَّن تفضيلات التطبيق في ملف DataStore باسم `almizan_settings`:
- إعدادات الاتصال: `api_mode` (`"local"` / `"external"`), `external_api_url`.
- الإعدادات العامة (`AppGeneralSettings`): `company_name`, `company_tax_number`, `company_phone`, `company_address`, `theme_mode` (`"system"` / `"light"` / `"dark"`), `default_branch_id`, `default_warehouse_id`, `default_currency_id`, `last_backup_at`.

### 5.3 آلية النسخ الاحتياطي والاستعادة (`BackupManager.kt`)
- تستخدم **Android Storage Access Framework (SAF)** عبر `ActivityResultContracts.CreateDocument` و`OpenDocument` بدون الحاجة لأذونات تخزين خطرة.
- **التصدير (`exportToUri`)**: يقرأ داخل `db.withTransaction` كافة الجداول الـ 27 مع `AppGeneralSettings` ويحولها إلى JSON بصيغة `albasit_backup_v1`.
- **الاستعادة (`restoreFromUri`)**: تتحقق من `format == "albasit_backup_v1"` ووجود جدول `users` و`accounts`، ثم تنفذ داخل `db.withTransaction`: `db.clearAllTables()` وإعادة إدراج جميع السجلات مع الحفاظ على المفاتيح الأساسية، وتحديث DataStore، وإعادة تحميل حالة التطبيق بالكامل.

---

## 6. آلية ربط الواجهات بالباك اند (Dual-Backend Integration & Isolation)

يدعم التطبيق الاتصال بـ API موحد عبر واجهة Retrofit (`AccountingApiService`)، ويحدد `AccountingRepository` عنوان الأساس ديناميكياً عبر `activeBaseUrl()` مع **عزل صارم بين الوضعين** (لا توجد مزامنة تلقائية بين SQLite وPostgreSQL):

1. **الوضع المحلي (`apiMode = "local"` — الافتراضي)**:
   - عند إنشاء `AccountingRepository` يتم تشغيل `LocalAccountingApiServer.start()`.
   - يقوم الخادم في الخلفية (`Dispatchers.IO`) بتنفيذ `AccountingEngine.ensureSeeded()` لبذر البيانات الأولية إذا كانت قاعدة البيانات فارغة.
   - يفتح `ServerSocket` على `127.0.0.1:18080` (أو منفذ حر تلقائي إذا كان مشغولاً)، ويستقبل طلبات `HTTP/1.1` JSON، ويوجهها داخل `route(method, rawPath, body)` إلى `AccountingDao` و`AccountingEngine`.
2. **الوضع الخارجي (`apiMode = "external"`)**:
   - يوجه Retrofit جميع الطلبات إلى الرابط المخصص المحفوظ في DataStore مع التحقق في `validateAndNormalizeExternalUrl()`:
     - **الإنتاج (Release)**: يشترط `https://` لأي خادم خارجي (ويسمح بـ `http` فقط للـ loopback `127.0.0.1` / `localhost` وداخل `app/src/main/res/xml/network_security_config.xml`).
     - **التطوير (Debug)**: يسمح إضافةً إلى ذلك بـ `http://10.0.2.2:3000/api/v1/` للاتصال بالمحاكي عبر `app/src/debug/res/xml/network_security_config.xml`.
   - تتوفر إمكانية **تبديل الوضع واختبار الاتصال (`/api/v1/health`)** مباشرة من `LoginScreen` قبل تسجيل الدخول ومن `GeneralSettingsScreen`.
   - عند تغيير الوضع أو رابط الخادم الخارجي عبر `setApiConfig(mode, customUrl)` يتم فوراً: مسح التوكن والجلسة المشفرة (`EncryptedSessionStore`)، مسح حالة الذاكرة (`AccountingUiState`)، وإلزام المستخدم بتسجيل الدخول على الخادم الجديد لمنع أي تداخل بيانات.
   - **عزل النسخ الاحتياطي**: في وضع `"external"` يتم تعطيل أدوات النسخ الاحتياطي والاستعادة المحلية (SQLite / JSON) في `BackupRestoreScreen` و`GeneralSettingsScreen` و`AccountingRepository` لأن بيانات الإنتاج محفوظة في PostgreSQL وتُنسخ احتياطياً عبر `pg_dump` على الخادم.
   - يُعطل `OkHttpClient` إعادة المحاولة الضمنية (`retryOnConnectionFailure(false)`) لتجنب تكرار طلبات الإنشاء/الترحيل عند انقطاع الشبكة، مع دعم ترويسة `Idempotency-Key` على الخادم.

---

## 7. مرجع نقاط النهاية (REST API Endpoints)

الـ Base URL الافتراضي محلياً: `http://127.0.0.1:18080/api/v1/` (والصيغة العامة: `<BASE_URL>/api/v1/`).

### المصادقة والملخص والترقيم التلقائي
| Method | Endpoint | الوصف | Request / Response |
| :--- | :--- | :--- | :--- |
| `POST` | `/auth/login` | تسجيل الدخول وإرجاع بيانات المستخدم وصلاحياته | Body: `LoginRequest(username, password)` → `LoginResponse(token, user)` |
| `GET` | `/dashboard/summary` | إحصائيات لوحة التحكم | `DashboardSummaryDto(totalSales, totalPurchases, cashBalance, inventoryValue, ...)` |
| `GET` | `/sequences/next` | جلب الرقم التسلسلي التالي (آخر رقم + 1) لكل الكيانات | `NextNumbersDto(branch, warehouse, category, unit, currency, user, customer, supplier, product, salesInvoice, salesReturn, purchaseInvoice, purchaseReturn, adjustment)` |

### المستخدمون والفروع والمستودعات والعملات
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET`, `POST`, `PUT`, `DELETE` | `/users`, `/users/{id}` | إدارة المستخدمين والدور الوظيفي الاختياري ومصفوفة الصلاحيات (`permissions`)؛ يُمنع حذف المستخدم رقم `1` |
| `GET`, `POST`, `PUT`, `DELETE` | `/branches`, `/branches/{id}` | إدارة الفروع |
| `GET`, `POST`, `PUT`, `DELETE` | `/warehouses`, `/warehouses/{id}` | إدارة المستودعات وربطها بالفروع |
| `GET`, `POST`, `PUT`, `DELETE` | `/currencies`, `/currencies/{id}` | إدارة العملات وأسعار التحويل |

### التصنيفات والوحدات والمنتجات والمستودعات والتحويلات والدفعات والجرد (المرحلة 3)
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET`, `POST`, `PUT`, `DELETE` | `/categories`, `/categories/{id}` | إدارة التصنيفات (مع منع حذف تصنيف مرتبط بمنتجات) |
| `GET`, `POST`, `PUT`, `DELETE` | `/units`, `/units/{id}` | إدارة الوحدات (مع منع حذف وحدة مستخدمة في المنتجات) |
| `GET`, `POST`, `PUT`, `DELETE` | `/warehouses`, `/warehouses/{id}` | إدارة المستودعات (تحقق فرادة الكود، التعطيل الآمن، حماية الحذف) |
| `GET` | `/warehouses/{id}/details` | تفاصيل المستودع وأرصدة أصنافه وآخر حركاته |
| `GET`, `POST`, `PUT`, `DELETE` | `/products`, `/products/{id}` | إدارة المنتجات ووحداتها المتعددة وأرصدتها وإعدادات الدفعات/الصلاحية/السالب |
| `GET` | `/products/{id}/stock-details` | تفاصيل رصيد الصنف عبر جميع المستودعات والدفعات والحركات |
| `GET` | `/products/by-barcode/{barcode}` | البحث الفوري بالباركود مع معلومات الرصيد والوحدات |
| `POST` | `/products/import` | استيراد دفعة منتجات (`ImportProductsRequest`) |
| `GET`, `PUT` | `/inventory-policy` | عرض وتحديث سياسات الرقابة والتقييم المخزني (`WAC`, `FEFO`/`FIFO`, `allowNegativeStock`) |
| `GET`, `POST`, `PUT`, `DELETE` | `/warehouse-transfers`, `/warehouse-transfers/{id}` | إنشاء وتعديل وحذف مسودات التحويلات بين المستودعات |
| `POST` | `/warehouse-transfers/{id}/post`, `/warehouse-transfers/{id}/reverse` | ترحيل أو عكس تحويل مخزني ذرياً مع الحفاظ على التكلفة والدفعات |
| `GET` | `/batches`, `/batches/expiry-alerts` | عرض دفعات/تشغيلات الأصناف وتنبيهات القرب والانتهاء |
| `POST` | `/batches` | إضافة أو تعديل بيانات دفعة/تشغيلة أو حظرها (`BLOCKED`) |
| `GET` | `/stock-movements` | دفتر حركات المخزون مع تصفية بالصنف والمستودع ونوع الحركة والتاريخ |
| `GET`, `POST`, `PUT`, `DELETE` | `/inventory-adjustments`, `/inventory-adjustments/{id}` | مسودات التسويات المخزنية المتحكم بها مع إلزامية السبب |
| `POST` | `/inventory-adjustments/{id}/post`, `/inventory-adjustments/{id}/reverse` | ترحيل أو عكس تسوية مخزنية وإنشاء/عكس القيد المحاسبي |
| `GET`, `POST` | `/stock-count-sessions` | عرض وبدء جلسات الجرد الفعلي ولقطة الأرصدة (`snapshotAt`, `lastMovementIdAtSnapshot`) |
| `PUT` | `/stock-count-sessions/{id}/items` | حفظ كميات العد الفعلي لبنود الجلسة |
| `POST` | `/stock-count-sessions/{id}/scan` | مسح باركود لتحديث الكمية المعدودة في جلسة الجرد |
| `POST` | `/stock-count-sessions/{id}/refresh-snapshot`, `/post`, `/cancel` | تحديث لقطة الجرد بعد حركات متزامنة أو الترحيل لتوليد تسوية آلية أو الإلغاء |
| `GET` | `/reports/inventory-reconciliation` | تقرير تقييم المخزون ومطابقة رصيد حساب المخزون `1104` في دفتر الأستاذ |

### العملاء والموردون
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET`, `POST`, `PUT`, `DELETE` | `/customers`, `/customers/{id}` | إدارة العملاء (مع منع حذف عميل مرتبط بفواتير) |
| `POST` | `/customers/import` | استيراد دفعة عملاء (`ImportCustomersRequest`) |
| `GET` | `/customers/{id}/statement` | كشف حساب العميل من سطور القيود (`List<JournalLineDto>`) |
| `GET`, `POST`, `PUT`, `DELETE` | `/suppliers`, `/suppliers/{id}` | إدارة الموردين (مع منع حذف مورد مرتبط بفواتير) |
| `POST` | `/suppliers/import` | استيراد دفعة موردين (`ImportSuppliersRequest`) |
| `GET` | `/suppliers/{id}/statement` | كشف حساب المورد (`List<JournalLineDto>`) |

### الفواتير والمردودات
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET`, `POST`, `PUT`, `DELETE` | `/sales-invoices`, `/sales-invoices/{id}` | إنشاء وتعديل وحذف مسودات فواتير المبيعات |
| `POST` | `/sales-invoices/{id}/post` | ترحيل فاتورة المبيعات (تحديث المخزون + الدفعات FEFO/FIFO + الرصيد + القيود) |
| `GET`, `POST`, `DELETE` | `/sales-returns`, `/sales-returns/{id}` | إنشاء وحذف مسودات مردود المبيعات |
| `POST` | `/sales-returns/{id}/post` | ترحيل مردود المبيعات واستعادة المخزون والتكلفة (`1104` / `4104`) |
| `GET`, `POST`, `PUT`, `DELETE` | `/purchase-invoices`, `/purchase-invoices/{id}` | إنشاء وتعديل وحذف مسودات فواتير المشتريات |
| `POST` | `/purchase-invoices/{id}/post` | ترحيل فاتورة المشتريات وتحديث المتوسط المرجح WAC وتسجيل الدفعة |
| `GET`, `POST`, `DELETE` | `/purchase-returns`, `/purchase-returns/{id}` | إنشاء وحذف مسودات مردود المشتريات |
| `POST` | `/purchase-returns/{id}/post` | ترحيل مردود المشتريات بتكلفة WAC ومعالجة فروقات السعر مع `4102` |

### المحاسبة والضرائب والتقارير والمراجعة (المرحلة الرابعة)
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET` | `/accounts` | الشجرة المحاسبية مع الأرصدة المحسوبة (`List<AccountDto>`) |
| `GET` | `/journal-entries` | دفتر اليومية مع تفاصيل السطور (`List<JournalEntryDto>`) |
| `GET`, `POST`, `PUT`, `DELETE` | `/tax-configs`, `/tax-configs/{id}` | إدارة إعدادات الضرائب (`VAT` / `SALES` / `WITHHOLDING` / `ZERO_RATED` / `EXEMPT`، شامِل/غير شامل، فترات السريان، حسابات الضريبة) |
| `GET` | `/reports/financial` | الملخص المالي العام السريع |
| `GET` | `/reports/trial-balance` | ميزان المراجعة (رصيد افتتاحي، حركة الفترة، رصيد ختامي، تحقق التوازن) |
| `GET` | `/reports/general-ledger` | دفتر الأستاذ العام لحساب محدد مع الرصيد الجاري والترقيم |
| `GET` | `/reports/profit-loss` | قائمة الدخل والأرباح والخسائر مع دعم مقارنة فترتين |
| `GET` | `/reports/balance-sheet` | الميزانية العمومية مع التحقق من معادلة الأصول = الخصوم + حقوق الملكية |
| `GET` | `/reports/cash-flow` | قائمة التدفقات النقدية التشغيلية والمطابقة مع النقدية والبنك |
| `GET` | `/reports/sales` | تقرير المبيعات الشامل (بالفترة، العميل، الصنف، طريقة الدفع، المقارنة) |
| `GET` | `/reports/purchases` | تقرير المشتريات الشامل (بالفترة، المورد، الصنف، طريقة الدفع، المقارنة) |
| `GET` | `/reports/partner-statement` | كشف حساب العميل أو المورد المفصل بالرصيد الافتتاحي والمتحرك |
| `GET` | `/reports/expenses` | تقرير المصروفات المصنف حسب التصنيف والحساب ونوع السداد مع الضريبة |
| `GET` | `/reports/inventory` | تقرير المخزون الموحد (التقييم الفعلي، الأصناف الحرجة، الصلاحية، الجرد) |
| `GET` | `/reports/tax` | التقرير الضريبي التفصيلي (مخرجات، مدخلات، معفى، صفري، صافي مستحق) |
| `GET` | `/reports/tax-reconciliation` | المطابقة الضريبية الرباعية (اللقطة ↔ القيود ↔ الأستاذ ↔ التقرير) |
| `GET` | `/audit-logs` | آخر 100 سجل مراجعة للعمليات |

---

## 8. منطق العمليات المحاسبية والمخزنية

ينفذ `AccountingEngine.kt` و`InventoryEngine.kt` و`InventoryControlEngine.kt` القواعد التالية ذرياً باستخدام `BigDecimal` (`MoneyMath` و`InventoryMath`):
- **حساب الكمية الأساسية والدقة**: `baseQty = item.quantity * item.factor` مع التحقق من `unitPrecision` لكل صنف.
- **التقييم بالمتوسط المرجح (WAC)**: يُحسب المتوسط المرجح لكل صنف في كل مستودع عند الشراء أو الاستلام أو التحويل الوارد أو التسوية الموجبة دون التأثير على تكلفة المستودعات الأخرى.
- **منع السحب بالسالب**: وفق سياسة المنشأة (`InventoryPolicy.allowNegativeStock`) مع إمكانية التجاوز المخصص لكل صنف (`Product.allowNegativeStock`).
- **تتبع الدفعات والصلاحية (FEFO/FIFO)**: الاختياري لكل صنف (`trackBatch`, `trackExpiry`) مع منع صرف الدفعات المنتهية أو المحظورة حسب السياسة.
- **التحويلات بين المستودعات**: تنقل الكمية والتكلفة والدفعة من مستودع لآخر بدون توليد أي قيود أرباح أو خسائر وهمية.
- **الجرد الفعلي والتسويات المتحكم بها**: تلتقط جلسة الجرد رصيد النظام ومعرّف آخر حركة (`lastMovementIdAtSnapshot`)؛ وعند ترحيلها تُنشأ تسوية مخزنية معتمدة تسجل حركة مخزون وقيد تسوية بين `INVENTORY (1104)` و`ADJUSTMENT (4105)`.

- **نظام الضرائب القابل للتكوين (`TaxMath` & `TaxEngine`)**:
  - التدرج الضريبي الحتمي لكل سطر: **إعفاء الشريك ← إعفاء الصنف ← ضريبة السطر ← ضريبة الصنف ← ضريبة رأس المستند ← الضريبة الافتراضية النشطة**.
  - دعم الحساب غير الشامل للضريبة (`EXCLUSIVE`) والشامل للضريبة (`INCLUSIVE`) بدقة `BigDecimal` بحيث يتحقق دائماً `taxableAmount + taxAmount == netAmount`.
  - **ثبات اللقطة التاريخية (Snapshot Immutability)**: تعديل أو تعطيل إعداد ضريبة لاحقاً لا يغير أي مستند مرحّل سابقاً، وتلتزم المردودات بنسبة ومصدر ضريبة الفاتورة الأصلية نسبياً.
- **منظومة التقارير والتصدير (`ReportingEngine` & `ExportManager`)**:
  - كافة التقارير المالية والتشغيلية والضريبية الـ 12 تعتمد على السجلات المرحّلة فقط بالعملة الأساسية مع عزل الصلاحيات والفروع من الخادم (`401`/`403`/`400`/`404`).
  - تشمل أدوات التصدير: PDF عربي RTL متعدد الصفحات (`PdfDocument`)، وExcel SpreadsheetML متعدد الأوراق، وCSV مع UTF-8 BOM وحماية من حقن الصيغ، والطباعة المباشرة عبر `PrintManager`.

---

## 9. البناء والتشغيل والاختبار

### تطبيق الأندرويد
- **البناء وتوليد APK التجريبي**:
  ```bash
  gradle assembleDebug
  ```
- **تشغيل اختبارات الوحدة وRobolectric** (تغطي المراحل 1 و2 و3 و4 بما فيها `Phase4TaxAndReportingUnitTest` و`Phase4ReportingAndTaxRobolectricTest`):
  ```bash
  gradle :app:testDebugUnitTest
  ```
- **ملاحظات صيانة مهمة**:
  - لا تقم بتعديل `signingConfigs` أو ملفات `debug.keystore*` في `app/build.gradle.kts`.
  - عند إضافة عمود أو جدول جديد في `Entities.kt`، يجب رفع رقم الإصدار في `AppDatabase` وإضافة `Migration` صريح، وتحديث `BackupManager.kt`/`BackupModels.kt`/`JsonBackupManager.kt` و`AccountingDao.kt` ليشمل الجدول الجديد في النسخ الاحتياطي.
  - عند إضافة شاشة جديدة، أضفها إلى `AppSection` في `AppDestinations.kt` وحدد `supportedActions()` الخاصة بها لتندمج تلقائياً مع القائمة الجانبية ونظام الصلاحيات.

### الخادم الخارجي (`/backend` — PostgreSQL + Prisma + Express)
```bash
# 1) نسخ ملف البيئة وضبط المتغيرات (DATABASE_URL, JWT_SECRET, CORS_ORIGINS)
cp backend/.env.example backend/.env

# 2) تثبيت الحزم وتوليد عميل Prisma
npm --prefix backend install
npm --prefix backend run prisma:generate

# 3) أخذ نسخة احتياطية إلزامية قبل أي هجرة على قاعدة بيانات قائمة
pg_dump "$DATABASE_URL" -Fc -f "almizan_pre_migrate.dump"

# 4) تطبيق الهجرات بشكل غير تدميري ثم البذر والتحقق
backend/node_modules/.bin/prisma migrate deploy --schema=backend/prisma/schema.prisma
npm --prefix backend run prisma:seed
npm --prefix backend run build
npm --prefix backend test
npm --prefix backend start   # يعمل على المنفذ 3000 خلف HTTPS Reverse Proxy (Caddy/Nginx)
```
- **نقاط فحص وتشغيل رئيسية**:
  - فحص الجاهزية: `GET /health` و `GET /api/v1/health`
  - توثيق OpenAPI: `GET /api/v1/docs.json` و `GET /api/v1/docs`
  - تدوير الجلسة وتغيير كلمة المرور: `POST /api/v1/auth/refresh` و `POST /api/v1/auth/change-password`
- **استكشاف الأخطاء الشائعة**:
  - `401 Unauthorized`: انتهاء الجلسة أو إبطال `jti` أو تغيير `tokenVersion` — يفرغ `AuthInterceptor` التوكن ويعيد التوجيه لشاشة الدخول.
  - `403 Forbidden`: غياب صلاحية القسم/العملية أو اختلاف الفرع — يظهر تنبيه واضح دون إسقاط الجلسة.
  - `409 Conflict`: تعارض ترحيل متزامن أو اختلاف حمولة `Idempotency-Key`.
  - `429 Too Many Requests`: تجاوز حد محاولات الدخول أو الطلبات — راجع ترويسة `Retry-After`.
  - أخطاء TLS في Release: تأكد من تفعيل HTTPS بشهادة صالحة على النطاق، حيث يُسمح بالـ HTTP في Debug فقط للمحاكي (`10.0.2.2`) والـ loopback.
