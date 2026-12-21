# Kotlin serialization serializers are retained by the library's consumer rules.
-keepattributes Signature,InnerClasses,EnclosingMethod

# Only release uses this file. Fold away developer routes and their composables.
-assumenosideeffects class io.github.betterzslf.platform.AndroidPlatformKt {
    public static boolean isDeveloperBuild() return false;
}
