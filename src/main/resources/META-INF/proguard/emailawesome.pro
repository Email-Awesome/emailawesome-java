# Email Awesome Java SDK: consumer keep rules, applied automatically by ProGuard and R8.
# internal.Models loads com.emailawesome.sdk.model.Access reflectively and calls its package-private
# instance() factory; without these rules a shrinker removes or renames them and the SDK fails to initialise.
-keep class com.emailawesome.sdk.model.Access {
    static com.emailawesome.sdk.internal.ModelAccess instance();
}
