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
Lite تستخدم package name مختلفًا (`com.me.downloader.lite`). يجب تسجيل تطبيق Android ثانٍ بهذا الاسم في Firebase، وإضافة SHA-1 نفسه، ثم دمج بيانات العميل الثانية في ملف Google Services أو إعداد ملف variant خاص بها. لم يتم تفعيل بناء Lite في GitHub Actions مؤقتًا حتى لا يفشل البناء بسبب ملف Firebase غير المطابق.

## ملاحظات أمان
- ملف `google-services.json` يحتوي إعدادات تطبيق عامة ومفتاح API مقيّدًا، وليس كلمة مرور حسابك. لا ترفع أي ملفات cookies أو مفاتيح توقيع خاصة إلى المستودع.
- تسجيل الدخول لا يمنح yt-dlp تلقائيًا جلسة YouTube. استيراد cookies ميزة منفصلة وتظل محلية ومشفرة على الجهاز.

## حدود الاختبار الحالية
لا تتوفر بيئة Android SDK/Gradle في بيئة التحرير الحالية، لذلك لم يتم الادعاء بأن APK تم بناؤه أو أن تسجيل الدخول اختُبر على جهاز فعلي. يجب اعتبار GitHub Actions أول اختبار بناء فعلي.
