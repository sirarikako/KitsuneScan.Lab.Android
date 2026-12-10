# AGP packages dependencies shared with androidTest in the target APK. The
# target's R8 run cannot see callers in the separate instrumentation APK.
# Preserve the runner's tracing API and the shared Kotlin runtime used by
# AndroidX Test storage and ActivityScenario in this smoke build.
-keep class androidx.tracing.Trace { public static *; }
-keep,allowoptimization class kotlin.** { *; }
-keep,allowoptimization class kotlinx.coroutines.** { *; }

# ActivityScenario's futures and lifecycle dependencies also share classes
# with the target. Preserve the runtime APIs supplied by those dependencies.
-keep,allowoptimization class androidx.concurrent.futures.** { *; }
-keep,allowoptimization interface com.google.common.util.concurrent.ListenableFuture { *; }
-keep,allowoptimization class androidx.lifecycle.Lifecycle { *; }
-keep,allowoptimization class androidx.lifecycle.Lifecycle$* { *; }
-keep,allowoptimization interface androidx.lifecycle.LifecycleOwner { *; }
