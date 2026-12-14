// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MassScopesTest {
    @Test
    fun adminWildcardGrantsWrite() {
        assertTrue(scopesAllowPlayerConfigWrite(listOf(MassScopes.ALL)))
        assertTrue(
            canWritePlayerConfig(
                JSONObject().put("role", "admin"),
                JSONArray().put(
                    JSONObject()
                        .put("role_id", "admin")
                        .put("scopes", JSONArray().put("*")),
                ),
            ),
        )
    }

    @Test
    fun guestCannotWrite() {
        val roles = JSONArray().put(
            JSONObject()
                .put("role_id", "guest")
                .put(
                    "scopes",
                    JSONArray()
                        .put("library.read")
                        .put("config.players.read"),
                ),
        )
        assertFalse(canWritePlayerConfig(JSONObject().put("role", "guest"), roles))
    }

    @Test
    fun customRoleWithWriteScopeCanWrite() {
        val roles = JSONArray().put(
            JSONObject()
                .put("role_id", "calibrator")
                .put(
                    "scopes",
                    JSONArray()
                        .put("config.players.read")
                        .put(MassScopes.CONFIG_PLAYERS_WRITE),
                ),
        )
        assertTrue(canWritePlayerConfig(JSONObject().put("role", "calibrator"), roles))
    }

    @Test
    fun adminFallbackWithoutRolesList() {
        assertTrue(canWritePlayerConfig(JSONObject().put("role", "admin"), null))
        assertFalse(canWritePlayerConfig(JSONObject().put("role", "user"), null))
    }
}
