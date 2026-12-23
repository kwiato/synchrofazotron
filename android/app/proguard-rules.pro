# kotlinx.serialization, Ktor, OkHttp and Compose ship their own rules.
# Only shrink and optimize: names stay, so a stack trace can be read as it is.
-dontobfuscate
# optional logging backend of Ktor, not on Android
-dontwarn org.slf4j.**
# The JSON models are looked up by reflection; a missing one would only show as
# "the device did not answer" at run time, so they are kept as they are.
-keep class pl.synchrofazotron.core.net.** { *; }
-keep class pl.synchrofazotron.core.prefs.** { *; }
-keep class pl.synchrofazotron.core.jellyfin.** { *; }
