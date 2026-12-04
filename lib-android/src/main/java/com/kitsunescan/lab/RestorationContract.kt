package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.android.BuildConfig
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** The input bitmap and file remain owned by the caller; do not mutate them during processing. */
data class ModelPackage(val id:String, val version:String, val sha256:String, val file:File, val tile:Int,
                        val schemaVersion:Int=1, val capabilities:ModelCapabilities=ModelCapabilities()) {
    init { require(id.isNotBlank() && version.isNotBlank() && sha256.matches(Regex("[0-9a-f]{64}")) && tile in listOf(256,512) && schemaVersion==1) }
    fun verify() {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer=ByteArray(65536)
            while(true) { val n=input.read(buffer); if(n<0) break; digest.update(buffer,0,n) }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) }==sha256) { "Model SHA-256 mismatch" }
    }
}

data class ProcessingProfile(
    val id:String="strnet2-experimental", val version:Int=1, val schemaVersion:Int=1,
    val window:Int=101, val offset:Int=10, val scale:Double=1.0,
    val interpolation:ScaleInterpolation=ScaleInterpolation.BICUBIC,
    val scaleWindow:Boolean=false
) {
    init {
        require(id.isNotBlank() && version>0 && schemaVersion==1)
        require(window in 11..151 && window%2==1 && offset in 0..30 && scale in InferenceScaleAdapter.FACTORS)
    }
}
data class RuntimeConfig(
    val backend:Backend=Backend.CPU, val threads:Int=4, val strict:Boolean=false,
    val blendMode:BlendMode=BlendMode.NATIVE, val reuseSession:Boolean=true,
    val nativeLibraryDir:String="", val diagnostics:Boolean=false, val sampleEvery:Int=8,
    val schemaVersion:Int=1, val selection:BackendSelection=BackendSelection.EXPLICIT
) {
    init { require(threads>0 && sampleEvery in listOf(1,8) && schemaVersion==1) }
}

/** Existing explicit CPU default is retained; production callers may request AUTO. */
enum class BackendSelection { EXPLICIT, AUTO }
enum class BackendRequest { AUTO, CPU, NPU, GPU, XNNPACK }
data class ModelCapabilities(val schemaVersion:Int=1,val coordinatePreserving:Boolean=false,
                             val supportsHtp:Boolean=true) {
    init { require(schemaVersion==1) }
}
data class BackendCapability(val backend:Backend,val available:Boolean,
                             val requiresModelVerification:Boolean)
object EngineIdentity {
    const val ID="kitsunescan-android"
    val version:String get()=BuildConfig.ENGINE_VERSION
    // Candidate spec is intentionally not frozen until actual acceptance.
    val pipelineVersion:Int?=null
    const val pipelineVariant="strnet2-l2-candidate-v1"
    const val experimental=true
}
data class ExecutionMetadata(val requestedBackend:Backend, val actualProviders:Map<String,ProviderStats>,
                             val sessionHit:Boolean, val actualBackend:Backend=requestedBackend,
                             val request:BackendRequest=BackendRequest.valueOf(requestedBackend.name),
                             val wholeRunFallbackReason:String?=null) {
    val verificationScope:String get()=if(sessionHit) "cached_session_first_tile" else "current_session_first_tile"
    val fallbackOccurred:Boolean get()=wholeRunFallbackReason!=null
    val mixedExecution:Boolean get()=actualProviders.size>1
}
enum class AlignmentSemantics { INPUT_GRID_RESTORED_CONTENT_UNVERIFIED }
data class CoordinateMapping(val inferenceScaleX:Double,val inferenceScaleY:Double,
                             val pixelCenterConvention:String="half_pixel",
                             val alignment:AlignmentSemantics=AlignmentSemantics.INPUT_GRID_RESTORED_CONTENT_UNVERIFIED)
data class EffectiveConfig(val profile:ProcessingProfile, val runtime:RuntimeConfig, val tile:Int,
                           val inputWidth:Int, val inputHeight:Int, val inferenceWidth:Int, val inferenceHeight:Int,
                           val effectiveWindow:Int, val outputWidth:Int=inputWidth,val outputHeight:Int=inputHeight,
                           val mapping:CoordinateMapping=CoordinateMapping(inferenceWidth.toDouble()/inputWidth,
                               inferenceHeight.toDouble()/inputHeight),
                           val outputInterpolation:ScaleInterpolation=profile.interpolation,
                           val schemaVersion:Int=1)
data class RestorationOutput(val images:LabResult, val effectiveConfig:EffectiveConfig,
                             val modelId:String,val modelVersion:String,val modelSha256:String,
                             val inferenceResult:Bitmap?=null) {
    val engineId:String get()=EngineIdentity.ID
    val engineVersion:String get()=EngineIdentity.version
    val pipelineVersion:Int? get()=EngineIdentity.pipelineVersion
    val pipelineVariant:String get()=EngineIdentity.pipelineVariant
    val experimental:Boolean get()=EngineIdentity.experimental
    val alignment:AlignmentSemantics get()=effectiveConfig.mapping.alignment
}
enum class LifecycleSignal { BACKGROUND_IDLE, MEMORY_PRESSURE }

/** Caller owns returned bitmaps (deduplicate identical references). Input is never recycled.
 * Each instance serializes restore/release. A callback must not reenter or release it.
 * The scheduled idle release takes the same lock as inference; no native call is interrupted.
 */
class AndroidRestorationEngine(private val idleTimeoutMs:Long=120_000):AutoCloseable {
    init { require(idleTimeoutMs>0) }
    private val cache=SessionCache()
    private val timer=java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task,"restoration-idle").apply { isDaemon=true }
    }.apply { removeOnCancelPolicy=true }
    private var pending:java.util.concurrent.ScheduledFuture<*>?=null
    private var generation=0L
    private var closed=false
    private var active=false
    private fun guard() { check(!active) { "Engine callback must not reenter or release" } }
    private fun cancelIdle() { generation++; pending?.cancel(false); pending=null }
    private fun scheduleIdle() {
        cancelIdle()
        if(!cache.hasVerifiedSession || closed) return
        val ticket=generation
        pending=timer.schedule({
            synchronized(this) {
                if(ticket==generation && !active && !closed) { cache.close(); pending=null }
            }
        },idleTimeoutMs,java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    @Synchronized
    fun capabilities(nativeLibraryDir:String):List<BackendCapability> {
        guard(); check(!closed)
        val available=Backend.available(nativeLibraryDir)
        return listOf(Backend.CPU,Backend.NPU).map { BackendCapability(it,it in available,it==Backend.NPU) }
    }
    @Synchronized
    fun hasCachedSession():Boolean { guard(); return cache.hasVerifiedSession }
    @Synchronized
    fun restore(model:ModelPackage, source:Bitmap, profile:ProcessingProfile, runtime:RuntimeConfig,
                cancelled:()->Boolean={false}, progress:(Int,Int)->Unit={_,_->}):RestorationOutput {
        guard(); check(!closed) { "Engine closed" }
        active=true; cancelIdle()
        try {
            if(cancelled()) throw CancellationException()
            model.verify()
            val plan=InferenceScaleAdapter.plan(source.width,source.height,0,profile.scale)
            val window=InferenceScaleAdapter.window(profile.window,profile.scale,profile.scaleWindow)
            if(!runtime.reuseSession) cache.close()
            val auto=runtime.selection==BackendSelection.AUTO
            val requested=if(auto) BackendRequest.AUTO else BackendRequest.valueOf(runtime.backend.name)
            val npuAvailable=model.capabilities.supportsHtp &&
                Backend.NPU in Backend.available(runtime.nativeLibraryDir)
            if(!auto && runtime.backend==Backend.NPU)
                require(npuAvailable) { "Requested HTP unavailable or incompatible model" }
            var chosen=if(auto) (if(npuAvailable) Backend.NPU else Backend.CPU) else runtime.backend
            var fallback=if(auto && !npuAvailable) "HTP unavailable or unsupported by model" else null
            val scaled=InferenceScaleAdapter.resize(source,plan,profile.interpolation)
            try {
                var emitted=false
                fun run(backend:Backend):LabResult = Engine.run(model.file,scaled,model.tile,window,profile.offset,
                    runtime.threads,cancelled,backend,runtime.nativeLibraryDir,runtime.strict,runtime.blendMode,
                    runtime.sampleEvery,if(runtime.reuseSession) cache else null,model.sha256,runtime.diagnostics) { done,total ->
                        emitted=true; progress(done,total)
                    }
                val raw=try { run(chosen) } catch(e:Exception) {
                    // Only backend/session failures before visible tile progress can retry an entire page.
                    // Do not catch cancellation, callback failures, invalid inputs or OOM.
                    if(!auto || chosen!=Backend.NPU || emitted || cancelled() ||
                        (e !is ai.onnxruntime.OrtException && e !is BackendVerificationException)) throw e
                    cache.close(); chosen=Backend.CPU; fallback="HTP initialization/first-tile verification failed: "+e.javaClass.simpleName
                    run(chosen)
                }
                var output:Bitmap?=null
                try {
                    if(cancelled()) throw CancellationException()
                    output=ContentProtection.restoreInputGrid(raw.result,source.width,source.height,profile.interpolation)
                    if(cancelled()) throw CancellationException()
                    val execution=checkNotNull(raw.execution).copy(requestedBackend=if(auto) Backend.NPU else runtime.backend,
                        request=requested,actualBackend=chosen,wholeRunFallbackReason=fallback)
                    val result=raw.copy(result=checkNotNull(output),execution=execution)
                    val diagnosticRaw=if(runtime.diagnostics) raw.result else null
                    if(!runtime.diagnostics && output!==raw.result) raw.result.recycle()
                    return RestorationOutput(result,EffectiveConfig(profile,runtime,model.tile,source.width,source.height,
                        scaled.width,scaled.height,window),model.id,model.version,model.sha256,diagnosticRaw)
                } catch(e:Throwable) {
                    if(output!=null && output!==raw.result) output.recycle()
                    raw.result.recycle(); raw.preprocessed?.recycle(); raw.score?.recycle()
                    throw e
                }
            } finally { if(scaled!==source) scaled.recycle() }
        } finally {
            active=false
            scheduleIdle()
        }
    }
    @Synchronized
    fun releaseSession() { guard(); cancelIdle(); cache.close() }
    @Synchronized
    fun signal(signal:LifecycleSignal) { guard(); if(!closed) releaseSession() }
    @Synchronized
    override fun close() { guard(); if(closed) return; closed=true; cancelIdle(); try { cache.close() } finally { timer.shutdownNow() } }
}
