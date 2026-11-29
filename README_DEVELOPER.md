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
│       │   │   ├── Entities.kt                # تعريف 27 جدول Room (@Entity)
│       │   │   ├── AccountingDao.kt           # استعلامات SQL وإدراج الدفعات للنسخ الاحتياطي
│       │   │   ├── AppDatabase.kt             # مثيل Room (version = 2) والترقية MIGRATION_1_2
│       │   │   └── BackupManager.kt           # التصدير والاستعادة الكاملة بصيغة JSON عبر SAF
│       │   ├── network/
│       │   │   ├── ApiModels.kt               # نماذج DTOs للطلبات والاستجابات والصلاحيات
│       │   │   ├── AccountingApiService.kt    # واجهة Retrofit لكافة الـ Endpoints
│       │   │   └── AccountingRepository.kt    # إدارة DataStore وRetrofit وLocalServer وBackupManager
│       │   └── server/
│       │       ├── LocalAccountingApiServer.kt# خادم HTTP/1.1 محلي مدمج على 127.0.0.1:18080
│       │       └── AccountingEngine.kt        # محرك الأعمال: البذر الأولي، القيود، المخزون، التقارير، الصلاحيات
│       ├── ui/
│       │   ├── AppDestinations.kt             # تعريف AppSection وPermissionAction ودوال فحص الصلاحيات
│       │   ├── AccountingViewModel.kt         # الحالة المركزية AccountingUiState وتنفيذ جميع الأوامر
│       │   ├── theme/                         # Color.kt, Type.kt, Theme.kt
│       │   ├── components/
│       │   │   ├── AccountingComponents.kt    # CompactTextField, CompactDateTimeField, SearchableDropdown, AppDropdown...
│       │   │   ├── CollapsibleSidebar.kt      # القائمة الجانبية القابلة للطي والمفلترة بالصلاحيات
│       │   │   └── MasterDetailLayout.kt      # قالب الشاشات الموحد + BottomSheet + HandleSelectionDirective
│       │   └── screens/
│       │       ├── LoginScreen.kt             # شاشة الدخول
│       │       ├── DashboardScreen.kt         # الرئيسية والرسوم البيانية والوصول السريع
│       │       ├── PartnersScreens.kt         # العملاء والموردون وكشف الحساب واستيراد CSV
│       │       ├── InvoicesScreens.kt         # فواتير ومردودات المبيعات والمشتريات
│       │       ├── InventoryScreens.kt        # المنتجات والوحدات والتصنيفات والجرد المخزني
│       │       ├── AccountingScreens.kt       # الشجرة المحاسبية ودفتر اليومية وحركة المخزون والمراجعة
│       │       ├── ReportsScreen.kt           # التقارير الخمسة والطباعة PDF
│       │       ├── SettingsScreen.kt          # المستخدمين والصلاحيات، العملات، الفروع، المستودعات
│       │       └── GeneralSettingsScreen.kt   # الإعدادات العامة، النسخ الاحتياطي، إعدادات الـ Backend API
│       └── util/
│           ├── CsvHelper.kt                   # قارئ ومحول ملفات CSV
│           └── PrintHelper.kt                 # مولد HTML للطباعة عبر Android PrintManager
└── backend/                                   # خادم Node.js + Express + Prisma المرافق
    ├── prisma/schema.prisma
    ├── prisma/seed.ts
    └── src/
        ├── server.ts
        ├── routes/api.ts
        └── services/accountingService.ts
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
- اسم القاعدة: `almizan_erp.db`، الإصدار الحالي: `version = 2`.
- مسار الترقية (`MIGRATION_1_2`): يضيف العمود `permissionsJson TEXT NOT NULL DEFAULT ''` إلى جدول `users`.
- جميع استعلامات القوائم الرئيسية مرتبة تنازلياً (`ORDER BY id DESC`) لتحقيق ترتيب المكدس `FILO`.
- تتألف القاعدة من **27 جدولاً**:
  - **التهيئة والأمان**: `branches`, `warehouses`, `currencies`, `users` (`permissionsJson`), `sequences`, `audit_logs`.
  - **المخزون والمنتجات**: `categories`, `units`, `products`, `product_stock` (فهرس فريد على `productId, warehouseId`), `product_units` (فهرس فريد على `productStockId, unitId`), `stock_movements`, `inventory_adjustments`, `inventory_adjustment_items`.
  - **العملاء والموردون**: `customers`, `suppliers`.
  - **الفواتير والمردودات**: `invoice_sales`, `invoice_sales_items`, `sales_returns`, `sales_return_items`, `invoice_purchases`, `invoice_purchase_items`, `purchase_returns`, `purchase_return_items`.
  - **المحاسبة**: `accounts` (`systemKey` لربط الحسابات النظامية)، `journal_entries`, `journal_lines`.

### 5.2 DataStore Preferences (`AccountingRepository.kt`)
تُخزَّن تفضيلات التطبيق في ملف DataStore باسم `almizan_settings`:
- إعدادات الاتصال: `api_mode` (`"local"` / `"external"`), `external_api_url`.
- الإعدادات العامة (`AppGeneralSettings`): `company_name`, `company_tax_number`, `company_phone`, `company_address`, `theme_mode` (`"system"` / `"light"` / `"dark"`), `default_branch_id`, `default_warehouse_id`, `default_currency_id`, `last_backup_at`.

### 5.3 آلية النسخ الاحتياطي والاستعادة (`BackupManager.kt`)
- تستخدم **Android Storage Access Framework (SAF)** عبر `ActivityResultContracts.CreateDocument` و`OpenDocument` بدون الحاجة لأذونات تخزين خطرة.
- **التصدير (`exportToUri`)**: يقرأ داخل `db.withTransaction` كافة الجداول الـ 27 مع `AppGeneralSettings` ويحولها إلى JSON بصيغة `albasit_backup_v1`.
- **الاستعادة (`restoreFromUri`)**: تتحقق من `format == "albasit_backup_v1"` ووجود جدول `users` و`accounts`، ثم تنفذ داخل `db.withTransaction`: `db.clearAllTables()` وإعادة إدراج جميع السجلات مع الحفاظ على المفاتيح الأساسية، وتحديث DataStore، وإعادة تحميل حالة التطبيق بالكامل.

---

## 6. آلية ربط الواجهات بالباك اند (Dual-Backend Integration)

يدعم التطبيق الاتصال بـ API موحد عبر واجهة Retrofit (`AccountingApiService`)، ويحدد `AccountingRepository` عنوان الأساس ديناميكياً عبر `activeBaseUrl()`:

1. **الوضع المحلي (`apiMode = "local"` — الافتراضي)**:
   - عند إنشاء `AccountingRepository` يتم تشغيل `LocalAccountingApiServer.start()`.
   - يقوم الخادم في الخلفية (`Dispatchers.IO`) بتنفيذ `AccountingEngine.ensureSeeded()` لبذر البيانات الأولية إذا كانت قاعدة البيانات فارغة.
   - يفتح `ServerSocket` على `127.0.0.1:18080` (أو منفذ حر تلقائي إذا كان مشغولاً)، ويستقبل طلبات `HTTP/1.1` JSON، ويوجهها داخل `route(method, rawPath, body)` إلى `AccountingDao` و`AccountingEngine`.
2. **الوضع الخارجي (`apiMode = "external"`)**:
   - يوجه Retrofit جميع الطلبات إلى الرابط المخصص المحفوظ في DataStore (مثلاً `http://10.0.2.2:3000/api/v1/` لمحاكي Android أو عنوان IP الخادم الفعلي).
   - عند تغيير الإعدادات عبر `setApiConfig(mode, customUrl)` يتم تصفير `cachedUrl` و`cachedService` لإعادة بناء مثيل Retrofit فوراً ثم تحديث كافة البيانات عبر `refreshAll()`.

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

### التصنيفات والوحدات والمنتجات والجرد
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET`, `POST`, `PUT`, `DELETE` | `/categories`, `/categories/{id}` | إدارة التصنيفات (مع منع حذف تصنيف مرتبط بمنتجات) |
| `GET`, `POST`, `PUT`, `DELETE` | `/units`, `/units/{id}` | إدارة الوحدات (مع منع حذف وحدة مستخدمة في المنتجات) |
| `GET`, `POST`, `PUT`, `DELETE` | `/products`, `/products/{id}` | إدارة المنتجات ووحداتها المتعددة وأرصدتها |
| `POST` | `/products/import` | استيراد دفعة منتجات (`ImportProductsRequest`) |
| `GET`, `POST` | `/inventory-adjustments` | عرض واعتماد محاضر الجرد المخزني وتحديث الأرصدة وتسجيل قيد التسوية |
| `GET` | `/stock-movements` | سجل حركات المخزون (وارد/صادر) |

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
| `POST` | `/sales-invoices/{id}/post` | ترحيل فاتورة المبيعات (تحديث المخزون + الرصيد + القيود) |
| `GET`, `POST`, `DELETE` | `/sales-returns`, `/sales-returns/{id}` | إنشاء وحذف مسودات مردود المبيعات |
| `POST` | `/sales-returns/{id}/post` | ترحيل مردود المبيعات |
| `GET`, `POST`, `PUT`, `DELETE` | `/purchase-invoices`, `/purchase-invoices/{id}` | إنشاء وتعديل وحذف مسودات فواتير المشتريات |
| `POST` | `/purchase-invoices/{id}/post` | ترحيل فاتورة المشتريات |
| `GET`, `POST`, `DELETE` | `/purchase-returns`, `/purchase-returns/{id}` | إنشاء وحذف مسودات مردود المشتريات |
| `POST` | `/purchase-returns/{id}/post` | ترحيل مردود المشتريات |

### المحاسبة والتقارير والمراجعة
| Method | Endpoint | الوصف |
| :--- | :--- | :--- |
| `GET` | `/accounts` | الشجرة المحاسبية مع الأرصدة المحسوبة (`List<AccountDto>`) |
| `GET` | `/journal-entries` | دفتر اليومية مع تفاصيل السطور (`List<JournalEntryDto>`) |
| `GET` | `/reports/financial` | التقرير المالي الشامل: ميزان المراجعة، الإيرادات، المصاريف، صافي الربح، الأصول، الخصوم، حقوق الملكية |
| `GET` | `/audit-logs` | آخر 100 سجل مراجعة للعمليات |

---

## 8. منطق العمليات المحاسبية والمخزنية

ينفذ `AccountingEngine.kt` القواعد التالية ذرياً:
- **حساب الكمية الأساسية**: `baseQty = item.quantity * item.factor`.
- **ضريبة القيمة المضافة**: `tax = round2((totalAmount - discountTotal) * 0.15)`.
- **ترحيل فاتورة المبيعات**:
  1. التحقق من توفر الكمية بالمستودع، ثم خصم `baseQty` وتوثيق `StockMovementEntity` من النوع `OUT`.
  2. قيد الإيراد والضريبة: من حـ/ `CASH` (نقدي) أو `BANK` (تحويل) أو `AR` (آجل + زيادة رصيد العميل) ← إلى مذكورين: حـ/ `REVENUE` + حـ/ `TAX_OUTPUT`.
  3. قيد التكلفة: من حـ/ `COGS` ← إلى حـ/ `INVENTORY`.
- **ترحيل فاتورة المشتريات**:
  1. زيادة مخزون المستودع وتوثيق `StockMovementEntity` من النوع `IN`.
  2. قيد الشراء: من مذكورين: حـ/ `INVENTORY` + حـ/ `TAX_INPUT` ← إلى حـ/ `CASH` أو `BANK` أو `AP` (مع زيادة رصيد المورد).
- **المردودات (مبيعات/مشتريات) والجرد**: تعكس الحركات المخزنية والقيود المحاسبية وأرصدة العملاء/الموردين بنفس مبدأ القيد المزدوج المتوازن.

---

## 9. البناء والتشغيل والاختبار

### تطبيق الأندرويد
- **البناء وتوليد APK التجريبي**:
  ```bash
  gradle assembleDebug
  ```
- **تشغيل اختبارات الوحدة**:
  ```bash
  gradle :app:testDebugUnitTest
  ```
- **ملاحظات صيانة مهمة**:
  - لا تقم بتعديل `signingConfigs` أو ملفات `debug.keystore*` في `app/build.gradle.kts`.
  - عند إضافة عمود أو جدول جديد في `Entities.kt`، يجب رفع رقم الإصدار في `AppDatabase` وإضافة `Migration` صريح، وتحديث `BackupManager.kt` و`AccountingDao.kt` ليشمل الجدول الجديد في النسخ الاحتياطي.
  - عند إضافة شاشة جديدة، أضفها إلى `AppSection` في `AppDestinations.kt` وحدد `supportedActions()` الخاصة بها لتندمج تلقائياً مع القائمة الجانبية ونظام الصلاحيات.

### الخادم الخارجي (`/backend`) — اختياري
```bash
cd backend
cp .env.example .env       # اضبط DATABASE_URL و JWT_SECRET
npm install
npm run prisma:generate
npm run prisma:migrate
npm run prisma:seed
npm run dev                # يعمل افتراضياً على المنفذ 3000
```
ثم من داخل التطبيق: **الإعدادات ← الإعدادات العامة ← إعدادات خادم الـ Backend API ← خادم خارجي** وأدخل الرابط `http://10.0.2.2:3000/api/v1/` (للمحاكي) أو عنوان الخادم على الشبكة.
