package com.jojo.pebbleshutter

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Two required steps, an optional test and the watch preview layouts.
 */
class MainActivity : Activity() {

    private val orange = 0xFFFF5500.toInt()
    private val grey = 0xFF9A9A9A.toInt()
    private val cardColor = 0xFF161616.toInt()
    private val lineColor = 0xFF3A3A3A.toInt()

    private lateinit var store: Store
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var troubleshooting: LinearLayout
    private lateinit var troubleshootingToggle: TextView
    private lateinit var shutterSteps: LinearLayout
    private lateinit var setupToggle: Button
    private lateinit var testResult: TextView
    private var editingShutter = false
    private lateinit var cropSetup: CropSetup
    private lateinit var layoutList: LinearLayout
    private lateinit var previewGuide: TextView
    private lateinit var layoutHelp: Button
    private lateinit var captureLayout: Button
    private lateinit var addLayout: Button
    private lateinit var previewForget: Button
    private lateinit var mono: RadioButton
    private lateinit var color: RadioButton
    private lateinit var rates: Map<Int, RadioButton>
    private val badges = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        cropSetup = CropSetup(this, store, ::showTestResult) { refresh() }
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }

        col.addView(label("Shutter Remote", 30f, Color.WHITE, bold = true))
        status = label("", 16f, Color.WHITE)
        col.addView(status, margins(top = 8))
        setupToggle = button("", primary = false) {
            editingShutter = !editingShutter
            refresh()
        }
        col.addView(setupToggle, margins(8))
        shutterSteps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(shutterSteps)

        // Step 1
        val step1 = card(1, "Allow access", "In Accessibility, select Shutter Remote and turn it on. This lets your watch press the camera shutter.")
        step1.addView(button("Open Accessibility", primary = true) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, margins(top = 12))
        step1.addView(button("Switch greyed out?", primary = false) {
            AlertDialog.Builder(this).setTitle("Allow restricted settings")
                .setMessage("In App info, tap ⋮ and choose Allow restricted settings. Then return to Accessibility and turn on Shutter Remote.")
                .setPositiveButton("Open App info") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }.setNegativeButton("Cancel", null).show()
        }, margins(top = 4))
        shutterSteps.addView(step1, margins(top = 16))

        // Step 2
        val step2 = card(2, "Set the shutter button", "Tap the shutter once in your camera. This takes a photo and shows Shutter Remote which button to press. Then return here.")
        step2.addView(button("Open camera", primary = true) {
            learnShutter()
        }, margins(top = 12))
        shutterSteps.addView(step2, margins(top = 12))

        col.addView(testCard(), margins(top = 12))
        col.addView(previewCard(), margins(top = 12))

        // Troubleshooting (hidden until tapped)
        troubleshootingToggle = label("Troubleshooting  ▾", 15f, orange, bold = true).apply {
            setOnClickListener {
                val show = troubleshooting.visibility != View.VISIBLE
                troubleshooting.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "Troubleshooting  ▴" else "Troubleshooting  ▾"
            }
        }
        col.addView(troubleshootingToggle, margins(top = 28))

        troubleshooting = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        troubleshooting.addView(label("If the button is not found, tap the spot yourself.", 13f, grey), margins(top = 8))
        troubleshooting.addView(button("Set shutter position manually", primary = false) {
            markShutterPosition()
        }, margins(top = 8))
        troubleshooting.addView(button("Reset Shutter Remote", primary = false) {
            AlertDialog.Builder(this).setTitle("Reset Shutter Remote?")
                .setMessage("This removes your shutter button and all preview layouts.")
                .setNegativeButton("Cancel", null).setPositiveButton("Reset") { _, _ ->
                    cropSetup.clear()
                    store.clear()
                    testResult.visibility = View.GONE
                    setBadge(badges[2], 3, false)
                    ShutterService.log("Saved button removed")
                    refresh()
                }.show()
        }, margins(top = 8))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Copy log", primary = false) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("log", ShutterService.logText()))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(button("Clear log", primary = false) { ShutterService.clearLog() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        troubleshooting.addView(row, margins(top = 8))
        logView = label("", 12f, grey).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        troubleshooting.addView(logView, margins(top = 8))
        col.addView(troubleshooting)

        setContentView(ScrollView(this).apply {
            avoidSystemBars(window)
            clipToPadding = true
            setBackgroundColor(Color.BLACK)
            addView(col)
        })
    }

    override fun onResume() {
        super.onResume()
        ShutterService.instance?.stopLearning()?.let(::showLearned)
        ShutterService.onLogChanged = { refresh() }
        refresh()
        cropSetup.resume()
    }

    override fun onPause() {
        cropSetup.pause()
        ShutterService.onLogChanged = null
        super.onPause()
    }

    override fun onDestroy() {
        cropSetup.clear()
        super.onDestroy()
    }

    private fun learnShutter() = withService {
        if (openCamera()) {
            testResult.visibility = View.GONE
            setBadge(badges[2], 3, false)
            it.startLearning(120)
        }
    }

    private fun showLearned(result: ShutterService.Learned) {
        if (result.saved) return showSavedShutter()
        val tap = result.unsure
        val dialog = AlertDialog.Builder(this)
            .setPositiveButton("Try again") { _, _ -> learnShutter() }
        if (tap == null) {
            dialog.setTitle("Shutter button not saved")
                .setMessage("Your camera didn’t report a shutter press. Try again and take a photo.\n\n" +
                    "If that doesn’t help, tap “Point to it”. The camera opens and turns grey after 3 seconds. Then tap where the shutter button is.")
                .setNeutralButton("Point to it") { _, _ -> markShutterPosition() }
                .setNegativeButton("Cancel", null)
        } else {
            val name = tap.label?.let { "“$it”" } ?: "a button without a name"
            dialog.setTitle("Was that the shutter?")
                .setMessage("The last button you pressed was $name. It doesn’t look like the shutter.\n\nTry again and take a photo. If it really was the shutter, tap “Use it”.")
                .setNegativeButton("Use it") { _, _ ->
                    withService { it.saveShutter(tap) }
                    showSavedShutter()
                    refresh()
                }
        }
        dialog.show()
    }

    /** Name the button, so that a wrong one doesn't go unnoticed. */
    private fun showSavedShutter() {
        val button = store.description?.let { "“$it”" } ?: "the shutter button"
        val camera = store.cameraPackage?.let {
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)) }.getOrNull()
        } ?: "your camera"
        Toast.makeText(this, "Saved $button in $camera.", Toast.LENGTH_LONG).show()
    }

    private fun markShutterPosition() = withService { if (openCamera()) it.startTapCalibration(3000) }

    private fun startSetup(action: SetupAction) {
        withService { service ->
            val pkg = store.cameraPackage
            if (pkg == null || !store.isSetUp) {
                Toast.makeText(this, "Set the shutter button in step 2 first.", Toast.LENGTH_LONG).show()
            } else if (openCamera(pkg)) {
                if (action.testPhoto) {
                    testResult.visibility = View.GONE
                    setBadge(badges[2], 3, false)
                }
                cropSetup.start(pkg, service, action)
            }
        }
    }

    private fun screenshotNote(): String = if (Build.VERSION.SDK_INT >= 34)
        "Android captures just the camera window. The screenshot isn't saved."
    else "Android captures the whole screen, including notifications. The screenshot isn't saved."

    private fun captureTiming(testPhoto: Boolean): String =
        "Shutter Remote opens the camera and takes a screenshot after $SETUP_DELAY_SECONDS seconds" +
            if (testPhoto) ", just before the test photo." else ". No photo is taken."

    private fun previewInstructions(): String =
        "You can use that time to aim. Avoid very dark scenes. " +
            "After the buzz or “Screenshot ready” message, return here to check the red frame."

    private fun testCard(): LinearLayout {
        val card = card(3, "Test the shutter")
        val photoOnly = "The camera opens. You have $SETUP_DELAY_SECONDS seconds to aim before it takes a photo."
        val explanation = label(photoOnly, 14f, grey)
        card.addView(explanation, margins(10))
        val includePreview = CheckBox(this).apply {
            setText(R.string.also_setup_preview)
            minHeight = dp(44)
            setTextColor(Color.WHITE)
            isSaveEnabled = false
        }
        val test = button("Take test photo", primary = true) {
            val action = if (includePreview.isChecked) SetupAction.TEST_AND_PREVIEW else SetupAction.TEST_ONLY
            includePreview.isChecked = false
            startSetup(action)
        }
        if (Build.VERSION.SDK_INT >= 30) {
            card.addView(includePreview, margins(6))
            val note = label(previewInstructions() + "\n" + screenshotNote(), 14f, grey).apply { visibility = View.GONE }
            card.addView(note, margins(4))
            includePreview.setOnCheckedChangeListener { _, checked ->
                explanation.text = if (checked) captureTiming(testPhoto = true) else photoOnly
                note.visibility = if (checked) View.VISIBLE else View.GONE
                test.text = if (checked) "Test photo + preview" else "Take test photo"
            }
        }
        card.addView(test, margins(10))
        testResult = label("", 14f, Color.WHITE).apply { visibility = View.GONE }
        card.addView(testResult, margins(8))
        return card
    }

    private fun showTestResult(result: ShutterService.Result) {
        testResult.text = when (result) {
            ShutterService.Result.OK -> "Shutter pressed. Check your camera roll for the test photo."
            ShutterService.Result.NO_BUTTON -> "Couldn't press the shutter. Repeat step 2 or try Troubleshooting."
            ShutterService.Result.NOT_CAMERA -> "Test cancelled. Keep your saved camera open until the photo is taken."
        }
        testResult.visibility = View.VISIBLE
        setBadge(badges[2], 3, result == ShutterService.Result.OK)
    }

    private fun previewCard(): LinearLayout {
        if (Build.VERSION.SDK_INT < 30) {
            return card(4, "Watch preview", "Preview needs Android 11 or later. You can still use the shutter.")
        }
        val card = card(4, "Watch preview")
        layoutList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(layoutList, margins(12))
        previewGuide = label("", 15f, Color.WHITE)
        card.addView(previewGuide, margins(10))
        card.addView(label(screenshotNote(), 14f, grey), margins(6))
        captureLayout = button("Set up preview", primary = true) {
            startSetup(if (store.previewLayouts.isEmpty()) SetupAction.PREVIEW_ONLY else SetupAction.TEST_PREVIEW)
        }
        card.addView(captureLayout, margins(12))
        addLayout = button("Add or update layout", primary = false) { startSetup(SetupAction.LAYOUT) }
        card.addView(addLayout, margins(8))
        layoutHelp = button("How layouts are chosen", primary = false) { explainLayouts() }
        card.addView(layoutHelp, margins(8))

        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        card.addView(button("Preview settings  ▾", primary = false) { toggle ->
            val show = options.visibility != View.VISIBLE
            options.visibility = if (show) View.VISIBLE else View.GONE
            (toggle as Button).text = if (show) "Preview settings  ▴" else "Preview settings  ▾"
        }, margins(6))
        card.addView(options)
        fun option(title: String) = RadioButton(this).apply {
            id = View.generateViewId()
            text = title
            setTextColor(Color.WHITE)
        }
        color = option("Colour when available")
        mono = option("Always black & white")
        color.setOnClickListener { store.previewColor = true }
        mono.setOnClickListener { store.previewColor = false }
        options.addView(RadioGroup(this).apply {
            addView(color)
            addView(mono)
        })
        options.addView(label("Black and white sends about half as much data, which saves battery on the watch. Monochrome watches always use it.", 14f, grey), margins(6))
        rates = listOf(3, 2, 1).associateWith { rate ->
            option(rate.toString()).apply { setOnClickListener { store.previewRate = rate } }
        }
        // Android 11 allows only one screenshot per second.
        if (Build.VERSION.SDK_INT >= 31) {
            options.addView(label("Updates per second", 15f, Color.WHITE), margins(14))
            options.addView(RadioGroup(this).apply {
                orientation = LinearLayout.HORIZONTAL
                for (button in rates.values) addView(button, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            options.addView(label("Fewer updates save battery on the watch while something moves. A still scene uses very little either way.", 14f, grey), margins(6))
        }
        previewForget = button("Turn off preview and forget layouts", primary = false) {
            AlertDialog.Builder(this).setTitle("Forget all preview layouts?")
                .setMessage("The shutter will still work. You'll need to set up preview again.")
                .setNegativeButton("Cancel", null).setPositiveButton("Forget layouts") { _, _ ->
                    cropSetup.clear()
                    store.forgetPreview()
                    refresh()
                }.show()
        }
        options.addView(previewForget, margins(8))
        return card
    }

    private fun explainLayouts() {
        AlertDialog.Builder(this).setTitle("How layouts are chosen")
            .setMessage("Your first layout is the default. It rotates with your phone unless you’ve saved a layout for that rotation.\n\n" +
                "To use a different frame, tap “Add or update layout” and hold the phone in that position. Tap “Adjust” to set the frame manually.\n\n" +
                "Auto looks for black borders around the preview. If it can’t find them, it uses your saved frame. Manual always uses the frame you chose.\n\n" +
                "Changing the aspect ratio alone doesn’t create a layout. If you save a manual frame for 16:9, it replaces the 4:3 frame for the same screen size and rotation.\n\n" +
                "The app looks for the same size and rotation, then a similar size at that rotation, then a rotated default. Each dimension must match within $LAYOUT_TOLERANCE_PERCENT%. If the phone can’t detect its position, it uses the screen rotation.")
            .setPositiveButton("Got it", null).show()
    }

    private fun showLayouts(enabled: Boolean) {
        val layouts = store.previewLayouts
        val state = enabled to layouts
        if (layoutList.tag == state) return
        layoutList.tag = state
        layoutList.removeAllViews()
        layoutList.visibility = if (enabled) View.VISIBLE else View.GONE
        layoutHelp.visibility = if (enabled) View.VISIBLE else View.GONE
        captureLayout.text = if (layouts.isEmpty()) "Set up preview" else "Test preview"
        addLayout.visibility = if (layouts.isEmpty()) View.GONE else View.VISIBLE
        previewGuide.text = if (layouts.isEmpty()) captureTiming(testPhoto = false) + " " + previewInstructions()
            else "Shutter Remote takes a screenshot after $PREVIEW_TEST_SECONDS seconds. You can use that time to turn your phone or change the aspect ratio. Return here after the buzz. No photo is taken."
        if (!enabled) return
        val title = when {
            layouts.isEmpty() -> "Set up preview again to enable rotation."
            layouts.size == 1 -> "1 saved layout"
            else -> "${layouts.size} saved layouts"
        }
        layoutList.addView(label(title, 15f, Color.WHITE, bold = true))
        val default = store.defaultLayout
        for (saved in layouts) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(LayoutThumbnail(this, saved), LinearLayout.LayoutParams(dp(54), dp(44)))
            val mode = if (saved.automatic) "Auto" else "Manual"
            val description = if (saved.layout == default) "Default · $mode" else mode
            row.addView(label("$description\n${saved.layout.title} · ${saved.layout.sizeLabel} px", 14f, Color.WHITE),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
            layoutList.addView(row, margins(10))
        }
        if (layouts.isNotEmpty()) {
            val tip = buildString {
                append("Your default layout rotates with your phone. You can save a separate frame for each rotation.")
                if (layouts.any { !it.automatic }) {
                    append("\n\nManual frames don’t resize automatically. If the preview changes shape, for example when you change the aspect ratio, update the frame for that rotation.")
                }
            }
            layoutList.addView(label(tip, 14f, grey), margins(10))
        }
    }

    private fun refresh() {
        val serviceOn = ShutterService.instance != null
        val setUp = store.isSetUp
        val ready = serviceOn && setUp
        val preview = Build.VERSION.SDK_INT >= 30 && store.previewEnabled
        setupToggle.visibility = if (ready) View.VISIBLE else View.GONE
        setupToggle.text = if (editingShutter) "Hide shutter setup  ▴" else "Show shutter setup  ▾"
        shutterSteps.visibility = if (ready && !editingShutter) View.GONE else View.VISIBLE
        setBadge(badges[0], 1, serviceOn)
        setBadge(badges[1], 2, setUp)
        if (Build.VERSION.SDK_INT >= 30) {
            setBadge(badges[3], 4, preview)
            previewForget.visibility = if (preview) View.VISIBLE else View.GONE
            showLayouts(preview)
            (if (store.previewColor) color else mono).isChecked = true
            rates[store.previewRate]?.isChecked = true
        }
        status.text = when {
            !ready -> "Steps 1 and 2 set up the shutter. The test photo and watch preview are optional."
            else -> "Keep the camera open on your phone. On your Pebble, press Middle to shoot or Up for the timer." +
                if (preview) " Press Down to toggle preview." else ""
        }
        logView.text = ShutterService.logText().ifEmpty { "Nothing yet" }
    }

    private fun withService(action: (ShutterService) -> Unit) {
        val s = ShutterService.instance
        if (s == null) {
            Toast.makeText(this, "Turn on the service first (step 1)", Toast.LENGTH_LONG).show()
            return
        }
        action(s)
    }

    private fun openCamera(onlyPackage: String? = null): Boolean {
        val pkg = onlyPackage ?: store.cameraPackage
        val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        return try {
            startActivity(launch ?: Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).setPackage(onlyPackage))
            true
        } catch (e: Exception) {
            ShutterService.log("Could not open the camera, please open it yourself")
            if (onlyPackage != null) Toast.makeText(this, "Could not open the saved camera. Repeat step 2.", Toast.LENGTH_LONG).show()
            false
        }
    }

    // ---------- Small UI helpers ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun margins(top: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun label(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    /** A rounded dark card with a numbered badge, a title and a short explanation. */
    private fun card(number: Int, title: String, hint: String? = null): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(cardColor)
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        }
        badges.add(badge)
        setBadge(badge, number, false)
        head.addView(badge, LinearLayout.LayoutParams(dp(32), dp(32)))
        head.addView(label(title, 18f, Color.WHITE, bold = true), LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { leftMargin = dp(12) })
        if (number >= 3) head.addView(label("Optional", 13f, grey))
        box.addView(head)
        if (hint != null) box.addView(label(hint, 14f, grey), margins(top = 10))
        return box
    }

    /** Orange filled circle with a tick when the step is done, otherwise an outlined circle with its number. */
    private fun setBadge(badge: TextView, number: Int, done: Boolean) {
        badge.text = if (done) "✓" else number.toString()
        badge.setTextColor(if (done) Color.BLACK else Color.WHITE)
        badge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (done) setColor(orange) else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), lineColor)
            }
        }
    }

    private fun button(text: String, primary: Boolean, onClick: (View) -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        setTextColor(if (primary) Color.BLACK else orange)
        stateListAnimator = null
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            if (primary) setColor(orange) else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), lineColor)
            }
        }
        setOnClickListener(onClick)
    }
}
