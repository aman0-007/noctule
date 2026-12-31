package io.github.aman0007.noctule.android.screen

import android.content.Context
import android.content.Intent
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.core.modem.ModemProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * One use of the screen, from opening to closing. Lives in memory, so that keys stay out of the `Intent` and the
 * activity may be made anew. Only used on the main thread.
 */
internal class Opening(
    val screen: NoctuleScreen,
    private val profile: ModemProfile,
    private val createClient: () -> NoctuleClient,
    private val ownsClient: Boolean = true,
    private val scope: CoroutineScope = MainScope(),
    private val onFinished: (ScreenResult) -> Unit = {},
) {
    private val id = UUID.randomUUID().toString()
    private var client: NoctuleClient? = null
    private var running: Job? = null
    private var finished = false
    val flow by lazy { ScreenFlow(createClient().also { client = it }, screen, profile) }

    /** The activity, while it exists. */
    var close: () -> Unit = {}

    init {
        all[id] = this
    }

    fun intent(context: Context): Intent =
        Intent(context, NoctuleScreenActivity::class.java).putExtra(ID, id)

    /** Uses the microphone from now on. [askForMicrophone] is described in [ScreenFlow.run]. */
    fun start(askForMicrophone: suspend (pressed: Boolean) -> Unit) {
        if (finished) return
        val previous = running
        running = scope.launch {
            previous?.cancelAndJoin()
            flow.run(askForMicrophone)
            close()
        }
    }

    /** Lets go of the microphone while the screen is hidden. */
    fun stop() {
        running?.cancel()
    }

    /** Reports the result once the microphone is free again. */
    fun finish() {
        if (finished) return
        finished = true
        all.remove(id)
        scope.launch {
            running?.cancelAndJoin()
            if (ownsClient) client?.close()
            onFinished(if (client == null) ScreenResult.Closed else flow.result)
            scope.cancel()
        }
    }

    companion object {
        private const val ID = "io.github.aman0007.noctule.SCREEN"
        private val all = HashMap<String, Opening>()

        /** Null if Android has ended the app since. The keys are gone then. */
        fun of(intent: Intent): Opening? = all[intent.getStringExtra(ID)]
    }
}
