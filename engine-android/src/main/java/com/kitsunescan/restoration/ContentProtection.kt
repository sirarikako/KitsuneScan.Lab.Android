package com.kitsunescan.restoration

import android.graphics.Bitmap

enum class ContentProtectionStrategy {
    NONE
}

/**
 * Reserved L2 P2 content-protection submodule boundary (distinct from OutputGrid.restoreToInput).
 * Currently NONE only: keep this boundary after composition for both initial and cached runs.
 * Any future strategy requiring additional inputs must extend the retained-artifact contract.
 * Unverified automatic region-protection strategies must never be enabled by default.
 */
internal object ContentProtection {
    fun apply(
        strategy: ContentProtectionStrategy,
        inferenceRestored: Bitmap
    ): Bitmap = when (strategy) {
        ContentProtectionStrategy.NONE -> inferenceRestored
    }
}
