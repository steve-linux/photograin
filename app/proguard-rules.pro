# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class io.github.steve_linux.photograin.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# Called by name from native code (ai_jni.cpp) while the AI noise reduction runs.
-keep interface io.github.steve_linux.photograin.data.AiDenoiser$Progress { boolean step(int, int); }

# Called by name from native code (vlm_jni.cpp) while the assistant answers.
-keep interface io.github.steve_linux.photograin.data.PhotoAssistant$PieceListener { boolean onPiece(java.lang.String); }
