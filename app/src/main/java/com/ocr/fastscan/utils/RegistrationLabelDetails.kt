package com.ocr.fastscan.utils

import java.util.Locale

internal object RegistrationLabelDetails {
    fun build(
        widthDots: Int,
        heightDots: Int,
        clientCode: String,
        clientName: String,
        grossWeight: Double?,
        volumetricWeight: Double?,
        length: Int?,
        width: Int?,
        height: Int?,
        footerText: String,
        orderNumber: String? = null
    ): String = buildString {
        val compact = heightDots < 840
        val margin = minOf(80, widthDots / 8)
        val contentWidth = (widthDots - margin * 2).coerceAtLeast(1)
        val clientY = if (compact) 426 else 450
        val nameY = if (compact) 465 else 520
        val weightY = if (compact) 522 else 650
        val step = if (compact) 24 else 52
        val weightFont = if (compact) 22 else 38
        append("^CF0,${if (compact) 28 else 50}\n")
        append("^FO$margin,$clientY^FB$contentWidth,1,0,L,0^FDClient code: ${safeField(clientCode)}^FS\n")
        append("^CF0,${if (compact) 23 else 35}\n")
        append("^FO$margin,$nameY^FB$contentWidth,2,0,L,0^FDClient name: ${safeField(clientName)}^FS\n")

        val rows = buildList {
            orderNumber?.trim()?.takeIf(String::isNotEmpty)?.let {
                add("Order number: ${safeField(it)}")
            }
            grossWeight?.takeIf { it.isFinite() && it > 0.0 }?.let {
                add("Gross weight: ${formatKg(it)} kg")
            }
            volumetricWeight?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                add("Volumetric weight: ${formatKg(it)} kg")
            }
            if (listOf(length, width, height).all { it != null && it > 0 }) {
                add("Sizes: ${length}x${width}x$height cm")
            }
        }
        append("^CF0,$weightFont\n")
        rows.forEachIndexed { index, row ->
            append("^FO$margin,${weightY + index * step}^FB$contentWidth,1,0,L,0^FD$row^FS\n")
        }
        val footerFont = if (compact) 22 else 28
        val footerY = heightDots - footerFont - 10
        val rowsBottom = if (rows.isEmpty()) nameY + (if (compact) 46 else 70)
            else weightY + (rows.size - 1) * step + weightFont
        if (footerY >= rowsBottom + 6) {
            append("^CF0,$footerFont\n^FO$margin,$footerY^FB$contentWidth,1,0,C,0^FD${safeField(footerText)}^FS")
        }
    }

    private fun formatKg(weight: Double): String = String.format(Locale.US, "%.2f", weight)

    private fun safeField(text: String): String = text.replace(Regex("[\\^~\\r\\n]"), " ")
}
