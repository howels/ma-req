// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.cal

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class FactoryCalibrationClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
) {
    fun download(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/plain,*/*")
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "Manufacturer lookup failed (${response.code}). Check the serial number.",
                )
            }
            return body
        }
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) RoomEQ/0.1"
    }
}
