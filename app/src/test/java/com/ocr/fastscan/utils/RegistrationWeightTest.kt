package com.ocr.fastscan.utils

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.ocr.fastscan.data.model.OrderDetails
import com.ocr.fastscan.data.model.SaveOrderRequest
import org.junit.Assert.*
import org.junit.Test

class RegistrationWeightTest {
    @Test
    fun `gross weight and calculated volume are serialized independently`() {
        val gross = RegistrationWeight.parseGross("2,00")
        val volume = RegistrationWeight.calculateVolume(30, 20, 10, 5000.0)
        val request = SaveOrderRequest(
            clientCode = "KG100", clientName = "Example", trackingNumber = "TEST100",
            grossWeight = gross, withBox = 0, recieverGuid = "receiver", userGuid = "receiver",
            length = 30, width = 20, height = 10, stockComment = null, volumetricWeight = volume
        )
        val json = JsonParser.parseString(Gson().toJson(request)).asJsonObject
        assertEquals(2.0, json["gross_weight"].asDouble, 0.001)
        assertEquals(1.2, json["v_weight"].asDouble, 0.001)
        assertFalse(JsonParser.parseString(Gson().toJson(request.copy(volumetricWeight = null)))
            .asJsonObject.has("v_weight"))
        val reloaded = Gson().fromJson(json, OrderDetails::class.java)
        assertEquals(2.0, reloaded.grossWeight!!, 0.001)
        assertEquals(1.2, reloaded.volumetricWeight!!, 0.001)
    }

    @Test
    fun `invalid parameters do not produce a weight`() {
        assertNull(RegistrationWeight.calculateVolume(30, 0, 10, 5000.0))
        assertNull(RegistrationWeight.calculateVolume(30, 20, 10, 0.0))
        assertNull(RegistrationWeight.parseGross("NaN"))
        assertNull(RegistrationWeight.parseGross("Infinity"))
        assertNull(RegistrationWeight.parseGross("0,00"))
    }

    @Test
    fun `volume uses configured divisor and rounds to two decimals`() {
        assertEquals(1.0, RegistrationWeight.calculateVolume(30, 20, 10, 6000.0)!!, 0.001)
        assertEquals(0.21, RegistrationWeight.calculateVolume(5, 17, 15, 6000.0)!!, 0.001)
        assertEquals(54_000_000.0, RegistrationWeight.calculateVolume(6000, 6000, 6000, 4000.0)!!, 0.001)
    }
}
