# MAS STORE — تطبيق أندرويد (Android Wrapper)

تطبيق أندرويد أصلي خفيف (Kotlin) بيحوّل متجر **MAS STORE** الحي على الويب إلى ملف APK حقيقي قابل للتثبيت على أي موبايل أندرويد.

- **رابط المتجر اللي التطبيق بيفتحه:** `https://mas-store-six.vercel.app`
- **اسم الحزمة (Package):** `com.mas.store` — نفس الاسم الموجود في ملف `.well-known/assetlinks.json` بتاع المتجر.
- **إصدار التطبيق:** versionName ‏`1.0` و versionCode ‏`1` (من `app/build.gradle.kts`).

## التطبيق بيعمل إيه؟

المتجر نفسه (الواجهة وقاعدة بيانات Supabase) بيفضل على الويب زي ما هو، والتطبيق بيضيف اللي المتصفح مش بيعرف يعمله كويس:

- **تثبيت مباشر للتطبيقات والألعاب:** تنزيل ملف الـ APK في الخلفية مع نسبة تقدم، التحقق من بصمة SHA-256 لو المتجر بعتها، وبعدين فتح مثبّت النظام بضغطة واحدة.
- **فتح التطبيقات المثبتة** من جوه المتجر، ومعرفة هل التطبيق مثبت أصلًا.
- **إشعارات أصلية**، مشاركة روابط المنتجات، فتح مواقع المنتجات جوه التطبيق من غير شريط عنوان.
- **تسجيل الدخول بجوجل:** صفحة Google بتتفتح في المتصفح الحقيقي، والنتيجة بترجع للتطبيق عبر الرابط العميق `masstore://auth`.

## إزاي المتجر بيكتشف إنه شغال جوه التطبيق؟

التطبيق بيعرّض للصفحة كائن جافاسكربت اسمه **`window.MASAndroid`** — وده بالظبط اللي ملف `app.js` بتاع المتجر بيدوّر عليه وبيستدعي دواله:

| الدالة | بتعمل إيه |
|---|---|
| `install(url, id, title, sha256)` | تبدأ تنزيل وتثبيت ملف APK |
| `cancel(id)` | تلغي تنزيل/تثبيت جاري |
| `getActive()` | بترجع JSON بالتنزيلات الجارية ونسبة كل واحد |
| `isInstalled(pkg)` / `open(pkg)` | هل التطبيق مثبت؟ وفتحه |
| `openExternal(url)` | فتح رابط في المتصفح الخارجي (بيستخدمها دخول جوجل) |
| `openSite(url, title)` | فتح موقع منتج جوه التطبيق |
| `notify(title, body)` / `setNotify(on)` | إشعارات أصلية وتفعيلها/إيقافها |
| `getVersion()` / `getVersionCode()` | إصدار التطبيق (بيستخدمها فحص تحديثات المتجر) |
| `getDeviceId()` | معرّف ثابت للجهاز |
| `getFcmToken()` | بترجع نص فاضي — النسخة الخفيفة دي من غير Firebase، فالمتجر بيتخطى تسجيل توكن الدفع وبيكمل عادي |
| `share(title, url)` | مشاركة أصلية من النظام |

والأحداث بترجع للصفحة عبر `window.onNativeEvent(json)` بأنواع: `progress` و`installing` و`confirm` و`done` و`cancelled` و`permission` و`error` و`pkgchanged` — نفس الأنواع اللي `app.js` بيعالجها.

> **مهم:** لو غيّرت في `app.js` اسم العلامة اللي المتجر بيدوّر عليها أو أسماء الدوال، لازم تطابقها هنا: الاسم بيتحدد في `MainActivity` عند `addJavascriptInterface(..., "MASAndroid")` والدوال موجودة في `MasAndroidBridge.kt`. كمان التطبيق بيضيف لاحقة `MASStoreApp/1.0` على الـ User Agent كعلامة إضافية.

## تغيير رابط المتجر

الرابط ثابت واحد في `MainActivity.kt`:

```kotlin
const val STORE_URL = "https://mas-store-six.vercel.app"
```

غيّره هناك بس، وكل حاجة (بما فيها فحص النطاقات الداخلية والروابط العميقة) هتتظبط على أساسه — راجع كمان `STORE_HOST` وفلتر الروابط في `AndroidManifest.xml` لو النطاق نفسه اتغير.

## بناء الـ APK على GitHub Actions

1. ارفع المشروع ده على ريبو GitHub (الملفات كلها نصية UTF-8، مفيش ملفات ثنائية).
2. أي Push على فرع `main` بيشغّل تلقائيًا Workflow اسمه **Build Debug APK** (ملف `.github/workflows/build-apk.yml`)، أو شغّله يدويًا من تبويب **Actions → Build Debug APK → Run workflow**.
3. الـ Workflow بيجهّز JDK 17 و Gradle 8.7 وينفّذ `gradle assembleDebug`.
4. بعد النجاح هتلاقي ملف الـ APK في **Artifacts** باسم **`mas-store-debug-apk`** — نزّله وثبّته على الموبايل.

البناء المحلي (اختياري) بنفس الأمر بعد تثبيت Android SDK و JDK 17:

```bash
gradle assembleDebug
# الناتج: app/build/outputs/apk/debug/app-debug.apk
```

> المشروع مفيهوش `gradle-wrapper.jar` (ملف ثنائي) عن قصد؛ الـ CI بيستخدم Gradle 8.7 المثبت، ولو فتحته في Android Studio هيولّد الـ Wrapper تلقائيًا.

## ملحوظة البصمة وملف assetlinks.json

ملف `.well-known/assetlinks.json` على موقع المتجر متسجل فيه بصمة SHA-256 لمفتاح توقيع معين. روابط المنتجات (`https://mas-store-six.vercel.app/p/...`) مش هتتفتح تلقائيًا جوه التطبيق (Android App Links) إلا لو الـ APK متوقّع **بنفس المفتاح** صاحب البصمة دي:

- لو عندك الـ keystore الأصلي: وقّع بيه نسخة الـ release.
- لو هتوقّع بمفتاح جديد (أو مفتاح الـ debug اللي GitHub Actions بيولّده): خد بصمة المفتاح الجديد وحطها في `assetlinks.json` على الموقع بدل/جنب البصمة الحالية، وبعدها الروابط هتتحقق وتشتغل.
- رابط تسجيل جوجل `masstore://auth` مش محتاج البصمة دي وبيشتغل على طول لأنه scheme خاص بالتطبيق.

## خطوات جاية مقترحة

1. ارفع المشروع وابنِ أول APK من Actions وجرّبه على موبايلك: افتح منتج، حمّل لعبة، وثبّتها من جوه التطبيق.
2. جرّب «فتح» لتطبيق مثبت، وجرّب تسجيل الدخول بجوجل مرة (بيفتح المتصفح وبيرجع بالتطبيق).
3. للإصدار الرسمي: اعمل keystore خاص بيك، وقّع نسخة release، وحدّث بصمته في `assetlinks.json`.
4. لو عايز إشعارات دفع (Push) والمتجر مقفول تمامًا: دي محتاجة إضافة Firebase للمشروع وتفعيل `getFcmToken()` — مش موجودة في النسخة الخفيفة دي عن قصد.

## بنية المشروع

```
app/src/main/java/com/mas/store/
├── MainActivity.kt        الشاشة الرئيسية والـ WebView والروابط العميقة
├── MasAndroidBridge.kt    واجهة window.MASAndroid اللي المتجر بيكلمها
├── ApkInstaller.kt        تنزيل الـ APK بالتقدم + التحقق من البصمة + التثبيت
└── SiteViewerActivity.kt  عارض مواقع المنتجات جوه التطبيق
.github/workflows/build-apk.yml   بناء الـ APK على GitHub Actions
```
