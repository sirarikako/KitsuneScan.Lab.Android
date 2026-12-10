# AGP shares androidx.tracing with the target APK. R8 cannot see calls from
# AndroidJUnitRunner in the separately built instrumentation APK.
# Keep only this class and its public static API (including beginSection/endSection)
# with original names. Internal implementation classes can still be optimized.
-keep class androidx.tracing.Trace { public static *; }
