# Herdly R8 / ProGuard rules
#
# JSch instantiates cipher, MAC, KEX, compression, signature and key-pair implementations
# reflectively by class name from its config map (Session.setConfig / JSch.config).
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**
-dontwarn org.bouncycastle.**

# Keep kotlinx.serialization generated serializers and companion accessors for model classes.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.herdwatch.model.**$$serializer { *; }
-keepclassmembers class dev.herdwatch.model.** {
    *** Companion;
}
-keepclasseswithmembers class dev.herdwatch.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
