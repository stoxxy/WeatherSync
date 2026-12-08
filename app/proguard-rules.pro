-keep public class * extends java.lang.Exception

# The first line ensures that source file names are hidden (will be named "SourceFile" in stack traces), the second instructs ProGuard to include the line numbers.
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

-dontwarn android.media.LoudnessCodecController$OnLoudnessCodecUpdateListener
-dontwarn android.media.LoudnessCodecController
-dontwarn org.slf4j.impl.StaticLoggerBinder

# LiteRT-LM's JNI layer resolves Kotlin configuration getters such as
# SamplerConfig.getTopK() by their original Java names. R8 cannot see those
# native lookups and otherwise removes or renames the methods, causing ART to
# abort the whole process while creating a conversation.
-keep class com.google.ai.edge.litertlm.** { *; }
