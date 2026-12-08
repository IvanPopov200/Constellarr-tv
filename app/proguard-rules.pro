# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.constellarr.tv.**$$serializer { *; }
-keepclassmembers class app.constellarr.tv.** {
    *** Companion;
}
-keepclasseswithmembers class app.constellarr.tv.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep libVLC JNI bindings
-keep class org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**

# Compile-time ErrorProne annotations referenced by Tink (androidx.security:security-crypto)
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi
