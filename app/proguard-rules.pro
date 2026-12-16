# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class io.github.steve_linux.photograin.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# Called by name from native code (ai_jni.cpp) while the AI noise reduction runs.
-keep interface io.github.steve_linux.photograin.data.AiDenoiser$Progress { boolean step(int, int); }
