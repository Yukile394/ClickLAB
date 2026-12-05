# Shell yetkisiyle app_process ile başlatılan sunucu: ismi ve yöntemleri korunmalı.
-keep class com.clicklab.app.server.** { *; }
-keep class io.github.muntashirakon.adb.** { *; }
-keep class org.conscrypt.** { *; }
-keep class sun.security.x509.** { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn org.conscrypt.**
-dontwarn sun.security.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
