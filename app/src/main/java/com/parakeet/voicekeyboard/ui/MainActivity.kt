package com.parakeet.voicekeyboard.ui

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.parakeet.voicekeyboard.ParakeetApplication
import com.parakeet.voicekeyboard.R
import com.parakeet.voicekeyboard.ime.KeyboardPrefs
import com.parakeet.voicekeyboard.model.DownloadState
import com.parakeet.voicekeyboard.model.DownloadStateHolder
import com.parakeet.voicekeyboard.model.ModelDownloadService
import com.parakeet.voicekeyboard.model.ModelManager
import com.parakeet.voicekeyboard.model.ParakeetModelSpec
import com.parakeet.voicekeyboard.model.Phase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

class MainActivity : AppCompatActivity() {

    private class ModelRow(
        val root: View,
        val radio: View,
        val info: TextView,
        val size: TextView,
        val action: ImageButton,
        val delete: ImageButton,
        val progress: ProgressBar,
    )

    /** A collapsible group of one engine's models. */
    private class Family(
        val name: String,
        val header: View,
        val note: TextView,
        val chevron: ImageView,
        val list: LinearLayout,
        val specs: List<ParakeetModelSpec>,
    )

    private lateinit var modelManager: ModelManager
    private lateinit var prefs: SharedPreferences

    private lateinit var cardCrashLog: MaterialCardView
    private lateinit var tvCrashLog: TextView
    private lateinit var cardDiag: MaterialCardView
    private lateinit var tvDiag: TextView
    private lateinit var btnDiagRetry: MaterialButton
    private lateinit var btnDiagDismiss: MaterialButton
    private lateinit var llModels: LinearLayout
    private lateinit var tvFreeSpace: TextView
    private lateinit var rowImport: View
    private lateinit var tvImport: TextView
    private lateinit var tvImportStatus: TextView
    private lateinit var progressImport: ProgressBar

    private val rows = LinkedHashMap<ParakeetModelSpec, ModelRow>()
    private val families = ArrayList<Family>()

    /** Names of the model families that are open. */
    private val expanded = LinkedHashSet<String>()
    private val handler = Handler(Looper.getMainLooper())
    private val refreshSetupLater = Runnable { refreshSetupUi() }

    private var uiScope: CoroutineScope? = null
    private var lastPhase: Phase? = null
    private var lastModelId: String? = null
    private var keepScreenOn = false

    /** Android no longer shows the microphone dialog; only the app's settings page can grant it. */
    private var micBlocked = false
    private var micRequestedAt = 0L

    /** Model waiting for the notification-permission dialog to close before its download starts. */
    private var pendingDownloadId: String? = null

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            micBlocked = true
            // An instant answer means no dialog was shown, so the tap would seem to do nothing.
            if (SystemClock.elapsedRealtime() - micRequestedAt < 400L) openAppSettings()
        }
        refreshSetupUi()
    }

    private val requestNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // Downloads work with or without notifications, so carry on either way.
        val id = pendingDownloadId
        pendingDownloadId = null
        if (id != null) {
            startDownloadNow(ParakeetModelSpec.fromId(id))
        }
    }

    private val pickArchiveLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) startImport(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelManager = ModelManager(applicationContext)
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        pendingDownloadId = savedInstanceState?.getString(STATE_PENDING_DOWNLOAD)

        cardCrashLog = findViewById(R.id.cardCrashLog)
        tvCrashLog = findViewById(R.id.tvCrashLog)
        cardDiag = findViewById(R.id.cardDiag)
        tvDiag = findViewById(R.id.tvDiag)
        btnDiagRetry = findViewById(R.id.btnDiagRetry)
        btnDiagDismiss = findViewById(R.id.btnDiagDismiss)
        llModels = findViewById(R.id.llModels)
        tvFreeSpace = findViewById(R.id.tvFreeSpace)
        rowImport = findViewById(R.id.rowImport)
        tvImport = findViewById(R.id.tvImport)
        tvImportStatus = findViewById(R.id.tvImportStatus)
        progressImport = findViewById(R.id.progressImport)

        val saved = savedInstanceState?.getStringArrayList(STATE_EXPANDED)
        if (saved != null) {
            expanded.addAll(saved)
        } else {
            expanded.add(modelManager.getSelectedModel().familyName)
        }

        keepClearOfSystemBars()

        findViewById<MaterialButton>(R.id.btnClearCrashLog).setOnClickListener {
            File(filesDir, ParakeetApplication.CRASH_LOG_FILE).delete()
            cardCrashLog.visibility = View.GONE
        }

        btnDiagRetry.setOnClickListener {
            for (spec in ParakeetModelSpec.entries) {
                if (modelManager.hadFailedLoad(spec) || modelManager.previousLoadDied(spec)) {
                    modelManager.setFailedLoad(spec, false)
                }
            }
            refreshDiagnosticsUi()
            refreshSetupUi()
        }
        btnDiagDismiss.setOnClickListener {
            // Hides the "last stopped" note only; a model that crashed on load stays flagged until Retry.
            prefs.edit().putLong(KEY_DIAG_DISMISSED, System.currentTimeMillis()).apply()
            refreshDiagnosticsUi()
        }

        findViewById<MaterialButton>(R.id.btnMicStep).setOnClickListener {
            if (micBlocked) {
                openAppSettings()
            } else {
                micRequestedAt = SystemClock.elapsedRealtime()
                requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        findViewById<MaterialButton>(R.id.btnEnableStep).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<MaterialButton>(R.id.btnChooseStep).setOnClickListener { showKeyboardPicker() }
        findViewById<ImageButton>(R.id.btnSwitchKeyboard).setOnClickListener { showKeyboardPicker() }

        buildModelRows()

        rowImport.setOnClickListener {
            if (DownloadStateHolder.current.isBusy) {
                ModelDownloadService.cancel(applicationContext)
            } else {
                pickArchiveLauncher.launch(arrayOf("*/*"))
            }
        }

        bindKeyboardOptions()

        refreshCrashLogUi()
        refreshDiagnosticsUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingDownloadId?.let { outState.putString(STATE_PENDING_DOWNLOAD, it) }
        outState.putStringArrayList(STATE_EXPANDED, ArrayList(expanded))
    }

    override fun onStart() {
        super.onStart()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        uiScope = scope
        // The panel only ever renders the state the download service publishes, so it is correct
        // after rotation, after returning from the notification, and after the app was closed.
        scope.launch {
            DownloadStateHolder.state.collect { render(it) }
        }
    }

    override fun onStop() {
        uiScope?.cancel()
        uiScope = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshCrashLogUi()
        refreshDiagnosticsUi()
        renderAll(DownloadStateHolder.current)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // The keyboard picker is a dialog, so choosing there only changes window focus. The
            // system can take a moment to record the choice, hence the second look.
            refreshSetupUi()
            handler.removeCallbacks(refreshSetupLater)
            handler.postDelayed(refreshSetupLater, 500L)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Screen edges and setup checklist

    /** Android 15 draws apps behind the system bars and the keyboard; pad the page clear of them. */
    private fun keepClearOfSystemBars() {
        val scroll = findViewById<ScrollView>(R.id.scrollRoot)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    private fun openAppSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ),
        )
    }

    private fun inputMethodManager(): InputMethodManager =
        getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun showKeyboardPicker() {
        inputMethodManager().showInputMethodPicker()
    }

    private fun isKeyboardChosen(): Boolean = try {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith("$packageName/") == true
    } catch (_: Throwable) {
        false
    }

    private fun refreshSetupUi() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val enabled = inputMethodManager().enabledInputMethodList.any { it.packageName == packageName }
        val chosen = enabled && isKeyboardChosen()
        val ready = mic && chosen
        if (ready && !prefs.getBoolean(KEY_SETUP_DONE, false)) {
            prefs.edit().putBoolean(KEY_SETUP_DONE, true).apply()
        }

        // The big icon is for the welcome screen only: until setup has been completed once.
        val welcome = !prefs.getBoolean(KEY_SETUP_DONE, false)
        val header = findViewById<LinearLayout>(R.id.header)
        header.gravity = if (welcome) Gravity.CENTER_HORIZONTAL else Gravity.START
        findViewById<View>(R.id.ivLogo).visibility = if (welcome) View.VISIBLE else View.GONE
        findViewById<View>(R.id.testBox).visibility = if (welcome) View.GONE else View.VISIBLE

        refreshStatusLine(ready, listOf(mic, enabled, chosen).count { it })

        findViewById<View>(R.id.sectionSetup).visibility = if (ready) View.GONE else View.VISIBLE
        findViewById<View>(R.id.cardSetup).visibility = if (ready) View.GONE else View.VISIBLE

        findViewById<MaterialButton>(R.id.btnMicStep)
            .setText(if (micBlocked) R.string.btn_app_settings else R.string.btn_allow)
        // The first thing left to do gets the filled button.
        val next = when {
            !mic -> 0
            !enabled -> 1
            else -> 2
        }
        setStep(
            R.id.markMic, R.id.labelMic, R.id.btnMicStep, "1", mic,
            R.string.step_mic, R.string.step_mic_done, !mic, next == 0,
        )
        setStep(
            R.id.markEnable, R.id.labelEnable, R.id.btnEnableStep, "2", enabled,
            R.string.step_enable, R.string.step_enable_done, !enabled, next == 1,
        )
        setStep(
            R.id.markChoose, R.id.labelChoose, R.id.btnChooseStep, "3", chosen,
            R.string.step_choose, R.string.step_choose_done, enabled && !chosen, next == 2,
        )
    }

    /** The line under the title: what is still missing, or which model is ready. */
    private fun refreshStatusLine(ready: Boolean, stepsDone: Int) {
        val spec = modelManager.getSelectedModel()
        var good = false
        val text = when {
            !ready -> getString(R.string.setup_progress, stepsDone)
            !modelManager.isModelInstalled(spec) -> getString(R.string.setup_need_model)
            modelManager.hadFailedLoad(spec) -> getString(R.string.setup_load_failed)
            else -> {
                good = true
                getString(R.string.setup_ready, spec.statusName)
            }
        }
        findViewById<TextView>(R.id.tvSetupStatus).text = text
        findViewById<View>(R.id.dotStatus).backgroundTintList =
            color(if (good) R.color.status_ready else R.color.status_busy)
    }

    private fun setStep(
        markId: Int,
        labelId: Int,
        buttonId: Int,
        number: String,
        done: Boolean,
        todoText: Int,
        doneText: Int,
        showButton: Boolean,
        isNext: Boolean,
    ) {
        val mark = findViewById<TextView>(markId)
        mark.text = if (done) "✓" else number
        mark.backgroundTintList = color(
            when {
                done -> R.color.kb_accent_dark
                isNext -> R.color.app_tonal
                else -> R.color.app_outline
            },
        )
        val label = findViewById<TextView>(labelId)
        label.setText(if (done) doneText else todoText)
        label.setTextColor(
            color(if (isNext && !done) R.color.kb_text_primary else R.color.app_text_secondary),
        )
        val button = findViewById<MaterialButton>(buttonId)
        button.visibility = if (showButton) View.VISIBLE else View.GONE
        button.backgroundTintList =
            if (isNext) color(R.color.kb_accent_dark) else ColorStateList.valueOf(0)
        button.setTextColor(color(if (isNext) R.color.kb_on_accent else R.color.app_link))
    }

    private fun bindKeyboardOptions() {
        val options = KeyboardPrefs(applicationContext)

        val numberRow = findViewById<MaterialSwitch>(R.id.swNumberRow)
        numberRow.isChecked = options.numberRow
        numberRow.setOnCheckedChangeListener { _, checked -> options.numberRow = checked }

        val emoji = findViewById<RadioGroup>(R.id.rgEmoji)
        emoji.check(if (options.fullEmojiPicker) R.id.rbEmojiFull else R.id.rbEmojiCompact)
        emoji.setOnCheckedChangeListener { _, checkedId ->
            options.fullEmojiPicker = checkedId == R.id.rbEmojiFull
        }
    }

    private fun color(id: Int): ColorStateList =
        ColorStateList.valueOf(ContextCompat.getColor(this, id))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    // ---------------------------------------------------------------------------------------------
    // Model list

    private fun buildModelRows() {
        val list = findViewById<LinearLayout>(R.id.llModels)
        list.removeAllViews()
        rows.clear()
        families.clear()
        for ((name, specs) in ParakeetModelSpec.entries.groupBy { it.familyName }) {
            if (families.isNotEmpty()) list.addView(divider(), dividerParams())

            val header = layoutInflater.inflate(R.layout.item_family, list, false)
            header.findViewById<TextView>(R.id.tvFamilyName).text = name
            val group = LinearLayout(this)
            group.orientation = LinearLayout.VERTICAL
            val family = Family(
                name = name,
                header = header,
                note = header.findViewById(R.id.tvFamilyNote),
                chevron = header.findViewById(R.id.ivChevron),
                list = group,
                specs = specs,
            )
            header.setOnClickListener {
                if (!expanded.remove(name)) expanded.add(name)
                applyExpanded(family)
            }
            list.addView(header)

            for (spec in specs) {
                group.addView(divider(), dividerParams())
                val view = layoutInflater.inflate(R.layout.item_model, group, false)
                view.findViewById<TextView>(R.id.tvModelName).text = spec.rowName
                val row = ModelRow(
                    root = view,
                    radio = view.findViewById(R.id.radio),
                    info = view.findViewById(R.id.tvModelInfo),
                    size = view.findViewById(R.id.tvModelSize),
                    action = view.findViewById(R.id.btnModelAction),
                    delete = view.findViewById(R.id.btnModelDelete),
                    progress = view.findViewById(R.id.progressModel),
                )
                row.root.setOnClickListener { useModel(spec) }
                row.action.setOnClickListener { onModelAction(spec) }
                row.delete.contentDescription = getString(R.string.delete_model, spec.statusName)
                row.delete.setOnClickListener { confirmDelete(spec) }
                group.addView(view)
                rows[spec] = row
            }
            list.addView(group)
            families.add(family)
            applyExpanded(family)
        }
    }

    private fun divider(): View {
        val line = View(this)
        line.setBackgroundColor(ContextCompat.getColor(this, R.color.app_line))
        return line
    }

    private fun dividerParams(): ViewGroup.LayoutParams =
        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))

    private fun applyExpanded(family: Family) {
        val open = family.name in expanded
        family.list.visibility = if (open) View.VISIBLE else View.GONE
        family.chevron.rotation = if (open) 180f else 0f
        if (Build.VERSION.SDK_INT >= 30) {
            family.header.stateDescription =
                getString(if (open) R.string.state_expanded else R.string.state_collapsed)
        }
    }

    /** Tapping a downloaded model makes it the one in use. */
    private fun useModel(spec: ParakeetModelSpec) {
        val state = DownloadStateHolder.current
        if (state.isBusy || !modelManager.isModelInstalled(spec)) return
        modelManager.setSelectedModel(spec)
        renderAll(state)
    }

    /** The download button, which turns into Cancel while its model is downloading. */
    private fun onModelAction(spec: ParakeetModelSpec) {
        val state = DownloadStateHolder.current
        if (state.isBusy) {
            if (state.modelId == spec.id) ModelDownloadService.cancel(applicationContext)
        } else if (!modelManager.isModelInstalled(spec)) {
            requestDownload(spec)
        }
    }

    private fun render(state: DownloadState) {
        val busy = state.isBusy

        if (busy != keepScreenOn) {
            keepScreenOn = busy
            if (busy) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        if (!busy || state.phase != lastPhase || state.modelId != lastModelId) {
            renderAll(state)
        } else {
            // Progress ticks: only touch what moves.
            val spec = ParakeetModelSpec.entries.firstOrNull { it.id == state.modelId }
            val row = spec?.let { rows[it] }
            if (row != null) showProgress(state, row.progress, row.info) else renderImport(state)
        }
    }

    /** Full redraw (touches the disk to see what is installed). */
    private fun renderAll(state: DownloadState) {
        // Open the family of a model that has just started, finished or failed, so it is seen.
        if ((state.phase != lastPhase || state.modelId != lastModelId) &&
            (state.isBusy || state.phase == Phase.ERROR || state.phase == Phase.DONE)
        ) {
            val spec = ParakeetModelSpec.entries.firstOrNull { it.id == state.modelId }
            if (spec != null) {
                expanded.add(spec.familyName)
                families.forEach { applyExpanded(it) }
            }
        }
        lastPhase = state.phase
        lastModelId = state.modelId
        renderRows(state)
        renderImport(state)
        tvFreeSpace.text = getString(R.string.free_space, freeSpaceLabel())
        refreshSetupUi()
    }

    private fun renderRows(state: DownloadState) {
        val busy = state.isBusy
        val selected = modelManager.getSelectedModel()
        val installedSpecs = rows.keys.filter { modelManager.isModelInstalled(it) }.toSet()

        for (family in families) {
            family.note.text = if (busy && family.specs.any { it.id == state.modelId }) {
                getString(R.string.family_downloading)
            } else {
                getString(
                    R.string.family_count,
                    family.specs.count { it in installedSpecs },
                    family.specs.size,
                )
            }
        }

        for ((spec, row) in rows) {
            val installed = spec in installedSpecs
            val partial = if (installed) 0L else modelManager.partialBytes(spec)
            val activeHere = busy && state.modelId == spec.id
            val inUse = installed && spec == selected
            val failed = state.phase == Phase.ERROR && state.modelId == spec.id

            row.radio.setBackgroundResource(
                when {
                    inUse -> R.drawable.bg_radio_on
                    installed -> R.drawable.bg_radio_off
                    else -> R.drawable.bg_radio_none
                },
            )
            row.radio.contentDescription = getString(
                when {
                    inUse -> R.string.state_in_use
                    installed -> R.string.state_downloaded
                    else -> R.string.state_not_downloaded
                },
            )
            row.root.isClickable = installed && !inUse && !busy
            row.size.text = ParakeetModelSpec.formatMb(spec.archiveBytes)

            row.info.setTextColor(color(if (failed) R.color.app_error else R.color.app_text_secondary))
            row.info.text = when {
                failed -> state.message
                partial > 0L -> "Paused · ${ParakeetModelSpec.formatMb(partial)} of " +
                    ParakeetModelSpec.formatMb(spec.archiveBytes)
                else -> spec.info
            }

            row.action.visibility = if (installed && !activeHere) View.GONE else View.VISIBLE
            row.action.setImageResource(if (activeHere) R.drawable.ic_close else R.drawable.ic_download)
            row.action.contentDescription = when {
                activeHere -> getString(R.string.cancel_download)
                partial > 0L -> getString(R.string.resume_model, spec.statusName)
                else -> getString(R.string.download_model, spec.statusName)
            }
            row.action.isEnabled = !busy || activeHere
            row.action.alpha = if (row.action.isEnabled) 1f else 0.4f

            row.delete.visibility =
                if ((installed || partial > 0L) && !activeHere) View.VISIBLE else View.GONE
            row.delete.isEnabled = !busy
            row.delete.alpha = if (busy) 0.4f else 1f

            row.progress.visibility = if (activeHere) View.VISIBLE else View.GONE
            if (activeHere) showProgress(state, row.progress, row.info)
        }
    }

    private fun renderImport(state: DownloadState) {
        val importing = state.isBusy && state.modelId == null
        val failed = state.phase == Phase.ERROR && state.modelId == null
        val result = failed ||
            (state.phase == Phase.CANCELLED && state.modelId == null) ||
            (state.phase == Phase.DONE && state.message.startsWith("Imported"))

        progressImport.visibility = if (importing) View.VISIBLE else View.GONE
        tvImportStatus.visibility = if (importing || result) View.VISIBLE else View.GONE
        if (importing) {
            showProgress(state, progressImport, tvImportStatus)
        } else if (result) {
            tvImportStatus.text = state.message
        }
        tvImportStatus.setTextColor(
            color(if (failed) R.color.app_error else R.color.app_text_secondary),
        )
        tvImport.setText(if (importing) R.string.btn_cancel_import else R.string.btn_import)
        rowImport.isEnabled = !state.isBusy || importing
        rowImport.alpha = if (rowImport.isEnabled) 1f else 0.4f
    }

    private fun showProgress(state: DownloadState, bar: ProgressBar, text: TextView) {
        val indeterminate = state.totalBytes <= 0L
        if (bar.isIndeterminate != indeterminate) bar.isIndeterminate = indeterminate
        if (!indeterminate) {
            bar.max = 100
            bar.progress = state.percent
        }
        text.text = if (state.phase == Phase.DOWNLOADING && state.totalBytes > 0L) {
            "${ParakeetModelSpec.formatMb(state.doneBytes)} of " +
                "${ParakeetModelSpec.formatMb(state.totalBytes)} · ${state.percent}%"
        } else {
            state.message
        }
    }

    private fun freeSpaceLabel(): String = try {
        ParakeetModelSpec.formatMb(StatFs(filesDir.path).availableBytes)
    } catch (_: Throwable) {
        "unknown"
    }

    // ---------------------------------------------------------------------------------------------
    // Actions

    private fun requestDownload(spec: ParakeetModelSpec) {
        if (DownloadStateHolder.current.isBusy) return
        if (Build.VERSION.SDK_INT >= 33 &&
            !askedNotificationPermission &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedNotificationPermission = true
            pendingDownloadId = spec.id
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startDownloadNow(spec)
        }
    }

    private fun startDownloadNow(spec: ParakeetModelSpec) {
        if (DownloadStateHolder.current.isBusy) return
        // Lock the buttons right away, before the service has reported in.
        DownloadStateHolder.set(
            DownloadState(spec.id, Phase.STARTING, 0L, spec.archiveBytes, "Starting..."),
        )
        try {
            ModelDownloadService.startDownload(applicationContext, spec)
        } catch (t: Throwable) {
            DownloadStateHolder.set(
                DownloadState(
                    spec.id, Phase.ERROR, 0L, spec.archiveBytes,
                    ModelDownloadService.friendlyError(t),
                ),
            )
        }
    }

    private fun startImport(uri: Uri) {
        if (DownloadStateHolder.current.isBusy) return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
            // Not every document provider offers a persistable grant; the service gets a temporary one.
        }
        DownloadStateHolder.set(DownloadState(null, Phase.STARTING, 0L, 0L, "Opening file..."))
        try {
            ModelDownloadService.startImport(applicationContext, uri)
        } catch (t: Throwable) {
            DownloadStateHolder.set(
                DownloadState(null, Phase.ERROR, 0L, 0L, ModelDownloadService.friendlyError(t)),
            )
        }
    }

    private fun confirmDelete(spec: ParakeetModelSpec) {
        if (DownloadStateHolder.current.isBusy) return
        val installed = modelManager.isModelInstalled(spec)
        MaterialAlertDialogBuilder(this)
            .setTitle(if (installed) "Delete ${spec.statusName}?" else "Delete partial download?")
            .setMessage(
                if (installed) {
                    "This frees ${ParakeetModelSpec.formatMb(spec.installedBytes)}. You can download it again later."
                } else {
                    "The partly downloaded file will be removed."
                },
            )
            .setPositiveButton("Delete") { _, _ ->
                if (!DownloadStateHolder.current.isBusy) {
                    modelManager.deleteModel(spec)
                    modelManager.deletePartial(spec)
                    DownloadStateHolder.set(DownloadState())
                    renderAll(DownloadStateHolder.current)
                    refreshDiagnosticsUi()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------------------------------------
    // Crash log and diagnostics

    private fun refreshCrashLogUi() {
        val crashFile = File(filesDir, ParakeetApplication.CRASH_LOG_FILE)
        if (crashFile.exists() && crashFile.length() > 0) {
            tvCrashLog.text = crashFile.readText().take(2500)
            cardCrashLog.visibility = View.VISIBLE
        } else {
            cardCrashLog.visibility = View.GONE
        }
    }

    private fun refreshDiagnosticsUi() {
        val lines = ArrayList<String>()

        val failed = ParakeetModelSpec.entries.filter {
            modelManager.hadFailedLoad(it) || modelManager.previousLoadDied(it)
        }
        for (spec in failed) {
            lines.add(
                "${spec.statusName} stopped the keyboard while loading, so the keyboard no longer " +
                    "tries to load it by itself. This usually means the phone ran out of memory. " +
                    "Choose a smaller model, or tap Retry loading.",
            )
        }

        val exitText = lastAbnormalExitText()
        if (exitText != null) lines.add(exitText)

        if (lines.isEmpty()) {
            cardDiag.visibility = View.GONE
            return
        }
        tvDiag.text = lines.joinToString("\n\n")
        btnDiagRetry.visibility = if (failed.isEmpty()) View.GONE else View.VISIBLE
        btnDiagDismiss.visibility = if (exitText == null) View.GONE else View.VISIBLE
        cardDiag.visibility = View.VISIBLE
    }

    /** Android 11+ remembers why this app's process last ended; report only abnormal endings. */
    private fun lastAbnormalExitText(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val dismissedAt = prefs.getLong(KEY_DIAG_DISMISSED, 0L)
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val exits = am.getHistoricalProcessExitReasons(packageName, 0, 8)
            for (info in exits) {
                if (info.timestamp <= dismissedAt) continue
                val what = when (info.reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE ->
                        "crashed inside a native library (often a model that is too large or damaged)"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY ->
                        "was stopped because the phone ran low on memory"
                    android.app.ApplicationExitInfo.REASON_SIGNALED ->
                        "was killed by the system (often because of low memory)"
                    android.app.ApplicationExitInfo.REASON_CRASH ->
                        "crashed (see the crash log)"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                        "was stopped for using too many resources"
                    else -> null
                }
                if (what != null) {
                    val whenText = DateFormat
                        .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                        .format(Date(info.timestamp))
                    return "Last time, the keyboard app $what. ($whenText)"
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val PREFS_NAME = "parakeet_prefs"
        private const val KEY_DIAG_DISMISSED = "diag_dismissed_ts"
        private const val KEY_SETUP_DONE = "setup_done"
        private const val STATE_EXPANDED = "expanded_families"
        private const val STATE_PENDING_DOWNLOAD = "pending_download"

        /** Ask for notification permission at most once per app process. */
        private var askedNotificationPermission = false
    }
}
