// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.audio

import audio.roomeq.measure.PeqBand
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DspParametricEqTest {
    @Test
    fun replacesExistingParametricEqAndKeepsOtherFilters() {
        val config = JSONObject()
            .put("enabled", false)
            .put("input_gain", 0.0)
            .put("output_gain", 0.0)
            .put("preset_id", "old")
            .put(
                "filters",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "gain")
                            .put("enabled", true)
                            .put("gain", -1.0),
                    )
                    .put(
                        JSONObject()
                            .put("type", "parametric_eq")
                            .put("enabled", true)
                            .put("preamp", 0.0)
                            .put("bands", JSONArray()),
                    ),
            )
        val updated = dspWithParametricEq(
            config,
            listOf(PeqBand(120.0, -5.0, 2.83), PeqBand(2_500.0, -3.0, 1.41)),
            -4.5,
        )
        assertTrue(updated.optBoolean("enabled"))
        assertTrue(updated.isNull("preset_id"))
        val filters = updated.getJSONArray("filters")
        assertEquals(2, filters.length())
        assertEquals("gain", filters.getJSONObject(0).getString("type"))
        val peq = filters.getJSONObject(1)
        assertEquals("parametric_eq", peq.getString("type"))
        assertEquals(-4.5, peq.getDouble("preamp"), 1e-9)
        assertEquals(2, peq.getJSONArray("bands").length())
        val first = peq.getJSONArray("bands").getJSONObject(0)
        assertEquals(120.0, first.getDouble("frequency"), 1e-9)
        assertEquals("peak", first.getString("type"))
        assertEquals("ALL", first.getString("channel"))
        assertTrue(dspAppliesParametricEq(updated))
    }

    @Test
    fun appendsParametricEqWhenMissing() {
        val config = JSONObject()
            .put("enabled", false)
            .put("filters", JSONArray())
        val updated = dspWithParametricEq(config, listOf(PeqBand(65.0, 4.5, 1.41)), -2.0)
        assertEquals(1, updated.getJSONArray("filters").length())
        assertFalse(dspAppliesParametricEq(dspWithEnabled(updated, false)))
    }

    @Test
    fun parametricEqDisablesConvolution() {
        val config = JSONObject()
            .put("enabled", true)
            .put(
                "filters",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "convolution")
                            .put("enabled", true)
                            .put("ir_id", "abc")
                            .put("gain", -3.0),
                    ),
            )
        val updated = dspWithParametricEq(config, listOf(PeqBand(100.0, -2.0, 1.41)), -1.0)
        val filters = updated.getJSONArray("filters")
        assertEquals(2, filters.length())
        val convolution = filters.getJSONObject(0)
        assertEquals("convolution", convolution.getString("type"))
        assertFalse(convolution.getBoolean("enabled"))
        assertEquals("", convolution.getString("ir_id"))
        assertEquals("parametric_eq", filters.getJSONObject(1).getString("type"))
    }

    @Test
    fun convolutionDisablesParametricEq() {
        val config = JSONObject()
            .put("enabled", false)
            .put(
                "filters",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("type", "parametric_eq")
                            .put("enabled", true)
                            .put("preamp", -2.0)
                            .put("bands", JSONArray().put(JSONObject().put("frequency", 100.0))),
                    ),
            )
        val updated = dspWithConvolution(config, irId = "ir123", gainDb = -1.5)
        assertTrue(updated.getBoolean("enabled"))
        val filters = updated.getJSONArray("filters")
        assertEquals(2, filters.length())
        val peq = filters.getJSONObject(0)
        assertFalse(peq.getBoolean("enabled"))
        assertEquals(0, peq.getJSONArray("bands").length())
        val convolution = filters.getJSONObject(1)
        assertEquals("convolution", convolution.getString("type"))
        assertTrue(convolution.getBoolean("enabled"))
        assertEquals("ir123", convolution.getString("ir_id"))
        assertEquals(-1.5, convolution.getDouble("gain"), 1e-9)
    }
}
