# NewPipeExtractor (Rhino JS engine)
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.voxtunnel.app.data.model.**$$serializer { *; }
-keepclassmembers class com.voxtunnel.app.data.model.** {
    *** Companion;
}

# OkHttp / ML Kit
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn com.google.mlkit.**
