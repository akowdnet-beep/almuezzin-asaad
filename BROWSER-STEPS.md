# v1.3.6 — خطوات المتصفح
1. في akowdnet-beep/almuezzin-asaad ارفع/استبدل من الحزمة: index.html, admin.html, README.md, icon-512.png, android/ كاملة (فيها assets محدثة وres/raw/adhan.mp3 وأيقونة التطبيق وأيقونة الإشعارات وversionCode 37 / 1.3.6) و.github/workflows/build.yml كما هو. لا تحذف شيئًا آخر، ولا تنشر BROWSER-STEPS.md. انتبه: حُذف res/drawable/ic_stat_asaad.xml وحلّ محله res/drawable-nodpi/ic_stat_asaad.png وic_notif_asaad.png، فاحذف الـxml القديم من المستودع إن بقي حتى لا يتعارض الاسمان.
2. انتظر GitHub Actions «Build APK» حتى ينجح، نزّل artifact muezzin-asaad-apk وفكّه وأعد muezzin-asaad.apk نفسه.
3. تحقق أن صفحتي GitHub Pages (index/admin) تحدثتا.
تعديل v1.3.6: إصلاح شاشة الإدارة السوداء فقط (حماية من التصميم المحفوظ التالف، عزل أخطاء الرسم، بدء آمن بالافتراضي، خلفية معاينة فاتحة). لا شيء آخر تغيّر عن v1.3.5.
