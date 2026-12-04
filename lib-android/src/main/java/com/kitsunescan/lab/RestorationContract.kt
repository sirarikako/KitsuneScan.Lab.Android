package com.kitsunescan.lab

import android.graphics.Bitmap
import com.kitsunescan.restoration.android.BuildConfig
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** The input bitmap and file remain owned by the caller; do not mutate them during processing. */
data class ModelPackage(val id:String, val version:String, val sha256:String, val file:File, val tile:Int) {
    init { require(id.isNotBlank() && version.isNotBlank() && sha256.matches(Regex("[0-9a-f]{64}")) && tile in listOf(256,512)) }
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
    val nativeLibraryDir:String="", val diagnostics:Boolean=false, val sampleEvery:Int=8
) {
    init { require(threads>0 && sampleEvery in listOf(1,8)) }
}
object EngineIdentity {
    const val ID="kitsunescan-android"
    val version:String get()=BuildConfig.ENGINE_VERSION
    // No cross-platform specification has been frozen for this Android experiment.
    val pipelineVersion:Int?=null
    const val experimental=true
}
data class ExecutionMetadata(val requestedBackend:Backend, val actualProviders:Map<String,ProviderStats>, val sessionHit:Boolean) {
    val verificationScope:String get()=if(sessionHit) "cached_session_first_tile" else "current_session_first_tile"
    val fallbackOccurred:Boolean get()=requestedBackend!=Backend.CPU && actualProviders.keys.any { it.equals("CPUExecutionProvider",true) }
}
data class EffectiveConfig(val profile:ProcessingProfile, val runtime:RuntimeConfig, val tile:Int,
                           val inputWidth:Int, val inputHeight:Int, val inferenceWidth:Int, val inferenceHeight:Int,
                           val effectiveWindow:Int)
data class RestorationOutput(val images:LabResult, val effectiveConfig:EffectiveConfig,
                             val modelId:String,val modelVersion:String,val modelSha256:String) {
    val engineId:String get()=EngineIdentity.ID
    val engineVersion:String get()=EngineIdentity.version
    val pipelineVersion:Int? get()=EngineIdentity.pipelineVersion
    val experimental:Boolean get()=EngineIdentity.experimental
}
/** Caller owns returned bitmaps. Processing is serialized per instance; close waits for active work.
 * Cancellation is cooperative at tile boundaries; never interrupt an in-flight native call.
 * Input must already be oriented, opaque and at base processing resolution.
 */
class AndroidRestorationEngine:AutoCloseable {
    private val cache=SessionCache()
    private var closed=false
    @Synchronized
    fun restore(model:ModelPackage, source:Bitmap, profile:ProcessingProfile, runtime:RuntimeConfig,
                cancelled:()->Boolean={false}, progress:(Int,Int)->Unit={_,_->}):RestorationOutput {
        check(!closed) { "Engine closed" }
        if(cancelled()) throw CancellationException()
        model.verify()
        val plan=InferenceScaleAdapter.plan(source.width,source.height,0,profile.scale)
        val window=InferenceScaleAdapter.window(profile.window,profile.scale,profile.scaleWindow)
        if(!runtime.reuseSession) cache.close()
        val scaled=InferenceScaleAdapter.resize(source,plan,profile.interpolation)
        try {
            val result=Engine.run(model.file,scaled,model.tile,window,profile.offset,runtime.threads,
                cancelled,runtime.backend,runtime.nativeLibraryDir,runtime.strict,runtime.blendMode,
                runtime.sampleEvery,if(runtime.reuseSession) cache else null,model.sha256,runtime.diagnostics,progress)
            return RestorationOutput(result,EffectiveConfig(profile,runtime,model.tile,source.width,source.height,
                scaled.width,scaled.height,window),model.id,model.version,model.sha256)
        } finally { if(scaled!==source) scaled.recycle() }
    }
    @Synchronized
    fun releaseSession() { cache.close() }
    @Synchronized
    override fun close() { closed=true; cache.close() }
}
