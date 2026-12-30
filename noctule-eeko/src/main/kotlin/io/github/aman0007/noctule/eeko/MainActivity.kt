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
    private lateinit var booth: Booth
    private var afterAsking: () -> Unit = {}
    private var onReturn: () -> Unit = {}

    /** Without the microphone, the action itself says what is wrong. */
    private val ask = registerForActivityResult(RequestPermission()) { afterAsking() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark icons on the bright sky above, light ones on the dark hill below.
        enableEdgeToEdge(SystemBarStyle.light(TRANSPARENT, TRANSPARENT), SystemBarStyle.dark(TRANSPARENT))
        port = AndroidPcmPort(this)
        modem = GgwaveModem()
        val radio = Radio(modem, port)
        val stage = Stage(lifecycleScope, radio)
        eeko = Eeko(lifecycleScope, radio, stage)
        booth = Booth(radio, stage)
        setContent { EekoScreen(eeko, booth, stage, ::withMicrophone) }
    }

    /** Never keeps the microphone on in the background, for example behind a phone call. */
    override fun onStop() {
        super.onStop()
        if (eeko.listen.on) {
            eeko.stop()
            onReturn = eeko::startListening
        } else if (booth.pause()) {
            onReturn = booth::resume
        }
    }

    /** Goes on where [onStop] left off. */
    override fun onStart() {
        super.onStart()
        onReturn()
        onReturn = {}
    }

    override fun onDestroy() {
        super.onDestroy()
        port.close()
        modem.close()
    }

    private fun withMicrophone(action: () -> Unit) {
        if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) return action()
        afterAsking = action
        ask.launch(RECORD_AUDIO)
    }
}
