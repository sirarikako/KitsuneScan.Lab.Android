package com.kitsunescan.restoration

import android.graphics.Bitmap

/**
 * Mandatory L2 output grid standardization: unconditionally restores inference-resolution
 * output back to the caller's L1 input dimensions (inputWidth x inputHeight) with no opt-out toggle.
 */
object OutputGrid {
    const val MAX_INFERENCE_PIXELS: Long = InferenceScaleAdapter.MAX_PIXELS

    fun restoreToInput(
        inferenceResult: Bitmap,
        inputWidth: Int,
        inputHeight: Int,
        interpolation: ScaleInterpolation
    ): Bitmap {
        require(inputWidth > 0 && inputHeight > 0) {
            "Invalid input dimensions: ${inputWidth}x${inputHeight}"
        }
        require(!inferenceResult.isRecycled && inferenceResult.width > 0 && inferenceResult.height > 0) {
            "Invalid or recycled inference bitmap"
        }
        val restored = InferenceScaleAdapter.resizeTo(
            source = inferenceResult,
            targetWidth = inputWidth,
            targetHeight = inputHeight,
            method = interpolation
        )
        check(restored.width == inputWidth && restored.height == inputHeight) {
            "OutputGrid failed to restore exact input dimensions"
        }
        return restored
    }
}
