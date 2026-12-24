-keep public class * extends java.lang.Exception

-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

-dontwarn android.media.LoudnessCodecController$OnLoudnessCodecUpdateListener
-dontwarn android.media.LoudnessCodecController
-dontwarn org.slf4j.impl.StaticLoggerBinder

# LiteRT calls getters such as SamplerConfig.getTopK() through JNI by name.
-keep class com.google.ai.edge.litertlm.** { *; }
