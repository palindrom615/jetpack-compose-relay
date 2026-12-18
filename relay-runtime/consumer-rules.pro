# Consumer ProGuard / R8 rules for jetpack-compose-relay (relay-runtime)
-keep class io.relaykotlin.runtime.query.** { *; }
-keep interface io.relaykotlin.runtime.query.FragmentRef { *; }
-keep class * implements io.relaykotlin.runtime.query.FragmentRef { *; }
