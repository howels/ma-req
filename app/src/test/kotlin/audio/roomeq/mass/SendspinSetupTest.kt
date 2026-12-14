// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SendspinSetupTest {
    @Test
    fun connectMethodChoosesPairAndPastesToken() {
        val step = JSONObject()
            .put("type", "form")
            .put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("key", "connect_method")
                            .put(
                                "options",
                                JSONArray()
                                    .put(JSONObject().put("value", "unpaired_with_input"))
                                    .put(JSONObject().put("value", "pair")),
                            ),
                    )
                    .put(JSONObject().put("key", "pairing_token").put("required", true)),
            )
        val values = valuesForSendspinSetupStep(step, "SP:0TOKEN")
        assertEquals("pair", values.getString("connect_method"))
        assertEquals("SP:0TOKEN", values.getString("pairing_token"))
    }

    @Test
    fun sourceInputActionPrefersPair() {
        val step = JSONObject()
            .put(
                "entries",
                JSONArray().put(
                    JSONObject()
                        .put("key", "source_input_action")
                        .put(
                            "options",
                            JSONArray()
                                .put(JSONObject().put("value", "dismiss"))
                                .put(JSONObject().put("value", "pair")),
                        ),
                ),
            )
        val values = valuesForSendspinSetupStep(step, "SP:0TOKEN")
        assertEquals("pair", values.getString("source_input_action"))
    }

    @Test
    fun defaultsFillOtherRequiredFields() {
        val step = JSONObject()
            .put(
                "entries",
                JSONArray().put(
                    JSONObject()
                        .put("key", "source_autostart_target")
                        .put("default_value", "off")
                        .put(
                            "options",
                            JSONArray()
                                .put(JSONObject().put("value", "off"))
                                .put(JSONObject().put("value", "player-a")),
                        ),
                ),
            )
        val values = valuesForSendspinSetupStep(step, "SP:0TOKEN")
        assertEquals("off", values.getString("source_autostart_target"))
        assertFalse(values.has("pairing_token"))
    }

    @Test
    fun abortReasonsThatMeanSettled() {
        assertTrue(setupFlowAbortIsSettled("already_paired"))
        assertTrue(setupFlowAbortIsSettled("nothing_to_configure"))
        assertFalse(setupFlowAbortIsSettled("pairing_error_token_invalid"))
        assertTrue(setupFlowFinished(JSONObject().put("type", "finish")))
        assertEquals("already_paired", setupFlowAbortReason(JSONObject().put("type", "abort").put("reason", "already_paired")))
    }

    @Test
    fun findPlayerObjectMatchesId() {
        val players = JSONArray()
            .put(JSONObject().put("player_id", "aaa").put("name", "A"))
            .put(JSONObject().put("player_id", "bbb").put("name", "B"))
        assertEquals("B", findPlayerObject(players, "bbb")!!.getString("name"))
    }
}
