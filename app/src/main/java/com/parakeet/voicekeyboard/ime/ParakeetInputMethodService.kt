package com.parakeet.voicekeyboard.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.parakeet.voicekeyboard.R
import com.parakeet.voicekeyboard.asr.ParakeetAsrEngine
import com.parakeet.voicekeyboard.audio.AudioRecorder
import com.parakeet.voicekeyboard.model.DownloadStateHolder
import com.parakeet.voicekeyboard.model.ModelManager
import com.parakeet.voicekeyboard.model.Phase
import com.parakeet.voicekeyboard.text.TextLogic
import com.parakeet.voicekeyboard.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ParakeetInputMethodService : InputMethodService(), KeyboardPages.Host {

    /** Colour of the status dot. */
    private enum class Dot(val color: Int) {
        READY(R.color.status_ready),
        BUSY(R.color.status_busy),
        RECORDING(R.color.kb_recording),
        UNAVAILABLE(R.color.status_off),
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var modelManager: ModelManager
    private lateinit var keyboardPrefs: KeyboardPrefs
    private val asrEngine = ParakeetAsrEngine()
    private val audioRecorder = AudioRecorder()

    private var tvStatus: TextView? = null
    private var tvMicHint: TextView? = null
    private var statusDot: View? = null
    private var progressAudioLevel: ProgressBar? = null
    private var btnMic: ImageButton? = null
    private var btnEmoji: KeyView? = null
    private var btnSymbols: KeyView? = null
    private var btnLetters: KeyView? = null
    private var voicePage: View? = null
    private var symbolsPage: View? = null
    private var qwertyPage: View? = null
    private var emojiPage: View? = null

    private var pages: KeyboardPages? = null
    private var emojiKeyboard: EmojiKeyboard? = null
    private var currentPage = KeyboardPages.Page.VOICE

    private var micDownTimeMs = 0L
    private var micTapToStop = false
    private var lastSpaceAtMs = 0L

    /** True right after a punctuation key added "mark + space". */
    private var autoSpaced = false

    /** Incremented whenever a different text field takes over, so late dictation results are dropped. */
    private var inputSession = 0

    /** True between "stop" and the moment the recorder has handed over its audio. */
    private var finishing = false
    private var pendingTranscriptions = 0
    private var loadJob: Job? = null

    /** Model id to error text of the last failed load. */
    private var loadError: Pair<String, String>? = null

    /** A short-lived problem shown in the status line. */
    private var statusMessage: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val clearStatusMessage = Runnable {
        statusMessage = null
        refreshStatus()
    }
    private val repeatBackspaceRunnable = object : Runnable {
        override fun run() {
            performBackspace()
            handler.postDelayed(this, 65L)
        }
    }

    /** Applies changes made on the app's setup screen while the keyboard is alive. */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (tvStatus != null && key != null) {
            when {
                key == KeyboardPrefs.KEY_NUMBER_ROW -> pages?.setNumberRow(keyboardPrefs.numberRow)
                key == KeyboardPrefs.KEY_FULL_EMOJI -> {
                    if (currentPage == KeyboardPages.Page.EMOJI) emojiKeyboard?.onShown()
                }
                key == "selected_model_id" -> loadSelectedModelAsync()
                key.startsWith("failed_load_") && !prefs.getBoolean(key, false) ->
                    loadSelectedModelAsync()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        modelManager = ModelManager(applicationContext)
        keyboardPrefs = KeyboardPrefs(applicationContext)
        keyboardPrefs.raw.registerOnSharedPreferenceChangeListener(prefsListener)
        // A model finishing its download (or being removed) changes what the status should say.
        serviceScope.launch {
            DownloadStateHolder.state
                .map { it.phase }
                .distinctUntilChanged()
                .collect { phase ->
                    if (tvStatus != null && (phase == Phase.DONE || phase == Phase.IDLE)) {
                        loadSelectedModelAsync()
                    }
                }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateInputView(): View {
        pages?.dismissPopups()

        val themedContext = ContextThemeWrapper(this, R.style.Theme_ParakeetVoiceKeyboard)
        val root = LayoutInflater.from(themedContext)
            .inflate(R.layout.keyboard_view, null) as FrameLayout
        keepClearOfSystemBars(root.findViewById(R.id.keyboardContent))

        tvStatus = root.findViewById(R.id.tvStatus)
        tvMicHint = root.findViewById(R.id.tvMicHint)
        statusDot = root.findViewById(R.id.statusDot)
        progressAudioLevel = root.findViewById(R.id.progressAudioLevel)
        btnMic = root.findViewById(R.id.btnMic)
        btnEmoji = root.findViewById(R.id.btnEmoji)
        btnSymbols = root.findViewById(R.id.btnSymbols)
        btnLetters = root.findViewById(R.id.btnLetters)
        voicePage = root.findViewById(R.id.voicePage)
        symbolsPage = root.findViewById(R.id.symbolsPage)
        qwertyPage = root.findViewById(R.id.qwertyPage)
        emojiPage = root.findViewById(R.id.emojiPage)
        currentPage = KeyboardPages.Page.VOICE

        val keyPages = KeyboardPages(themedContext, root, this)
        keyPages.build(
            root.findViewById(R.id.symbolsPage),
            root.findViewById(R.id.qwertyPage),
            keyboardPrefs.numberRow,
        )
        pages = keyPages
        emojiKeyboard = EmojiKeyboard(
            themedContext,
            root.findViewById<LinearLayout>(R.id.emojiPage),
            keyboardPrefs,
            this,
        )

        root.findViewById<KeyView>(R.id.btnSettings).setOnClickListener {
            performKeyHaptic(it)
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }

        // Top bar: each page button toggles between its page and the voice page.
        bindPageButton(btnEmoji, KeyboardPages.Page.EMOJI)
        bindPageButton(btnSymbols, KeyboardPages.Page.SYMBOLS)
        bindPageButton(btnLetters, KeyboardPages.Page.QWERTY)

        bindVoiceKeys(root)

        btnMic?.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    micDownTimeMs = SystemClock.elapsedRealtime()
                    if (!audioRecorder.isRecording) {
                        startDictation(v)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val heldMs = SystemClock.elapsedRealtime() - micDownTimeMs
                    if (audioRecorder.isRecording) {
                        if (heldMs > 350L) {
                            stopAndTranscribe(v)
                        } else if (micTapToStop) {
                            stopAndTranscribe(v)
                        } else {
                            micTapToStop = true
                            tvMicHint?.text = getString(R.string.hint_tap_to_stop)
                        }
                    }
                    true
                }
                else -> false
            }
        }
        // Only reached through accessibility services: the touch listener handles real touches.
        btnMic?.setOnClickListener {
            if (audioRecorder.isRecording) {
                stopAndTranscribe(it)
            } else {
                startDictation(it)
                micTapToStop = true
            }
        }

        loadSelectedModelAsync()
        return root
    }

    private fun bindPageButton(button: KeyView?, page: KeyboardPages.Page) {
        button?.setOnClickListener {
            performKeyHaptic(it)
            showPage(if (currentPage == page) KeyboardPages.Page.VOICE else page)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindVoiceKeys(root: View) {
        fun key(id: Int, action: () -> Unit): KeyView {
            val view = root.findViewById<KeyView>(id)
            view.setOnClickListener {
                performKeyHaptic(it)
                action()
            }
            return view
        }

        val comma = key(R.id.btnComma) { commitPunctuation(",") }
        key(R.id.btnPeriod) { commitPunctuation(".") }
        key(R.id.btnQuestion) { commitPunctuation("?") }
        key(R.id.btnExclamation) { commitPunctuation("!") }
        key(R.id.btnDash) { onKeyText("-") }
        key(R.id.btnColon) { onKeyText(":") }
        val apostrophe = key(R.id.btnApostrophe) { onKeyText("'") }
        val quote = key(R.id.btnQuote) { onKeyText("\"") }
        key(R.id.btnSpace) { onSpaceKey() }
        key(R.id.btnEnter) { onEnterKey() }
        root.findViewById<KeyView>(R.id.btnBackspace).setOnTouchListener { v, event ->
            onBackspaceTouch(v, event)
        }

        // The two quote keys always match the width of the comma key.
        comma.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = right - left
            if (width > 0) {
                comma.post { matchKeyWidth(width, apostrophe, quote) }
            }
        }
    }

    /** Android 15 can draw the keyboard behind the navigation bar; pad it clear when that happens. */
    private fun keepClearOfSystemBars(content: View) {
        val left = content.paddingLeft
        val top = content.paddingTop
        val right = content.paddingRight
        val bottom = content.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(left + bars.left, top, right + bars.right, bottom + bars.bottom)
            insets
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        if (!restarting) {
            // A different text field: nothing dictated before may be delivered here.
            inputSession++
            lastSpaceAtMs = 0L
            autoSpaced = false
            pages?.resetShift()
        }
    }

    override fun onFinishInput() {
        lastSpaceAtMs = 0L
        autoSpaced = false
        super.onFinishInput()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        loadSelectedModelAsync()
        if (currentPage == KeyboardPages.Page.QWERTY) {
            pages?.updateAutoShift()
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd,
        )
        // A jump of more than a few characters means the user moved the cursor.
        if (newSelStart != newSelEnd || kotlin.math.abs(newSelStart - oldSelStart) > 2) {
            autoSpaced = false
        }
        if (currentPage == KeyboardPages.Page.QWERTY) {
            pages?.updateAutoShift()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        handler.removeCallbacks(repeatBackspaceRunnable)
        pages?.dismissPopups()
        if (audioRecorder.isRecording) {
            audioRecorder.stopAndCollect()
            setIdleUi()
            refreshStatus()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        keyboardPrefs.raw.unregisterOnSharedPreferenceChangeListener(prefsListener)
        pages?.dismissPopups()
        tvStatus = null
        if (audioRecorder.isRecording) {
            audioRecorder.stopAndCollect()
        }
        serviceScope.launch {
            try {
                asrEngine.release()
            } catch (_: Throwable) {
            } finally {
                serviceScope.cancel()
            }
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Pages

    private fun showPage(page: KeyboardPages.Page) {
        if (page == currentPage) return
        // Leaving the voice page while recording: finish and transcribe what was said so far.
        if (audioRecorder.isRecording) {
            stopAndTranscribe(null)
        }
        handler.removeCallbacks(repeatBackspaceRunnable)
        currentPage = page

        // The voice page stays INVISIBLE (not GONE): it sets the height of every page.
        voicePage?.visibility = if (page == KeyboardPages.Page.VOICE) View.VISIBLE else View.INVISIBLE
        symbolsPage?.visibility = if (page == KeyboardPages.Page.SYMBOLS) View.VISIBLE else View.GONE
        qwertyPage?.visibility = if (page == KeyboardPages.Page.QWERTY) View.VISIBLE else View.GONE
        emojiPage?.visibility = if (page == KeyboardPages.Page.EMOJI) View.VISIBLE else View.GONE

        highlight(btnEmoji, page == KeyboardPages.Page.EMOJI)
        highlight(btnSymbols, page == KeyboardPages.Page.SYMBOLS)
        highlight(btnLetters, page == KeyboardPages.Page.QWERTY)
        pages?.onShown(page)
        if (page == KeyboardPages.Page.EMOJI) emojiKeyboard?.onShown()
    }

    private fun highlight(button: KeyView?, active: Boolean) {
        button?.style = if (active) KeyView.Style.ACTIVE else KeyView.Style.NORMAL
    }

    private fun matchKeyWidth(width: Int, vararg keys: View) {
        for (key in keys) {
            val lp = key.layoutParams ?: continue
            if (lp.width != width) {
                lp.width = width
                key.layoutParams = lp
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // KeyboardPages.Host

    override fun onKeyText(text: String) {
        currentInputConnection?.commitText(text, 1)
        lastSpaceAtMs = 0L
        autoSpaced = false
        pages?.updateAutoShift()
    }

    override fun onSpaceKey() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.elapsedRealtime()
        autoSpaced = false
        if (lastSpaceAtMs != 0L && now - lastSpaceAtMs < 400L && allowsAutoPunctuation()) {
            // Double space after a word becomes ". "
            val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
            if (before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                ic.endBatchEdit()
                lastSpaceAtMs = 0L
                pages?.updateAutoShift()
                return
            }
        }
        ic.commitText(" ", 1)
        lastSpaceAtMs = now
        pages?.updateAutoShift()
    }

    override fun onEnterKey() {
        val ic = currentInputConnection ?: return
        lastSpaceAtMs = 0L
        autoSpaced = false

        val info = currentInputEditorInfo
        var handled = false
        if (info != null && (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0) {
            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            if (info.actionLabel != null && info.actionId != 0) {
                handled = ic.performEditorAction(info.actionId)
            } else if (action != EditorInfo.IME_ACTION_NONE &&
                action != EditorInfo.IME_ACTION_UNSPECIFIED
            ) {
                handled = ic.performEditorAction(action)
            }
        }
        if (!handled) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        pages?.updateAutoShift()
    }

    override fun onBackspaceTouch(view: View, event: MotionEvent): Boolean {
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                performKeyHaptic(view)
                performBackspace()
                handler.removeCallbacks(repeatBackspaceRunnable)
                handler.postDelayed(repeatBackspaceRunnable, 350L)
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.isPressed = false
                handler.removeCallbacks(repeatBackspaceRunnable)
                true
            }
            else -> true
        }
    }

    override fun onSwitchPage(page: KeyboardPages.Page) {
        showPage(page)
    }

    override fun performKeyHaptic(view: View) {
        // Follows the system "touch feedback" setting.
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    override fun wantsAutoCaps(): Boolean {
        val info = currentInputEditorInfo ?: return false
        if (!allowsAutoPunctuation()) return false
        val ic = currentInputConnection ?: return false
        return ic.getCursorCapsMode(info.inputType) != 0
    }

    /** False for password, e-mail, URL and number fields, where auto-capitalising or ". " would be wrong. */
    private fun allowsAutoPunctuation(): Boolean {
        val info = currentInputEditorInfo ?: return false
        val type = info.inputType
        if ((type and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_FILTER,
            -> false
            else -> true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Status line

    /** The one place that sets the status text and dot, always from the current facts. */
    private fun refreshStatus() {
        val text = tvStatus ?: return
        val spec = modelManager.getSelectedModel()
        val message = statusMessage
        val error = loadError
        val dot: Dot
        val label: String
        when {
            audioRecorder.isRecording -> {
                dot = Dot.RECORDING
                label = getString(R.string.status_listening)
            }
            finishing || pendingTranscriptions > 0 -> {
                dot = Dot.BUSY
                label = getString(R.string.status_transcribing)
            }
            message != null -> {
                dot = Dot.UNAVAILABLE
                label = message
            }
            !modelManager.isModelInstalled(spec) -> {
                dot = Dot.UNAVAILABLE
                label = getString(R.string.status_no_model)
            }
            !hasMicPermission() -> {
                dot = Dot.UNAVAILABLE
                label = getString(R.string.status_no_permission)
            }
            asrEngine.isReadyFor(spec.id) -> {
                dot = Dot.READY
                label = getString(R.string.status_ready, spec.statusName)
            }
            loadJob?.isActive == true -> {
                dot = Dot.BUSY
                label = getString(R.string.status_loading, spec.statusName)
            }
            error != null && error.first == spec.id -> {
                dot = Dot.UNAVAILABLE
                label = getString(R.string.status_load_error, error.second)
            }
            modelManager.hadFailedLoad(spec) -> {
                dot = Dot.UNAVAILABLE
                label = getString(R.string.status_load_failed)
            }
            else -> {
                dot = Dot.UNAVAILABLE
                label = getString(R.string.status_not_loaded, spec.statusName)
            }
        }
        text.text = label
        statusDot?.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, dot.color))
    }

    private fun showStatusMessage(message: String) {
        statusMessage = message
        handler.removeCallbacks(clearStatusMessage)
        handler.postDelayed(clearStatusMessage, 4000L)
        refreshStatus()
    }

    // ---------------------------------------------------------------------------------------------
    // Model loading and dictation

    private fun loadSelectedModelAsync() {
        val spec = modelManager.getSelectedModel()
        if (!modelManager.isModelInstalled(spec) || !hasMicPermission() ||
            asrEngine.isReadyFor(spec.id)
        ) {
            refreshStatus()
            return
        }

        // If the app died while loading this model last time, don't walk into the same crash again.
        val died = modelManager.previousLoadDied(spec)
        if (died || modelManager.hadFailedLoad(spec)) {
            if (died) {
                modelManager.setFailedLoad(spec, true)
                modelManager.markLoadFinished(spec)
            }
            refreshStatus()
            return
        }

        // One load at a time. When it ends, it checks again in case another model was chosen.
        if (loadJob?.isActive == true) {
            refreshStatus()
            return
        }
        loadError = null
        loadJob = serviceScope.launch {
            try {
                asrEngine.ensureLoaded(
                    spec,
                    modelManager.getModelDir(spec),
                    onNativeLoadStart = { modelManager.markLoadStarted(spec) },
                    onNativeLoadEnd = { modelManager.markLoadFinished(spec) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                loadError = spec.id to (t.message ?: t.javaClass.simpleName)
            } finally {
                // Posted so that this job has finished by the time the status is worked out.
                handler.post {
                    if (modelManager.getSelectedModel().id != spec.id) {
                        loadSelectedModelAsync()
                    } else {
                        refreshStatus()
                    }
                }
            }
        }
        refreshStatus()
    }

    private fun startDictation(source: View?) {
        if (finishing) return
        statusMessage = null
        val spec = modelManager.getSelectedModel()
        if (!hasMicPermission() || !modelManager.isModelInstalled(spec)) {
            refreshStatus()
            return
        }
        if (!asrEngine.isReadyFor(spec.id)) {
            loadSelectedModelAsync()
            return
        }

        val started = audioRecorder.start(
            scope = serviceScope,
            onAmplitude = { rms ->
                val scaled = (rms * 400f).toInt().coerceIn(4, 100)
                handler.post {
                    progressAudioLevel?.progress = scaled
                }
            },
            onMaxDurationReached = {
                handler.post {
                    stopAndTranscribe(null)
                }
            },
        )

        if (started) {
            micTapToStop = false
            source?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            tvMicHint?.text = getString(R.string.hint_release_or_tap)
            btnMic?.setBackgroundResource(R.drawable.bg_mic_recording)
            progressAudioLevel?.visibility = View.VISIBLE
            progressAudioLevel?.progress = 10
            refreshStatus()
        } else {
            showStatusMessage(getString(R.string.status_mic_unavailable))
        }
    }

    private fun stopAndTranscribe(source: View?) {
        if (finishing || !audioRecorder.isRecording) return
        finishing = true
        source?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        setIdleUi()
        val session = inputSession

        serviceScope.launch {
            val samples = try {
                audioRecorder.finishRecording()
            } finally {
                finishing = false
            }

            if (samples.size < AudioRecorder.SAMPLE_RATE / 4) {
                refreshStatus()
                return@launch
            }

            pendingTranscriptions++
            refreshStatus()
            var error: String? = null
            try {
                val text = asrEngine.transcribe(samples, AudioRecorder.SAMPLE_RATE)
                // Only deliver into the field the user was dictating into.
                if (text.isNotBlank() && session == inputSession) {
                    commitDictatedText(text)
                }
            } catch (t: Throwable) {
                error = "Error: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                pendingTranscriptions--
            }

            if (error != null) showStatusMessage(error) else refreshStatus()
        }
        refreshStatus()
    }

    private fun setIdleUi() {
        micTapToStop = false
        tvMicHint?.text = getString(R.string.hint_tap_or_hold)
        btnMic?.setBackgroundResource(R.drawable.bg_mic_idle)
        progressAudioLevel?.visibility = View.GONE
        progressAudioLevel?.progress = 0
    }

    private fun commitDictatedText(rawText: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        val finalText = if (TextLogic.needsLeadingSpace(before)) " $rawText" else rawText
        ic.commitText(finalText, 1)
        lastSpaceAtMs = 0L
        autoSpaced = false
    }

    /** `, . ? !` on the voice page: adds a space in ordinary text, but not in e-mail, URL etc. */
    private fun commitPunctuation(mark: String) {
        val ic = currentInputConnection ?: return
        lastSpaceAtMs = 0L
        if (!allowsAutoPunctuation()) {
            ic.commitText(mark, 1)
            autoSpaced = false
            return
        }
        ic.beginBatchEdit()
        // "?" then "!" should give "?!", not "? !".
        if (autoSpaced && TextLogic.endsWithSpacedMark(ic.getTextBeforeCursor(2, 0) ?: "")) {
            ic.deleteSurroundingText(1, 0)
        }
        ic.commitText("$mark ", 1)
        ic.endBatchEdit()
        autoSpaced = true
    }

    private fun performBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            val before = ic.getTextBeforeCursor(64, 0)
            if (before.isNullOrEmpty()) {
                // Some apps (terminals, custom editors) only understand the key itself.
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            } else {
                // A whole emoji at once, never half of one.
                ic.deleteSurroundingText(TextLogic.lastClusterLength(before), 0)
            }
        }
        lastSpaceAtMs = 0L
        autoSpaced = false
        if (currentPage == KeyboardPages.Page.QWERTY) {
            pages?.updateAutoShift()
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
}
