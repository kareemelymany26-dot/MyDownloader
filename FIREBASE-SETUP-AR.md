# إعداد تسجيل الدخول بـ Google وFirebase

## ما تم دمجه
- Firebase Authentication + Google Credential Manager داخل شاشة الإعدادات.
- زر تسجيل الدخول يعرض حسابات Google المتاحة، وليس حساب المطور فقط.
- عرض الحساب الحالي وتسجيل الخروج.
- تسجيل الدخول إلى التطبيق منفصل تمامًا عن YouTube cookies.

## خطوات مطلوبة بعد رفع المشروع إلى GitHub
1. افتح Firebase Console ثم Project settings > Your apps > تطبيق Android `com.me.downloader`.
2. أضف SHA-1 الذي ستطبعه خطوة `Print APK signing certificate SHA-1` في GitHub Actions.
3. تأكد أن Authentication > Sign-in method > Google مفعّل.
4. نزّل `google-services.json` الجديد بعد إضافة SHA-1، واستبدل الملف الموجود في `android/app/src/full/google-services.json`.
5. ارفع التعديل إلى GitHub وشغّل Actions مرة أخرى.
6. نزّل APK من Artifact باسم `MyDownloader-Full-APK` وثبّته على الجهاز.
7. افتح Settings > App account > Continue with Google.

## نسخة Lite
تم تفعيل بناء APK الخاص بـ Lite في GitHub Actions، لكن تسجيل الدخول بـ Google معطّل داخل Lite مؤقتًا حتى لا يستخدم إعدادات Firebase الخاصة بتطبيق Full بالخطأ. السبب أن Lite تستخدم package name مختلفًا (`com.me.downloader.lite`).

لتفعيل تسجيل الدخول في Lite لاحقًا:
1. سجّل تطبيق Android جديدًا داخل مشروع Firebase نفسه بالاسم `com.me.downloader.lite`.
2. أضف SHA-1 وSHA-256 لشهادة توقيع APK نفسها.
3. نزّل ملف `google-services.json` الخاص بتطبيق Lite وضعه في `android/app/src/lite/google-services.json`.
4. بعد ذلك يمكن إزالة تعطيل مهمة Google Services الخاصة بـ Lite وإظهار تسجيل الدخول لها.

## ملاحظات أمان
- ملف `google-services.json` يحتوي إعدادات تطبيق عامة ومفتاح API مقيّدًا، وليس كلمة مرور حسابك. لا ترفع أي ملفات cookies أو مفاتيح توقيع خاصة إلى المستودع.
- تسجيل الدخول لا يمنح yt-dlp تلقائيًا جلسة YouTube. استيراد cookies ميزة منفصلة وتظل محلية ومشفرة على الجهاز.

## حدود الاختبار الحالية
تم إجراء مراجعة ساكنة للتعديلات وإضافة اختبارات MockWebServer لحالات رفض Range أثناء التنزيل واستجابة 200 لطلب الاستكمال. لا تتوفر بيئة Android SDK/Gradle في بيئة التحرير الحالية، لذلك لم يتم الادعاء بأن APK تم بناؤه أو أن تسجيل الدخول اختُبر على جهاز فعلي. يجب اعتبار GitHub Actions أول اختبار بناء فعلي، ثم تثبيت النسختين واختبارهما على جهاز Android.
