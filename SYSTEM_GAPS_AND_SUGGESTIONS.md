# تقرير النواقص الفعلية والاقتراحات — نظام البسيط المحاسبي والمخزني

يوثّق هذا المستند مراجعة فنية محدّثة لواقع الشيفرة الحالية في تطبيق الأندرويد (`/app`) والخادم الخارجي (`/backend`) بعد اكتمال **المراحل الخمس (Phases 1–5)**. تم استبدال القائمة القديمة بما تم إغلاقه فعلياً مقابل الفجوات والأخطاء التقنية الحقيقية الموجودة حالياً في الملفات المصدرية.

---

## 1. ملخص الفجوات التي تم إغلاقها (Phases 1–5)

جميع العناصر التي كانت مصنفة سابقاً كنواقص تأسيسية أصبحت **منفذة ومكتملة في الكود والاختبارات**:
- **المرحلة 1 (الأمان وRBAC)**: تجزئة PBKDF2 (`PasswordHasher.kt`) وbcryptjs (`utils/password.ts`)، مصادقة JWT HS256 مع `jti` وإبطال `revoked_tokens` و`tokenVersion`، حفظ الجلسات عبر Keystore AES-256-GCM (`EncryptedSessionStore.kt`)، عزل الأصل في `AuthInterceptor.kt`، تعقيم `AuditSanitizer.kt`، وفرض الصلاحيات على 38 قسماً وعزل الفروع على الخادمين المحلي والخارجي.
- **المرحلة 2 (المحاسبة المتقدمة والفترات المالية)**: شجرة حسابات قابلة للتعديل (`accounts`)، قيود يومية يدوية وعكسها، سندات القبض والصرف والمصاريف مع تخصيص الفواتير، الأرصدة الافتتاحية (`5103`)، إغلاق الفترات والسنوات المالية (`5102`)، تعدد العملات وأرباح/خسائر فروق العملة (`3201`/`4201`)، وأعمار الديون.
- **المرحلة 3 (الرقابة المخزنية والباركود)**: سياسات المخزون (`inventory_policies`)، المتوسط المرجح (`WAC`) في `InventoryMath.kt`، تتبع الدفعات والصلاحية (`FEFO`/`FIFO`)، التحويلات بين المستودعات، التسويات وجلسات الجرد الفعلي مع كشف تعارض اللقطة، وماسح الباركود بالكاميرا (CameraX + ML Kit في `BarcodeScannerDialog.kt`).
- **المرحلة 4 (الضرائب والتقارير والتصدير)**: نظام الضرائب القابل للتكوين (`tax_configs`) وثبات اللقطة التاريخية، 11 تقريراً متقدماً + المطابقة الرباعية + لوحة التحكم، ومحرّك تصدير PDF RTL وExcel SpreadsheetML وCSV BOM (`ExportManager.kt`) والطباعة عبر `PrintHelper.kt`.
- **المرحلة 5 (الخادم الخارجي والنسخ الاحتياطي)**: توافق كامل بين `AccountingApiService.kt` و`/backend` مع توثيق OpenAPI ومحدد المعدل و`Idempotency-Key`، ونظام نسخ احتياطي واستعادة متكامل لـ SQLite وJSON للـ 44 جدولاً مع تشفير AES-256-GCM ونسخة أمان قبلية والتراجع التلقائي (`BackupRestoreRepository.kt`).
- **استكمال المرحلة الأولى (الدقة المالية والمطابقة الضريبية الرباعية وتكافؤ الوضعين)**:
  - اعتماد الحساب العشري الدقيق (`BigDecimal` في Android و`Prisma.Decimal` في الخادم الخارجي) مع حقول `*Decimal: String?` بدون فقد دقة `Double` في ميزان المراجعة والأستاذ العام وكشوف الحسابات والتقارير المالية والضريبية وأعمار الديون والنقدية والبنوك وملخص لوحة التحكم وملفات التصدير.
  - فصل احتساب الركن الرابع (رصيد الأستاذ العام) في `ReportingEngine.kt` و`reportingPhase4Service.ts` عبر محرّك مستقل يستخرج الأرصدة الافتتاحية والحركة المرحّلة للقيود، مع قصر `GL_BALANCE_DRIFT` على حسابات الضرائب والفروع الناتجة عن فحص الدليل/التطابق الصافي (عدم اعتبار اختلاف أبعاد فرعية خارج جدول `gl_balances` العام انحرافاً خاطئاً).
  - توحيد قواعد عزل وحل الفروع الصارمة في `BranchResolver.kt` و`branchResolution.ts` مع إضافة `journal_lines.branchId` و`sales_returns.branchId` و`purchase_returns.branchId` (ترقية Room `MIGRATION_6_7` ومخطط Prisma)، والتفرقة على مستوى السطر (`line.branchId`)، وتتبع جميع حالات سلاسل القيود العكسية العشر (`NONE`, `LEVEL_1`, `LEVEL_2`, `DEPTH_5`, `DEPTH_EXCEEDED`, `DIRECT_CYCLE`, `INDIRECT_CYCLE`, `DANGLING_TARGET`, `BRANCH_CONFLICT`, `DRAFT_IN_CHAIN`)، والتشخيص غير الصامت عند تصفية `branchId` (`hasBranchResolutionIssues` والعدادات والمجاميع وسجل `ERROR` تجميعي آمن `sourceId = 0, documentNo = null`)، والتحقق الصارم من معامل `branchId` عبر REST (HTTP 400).
  - اكتشاف حسابات الضرائب عبر `Account.systemTag` والارتباط البنيوي (`tax_configs` / `tax_lines`) بدون الاعتماد على البادئة `61*` أو تطابق الأسماء (`TAX_ACCOUNT_UNLINKED`)، وحماية حذف إعدادات الضريبة عبر 10 جداول (`deleteTaxConfig`)، وتوحيد عقد التكافؤ بين الوضعين عبر `/fixtures/phase1_parity_fixtures.json`.

---

## 2. النواقص والفجوات البرمجية الفعلية المتبقية حالياً

### أ. أخطاء وفجوات في المنطق المحاسبي والضريبي
1. **عدم خصم مردودات المبيعات والمشتريات الآجلة من `paidAmount` على الفاتورة الأصلية** *(مؤجل للمرحلة الثانية)*:
   - عند ترحيل مردود مبيعات أو مشتريات آجل (`AccountingEngine.kt:postSalesReturn` / `postPurchaseReturn` و`inventoryPhase3Service.ts`)، يُعدَّل `currentBalance` للعميل/المورد وتُرحَّل القيود بشكل صحيح، لكن حقل `paidAmount` على `InvoiceSales` / `InvoicePurchase` لا يُحدَّث ولا تُخصم قيمة المردود من المتبقي المستحق للفاتورة (يُحدَّث `paidAmount` فقط عبر سندات القبض/الصرف في `AccountingVoucherExpenseEngine.kt` / `voucherExpenseService.ts`). يؤدي ذلك إلى بقاء الفاتورة المرتجعة آجلاً مفتوحةً في تقرير أعمار الديون (`getAgingReport`).
2. **غياب عكس الفواتير والمرتجعات المرحّلة (`Invoice / Return Reversal`)** *(مؤجل للمرحلة الثانية)*:
   - تدعم القيود اليدوية وسندات القبض والصرف والمصاريف والأرصدة الافتتاحية والتحويلات والتسويات نقطة نهاية `/reverse`، بينما لا تملك فواتير المبيعات والمشتريات ومردوداتها أي إجراء عكس أو إشعار دائن/مدين عكسي بعد الترحيل.
3. **معاينة الضريبة في واجهة الفواتير لا تتحقق من تاريخ السريان وتحتفظ باحتياط `0.15`**:
   - في `InvoicesScreens.kt` تعتمد دالة `previewDocumentTax` على `taxConfigs` النشطة و`0.15` كقيمة افتراضية عند عدم تحديد إعداد، دون فحص نطاق التاريخ (`effectiveFrom` / `effectiveTo`) في المعاينة الحية قبل الحفظ مثلما يفعل `TaxEngine` / `taxPhase4Service` على الخادم عند الترحيل.

### ب. فجوات في المخزون والتقييم والباركود
5. **دعم فعلي وحيد للتقييم بـ `WAC` مع بقاء `FIFO` كخيار واجهة غير منفذ للتقييم**:
   - رغم وجود حقل `costingMethod` في `InventoryPolicy` (الافتراضي `"WAC"`)، تقتصر الحسابات في `InventoryMath.kt` و`AccountingEngine.kt` و`inventoryPhase3Service.ts` على المتوسط المرجح (`WAC`)، ويبقى الحقل للقراءة فقط في `GeneralSettingsScreen.kt` (السطر `711`)، بينما يطبق `allocationPolicy` (`FIFO`/`FEFO`) اختيار الدفعات الكمية فقط دون طبقات تكلفة `FIFO` محاسبية.
6. **الجرد الفعلي يعمل على مستوى الصنف الإجمالي لا على مستوى التشغيلات (`ProductBatch`)**:
   - يحتوي نموذج `StockCountItem` على `batchId` و`batchNo` في Room وPrisma، إلا أن `createCountSession` و`scanBarcodeInCountSession` (`InventoryControlEngine.kt:844, 940` و`inventoryPhase3Service.ts`) يلتقطان اللقطة ويحدثان الكمية لكل `(productId, warehouseId)` فقط دون فرز أو عدّ منفصل لكل تشغيلة/صلاحية.
7. **حظر الأداء على الخيط الرئيسي أثناء مسح الباركود في شاشة الجرد (`ANR Risk`)**:
   - في `InventoryCountScreen.kt` (السطر `151`) تُستدعى `runBlocking { vm.scanBarcodeInCountSessionDirect(...) }` مباشرةً داخل callback الكاميرا في Compose بدلاً من إطلاق Coroutine عبر `rememberCoroutineScope()` (بخلاف `WarehouseTransfersScreen.kt:411` التي تستخدم `coroutineScope.launch`).

### ج. فجوات التكامل والمزامنة والنسخ الاحتياطي
8. **عدم وجود مزامنة ثنائية الاتجاه أو طابور عمل Offline بين `local` و`external`**:
   - يعمل الوضعان بعزل تام في `AccountingRepository.kt`: عند الانتقال من `local` إلى `external` (أو العكس) تُمسح الجلسة وتظهر بيانات الخادم المختار فقط، ولا توجد آلية لمزامنة الفواتير المسجلة محلياً عند عودة الاتصال بالخادم الخارجي.
9. **ازدواجية وتناقض واجهتي النسخ الاحتياطي (`GeneralSettingsScreen` مقابل `BackupRestoreScreen`)**:
   - لا يزال قسم النسخ الاحتياطي داخل `GeneralSettingsScreen.kt` (الأسطر `83–128`) يستدعي `vm.exportBackup` / `vm.restoreBackup` المرتبط بالمدير القديم `BackupManager.kt` (`albasit_backup_v1` — 27 جدولاً فقط، غير مشفّر، بدون فحص `SHA-256` أو نسخة أمان قبلية)، بينما توجد الشاشة المتكاملة `BackupRestoreScreen.kt` (`BackupRestoreRepository.kt`) لـ 44 جدولاً بتشفير AES-256-GCM وSQLite WAL checkpoint. هذا يربك المستخدم وقد يصدّر نسخة ناقصة من الإعدادات العامة.

### د. فجوات واجهة المستخدم والهوية وتعدد العملات والتصدير
10. **ترميز العملة `"ر.س"` بشكل ثابت (Hardcoded) في الواجهات والتنبيهات والطباعة**:
    - عشرات المواضع في `PrintHelper.kt`، `InvoicesScreens.kt`، `VouchersScreens.kt`، `WarehouseTransfersScreen.kt`، `SettingsScreen.kt`، `ReportsScreen.kt`، `ReportingEngine.kt:2535`، و`reportingPhase4Service.ts:2541` تطبع `"ر.س"` نصياً بدلاً من قراءة `symbol` الخاص بالعملة الافتراضية من `currencies` (`isDefault = true`).
11. **إدارة العملات في الواجهة تفتقر لتعديل الكسور العشرية وتعيين العملة الافتراضية**:
    - في `SettingsScreen.kt` (السطر `493`) يُرسل `CurrenciesSettingsPane` القيمتين `decimalPlaces = 2` و`isDefault = false` ثابتتين، ما يمنع تعديل عدد المنازل العشرية أو تغيير العملة الافتراضية عبر الواجهة.
12. **نقص أزرار التصدير الموحد (`ExportManager`: PDF / Excel / CSV) في تبويب أعمار الديون والنقدية**:
    - في `ReportsScreen.kt` (السطر `414` — `AgingAndCashBankPane`) تتوفر الطباعة عبر `PrintHelper` فقط دون أزرار تصدير PDF/Excel/CSV المتوفرة في باقي التبويبات (`FinancialReportsTab`, `OperationalReportsTab`, `TaxReportsTab`).
13. **عدم توحيد الهوية التجارية بين «البسيط» و«الميزان»**:
    - يظهر الاسم الظاهر «نظام البسيط المحاسبي والمخزني» في الواجهات و`strings.xml`، مقابل بقايا تسمية «الميزان» في البريد الافتراضي (`admin@almizan.sa` / `@albasit.sa` في `SettingsScreen.kt:164`)، ووصف OpenAPI (`AlMizan Accounting API`), ومعرّفات DB/Theme (`almizan_erp.db`, `AlMizanTheme`, `applicationId`).

### هـ. فجوات الأمان التشغيلي والبناء والاختبارات وCI
14. **ملف `app/proguard-rules.pro` فارغ من قواعد الاحتفاظ المخصصة (`Keep Rules`)**:
    - حالياً `isMinifyEnabled = false` في `app/build.gradle.kts`، لكن تفعيل التصغير/التعتيم لاحقاً سيكسر نماذج Moshi وRoom وRetrofit ما لم تُضف قواعد `-keep` الصريحة رغم استخدام `moshi-kotlin-codegen` و`KotlinJsonAdapterFactory`.
15. **بعض الفوارق الأمنية في الخادم المحلي مقارنةً بالخادم الخارجي**:
    - يفتقر `LocalAccountingApiServer.kt` إلى دعم `Idempotency-Key`، وتحديد معدل الطلبات (Rate Limiting) لمحاولات الدخول المتكررة، كما يحتفظ بمخزن مؤقت في الذاكرة `_logs: StateFlow<List<ApiRequestLog>>` لا يُعرض في أي شاشة حالياً.
16. **فجوات تغطية الاختبارات والتكامل المستمر (CI)**:
    - تم تحديث `.github/workflows/android-apk.yml` لتشغيل `:app:testDebugUnitTest` و`npm --prefix backend run build && npm --prefix backend test` إلى جانب بناء APK، لكن اختبارات الخادم الخارجي (`backend/tests/*.test.ts`) لا تزال تعتمد على محاكاة Prisma في الذاكرة ولا تشغّل بعد خدمة PostgreSQL حقيقية في CI للتحقق من `prisma migrate deploy` والقيود وقيم `DECIMAL` الفعلية (كما لا يتوفر خادم PostgreSQL أو محاكي Android `adb` فعلي في بيئة البناء الحالية).
    - لا تزال ملفات القوالب الافتراضية (`ExampleUnitTest.kt` و`ExampleInstrumentedTest.kt`) موجودة دون اختبارات UI Compose شاملة (UI Tests) لشاشات الدخول والفواتير والجرد على محاكي/جهاز فعلي.

---

## 3. خارطة طريق واقتراحات التطوير ذات الأولوية

### أولوية حرجة (`Critical` — محاسبية وتقنية)
1. *(مكتمل في المرحلة الأولى)* **إصلاح المطابقة الضريبية الرباعية واستقلال الأستاذ العام والدقة العشرية وتوحيد الفروع**: تم الإغلاق بالكامل في `ReportingEngine.kt` و`BranchResolver.kt` و`reportingPhase4Service.ts` و`branchResolution.ts` مع عقد التكافؤ `/fixtures/phase1_parity_fixtures.json`.
2. **معالجة أثر المردودات الآجلة على `paidAmount` وعكس الفواتير**:
   - تحديث `postSalesReturn` و`postPurchaseReturn` ليتم تقليل الرصيد المفتوح على الفاتورة الأصلية المرتبطة (أو تتبع `creditedAmount` منفصل) حتى ينعكس صحيحاً في تقرير أعمار الديون (`getAgingReport`) وتخصيص السندات.
   - إضافة نقطة نهاية وإجراء عكس منضبط (`reverse` / إشعار دائن ومدين) للفواتير والمرتجعات المرحّلة مع فحص عدم وجود تخصيصات سندات مرتبطة.
3. **إزالة `runBlocking` من `InventoryCountScreen.kt:151`**:
   - استبدال `runBlocking` بـ `coroutineScope.launch` مع مؤشر تحميل وحظر التداخل أثناء المسح المتكرر للباركود.

### أولوية عالية (`High` — تكامل وأمان واستقرار)
4. **توحيد منظومة النسخ الاحتياطي وإزالة المسار القديم**:
   - حذف استدعاء `BackupManager` (النسخة القديمة الـ 27 جدولاً) من `GeneralSettingsScreen.kt` وتوجيه زر النسخ الاحتياطي مباشرةً إلى `BackupRestoreScreen` (`BackupRestoreRepository`) ثم إهمال/إزالة `BackupManager.kt`.
5. **إضافة خدمة PostgreSQL E2E في CI**:
   - إضافة خدمة PostgreSQL إلى وظيفة `backend-tests` في `.github/workflows/android-apk.yml` لتنفيذ `prisma migrate deploy` + `seed.ts` واختبارات التكامل على قاعدة بيانات حقيقية (بعد أن تم تفعيل `:app:testDebugUnitTest` و`backend test` في الـ Workflow).
6. **تجهيز `app/proguard-rules.pro` وتفعيل `isMinifyEnabled = true` لإصدار Release**:
   - إضافة قواعد الاحتفاظ بـ Moshi DTOs، Room Entities، Retrofit interfaces، وCameraX/ML Kit، واختبار APK الإصدار (`assembleRelease`) قبل النشر.
7. **إضافة الجرد التفصيلي حسب التشغيلة (`Batch-Level Stock Count`)**:
   - تفعيل تعبئة `batchId` و`batchNo` داخل `createCountSession` و`scanBarcodeInCountSession` للأصناف التي لديها `trackBatch = true` أو `trackExpiry = true` للاستفادة الكاملة من حقول `StockCountItem` الموجودة فعلاً في قاعدة البيانات.

### أولوية متوسطة (`Medium` — تجربة مستخدم واستكمال المزايا)
8. **تعميم رمز العملة الديناميكي ودعم تعديل العملة الافتراضية**:
   - استبدال جميع نصوص `"ر.س"` الثابتة بـ `state.currencies.firstOrNull { it.isDefault }?.symbol` وتوفير حقلي `decimalPlaces` وتعيين الافتراضية داخل `CurrenciesSettingsPane`.
9. **توحيد التصدير في `AgingAndCashBankPane` وإضافة الطباعة الحرارية (ESC/POS)**:
   - إضافة أزرار تصدير `PDF / Excel / CSV` عبر `ExportManager` في `ReportsScreen.kt:414`، ودراسة إضافة دعم الطابعات الحرارية البلوتوث `58mm/80mm` ومشاركة ملفات PDF مباشرة عبر Intent نظام أندرويد.
10. **دعم المزامنة المرحلية (Offline Sync Queue) في الوضع الخارجي**:
    - إنشاء سجل عمليات معلق مع `Idempotency-Key` لإتاحة تسجيل المبيعات مؤقتاً عند انقطاع الإنترنت ومزامنتها مع الخادم الخارجي عند عودة الاتصال.

### أولوية منخفضة / تنظيف برمجي (`Low / Cleanup`)
11. **تنظيف الشيفرة الميتة وتوحيد الهوية**:
    - إزالة `_logs` غير المستخدم في `LocalAccountingApiServer.kt` أو عرض شاشة تشخيص خاصة بالمطورين لمتابعته.
    - توحيد تسمية النظام ونطاقات البريد الافتراضية (`@albasit.sa` مقابل `@almizan.sa`) بين `README` و`Seed` و`SettingsScreen`.
    - إضافة اختبارات Compose UI (`createComposeRule`) لمسارات الدخول وإنشاء الفواتير والجرد في `app/src/test`.
