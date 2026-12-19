-keep class com.philj56.gbcc.SettingsFragment {
	<init>();
}

-keep class com.philj56.gbcc.romm.** { *; }
-keep class com.philj56.gbcc.emu.** { *; }

# OkHttp & Commons Compress optional runtime dependencies
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.**
-dontwarn org.brotli.**
-dontwarn java.nio.file.**

# For readable stack traces
-renamesourcefileattribute SourceFile
-keepattributes SourceFile, LineNumberTable

-repackageclasses ''
-allowaccessmodification
