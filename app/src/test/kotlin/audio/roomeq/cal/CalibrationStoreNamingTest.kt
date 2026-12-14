// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.cal

import audio.roomeq.measure.CalibrationMic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CalibrationStoreNamingTest {
    @TempDir
    lateinit var temp: File

    @Test
    fun exportNameUsesMicAndSerial() {
        val store = CalibrationStore(temp)
        assertEquals(
            "roomeq_imm_6c_99-00192.txt",
            store.exportFileName(CalibrationMic.IMM_6C, "99-00192"),
        )
    }

    @Test
    fun offlineRoundTrip() {
        val store = CalibrationStore(temp)
        val body = "*1000Hz  -12.3\n20.0  1.0\n1000.0  0.0\n"
        store.save(CalibrationMic.UMIK_1, "7001234", body)
        assertTrue(store.has(CalibrationMic.UMIK_1, "7001234"))
        assertEquals(body.trim(), store.load(CalibrationMic.UMIK_1, "7001234"))
    }

    @Test
    fun distinctSerialsDoNotCollide() {
        val store = CalibrationStore(temp)
        store.save(CalibrationMic.IMM_6, "a/b", "20.0  1.0\n1000.0  0.0\n")
        store.save(CalibrationMic.IMM_6, "a_b", "20.0  2.0\n1000.0  0.0\n")
        assertTrue(store.load(CalibrationMic.IMM_6, "a/b")!!.contains("1.0"))
        assertTrue(store.load(CalibrationMic.IMM_6, "a_b")!!.contains("2.0"))
    }
}
