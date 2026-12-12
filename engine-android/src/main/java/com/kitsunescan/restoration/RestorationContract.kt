package com.kitsunescan.restoration

import ai.onnxruntime.OrtException
import android.graphics.Bitmap
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "Experimental restoration diagnostic or Lab-only API; reserved for Lab and tests, must not be opted in by production KitsuneScan."
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR
)
annotation class ExperimentalRestorationApi

enum class ScaleInterpolation {
    BICUBIC,
    LANCZOS4
}

enum class BackendSelection {
    EXPLICIT,
    AUTO
}

enum class BackendRequest {
    AUTO,
    CPU,
    NPU,
    GPU,
    XNNPACK
}

data class ModelCapabilities(
    val schemaVersion: Int = 1,
    val inputChannels: Int = 3,
    val inputColorSpace: String = SUPPORTED_INPUT_COLOR_SPACE,
    val supportsScoreOutput: Boolean = true,
    val coordinatePreserving: Boolean = false,
    val supportsHtp: Boolean = true
) {
    init {
        require(schemaVersion in EngineIdentity.SUPPORTED_MODEL_SCHEMAS) {
            "Unsupported model capabilities schemaVersion: $schemaVersion"
        }
        require(inputChannels == 3) {
            "Only 3-channel input models are supported: $inputChannels"
        }
        require(inputColorSpace == SUPPORTED_INPUT_COLOR_SPACE) {
            "Unsupported inputColorSpace: $inputColorSpace (expected $SUPPORTED_INPUT_COLOR_SPACE)"
        }
        require(supportsScoreOutput) {
            "Current STRnet2 contract requires score/mask output (supportsScoreOutput=true)"
        }
    }

    companion object {
        const val SUPPORTED_INPUT_COLOR_SPACE: String = "RGB_BINARY_FLOAT01"
    }
}

/** The input file remains owned by the caller and must not be mutated during processing. */
data class ModelPackage(
    val id: String,
    val version: String,
    val sha256: String,
    val file: File,
    val tile: Int,
    val schemaVersion: Int = 1,
    val capabilities: ModelCapabilities = ModelCapabilities()
) {
    init {
        require(id.isNotBlank() && version.isNotBlank())
        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid SHA-256 hex digest" }
        require(tile == 256 || tile == 512)
        require(schemaVersion in EngineIdentity.SUPPORTED_MODEL_SCHEMAS)
    }

    fun verify() {
        require(file.isFile) { "Model file does not exist: ${file.path}" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        require(actual == sha256) { "Model SHA-256 mismatch" }
    }
}

class ProcessingProfile(
    val profileId: String = "strnet2-l2-default",
    val profileVersion: Int = 1,
    val schemaVersion: Int = 1,
    val window: Int = 101,
    val offset: Int = 10,
    val contentProtection: ContentProtectionStrategy = ContentProtectionStrategy.NONE,
    val scale: Double = 1.0,
    val interpolation: ScaleInterpolation = ScaleInterpolation.BICUBIC,
    val scaleWindow: Boolean = false
) {
    init {
        require(profileId.isNotBlank() && profileVersion > 0)
        require(schemaVersion in EngineIdentity.SUPPORTED_PROFILE_SCHEMAS)
        require(window in 11..151 && window % 2 == 1)
        require(offset in 0..30)
        require(scale in InferenceScaleAdapter.FACTORS)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProcessingProfile) return false
        return profileId == other.profileId &&
            profileVersion == other.profileVersion &&
            schemaVersion == other.schemaVersion &&
            window == other.window &&
            offset == other.offset &&
            scale == other.scale &&
            interpolation == other.interpolation &&
            scaleWindow == other.scaleWindow &&
            contentProtection == other.contentProtection
    }

    override fun hashCode(): Int {
        var result = profileId.hashCode()
        result = 31 * result + profileVersion
        result = 31 * result + schemaVersion
        result = 31 * result + window
        result = 31 * result + offset
        result = 31 * result + scale.hashCode()
        result = 31 * result + interpolation.hashCode()
        result = 31 * result + scaleWindow.hashCode()
        result = 31 * result + contentProtection.hashCode()
        return result
    }

    override fun toString(): String =
        "ProcessingProfile(profileId=$profileId, profileVersion=$profileVersion, schemaVersion=$schemaVersion, " +
            "window=$window, offset=$offset, scale=$scale, interpolation=$interpolation, " +
            "scaleWindow=$scaleWindow, contentProtection=$contentProtection)"

    companion object {
        val SUPPORTED_SCALES: List<Double> = InferenceScaleAdapter.FACTORS

        @ExperimentalRestorationApi
        fun experimental(
            profileId: String = "strnet2-experimental",
            profileVersion: Int = 1,
            schemaVersion: Int = 1,
            window: Int = 101,
            offset: Int = 10,
            scale: Double = 1.0,
            interpolation: ScaleInterpolation = ScaleInterpolation.BICUBIC,
            scaleWindow: Boolean = false,
            contentProtection: ContentProtectionStrategy = ContentProtectionStrategy.NONE
        ): ProcessingProfile = ProcessingProfile(
            profileId = profileId,
            profileVersion = profileVersion,
            schemaVersion = schemaVersion,
            window = window,
            offset = offset,
            scale = scale,
            interpolation = interpolation,
            scaleWindow = scaleWindow,
            contentProtection = contentProtection
        )
    }
}

data class RuntimeConfig(
    val selection: BackendSelection = BackendSelection.EXPLICIT,
    val backend: Backend = Backend.CPU,
    val threads: Int = 4,
    val strict: Boolean = false,
    val reuseSession: Boolean = true,
    val nativeLibraryDir: String = "",
    val schemaVersion: Int = 1,
    val cacheDir: File? = null
) {
    init {
        require(threads > 0 && schemaVersion in EngineIdentity.SUPPORTED_RUNTIME_SCHEMAS)
        if (cacheDir != null) {
            require(!cacheDir.exists() || cacheDir.isDirectory) {
                "Runtime cacheDir must be a directory: ${cacheDir.path}"
            }
        }
    }
}

enum class ModelValidationFailure {
    FILE_MISSING,
    SHA256_MISMATCH,
    SESSION_LOAD_FAILED,
    INCOMPATIBLE_CONTRACT
}

sealed interface ModelValidationResult {
    data class Valid(
        val modelId: String,
        val modelVersion: String,
        val modelSha256: String,
        val tile: Int,
        val inputName: String = "image",
        val outputNames: Set<String> = setOf("restored", "mask")
    ) : ModelValidationResult

    data class Invalid(
        val reason: ModelValidationFailure,
        val message: String
    ) : ModelValidationResult
}

@ExperimentalRestorationApi
data class ExperimentalRestorationOptions(
    val blendMode: BlendMode = BlendMode.NATIVE,
    val sampleEvery: Int = 8,
    val quality: QualityInferenceOptions = QualityInferenceOptions(),
    val composition: QualityComposition = QualityComposition()
) {
    init {
        require(sampleEvery == 1 || sampleEvery == 8)
    }
}

/**
 * Diagnostic bitmaps at inference resolution. Owned by the receiver of onDiagnostics;
 * independent from the caller's source bitmap and RestorationOutput.bitmap.
 */
@ExperimentalRestorationApi
data class RestorationDiagnostics(
    val inferenceOriginal: Bitmap,
    val modelInput: Bitmap,
    val inferenceRaw: Bitmap,
    val score: Bitmap,
    val scaleMs: Long,
    val log: String,
    val colorMask: Bitmap? = null,
    val colorResult: Bitmap? = null,
    val inferenceOptions: QualityInferenceOptions = QualityInferenceOptions(),
    val initialComposition: QualityComposition = QualityComposition(),
    val colorPreeraseMs: Long? = null
) {
    fun dispose() {
        listOfNotNull(inferenceOriginal, modelInput, inferenceRaw, score, colorMask, colorResult)
            .distinct()
            .forEach { if (!it.isRecycled) it.recycle() }
    }
}

data class BackendCapability(
    val backend: Backend,
    val available: Boolean,
    val requiresModelVerification: Boolean
)

object EngineIdentity {
    const val ID: String = "kitsunescan-android"
    val version: String get() = BuildConfig.ENGINE_VERSION
    // Candidate specification remains unfrozen until real-device acceptance tags engine-v1.0.0.
    val pipelineVersion: Int? = null
    const val PIPELINE_VARIANT: String = "strnet2-l2-candidate-v1"
    const val EXPERIMENTAL: Boolean = true
    val SUPPORTED_MODEL_SCHEMAS: Set<Int> = setOf(1)
    val SUPPORTED_PROFILE_SCHEMAS: Set<Int> = setOf(1)
    val SUPPORTED_RUNTIME_SCHEMAS: Set<Int> = setOf(1)
}

data class ExecutionMetadata(
    val requestedBackend: BackendRequest,
    val actualBackend: Backend,
    val actualProviders: Map<String, ProviderStats>,
    val sessionHit: Boolean,
    val wholeRunFallbackReason: String? = null,
    val totalMs: Long,
    val ortRunMs: Long,
    val loadMs: Long,
    val prepMs: Long,
    val inferMs: Long,
    val scaleMs: Long,
    val restoreGridMs: Long,
    val tileCount: Int,
    val peakSampledPssMiB: Long,
    val diagnosticSummary: String,
    val modelRunCount: Int = tileCount
) {
    val verificationScope: String
        get() = if (sessionHit) "cached_session_first_tile" else "current_session_first_tile"
    val fallbackOccurred: Boolean
        get() = wholeRunFallbackReason != null
    val mixedExecution: Boolean
        get() = actualProviders.size > 1
}

enum class AlignmentSemantics {
    INPUT_GRID_RESTORED_CONTENT_UNVERIFIED
}

data class CoordinateMapping(
    val inferenceScaleX: Double,
    val inferenceScaleY: Double,
    val pixelCenterConvention: String = "half_pixel",
    val alignment: AlignmentSemantics = AlignmentSemantics.INPUT_GRID_RESTORED_CONTENT_UNVERIFIED
)

data class EffectiveConfig(
    val profile: ProcessingProfile,
    val runtime: RuntimeConfig,
    val tile: Int,
    val inputWidth: Int,
    val inputHeight: Int,
    val inferenceWidth: Int,
    val inferenceHeight: Int,
    val effectiveWindow: Int,
    val outputWidth: Int = inputWidth,
    val outputHeight: Int = inputHeight,
    val mapping: CoordinateMapping = CoordinateMapping(
        inferenceScaleX = inferenceWidth.toDouble() / inputWidth,
        inferenceScaleY = inferenceHeight.toDouble() / inputHeight
    ),
    val outputInterpolation: ScaleInterpolation = profile.interpolation,
    val schemaVersion: Int = 1,
    val binarizationEnabled: Boolean = true,
    val preprocessing: PreprocessingReport? = null
) {
    init {
        require(outputWidth == inputWidth && outputHeight == inputHeight)
    }
}

data class RestorationOutput(
    val bitmap: Bitmap,
    val effectiveConfig: EffectiveConfig,
    val execution: ExecutionMetadata,
    val modelId: String,
    val modelVersion: String,
    val modelSha256: String,
    val binaryReference: BinaryReference? = null,
    val whiteBackground: Int? = null,
    /** Caller-owned, lossless L1 input. Absent for binary and unchanged RGB pages. */
    val rgbReference: Bitmap? = null
) {
    init {
        require(rgbReference == null || (binaryReference == null && rgbReference.width == bitmap.width &&
            rgbReference.height == bitmap.height))
        require(binaryReference == null || (binaryReference.width == bitmap.width && binaryReference.height == bitmap.height))
        require(whiteBackground == null || whiteBackground in 0..255)
        require(
            bitmap.width == effectiveConfig.inputWidth &&
                bitmap.height == effectiveConfig.inputHeight
        ) { "RestorationOutput bitmap dimensions must equal input dimensions" }
    }

    val engineId: String get() = EngineIdentity.ID
    val engineVersion: String get() = EngineIdentity.version
    val pipelineVersion: Int? get() = EngineIdentity.pipelineVersion
    val pipelineVariant: String get() = EngineIdentity.PIPELINE_VARIANT
    val experimental: Boolean get() = EngineIdentity.EXPERIMENTAL
    val alignment: AlignmentSemantics get() = effectiveConfig.mapping.alignment
}

enum class LifecycleSignal {
    BACKGROUND_IDLE,
    MEMORY_PRESSURE,
    MODEL_SWITCHED
}

@OptIn(ExperimentalRestorationApi::class)
internal fun interface RawExecutor {
    fun run(
        model: ModelPackage,
        scaled: Bitmap,
        effectiveWindow: Int,
        profile: ProcessingProfile,
        runtime: RuntimeConfig,
        backend: Backend,
        diagnostics: Boolean,
        blendMode: BlendMode,
        sampleEvery: Int,
        sessionCache: SessionCache?,
        cancelled: () -> Boolean,
        progress: (Int, Int) -> Unit
    ): RawEngineRun
}

/**
 * Thread-safe serialized restoration engine with default 120s idle session release.
 * Caller owns the source bitmap (never mutated or recycled) and returned RestorationOutput.bitmap.
 * Progress and diagnostic callbacks must not reenter or release the engine.
 */
class AndroidRestorationEngine internal constructor(
    private val idleTimeoutMs: Long,
    private val availableBackendsProvider: (String) -> List<Backend>,
    private val rawExecutor: RawExecutor?,
    private val modelValidator: ((File, Int) -> Unit)? = null
) : AutoCloseable {
    constructor(idleTimeoutMs: Long = 120_000L) : this(
        idleTimeoutMs = idleTimeoutMs,
        availableBackendsProvider = Backend::available,
        rawExecutor = null,
        modelValidator = null
    )

    init {
        require(idleTimeoutMs > 0)
    }

    private val cache = SessionCache()
    private val timer = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "restoration-idle").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var pending: ScheduledFuture<*>? = null
    private var generation = 0L
    private var closed = false
    private var active = false

    private fun guard() {
        check(!active) { "Engine callback must not reenter or release" }
    }

    private fun cancelIdle() {
        generation++
        pending?.cancel(false)
        pending = null
    }

    private fun scheduleIdle() {
        cancelIdle()
        if (!cache.hasVerifiedSession || closed) return
        val ticket = generation
        pending = timer.schedule(
            {
                synchronized(this) {
                    if (ticket == generation && !active && !closed) {
                        cache.close()
                        pending = null
                    }
                }
            },
            idleTimeoutMs,
            TimeUnit.MILLISECONDS
        )
    }

    @Synchronized
    fun capabilities(nativeLibraryDir: String): List<BackendCapability> {
        guard()
        check(!closed) { "Engine closed" }
        val available = availableBackendsProvider(nativeLibraryDir)
        return listOf(Backend.CPU, Backend.NPU).map {
            BackendCapability(
                backend = it,
                available = it in available,
                requiresModelVerification = it == Backend.NPU
            )
        }
    }

    /**
     * Validates model file integrity (SHA-256) and ONNX STRnet2 tensor compatibility
     * using a temporary CPU session without affecting any cached inference session.
     */
    @Synchronized
    fun validateModel(model: ModelPackage): ModelValidationResult {
        guard()
        check(!closed) { "Engine closed" }
        if (!model.file.isFile) {
            return ModelValidationResult.Invalid(
                reason = ModelValidationFailure.FILE_MISSING,
                message = "Model file does not exist: ${model.file.path}"
            )
        }
        try {
            model.verify()
        } catch (e: IllegalArgumentException) {
            val reason = if (!model.file.isFile) {
                ModelValidationFailure.FILE_MISSING
            } else {
                ModelValidationFailure.SHA256_MISMATCH
            }
            return ModelValidationResult.Invalid(
                reason = reason,
                message = e.message ?: "Model SHA-256 mismatch"
            )
        } catch (e: Exception) {
            return ModelValidationResult.Invalid(
                reason = ModelValidationFailure.FILE_MISSING,
                message = e.message ?: "Unable to read model file"
            )
        }
        return try {
            val validator = modelValidator ?: SessionCache::validateModelFile
            validator(model.file, model.tile)
            ModelValidationResult.Valid(
                modelId = model.id,
                modelVersion = model.version,
                modelSha256 = model.sha256,
                tile = model.tile
            )
        } catch (e: IllegalArgumentException) {
            ModelValidationResult.Invalid(
                reason = ModelValidationFailure.INCOMPATIBLE_CONTRACT,
                message = e.message ?: "Incompatible ONNX model contract"
            )
        } catch (e: OrtException) {
            ModelValidationResult.Invalid(
                reason = ModelValidationFailure.SESSION_LOAD_FAILED,
                message = e.message ?: "Failed to load ONNX model"
            )
        } catch (e: Exception) {
            ModelValidationResult.Invalid(
                reason = ModelValidationFailure.SESSION_LOAD_FAILED,
                message = e.message ?: "Failed to validate ONNX model"
            )
        }
    }

    @Synchronized
    fun hasCachedSession(): Boolean {
        guard()
        return cache.hasVerifiedSession
    }

    @Synchronized
    fun restore(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile = ProcessingProfile(),
        runtime: RuntimeConfig = RuntimeConfig(),
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): RestorationOutput {
        @OptIn(ExperimentalRestorationApi::class)
        return restoreInternal(
            model = model,
            source = source,
            profile = profile,
            runtime = runtime,
            blendMode = BlendMode.NATIVE,
            sampleEvery = 8,
            onDiagnostics = null,
            cancelled = cancelled,
            progress = progress
        )
    }

    @ExperimentalRestorationApi
    @Synchronized
    fun restore(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile,
        runtime: RuntimeConfig = RuntimeConfig(),
        experimental: ExperimentalRestorationOptions = ExperimentalRestorationOptions(),
        onDiagnostics: ((RestorationDiagnostics) -> Unit)? = null,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): RestorationOutput = restoreInternal(
        model = model,
        source = source,
        profile = profile,
        runtime = runtime,
        blendMode = experimental.blendMode,
        sampleEvery = experimental.sampleEvery,
        onDiagnostics = onDiagnostics,
        cancelled = cancelled,
        progress = progress,
        requestedQuality = experimental.quality,
        composition = experimental.composition
    )

    /** One-shot production restoration. */
    @OptIn(ExperimentalRestorationApi::class)
    @Synchronized
    fun restore(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile,
        runtime: RuntimeConfig,
        options: RestorationOptions,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): RestorationOutput = restoreInternal(
        model, source, profile, runtime, BlendMode.NATIVE, 8, null, cancelled, progress,
        QualityInferenceOptions(mirror = options.mirror, binarizationEnabled = options.binarizationEnabled),
        options.composition, preprocessing = options.preprocessing
    )

    /** Retains an independent Float32 snapshot for repeated production composition. */
    @OptIn(ExperimentalRestorationApi::class)
    @Synchronized
    fun restoreRecomposable(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile = ProcessingProfile(),
        runtime: RuntimeConfig = RuntimeConfig(),
        options: RestorationOptions = RestorationOptions(),
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): RecomposableRestoration {
        require(options.preprocessing == null) { "Use one-shot restore for preprocessing references" }
        return restoreRecomposable(
            model, source, profile, runtime,
            experimental = ExperimentalRestorationOptions(
                quality = QualityInferenceOptions(mirror = options.mirror, binarizationEnabled = options.binarizationEnabled),
                composition = options.composition
            ),
            cancelled = cancelled, progress = progress
        )
    }

    /** One model inference with an explicitly retained Float32 recomposition snapshot. */
    @ExperimentalRestorationApi
    @Synchronized
    fun restoreRecomposable(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile,
        runtime: RuntimeConfig = RuntimeConfig(),
        experimental: ExperimentalRestorationOptions,
        onDiagnostics: ((RestorationDiagnostics) -> Unit)? = null,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): RecomposableRestoration {
        var captured: QualityArtifacts? = null
        val output = restoreInternal(
            model, source, profile, runtime, experimental.blendMode, experimental.sampleEvery,
            onDiagnostics, cancelled, progress, experimental.quality, experimental.composition,
            onArtifacts = { captured = it }
        )
        return RecomposableRestoration(output, experimental.quality, experimental.composition, checkNotNull(captured))
    }

    /** Initial output and previews share a single evaluation of the retained grid.
     * The preview receiver owns every delivered Bitmap, including on failure.
     */
    @ExperimentalRestorationApi
    @Synchronized
    fun restoreRecomposableWithPreviews(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile,
        runtime: RuntimeConfig,
        experimental: ExperimentalRestorationOptions,
        kinds: List<QualityImage>,
        maxEdge: Int = 1600,
        onDiagnostics: ((RestorationDiagnostics) -> Unit)? = null,
        cancelled: () -> Boolean = { false },
        progress: (Int, Int) -> Unit = { _, _ -> },
        onStatistics: ((QualityStatistics) -> Unit)? = null,
        visitor: (QualityImage, Bitmap) -> Unit
    ): RecomposableRestoration {
        require(maxEdge > 0)
        var captured: QualityArtifacts? = null
        val output = restoreInternal(
            model, source, profile, runtime, experimental.blendMode, experimental.sampleEvery,
            onDiagnostics, cancelled, progress, experimental.quality, experimental.composition,
            onArtifacts = { captured = it },
            onEvaluation = { evaluated ->
                for (kind in kinds.distinct()) visitor(kind, evaluated.render(kind, maxEdge))
                onStatistics?.invoke(evaluated.statistics())
            }
        )
        return RecomposableRestoration(output, experimental.quality, experimental.composition, checkNotNull(captured))
    }

    @OptIn(ExperimentalRestorationApi::class)
    private fun restoreInternal(
        model: ModelPackage,
        source: Bitmap,
        profile: ProcessingProfile,
        runtime: RuntimeConfig,
        blendMode: BlendMode,
        sampleEvery: Int,
        onDiagnostics: ((RestorationDiagnostics) -> Unit)?,
        cancelled: () -> Boolean,
        progress: (Int, Int) -> Unit,
        requestedQuality: QualityInferenceOptions = QualityInferenceOptions(),
        composition: QualityComposition = QualityComposition(),
        onArtifacts: ((QualityArtifacts) -> Unit)? = null,
        onEvaluation: ((QualityEvaluation) -> Unit)? = null,
        preprocessing: PreprocessingOptions? = null
    ): RestorationOutput {
        guard()
        check(!closed) { "Engine closed" }
        require(!source.isRecycled && source.width > 0 && source.height > 0) { "Invalid source bitmap" }
        active = true
        cancelIdle()
        try {
            if (cancelled()) throw CancellationException("已取消")
            model.verify()
            val plan = InferenceScaleAdapter.plan(source.width, source.height, profile.scale)
            val effectiveWindow = InferenceScaleAdapter.window(profile.window, profile.scale, profile.scaleWindow)
            if (!runtime.reuseSession) cache.close()

            val auto = runtime.selection == BackendSelection.AUTO
            val requested = if (auto) BackendRequest.AUTO else BackendRequest.valueOf(runtime.backend.name)
            val available = availableBackendsProvider(runtime.nativeLibraryDir)
            val npuAvailable = (auto || runtime.backend == Backend.NPU) &&
                model.capabilities.supportsHtp &&
                Backend.NPU in available
            if (!auto && runtime.backend != Backend.CPU) {
                require(runtime.backend in available && (runtime.backend != Backend.NPU || model.capabilities.supportsHtp)) {
                    "Requested backend ${runtime.backend.name} unavailable or incompatible with model"
                }
            }
            var chosen = if (auto) (if (npuAvailable) Backend.NPU else Backend.CPU) else runtime.backend
            var fallback = if (auto && !npuAvailable) "HTP unavailable or unsupported by model" else null

            val paperStart = SystemClock.elapsedRealtime()
            val paper = preprocessing?.prepare(source, cancelled)
            val paperMs = if (paper == null) 0L else SystemClock.elapsedRealtime() - paperStart
            val base = paper?.bitmap ?: source
            val quality = if (paper == null) requestedQuality else requestedQuality.copy(
                color = paper.report.requested.ink,
                binarizationEnabled = paper.report.actual == PaperMode.GAUSSIAN_BINARY
            )
            val scaleStart = SystemClock.elapsedRealtime()
            var scaledPage: Bitmap? = null
            val scaled = try {
                if (cancelled()) throw CancellationException("已取消")
                InferenceScaleAdapter.resize(base, plan, profile.interpolation).also { scaledPage = it }
            } finally {
                if (base !== source && base !== scaledPage) base.recycle()
            }
            val scaleMs = SystemClock.elapsedRealtime() - scaleStart
            val captureDiagnostics = onDiagnostics != null
            val captureArtifacts = onArtifacts != null || onEvaluation != null || composition.requiresArtifacts()
            var transferredScaledToDiagnostics = false

            try {
                var emitted = false
                fun execute(backend: Backend): RawEngineRun {
                    val sessionRef = if (runtime.reuseSession) cache else null
                    val runner = rawExecutor
                    return if (runner != null) {
                        require(!captureArtifacts && quality == QualityInferenceOptions()) { "Injected executor does not implement quality experiments" }
                        runner.run(
                            model,
                            scaled,
                            effectiveWindow,
                            profile,
                            runtime,
                            backend,
                            captureDiagnostics,
                            blendMode,
                            sampleEvery,
                            sessionRef,
                            cancelled
                        ) { done, total ->
                            emitted = true
                            progress(done, total)
                        }
                    } else {
                        Engine.run(
                            model = model.file,
                            source = scaled,
                            tile = model.tile,
                            window = effectiveWindow,
                            offset = profile.offset,
                            threads = runtime.threads,
                            cancelled = cancelled,
                            backend = backend,
                            nativeLibraryDir = runtime.nativeLibraryDir,
                            strict = runtime.strict,
                            blendMode = blendMode,
                            sampleEvery = sampleEvery,
                            sessionCache = sessionRef,
                            modelIdentity = model.sha256,
                            diagnostics = captureDiagnostics,
                            profileCacheDir = runtime.cacheDir,
                            referenceWidth = source.width,
                            referenceHeight = source.height,
                            quality = quality,
                            captureArtifacts = captureArtifacts
                        ) { done, total ->
                            emitted = true
                            progress(done, total)
                        }
                    }
                }

                val raw = try {
                    execute(chosen)
                } catch (e: Exception) {
                    // Only backend/session failures before visible tile progress can retry the whole page on CPU.
                    if (
                        !auto ||
                        chosen != Backend.NPU ||
                        emitted ||
                        cancelled() ||
                        (e !is OrtException && e !is BackendVerificationException)
                    ) {
                        throw e
                    }
                    cache.close()
                    chosen = Backend.CPU
                    fallback = "HTP initialization/first-tile verification failed: ${e.javaClass.simpleName}"
                    execute(chosen)
                }

                var composedInference: Bitmap? = null
                var protectedInference: Bitmap? = null
                var finalOutput: Bitmap? = null
                var rgbReference: Bitmap? = null
                var diagOriginal: Bitmap? = null
                var diagRaw: Bitmap? = null
                try {
                    if (cancelled()) throw CancellationException("已取消")
                    val evaluated = if (composition.requiresArtifacts() || onEvaluation != null) {
                        checkNotNull(raw.qualityArtifacts).evaluate(composition, cancelled)
                    } else null
                    composedInference = if (composition.requiresArtifacts()) {
                        checkNotNull(evaluated).render(QualityImage.COMPOSED, 0)
                    } else raw.result
                    protectedInference = ContentProtection.apply(profile.contentProtection, composedInference)
                    val restoreStart = SystemClock.elapsedRealtime()
                    finalOutput = OutputGrid.restoreToInput(
                        inferenceResult = protectedInference,
                        inputWidth = source.width,
                        inputHeight = source.height,
                        interpolation = profile.interpolation
                    )
                    val restoreGridMs = SystemClock.elapsedRealtime() - restoreStart
                    // Diagnostics need raw.result and the caller owns finalOutput, but
                    // the temporary inference-resolution composition is no longer needed.
                    listOfNotNull(composedInference, protectedInference).distinct()
                        .filter { it !== raw.result && it !== finalOutput }
                        .forEach { if (!it.isRecycled) it.recycle() }
                    if (cancelled()) throw CancellationException("已取消")

                    val scaleReport = "输入图 ${source.width}×${source.height} → 推理 ${scaled.width}×${scaled.height} → 输出 ${finalOutput.width}×${finalOutput.height} | " +
                        "${profile.scale}× | ${if (scaled === base) "无插值" else profile.interpolation.name} | " +
                        (if (quality.binarizationEnabled) "窗口 ${profile.window} → $effectiveWindow" else "二值化关闭 · RGB 输入") + " | 放大 ${scaleMs}ms · 还原 ${restoreGridMs}ms"
                    val fullLog = "$scaleReport\n${raw.log}" +
                        "\n初始合成模式: ${composition.mode.name} · 分数阈值: ${composition.handwritingThreshold} · 强制擦白阈值: ${composition.hardEraseThreshold} · AI 扩张: ${composition.expansionMode.name}/${composition.dilationRadius}px (推理网格)/${composition.expansionTarget.name}" +
                        "\n连通扩张: seed=${composition.connectedSeedThreshold}, candidate=${composition.connectedCandidateThreshold}, effectiveDistance=${composition.effectiveConnectedMaxDistance}px, nearInk=${composition.connectedRestrictNearOriginalInk}" +
                        "\n残留清理: ${composition.residualCleanup} · 小噪点清理: ${composition.noiseCleanup}" +
                        "\n彩笔预擦除: ${quality.color.enabled} · 颜色: ${quality.color.colors.name} · 方法: ${quality.color.method.name} · 强度: ${quality.color.strength} · 扩张: ${quality.color.dilation}px (推理网格)" +
                        (fallback?.let { "\n自动回退原因: $it" } ?: "")

                    onEvaluation?.invoke(checkNotNull(evaluated))
                    if (cancelled()) throw CancellationException("已取消")
                    if (onDiagnostics != null) {
                        diagOriginal = if (scaled === source) {
                            checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
                        } else {
                            scaled
                        }
                        diagRaw = if (raw.result === finalOutput) {
                            checkNotNull(raw.result.copy(Bitmap.Config.ARGB_8888, false))
                        } else {
                            raw.result
                        }
                        onDiagnostics(
                            RestorationDiagnostics(
                                inferenceOriginal = checkNotNull(diagOriginal),
                                modelInput = checkNotNull(raw.preprocessed),
                                inferenceRaw = checkNotNull(diagRaw),
                                score = checkNotNull(raw.score),
                                scaleMs = scaleMs,
                                log = fullLog,
                                colorMask = raw.colorMask,
                                colorResult = raw.colorResult,
                                inferenceOptions = quality,
                                initialComposition = composition,
                                colorPreeraseMs = raw.colorMs
                            )
                        )
                        transferredScaledToDiagnostics = scaled !== source
                    } else {
                        if (raw.result !== finalOutput) {
                            raw.result.recycle()
                        }
                        raw.preprocessed?.recycle()
                        raw.score?.recycle()
                    }

                    val metadata = ExecutionMetadata(
                        requestedBackend = requested,
                        actualBackend = chosen,
                        actualProviders = raw.providers,
                        sessionHit = raw.sessionHit,
                        wholeRunFallbackReason = fallback,
                        totalMs = raw.totalMs + paperMs,
                        ortRunMs = raw.runMs,
                        loadMs = raw.loadMs,
                        prepMs = raw.prepMs + paperMs,
                        inferMs = raw.inferMs,
                        scaleMs = scaleMs,
                        restoreGridMs = restoreGridMs,
                        tileCount = raw.tileCount,
                        peakSampledPssMiB = raw.peakPssMiB,
                        diagnosticSummary = fullLog,
                        modelRunCount = raw.modelRunCount
                    )
                    onArtifacts?.invoke(checkNotNull(raw.qualityArtifacts))
                    val report = paper?.report?.copy(inkPixels = raw.inkPixels)
                    rgbReference = report?.reference(scaled, raw.repairedInput, source, profile.interpolation)
                    if (report != null && cancelled()) throw CancellationException("已取消")
                    return RestorationOutput(
                        bitmap = checkNotNull(finalOutput),
                        effectiveConfig = EffectiveConfig(
                            profile = profile,
                            runtime = runtime,
                            tile = model.tile,
                            inputWidth = source.width,
                            inputHeight = source.height,
                            inferenceWidth = scaled.width,
                            inferenceHeight = scaled.height,
                            effectiveWindow = effectiveWindow,
                            binarizationEnabled = quality.binarizationEnabled,
                            preprocessing = report
                        ),
                        execution = metadata,
                        modelId = model.id,
                        modelVersion = model.version,
                        modelSha256 = model.sha256,
                        binaryReference = raw.binaryReference,
                        whiteBackground = raw.whiteBackground,
                        rgbReference = rgbReference
                    )
                } catch (t: Throwable) {
                    listOfNotNull(rgbReference, finalOutput, composedInference, protectedInference, diagOriginal, diagRaw, raw.result, raw.preprocessed, raw.score, raw.colorMask, raw.colorResult)
                        .filter { it !== source && it !== scaled }
                        .distinct()
                        .forEach { if (!it.isRecycled) it.recycle() }
                    throw t
                }
            } finally {
                if (scaled !== source && !transferredScaledToDiagnostics && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        } finally {
            active = false
            scheduleIdle()
        }
    }

    @Synchronized
    fun releaseSession() {
        guard()
        cancelIdle()
        cache.close()
    }

    @Synchronized
    fun signal(signal: LifecycleSignal) {
        guard()
        if (!closed) {
            releaseSession()
        }
    }

    @Synchronized
    override fun close() {
        guard()
        if (closed) return
        closed = true
        cancelIdle()
        try {
            cache.close()
        } finally {
            timer.shutdownNow()
        }
    }
}
