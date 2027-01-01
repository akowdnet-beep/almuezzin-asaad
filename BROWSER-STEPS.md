# v1.3.3 — خطوات المتصفح
1. في akowdnet-beep/almuezzin-asaad ارفع/استبدل من الحزمة: index.html, admin.html, README.md, icon-512.png, android/ كاملة (فيها assets محدثة وres/raw/adhan.mp3 وأيقونة التطبيق وأيقونة الإشعارات الجديدة وversionCode 34 / 1.3.3) و.github/workflows/build.yml كما هو. لا تحذف شيئًا آخر، ولا تنشر BROWSER-STEPS.md. انتبه: حُذف res/drawable/ic_stat_asaad.xml وحلّ محله res/drawable-nodpi/ic_stat_asaad.png وic_notif_asaad.png، فاحذف الـxml القديم من المستودع إن بقي حتى لا يتعارض الاسمان.
2. انتظر GitHub Actions «Build APK» حتى ينجح، نزّل artifact muezzin-asaad-apk وفكّه وأعد muezzin-asaad.apk نفسه.
3. تحقق أن صفحتي GitHub Pages (index/admin) تحدثتا.
تعديل v1.3.3: أُضيفت 4733 مدينة وقرية سودانية بإحداثيات OpenStreetMap (المجموع 5292، السودانية 4850). لا شيء آخر تغيّر عن v1.3.2.
