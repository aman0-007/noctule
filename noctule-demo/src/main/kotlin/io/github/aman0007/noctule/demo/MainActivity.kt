package io.github.aman0007.noctule.demo

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.core.modem.ModemProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var controller: DemoController

    private var isValidator = false
    private var selectedFlow = DemoFlow.STANDARD
    private var selectedProfile = ModemProfile.DEFAULT
    private var selectedPolicy = RedemptionPolicy.SingleUse
    private var isBusy = false
    private val logLines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private lateinit var roleSenderBtn: Button
    private lateinit var roleValidatorBtn: Button
    private lateinit var subjectRow: View
    private lateinit var subjectInput: EditText
    private lateinit var policyRow: View
    private lateinit var primaryBtn: Button
    private lateinit var challengeBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var clearDbBtn: Button
    private lateinit var permissionBtn: Button
    private lateinit var statusText: TextView
    private lateinit var headsetText: TextView
    private lateinit var telemetryText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        controller = DemoController(
            context = this,
            onLog = { msg -> runOnUiThread { appendLog(msg) } },
            onState = { state -> runOnUiThread { statusText.text = state } },
            onBusyChanged = { busy -> runOnUiThread { setBusy(busy) } },
        )

        setContentView(buildUi())
        updateRoleUi()
        updatePermissionUi()
        observeTelemetry()
        appendLog("Noctule Demo ready (DEMO key, domain=0x1234)")
        controller.preflight()?.let { appendLog("Preflight: $it") }
    }

    override fun onDestroy() {
        uiScope.cancel()
        controller.close()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RECORD_AUDIO) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            appendLog(if (granted) "RECORD_AUDIO granted" else "RECORD_AUDIO denied")
            updatePermissionUi()
        }
    }

    private fun observeTelemetry() {
        uiScope.launch {
            controller.headset.collect { device ->
                runOnUiThread {
                    headsetText.text = if (device != null) {
                        getString(R.string.headset_blocked, device.toString())
                    } else {
                        getString(R.string.headset_none)
                    }
                    headsetText.setTextColor(if (device != null) Color.parseColor("#FFB74D") else Color.parseColor("#81C784"))
                }
            }
        }
        uiScope.launch {
            controller.diagnostics.collect { diag ->
                val ch = controller.channel.value
                runOnUiThread { telemetryText.text = formatTelemetry(diag, ch) }
            }
        }
        uiScope.launch {
            controller.channel.collect { ch ->
                val diag = controller.diagnostics.value
                runOnUiThread { telemetryText.text = formatTelemetry(diag, ch) }
            }
        }
    }

    private fun formatTelemetry(
        diag: io.github.aman0007.noctule.audio.AudioDiagnostics,
        ch: io.github.aman0007.noctule.core.audio.ChannelState?,
    ): String = buildString {
        append("Mic: ${diag.microphoneSource ?: "-"} | ")
        append("TS: ${diag.captureTimestamps ?: "-"} | ")
        append("Silenced: ${diag.microphoneSilenced ?: "-"}\n")
        append("Out: ${diag.outputRoute ?: "-"} | ")
        append("Latency: ${diag.outputLatency ?: "-"} | ")
        append("Bursts: ${diag.completedBursts}")
        if (ch != null) {
            append(String.format(Locale.US, "\nBand: %.1f dB | SNR: %.1f dB | Busy: %s", ch.bandLevelDb, ch.snrDb, ch.busy))
        }
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestMicPermission() {
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_RECORD_AUDIO)
    }

    private fun updatePermissionUi() {
        val granted = hasMicPermission()
        permissionBtn.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun updateRoleUi() {
        roleSenderBtn.background = pill(if (!isValidator) "#2563EB" else "#1E293B")
        roleValidatorBtn.background = pill(if (isValidator) "#2563EB" else "#1E293B")
        subjectRow.visibility = if (isValidator) View.GONE else View.VISIBLE
        policyRow.visibility = if (isValidator && selectedFlow != DemoFlow.BROADCAST) View.VISIBLE else View.GONE
        primaryBtn.text = getString(
            when {
                isValidator -> R.string.btn_start_listening
                selectedFlow == DemoFlow.CHALLENGE -> R.string.btn_wait_respond
                selectedFlow == DemoFlow.BROADCAST -> R.string.btn_send_broadcast
                else -> R.string.btn_send_token
            },
        )
        challengeBtn.visibility = if (isValidator && selectedFlow == DemoFlow.CHALLENGE) View.VISIBLE else View.GONE
        challengeBtn.isEnabled = isBusy
        clearDbBtn.visibility = if (isValidator) View.VISIBLE else View.GONE
        stopBtn.isEnabled = isBusy
    }

    private fun setBusy(busy: Boolean) {
        isBusy = busy
        stopBtn.isEnabled = busy
        challengeBtn.isEnabled = busy
    }

    private fun appendLog(message: String) {
        val line = "${timeFormat.format(Date())}  $message"
        logLines.addLast(line)
        while (logLines.size > MAX_LOG_LINES) logLines.removeFirst()
        logText.text = logLines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(16), dp(36), dp(16), dp(16))
        }

        root.addView(
            TextView(this).apply {
                text = getString(R.string.app_title)
                textSize = 22f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            },
        )
        root.addView(
            TextView(this).apply {
                text = getString(R.string.app_subtitle)
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(2), 0, dp(12))
            },
        )

        permissionBtn = actionButton(getString(R.string.grant_mic_permission), "#D97706") {
            requestMicPermission()
        }
        root.addView(permissionBtn, matchWrap(bottom = 8))

        // Role selector
        val roleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        roleSenderBtn = actionButton(getString(R.string.role_sender), "#2563EB") {
            if (isValidator) {
                controller.stop()
                isValidator = false
                updateRoleUi()
            }
        }
        roleValidatorBtn = actionButton(getString(R.string.role_validator), "#1E293B") {
            if (!isValidator) {
                controller.stop()
                isValidator = true
                updateRoleUi()
            }
        }
        roleRow.addView(roleSenderBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        roleRow.addView(roleValidatorBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) })
        root.addView(roleRow, matchWrap(bottom = 10))

        // Flow & Profile card
        val configCard = card()
        configCard.addView(
            labeledSpinner(
                label = getString(R.string.label_flow),
                items = DemoFlow.entries.map { it.label },
                initial = selectedFlow.ordinal,
                onSelect = { idx ->
                    selectedFlow = DemoFlow.entries[idx]
                    updateRoleUi()
                },
            ),
        )
        configCard.addView(
            labeledSpinner(
                label = getString(R.string.label_profile),
                items = ModemProfile.entries.map { it.name },
                initial = selectedProfile.ordinal,
                onSelect = { idx -> selectedProfile = ModemProfile.entries[idx] },
            ),
        )
        policyRow = labeledSpinner(
            label = getString(R.string.label_policy),
            items = RedemptionPolicy.entries.map { it.name },
            initial = selectedPolicy.ordinal,
            onSelect = { idx -> selectedPolicy = RedemptionPolicy.entries[idx] },
        )
        configCard.addView(policyRow)

        subjectInput = EditText(this).apply {
            setText(R.string.default_ticket_id)
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        subjectRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
            addView(
                TextView(this@MainActivity).apply {
                    text = getString(R.string.label_ticket_id)
                    setTextColor(Color.parseColor("#CBD5E1"))
                    textSize = 13f
                },
                LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            addView(subjectInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        configCard.addView(subjectRow)
        root.addView(configCard, matchWrap(bottom = 10))

        // Action buttons
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        primaryBtn = actionButton(getString(R.string.btn_send_token), "#16A34A") {
            if (!hasMicPermission()) {
                requestMicPermission()
                return@actionButton
            }
            if (isValidator) {
                controller.startValidator(selectedFlow, selectedProfile, selectedPolicy)
            } else {
                val subject = subjectInput.text.toString().toLongOrNull()?.coerceIn(0L, 0xFFFF_FFFF_FFFFL) ?: 42L
                controller.startSender(selectedFlow, selectedProfile, subject)
            }
        }
        stopBtn = actionButton(getString(R.string.btn_stop), "#DC2626") { controller.stop() }
        btnRow.addView(primaryBtn, LinearLayout.LayoutParams(0, dp(46), 1.6f).apply { marginEnd = dp(6) })
        btnRow.addView(stopBtn, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(6) })
        root.addView(btnRow, matchWrap(bottom = 8))

        val secondaryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        challengeBtn = actionButton(getString(R.string.btn_issue_challenge), "#7C3AED") { controller.issueChallenge() }
        clearDbBtn = actionButton(getString(R.string.btn_clear_replay_db), "#334155") { controller.clearReplayStore() }
        secondaryRow.addView(challengeBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) })
        secondaryRow.addView(clearDbBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(6) })
        root.addView(secondaryRow, matchWrap(bottom = 10))

        // Status & telemetry card
        val statusCard = card()
        statusText = TextView(this).apply {
            text = getString(R.string.status_idle)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
        }
        headsetText = TextView(this).apply {
            text = getString(R.string.headset_checking)
            textSize = 12f
            setTextColor(Color.parseColor("#81C784"))
            setPadding(0, dp(4), 0, dp(4))
        }
        telemetryText = TextView(this).apply {
            text = getString(R.string.telemetry_placeholder)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        statusCard.addView(statusText)
        statusCard.addView(headsetText)
        statusCard.addView(telemetryText)
        root.addView(statusCard, matchWrap(bottom = 10))

        // Log panel
        root.addView(
            TextView(this).apply {
                text = getString(R.string.label_event_log)
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, 0, 0, dp(4))
            },
        )
        logText = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        logScroll = ScrollView(this).apply {
            background = pill("#020617")
            addView(logText)
        }
        root.addView(logScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = pill("#1E293B")
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun labeledSpinner(label: String, items: List<String>, initial: Int, onSelect: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        row.addView(
            TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13f
            },
            LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        val spinner = Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    super.getView(position, convertView, parent).also { view ->
                        (view as? TextView)?.apply {
                            setTextColor(Color.WHITE)
                            textSize = 13f
                            setPadding(dp(4), dp(8), dp(4), dp(8))
                        }
                    }

                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                    super.getDropDownView(position, convertView, parent).also { view ->
                        view.setBackgroundColor(Color.parseColor("#1E293B"))
                        (view as? TextView)?.apply {
                            setTextColor(Color.WHITE)
                            textSize = 14f
                            setPadding(dp(12), dp(12), dp(12), dp(12))
                        }
                    }
            }
            setPopupBackgroundDrawable(pill("#1E293B"))
            setSelection(initial)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    (view as? TextView)?.setTextColor(Color.WHITE)
                    onSelect(position)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        row.addView(spinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun actionButton(label: String, hexColor: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        background = pill(hexColor)
        setOnClickListener { onClick() }
    }

    private fun pill(hexColor: String) = GradientDrawable().apply {
        setColor(Color.parseColor(hexColor))
        cornerRadius = dp(10).toFloat()
    }

    private fun matchWrap(bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(bottom)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val REQ_RECORD_AUDIO = 1001
        const val MAX_LOG_LINES = 200
    }
}
