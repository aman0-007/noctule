package io.github.aman0007.noctule.android.screen

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.aman0007.noctule.android.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Shows a [ScreenFlow] as a sheet over the app. */
internal class NoctuleScreenActivity : Activity() {
    private val scope = MainScope()
    private var opening: Opening? = null
    private var microphoneAnswer: CompletableDeferred<Unit>? = null
    private var shown: ScreenState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val opening = Opening.of(intent) ?: return finish()
        this.opening = opening
        setContentView(R.layout.noctule_screen)
        fitWindow()
        showHeader(opening.screen)
        findViewById<BatsView>(R.id.noctule_bats).isEep =
            opening.screen is NoctuleScreen.ShowTicket || opening.screen is NoctuleScreen.TakeAttendance
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        opening.close = ::finish
        scope.launch { opening.flow.state.collect { show(it) } }
    }

    override fun onStart() {
        super.onStart()
        opening?.start(::askForMicrophone)
    }

    override fun onStop() {
        opening?.stop()
        super.onStop()
    }

    override fun finish() {
        opening?.let {
            setResult(RESULT_OK, OpenNoctuleScreen.resultIntent(it.flow.result))
            it.finish()
        }
        super.finish()
    }

    override fun onDestroy() {
        scope.cancel()
        if (isFinishing) opening?.finish()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (opening != null) fitWidth()
    }

    private fun fitWindow() {
        fitWidth()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val sheet = findViewById<View>(R.id.noctule_sheet)
        ViewCompat.setOnApplyWindowInsetsListener(sheet) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            sheet.setPadding(0, 0, 0, bars.bottom)
            (sheet.layoutParams as ViewGroup.MarginLayoutParams).setMargins(bars.left, bars.top + dp(16), bars.right, 0)
            sheet.requestLayout()
            insets
        }
    }

    /** All of a phone, but not all of a tablet. */
    private fun fitWidth() {
        val sheet = findViewById<View>(R.id.noctule_sheet)
        val isWide = resources.configuration.screenWidthDp > MAX_WIDTH
        sheet.layoutParams = sheet.layoutParams.apply {
            width = if (isWide) dp(MAX_WIDTH) else ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    private fun showHeader(screen: NoctuleScreen) {
        val title = screen.title.trim()
        text(R.id.noctule_initial, title.takeIf { it.isNotEmpty() }?.let(::initialOf))
        text(R.id.noctule_event, title)
        text(R.id.noctule_event_details, screen.subtitle)
        findViewById<View>(R.id.noctule_close).setOnClickListener { finish() }
    }

    private fun show(state: ScreenState) {
        val before = shown
        shown = state
        findViewById<BatsView>(R.id.noctule_bats).run {
            if (before != null && scene != state.scene && (state.scene == Scene.YES || state.scene == Scene.NO)) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            scene = state.scene
        }
        text(R.id.noctule_title, state.title.text())
        text(R.id.noctule_message, state.message?.text().orEmpty(), keepRoom = true)
        text(R.id.noctule_status, state.status?.text().takeIf { state.buttons.isEmpty() })
        if (before?.buttons != state.buttons) showButtons(state.buttons)
        if (before?.people != state.people) showPeople(state.people)
    }

    private fun showButtons(buttons: List<ScreenButton>) {
        val row = findViewById<LinearLayout>(R.id.noctule_buttons)
        row.removeAllViews()
        buttons.forEachIndexed { i, button ->
            val view = layoutInflater.inflate(R.layout.noctule_button, row, false) as Button
            view.setText(button.label)
            if (i > 0) {
                view.setBackgroundResource(R.drawable.noctule_button_soft)
                view.setTextColor(getColor(R.color.noctule_text))
            }
            view.setOnClickListener { opening?.flow?.press(button) }
            row.addView(view)
        }
    }

    /** Keeps the rows, because this is called for every phone. The order of the people never changes. */
    private fun showPeople(people: Map<Long, Presence>) {
        val list = findViewById<LinearLayout>(R.id.noctule_people)
        list.visibility = if (people.isEmpty()) View.GONE else View.VISIBLE
        val names = (opening?.screen as? NoctuleScreen.TakeAttendance)?.people.orEmpty()
        people.entries.forEachIndexed { i, (subjectId, presence) ->
            val row = list.getChildAt(i) ?: layoutInflater.inflate(R.layout.noctule_person, list, false).also {
                it.findViewById<TextView>(R.id.noctule_person_name).text = screenName(names, subjectId).text()
                list.addView(it)
            }
            row.findViewById<TextView>(R.id.noctule_person_status).run {
                text = presence.label?.let(::getString).orEmpty()
                setTextColor(getColor(presence.color))
            }
        }
    }

    /** Hides the view if there is no [text], unless it should [keepRoom] for it. */
    private fun text(id: Int, text: String?, keepRoom: Boolean = false) = findViewById<TextView>(id).run {
        if (this.text.toString() != text.orEmpty()) this.text = text.orEmpty()
        visibility = if (text.isNullOrEmpty() && !keepRoom) View.GONE else View.VISIBLE
    }

    private fun Words.text(): String =
        getString(id, *args.map { if (it is Words) it.text() else it }.toTypedArray())

    /** Suspends until the user has answered. After two refusals only the settings can help. */
    private suspend fun askForMicrophone(pressed: Boolean) {
        if (pressed && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            )
            return
        }
        // Still open if the screen was hidden meanwhile.
        val answer = microphoneAnswer ?: CompletableDeferred<Unit>().also {
            microphoneAnswer = it
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0)
        }
        answer.await()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        microphoneAnswer?.complete(Unit)
        microphoneAnswer = null
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        /** In dp. */
        const val MAX_WIDTH = 480

        /** One whole character, even if it is an emoji or a Hindi letter with its vowel. */
        fun initialOf(title: String): String = java.text.BreakIterator.getCharacterInstance().run {
            setText(title)
            title.substring(0, next()).uppercase()
        }
    }
}
