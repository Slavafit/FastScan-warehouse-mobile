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
        weight: String,
        length: Int? = null,
        width: Int? = null,
        height: Int? = null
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
        val clientY = 450
        val nameY = 520
        val weightY = 650
        val hasDimensions = listOf(length, width, height).all { it != null && it > 0 }
        val dimensionsBlock = if (hasDimensions) {
            "^CF0,38\n^FO80,720^FB600,1,0,L,0^FDSizes: ${length}x${width}x$height cm^FS"
        } else {
            ""
        }
        val appLabel = getAppLabel()
        val appLabelY = (heightDots - 38).coerceAtLeast(720 + if (hasDimensions) 48 else 0)
        val weightBlock = """
            ^CF0,48
            ^FO80,$weightY^FB600,1,0,L,0^FD${if (hasDimensions) "Volumetric weight" else "Weight"}: $weight kg^FS
        """.trimIndent()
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
            ^CF0,50
            ^FO80,$clientY^FDClient code: $clientCode^FS
            ^CF0,35
            ^FO80,$nameY^FB600,2,0,L,0^FDClient name: $client^FS
            $weightBlock
            $dimensionsBlock
            ^CF0,28
            ^FO80,$appLabelY^FB${(widthDots - 160).coerceAtLeast(1)},1,0,C,0^FD$appLabel^FS
            ^XZ
        """.trimIndent()
        
        sendToPrinter(printerIp, zpl)
    }

    /**
     * Прямая печать этикетки коробки (ZPL)
     */
    fun printBoxLabel(
        trackingNumber: String,
        weight: String,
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
        val appVersion = getAppVersion()
        val developer = context.getString(R.string.developer_title)
        val weightWarning = buildWeightWarning(weight, 740)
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
            ^FO80,330^A0N,80,80^FD$last4^FS
            ^FO80,420^GB600,3,3^FS
            ^CF0,30
            ^FO80,440^FD${warehouseIdentity.packedIn}: $dateStr^FS
            ^FO80,480^GB600,3,3^FS
            ^FO80,510^A0N,120,120^FD$partialName^FS
            ^CF0,50
            ^FO80,660^FDWeight total: $weight kg^FS
            $weightWarning
            ^CF0,50
            ^FO80,860^FDSizes: ${length}x${width}x$height cm^FS
            ^FO80,880^BQN,2,10^FDQA$trackingNumber^FS
            ^CF0,28
            ^FO360,1045^FB340,1,0,L,0^FD$appLabel^FS
            ^CF0,24
            ^FO360,1085^FB340,1,0,L,0^FDVersion $appVersion^FS
            ^FO360,1120^FB340,1,0,L,0^FDDev: $developer^FS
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
            ^FO60,$y^GB680,100,5^FS
            ^CF0,46
            ^FO80,${y + 24}^FB640,1,0,C,0^FDWARNING: HEAVY WEIGHT^FS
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
