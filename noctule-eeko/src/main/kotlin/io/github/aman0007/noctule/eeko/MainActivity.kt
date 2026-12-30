package io.github.aman0007.noctule.eeko

import android.Manifest.permission.RECORD_AUDIO
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Color.TRANSPARENT
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.lifecycleScope
import io.github.aman0007.noctule.audio.AndroidPcmPort
import io.github.aman0007.noctule.modem.ggwave.GgwaveModem

class MainActivity : ComponentActivity() {
    private lateinit var port: AndroidPcmPort
    private lateinit var modem: GgwaveModem
    private lateinit var eeko: Eeko
    private var afterAsking: (Boolean) -> Unit = {}
    private val ask = registerForActivityResult(RequestPermission()) { afterAsking(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark icons on the bright sky above, light ones on the dark hill below.
        enableEdgeToEdge(SystemBarStyle.light(TRANSPARENT, TRANSPARENT), SystemBarStyle.dark(TRANSPARENT))
        port = AndroidPcmPort(this)
        modem = GgwaveModem()
        eeko = Eeko(lifecycleScope, modem, port)
        setContent {
            EekoScreen(
                eeko,
                onSend = { text -> withMicrophone { eeko.send(text, canHear = it) } },
                onListen = { withMicrophone { eeko.startListening() } },
            )
        }
    }

    /** Never keeps the microphone on in the background. */
    override fun onStop() {
        super.onStop()
        if (eeko.listen.on) eeko.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        port.close()
        modem.close()
    }

    private fun withMicrophone(action: (Boolean) -> Unit) {
        if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) return action(true)
        afterAsking = action
        ask.launch(RECORD_AUDIO)
    }
}
