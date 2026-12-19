# Shrink, don't rename: smaller APK without the risks of obfuscation.
-dontobfuscate

# The app itself: services and activities are started by name, ShellService is loaded by Shizuku in its own process.
-keep class dev.phonemcp.** { *; }

# Ktor (the MCP server) and coroutines use reflection and service files in places; keep them whole.
-keep class io.ktor.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keepclassmembers class kotlinx.serialization.json.** { *; }

# Shizuku API and its binder classes.
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# Ktor and its dependencies reference JVM classes Android doesn't have (management beans, slf4j bindings).
-dontwarn **
