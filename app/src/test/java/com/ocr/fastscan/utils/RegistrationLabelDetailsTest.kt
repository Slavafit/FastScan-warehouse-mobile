package com.ocr.fastscan.utils

import org.junit.Assert.*
import org.junit.Test

class RegistrationLabelDetailsTest {
    @Test
    fun `prints both independent weights and dimensions on regular and short stock`() {
        for (height in listOf(640, 800, 840, 1200)) {
            val zpl = RegistrationLabelDetails.build(800, height, "KG100", "Client", 2.0, 1.2, 30, 20, 10, "FastScan")
            assertTrue(zpl.contains("Gross weight: 2.00 kg"))
            assertTrue(zpl.contains("Volumetric weight: 1.20 kg"))
            assertTrue(zpl.contains("Sizes: 30x20x10 cm"))
            assertTrue(zpl.contains("^FDFastScan^FS"))
            val yPositions = Regex("\\^FO\\d+,(\\d+)").findAll(zpl).map { it.groupValues[1].toInt() }.toList()
            assertEquals(6, yPositions.size)
            assertTrue(yPositions.zipWithNext().all { (a, b) -> a < b })
            assertTrue(yPositions.last() + 22 < height)
        }
    }

    @Test
    fun `missing dimensions and volume never relabel the gross weight`() {
        val zpl = RegistrationLabelDetails.build(800, 1200, "KG100", "Client", 2.0, null, null, null, null, "FastScan")
        assertTrue(zpl.contains("Gross weight: 2.00 kg"))
        assertFalse(zpl.contains("Volumetric weight"))
        assertFalse(zpl.contains("Sizes:"))
    }
}
