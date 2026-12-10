package com.ocr.fastscan.utils

import java.math.BigDecimal
import java.math.RoundingMode

internal object RegistrationWeight {
    fun parseGross(raw: String): Double? = raw.trim().replace(',', '.').toDoubleOrNull()
        ?.takeIf { it.isFinite() && it > 0.0 }

    fun calculateVolume(length: Int, width: Int, height: Int, divider: Double): Double? {
        if (length <= 0 || width <= 0 || height <= 0 || !divider.isFinite() || divider <= 0.0) return null
        val weight = (length.toDouble() * width * height) / divider
        if (!weight.isFinite()) return null
        return BigDecimal.valueOf(weight).setScale(2, RoundingMode.HALF_UP).toDouble()
    }
}
