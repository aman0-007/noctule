package dev.sonicsdk.bench

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import dev.sonicsdk.audio.RoutePolicy
import dev.sonicsdk.core.modem.ModemProfile
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** One screen, built in code. Work runs only while it is visible. */
class MainActivity : Activity() {
    private val scope = MainScope()
    private val lines = ArrayDeque<String>()
    private lateinit var bench: Bench
    private var settings = Settings()
    private var running: Job? = null
    private var visible = false

    private lateinit var headline: TextView
    private lateinit var status: TextView
    private lateinit var sendButton: Button
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bench = Bench(applicationContext, ::log)
        setContentView(buildScreen())
        scope.launch { bench.checkNativeModem() }
        scope.launch { showLive() }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (hasMicrophone()) restart() else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }

    override fun onStop() {
        visible = false
        running?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // An empty result means the dialog was interrupted, not that the user refused.
        if (grantResults.isEmpty()) return
        if (hasMicrophone()) restart() else log("Microphone permission refused. Allow it in system settings.")
    }

    private fun hasMicrophone() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun restart() {
        if (!visible || !hasMicrophone()) return
        val previous = running
        val current = settings
        running = scope.launch {
            previous?.cancelAndJoin() // Only one microphone and speaker owner at a time.
            bench.run(current)
        }
    }

    private suspend fun showLive() {
        while (true) {
            val live = bench.live.value
            headline.text = live.headline
            sendButton.visibility = if (settings.role == Role.Sender) View.VISIBLE else View.GONE
            sendButton.isEnabled = live.canSend
            val channel = live.channel?.let {
                "%s  SNR %+.1f dB  level %.0f dB".format(if (it.busy) "BUSY" else "idle", it.snrDb, it.bandLevelDb)
            } ?: "closed"
            status.text = getString(R.string.status, channel, live.microphone, live.route)
            delay(100)
        }
    }

    /** Safe from any thread. */
    private fun log(message: String) {
        val line = "${LocalTime.now().format(TIME)} $message"
        Log.i("SonicBench", message)
        runOnUiThread {
            lines += line
            if (lines.size > MAX_LINES) lines.removeFirst()
            logText.text = lines.joinToString("\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun buildScreen(): View {
        headline = TextView(this).apply { textSize = 22f; setTypeface(typeface, Typeface.BOLD) }
        status = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 13f }
        sendButton = Button(this).apply { setText(R.string.send); textSize = 20f; setOnClickListener { bench.send() } }
        logText = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply { addView(logText) }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(
                picker(Role.entries, settings.role) { change(settings.copy(role = it)) },
                picker(PROFILES, settings.profile) { change(settings.copy(profile = it)) },
            ))
            addView(row(
                picker(RoutePolicy.entries, settings.routePolicy) { change(settings.copy(routePolicy = it)) },
                picker(CONDITIONS, CONDITIONS.first()) { bench.startCondition(it) },
            ))
            addView(headline)
            addView(status)
            addView(sendButton)
            addView(logScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(row(
                Button(context).apply { setText(R.string.share_log); setOnClickListener { share() } },
                Button(context).apply { setText(R.string.clear); setOnClickListener { lines.clear(); logText.text = "" } },
            ))
            val margin = (12 * resources.displayMetrics.density).toInt()
            setPadding(margin, margin, margin, margin)
            if (Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(margin + bars.left, margin + bars.top, margin + bars.right, margin + bars.bottom)
                insets
            }
        }
    }

    private fun change(new: Settings) {
        if (new == settings) return
        settings = new
        restart()
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, lines.joinToString("\n"))
        startActivity(Intent.createChooser(send, null))
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        for (view in views) addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun <T : Any> picker(options: List<T>, initial: T, onPick: (T) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, options)
        setSelection(options.indexOf(initial))
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onPick(options[position])
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private companion object {
        val PROFILES = listOf(ModemProfile.BALANCED, ModemProfile.ROBUST, ModemProfile.FAST)
        val CONDITIONS = listOf("0.3 m", "1 m", "3 m", "Headset", "Noise")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        const val MAX_LINES = 1_500
    }
}
