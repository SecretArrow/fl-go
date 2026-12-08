# No JNI boundary anymore: the core is pure Kotlin (fl-go), so no Rust keep rules.

# Kotlinx serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.secretarrow.flgo.**$$serializer { *; }
-keepclassmembers class com.secretarrow.flgo.** { *** Companion; }
-keepclasseswithmembers class com.secretarrow.flgo.** { kotlinx.serialization.KSerializer serializer(...); }

# Room entities are accessed through generated code (no reflection), but keep
# the DAO/DB names for readable crash logs.
-keepnames class com.secretarrow.flgo.core.data.db.** { *; }

# ZXing (reflection-free but harmless to keep its entry points)
-keep class com.google.zxing.** { *; }

# OkHttp (R8 rule shipped with the library; kept explicit for release determinism)
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
