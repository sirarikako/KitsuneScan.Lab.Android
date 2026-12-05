package com.kitsunescan.restoration

import android.graphics.Bitmap

enum class ContentProtectionStrategy {
    NONE
}

/**
 * Reserved L2 P2 content-protection submodule boundary (distinct from OutputGrid.restoreToInput).
 * Unverified automatic region-protection strategies must never be enabled by default.
 */
internal object ContentProtection {
    fun apply(
        strategy: ContentProtectionStrategy,
        inferenceOriginal: Bitmap,
        inferenceRestored: Bitmap,
        scorePixels: IntArray?,
        capabilities: ModelCapabilities
    ): Bitmap = when (strategy) {
        ContentProtectionStrategy.NONE -> inferenceRestored
    }
}
