package com.ocr.fastscan.utils

import android.app.Activity
import android.content.Context
import android.os.Build
import android.widget.Toast
import com.ocr.fastscan.R
import androidx.preference.PreferenceManager
import java.io.OutputStream
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*

class PrintHelper(private val activity: Activity) {

    private val context: Context = activity
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    /**
     * Прямая печать этикетки заказа (ZPL)
     */
    fun printLabel(
        trackingNumber: String,
        clientCode: String,
        client: String,
        grossWeight: Double?,
        length: Int? = null,
        width: Int? = null,
        height: Int? = null,
        volumetricWeight: Double? = null,
        orderNumber: String? = null
    ) {
        val printerIp = getPrinterIp()
        if (printerIp.isEmpty()) {
            StatusToast.error(context, R.string.printer_ip_error)
            return
        }

        val widthDots = getPrinterWidth() * 8
        val heightDots = getPrinterHeight() * 8
        val codeBlock = GeneratedOrderLabelLayout.buildCodeBlock(trackingNumber, widthDots)
        val dividerY = 410
        val details = RegistrationLabelDetails.build(
            widthDots, heightDots, clientCode, client, grossWeight, volumetricWeight, length, width, height,
            "${getAppLabel()} · ${context.getString(R.string.label_footer_location)}", orderNumber
        )
        val headerY = 10
        val warehouseIdentity = WarehousePrintIdentityResolver.resolve(getWarehouseCountryCode())

        val zpl = """
            ^XA
            ^PW$widthDots
            ^LL$heightDots
            ^CI28
            ^CF0,40
            ^FO80,$headerY^FD${warehouseIdentity.header}^FS
            $codeBlock
            ^FO80,$dividerY^GB600,3,3^FS
            $details
            ^XZ
        """.trimIndent()
        
        sendToPrinter(printerIp, zpl)
    }

    /**
     * Прямая печать этикетки коробки (ZPL)
     */
    fun printBoxLabel(
        trackingNumber: String,
        grossWeight: String,
        volumetricWeight: String,
        last4: String,
        partialName: String,
        length: String,
        width: String,
        height: String
    ) {
        val printerIp = getPrinterIp()
        if (printerIp.isEmpty()) {
            StatusToast.error(context, R.string.printer_ip_error)
            return
        }

        val widthDots = getPrinterWidth() * 8
        val heightDots = getPrinterHeight() * 8
        val dateStr = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        val appLabel = getAppLabel()
        val footerLocation = context.getString(R.string.label_footer_location)
        val appVersion = getAppVersion()
        val developer = context.getString(R.string.developer_title)
        val weightWarning = buildWeightWarning(grossWeight, 710)
        val warehouseIdentity = WarehousePrintIdentityResolver.resolve(getWarehouseCountryCode())
        
        val zpl = """
            ^XA
            ^PW$widthDots
            ^LL$heightDots
            ^CI28
            ^CF0,50
            ^FO80,40^FD${warehouseIdentity.header}^FS
            ^BY3,3,120
            ^FO80,110^BCN,120,Y,N,N^FD$trackingNumber^FS
            ^FO80,280^A0N,80,80^FD$last4^FS
            ^FO80,370^GB600,3,3^FS
            ^CF0,30
            ^FO80,390^FD${warehouseIdentity.packedIn}: $dateStr^FS
            ^FO80,430^GB600,3,3^FS
            ^FO80,460^A0N,120,120^FD$partialName^FS
            ^CF0,38
            ^FO60,590^FB680,1,0,L,0^FDGross weight: $grossWeight kg^FS
            ^CF0,32
            ^FO60,650^FB680,1,0,L,0^FDVolumetric weight: $volumetricWeight kg^FS
            $weightWarning
            ^CF0,50
            ^FO80,810^FDSizes: ${length}x${width}x$height cm^FS
            ^FO80,870^BQN,2,10^FDQA$trackingNumber^FS
            ^CF0,28
            ^FO360,995^FB340,1,0,L,0^FD$appLabel^FS
            ^CF0,22
            ^FO360,1027^FB340,1,0,L,0^FD$footerLocation^FS
            ^CF0,24
            ^FO360,1057^FB340,1,0,L,0^FDVersion $appVersion^FS
            ^FO360,1087^FB340,1,0,L,0^FDDev: $developer^FS
            ^PQ2
            ^XZ
        """.trimIndent()
        
        sendToPrinter(printerIp, zpl)
    }

    /**
     * Тестовая печать для настроек
     */
    fun printTestLabel() {
        val printerIp = getPrinterIp()
        if (printerIp.isEmpty()) {
            StatusToast.error(context, R.string.printer_ip_error)
            return
        }

        val widthMm = getPrinterWidth()
        val heightMm = getPrinterHeight()
        val widthDots = widthMm * 8
        val heightDots = heightMm * 8

        val testZpl = """
            ^XA
            ^PW$widthDots
            ^LL$heightDots
            ^CI28
            ^CF0,60
            ^FO80,50^FDTEST PRINT^FS
            ^FO80,120^FDZebra ZPL Direct^FS
            ^BY3,3,100
            ^FO80,200^BCN,100,Y,N,N^FD12345678^FS
            ^CF0,40
            ^FO80,350^FDIP: $printerIp^FS
            ^FO80,400^FDSize: ${widthMm}x${heightMm}mm^FS
            ^FO80,450^FDStatus: OK^FS
            ^XZ
        """.trimIndent()
        
        sendToPrinter(printerIp, testZpl)
    }

    private fun getPrinterIp(): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString("printer_ip", "192.168.1.168") ?: "192.168.1.168"
    }

    private fun getPrinterWidth(): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val widthStr = prefs.getString("printer_width", "100") ?: "100"
        return widthStr.toIntOrNull() ?: 100
    }

    private fun getPrinterHeight(): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val heightStr = prefs.getString("printer_height", "150") ?: "150"
        return heightStr.toIntOrNull() ?: 150
    }

    private fun getWarehouseCountryCode(): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(
            LicenseChecker.PREF_COUNTRY_CODE,
            LicenseChecker.DEFAULT_COUNTRY_CODE
        ).orEmpty()
    }

    private fun getAppLabel(): String {
        return context.packageManager.getApplicationLabel(context.applicationInfo).toString()
    }

    private fun getAppVersion(): String {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val versionName = packageInfo.versionName ?: "-"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            "$versionName ($versionCode)"
        } catch (e: Exception) {
            "-"
        }
    }

    private fun buildWeightWarning(weight: String, y: Int): String {
        val numericWeight = weight.trim().replace(',', '.').toDoubleOrNull() ?: return ""
        if (numericWeight <= 25.0) return ""

        return """
            ^FO60,$y^GB680,90,5^FS
            ^FO105,${y + 4}^GC24,4,B^FS
            ^FO101,${y + 28}^GB32,6,6,B^FS
            ^FO97,${y + 34}^GB40,6,6,B^FS
            ^FO93,${y + 40}^GB48,6,6,B^FS
            ^FO89,${y + 46}^GB56,6,6,B^FS
            ^FO85,${y + 52}^GB64,6,6,B^FS
            ^FO83,${y + 58}^GB68,6,6,B^FS
            ^FO83,${y + 64}^GB68,6,6,B^FS
            ^FO85,${y + 70}^GB64,6,6,B^FS
            ^FO87,${y + 76}^GB60,6,6,B^FS
            ^CF0,26
            ^FO92,${y + 46}^FR^FB50,1,0,C,0^FD25+^FS
            ^CF0,38
            ^FO200,${y + 24}^FB530,1,0,C,0^FDWARNING: HEAVY WEIGHT^FS
        """.trimIndent()
    }

    private fun sendToPrinter(ip: String, data: String) {
        scope.launch {
            try {
                val socket = Socket(ip, 9100)
                socket.soTimeout = 5000
                val out: OutputStream = socket.getOutputStream()
                out.write(data.toByteArray(Charsets.UTF_8))
                out.flush()
                socket.close()
                withContext(Dispatchers.Main) {
                    showToast(context.getString(R.string.test_print_result, ip))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    StatusToast.error(context, context.getString(R.string.test_print_error, e.message))
                }
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

internal data class WarehousePrintIdentity(
    val header: String,
    val packedIn: String
)

internal object WarehousePrintIdentityResolver {
    fun resolve(countryCode: String): WarehousePrintIdentity =
        if (countryCode.trim().uppercase(Locale.ROOT) == "US") {
            WarehousePrintIdentity(header = "Onza USA", packedIn = "Packed in USA")
        } else {
            WarehousePrintIdentity(header = "Onza España", packedIn = "Packed in Malaga")
        }
}

internal object GeneratedOrderLabelLayout {
    const val QR_Y = 0
    const val QR_MAGNIFICATION = 9
    const val TRACKING_TEXT_Y = 350
    const val TRACKING_TEXT_HORIZONTAL_MARGIN = 60

    // ONZA + 8 digits uses a version 2 QR: 25 printed modules plus its quiet zone.
    const val QR_PRINTED_MODULES = 25
    const val QR_MODULES_WITH_QUIET_ZONE = 33
    const val MIN_TEXT_GAP_DOTS = 40

    val qrPrintedSizeDots: Int
        get() = QR_PRINTED_MODULES * QR_MAGNIFICATION

    val estimatedQrBottom: Int
        get() = QR_Y + QR_MODULES_WITH_QUIET_ZONE * QR_MAGNIFICATION

    fun qrX(labelWidthDots: Int): Int =
        ((labelWidthDots - qrPrintedSizeDots) / 2).coerceAtLeast(0)

    fun trackingTextWidth(labelWidthDots: Int): Int =
        (labelWidthDots - TRACKING_TEXT_HORIZONTAL_MARGIN * 2).coerceAtLeast(1)

    fun buildCodeBlock(trackingNumber: String, labelWidthDots: Int): String = """
        ^FO${qrX(labelWidthDots)},$QR_Y^BQN,2,$QR_MAGNIFICATION^FDQA,$trackingNumber^FS
        ^CF0,34
        ^FO$TRACKING_TEXT_HORIZONTAL_MARGIN,$TRACKING_TEXT_Y^FB${trackingTextWidth(labelWidthDots)},1,0,C,0^FD$trackingNumber^FS
    """.trimIndent()
}
