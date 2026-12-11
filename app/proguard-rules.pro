# kotlinx.serialization: keep generated serializers of @Serializable classes.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.hoiekim.turnip.** {
    *** Companion;
}
-keepclasseswithmembers class com.hoiekim.turnip.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# LiteRT reaches its Java classes from native code.
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
