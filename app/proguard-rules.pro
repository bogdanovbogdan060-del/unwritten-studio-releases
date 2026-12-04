# JNI entry points and callbacks
-keep class studio.unwritten.app.llm.LlamaNative { *; }
-keep interface studio.unwritten.app.llm.LlamaNative$TokenCallback { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
# Kokoro adapter: instantiated by name in UnwrittenApp (only present in -Punwritten.sherpa=true builds)
-keep class studio.unwritten.app.tts.SherpaTtsProvider { public <init>(); }
# Filament (JNI)
-keep class com.google.android.filament.** { *; }
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class studio.unwritten.core.** { *** Companion; }
-keepclasseswithmembers class studio.unwritten.core.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class studio.unwritten.core.**$$serializer { *; }
# Tink (via androidx.security:security-crypto) references compile-time-only annotations that are not
# present at runtime. These are exactly the classes listed in R8's generated missing_rules.txt.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi
-dontwarn javax.annotation.Nullable
-dontwarn javax.annotation.concurrent.GuardedBy
