# Proguard rules for EarBridge
-keepattributes *Annotation*
-keepclassmembers class * {
    @com.google.firebase.ai.type.PublicPreviewAPI *;
}
