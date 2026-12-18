# Keep Kotlin Serialization & Protocol models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.os404.connect.core.protocol.**$$serializer { *; }
-keepclassmembers class com.os404.connect.core.protocol.** { *** Companion; }

# Keep BouncyCastle & Conscrypt crypto classes
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.** { *; }
