# Consumer ProGuard / R8 rules for jetpack-compose-relay (relay-runtime)
-keep class io.github.palindrom615.relay.runtime.query.** { *; }
-keep interface io.github.palindrom615.relay.runtime.query.FragmentRef { *; }
-keep class * implements io.github.palindrom615.relay.runtime.query.FragmentRef { *; }

# kotlinx.serialization: the library declares no @Serializable types, but keep
# generated/app serializers reachable via Companion.serializer() lookups.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class **$$serializer { *; }
-keepclassmembers class ** {
    *** Companion;
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}
