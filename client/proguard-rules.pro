# Kwik / agent15 use reflection-free JCA lookups; keep BouncyCastle lightweight API intact.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-keep class tech.kwik.** { *; }
-dontwarn tech.kwik.**

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.pipi.**$$serializer { *; }
-keepclassmembers class com.pipi.** { *** Companion; }
-keepclasseswithmembers class com.pipi.** { kotlinx.serialization.KSerializer serializer(...); }
