package com.kitsunescan.lab

import com.kitsunescan.restoration.ExperimentalRestorationApi
import com.kitsunescan.restoration.QualityImage
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalRestorationApi::class)
class LabComparisonTest {
    @Test fun dragOnlyRendersVisibleDynamicImages() {
        val expected = mapOf(
            LabComparison.INPUT_COMPOSED to listOf(QualityImage.COMPOSED),
            LabComparison.INPUT_RAW to emptyList(),
            LabComparison.RAW_COMPOSED to listOf(QualityImage.COMPOSED),
            LabComparison.ORIGINAL_COLOR to emptyList(),
            LabComparison.SCORE_THRESHOLD to listOf(QualityImage.THRESHOLD_MASK),
            LabComparison.COLOR_MASK to emptyList(),
            LabComparison.BASE_FINAL to emptyList(),
            LabComparison.THRESHOLD_EXPANDED to listOf(QualityImage.THRESHOLD_MASK, QualityImage.EFFECTIVE_MASK),
            LabComparison.SCORE_HARD to listOf(QualityImage.HARD_ERASE_MASK),
            LabComparison.INPUT_ERASED to listOf(QualityImage.ACTUAL_ERASED_MASK),
            LabComparison.INPUT_RESIDUAL to emptyList(),
            LabComparison.INPUT_NOISE to emptyList(),
            LabComparison.ORIGINAL_PREPROCESSED to emptyList(),
            LabComparison.BASE_ENHANCED to emptyList(),
            LabComparison.BORDER_BEFORE_AFTER to emptyList(),
            LabComparison.BORDER_MASKS to emptyList(),
            LabComparison.EDGE_SHADOW to emptyList()
        )
        assertEquals(LabComparison.entries.toSet(), expected.keys)
        LabComparison.entries.forEach {
            assertEquals(it.name, expected.getValue(it), it.dragPreviewKinds())
            assertTrue(it.dragPreviewKinds().size <= 2)
        }
    }
}
