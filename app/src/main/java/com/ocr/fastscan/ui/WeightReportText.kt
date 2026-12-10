package com.ocr.fastscan.ui

import android.content.Context
import com.ocr.fastscan.R

internal fun Context.formatVolumetricWeight(weight: Double?): String =
    weight?.takeIf { it.isFinite() && it >= 0.0 }?.let { getString(R.string.volume_weight, it) }
        ?: getString(R.string.volumetric_weight_missing)

internal fun Context.formatVolumetricTotal(total: VolumetricWeightTotal): String {
    val weight = formatVolumetricWeight(total.kilograms.takeIf { total.known > 0 })
    return if (total.known < total.count) {
        getString(R.string.report_volume_coverage, weight, total.known, total.count)
    } else weight
}
