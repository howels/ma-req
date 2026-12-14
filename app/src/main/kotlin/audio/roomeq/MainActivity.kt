// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import audio.roomeq.ui.RoomEqScreen
import audio.roomeq.ui.RoomEqTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RoomEqTheme {
                RoomEqScreen()
            }
        }
    }
}
