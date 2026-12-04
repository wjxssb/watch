package io.ocwatch.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Text entry that goes straight to the watch's keyboard. The system input sheet offers its own microphone
 * first, which does not work on every watch; the keyboard has its own voice key, so nothing is lost.
 *
 * Shows the label, the text being written and a confirm button; the keyboard opens at once, and its
 * "done"/"send" key confirms. Result: extra "text".
 */
class TextEntryActivity : Activity() {
    private lateinit var field: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The keyboard opens at once; nothing is resized or panned for it, because the line lifts itself by the
        // keyboard's own height below (a window the screen behind shows through is not resized for the keyboard).
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt() }
        val accent = intent.getIntExtra(EXTRA_ACCENT, 0xFFFAB283.toInt())

        // Raw: the text exactly as it is (a clipboard entry: its spaces, line breaks and letters stay as they are).
        raw = intent.getBooleanExtra(EXTRA_RAW, false)
        field = EditText(this).apply {
            setText(intent.getStringExtra(EXTRA_INITIAL) ?: "")
            setSelection(text.length)
            // What to write, where a caller needs to say it, is the empty line's own hint, so it costs no room of
            // its own — and a caller that needs to say nothing (the message box) leaves the line bare.
            hint = intent.getStringExtra(EXTRA_LABEL) ?: ""
            setHintTextColor(0xFF63636C.toInt())
            setTextColor(0xFFEDEDED.toInt())
            textSize = 15f
            // One logical line that wraps: the keyboard's action key confirms instead of inserting a newline.
            inputType = if (raw) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            setHorizontallyScrolling(false)
            maxLines = if (raw) 7 else 5
            // On a screen this small the keyboard otherwise takes the whole dial for itself and draws its own copy
            // of the line and its own action button over everything — that is the window the writer did not want
            // (2026-12-04). These two say: keys only, the line stays ours.
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = GradientDrawable().apply { setColor(0xFF1E1E23.toInt()); cornerRadius = dp(18f).toFloat() }
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            // The bezel moves the cursor, one character at a time: a finger on a dial this size cannot put it
            // between two letters, and that is what taking a word out or putting one in needs (2026-12-04, the user).
            isFocusableInTouchMode = true
            setOnGenericMotionListener { _, event ->
                if (event.action == android.view.MotionEvent.ACTION_SCROLL &&
                    event.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER)
                ) {
                    val turn = event.getAxisValue(android.view.MotionEvent.AXIS_SCROLL)
                    val step = if (turn > 0) 1 else -1
                    val at = (selectionEnd + step).coerceIn(0, text.length)
                    setSelection(at)
                    true
                } else false
            }
            setOnEditorActionListener { _, action, event ->
                if (action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_GO ||
                    (!raw && event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    // The watch keyboard sends "done" first and commits its text right after: let it land.
                    postDelayed({ finishWithText() }, 150); true
                } else false
            }
        }
        // Only ever seen if the keyboard does not come up at all: while it is up it covers this screen, and when it
        // closes the text goes straight back, so there is no moment to stand here and press a second button
        // (2026-12-04, the writer: the screen in between is one screen too many).
        val ok = TextView(this).apply {
            text = "Done"
            setTextColor(0xFF2A1607.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(20f).toFloat() }
            setPadding(dp(22f), dp(8f), dp(22f), dp(8f))
            setOnClickListener { field.postDelayed({ finishWithText() }, 150) }
        }
        confirm = ok
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(ok, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
        }
        // Nothing of this window is drawn but the line itself, and it sits just above the keys, over the screen
        // that asked for it — so writing never looks like going somewhere else.
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        setContentView(root)
        // A window that lets the screen behind show through is not resized for the keyboard, so the line is lifted
        // by the keyboard's own height. This is also where the keyboard coming and going is heard.
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val keys = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
            v.setPadding(0, 0, 0, keys)
            if (insets.isVisible(android.view.WindowInsets.Type.ime())) {
                sawKeyboard = true; imeSeenAt = System.currentTimeMillis(); confirm.visibility = View.GONE
            } else if (sawKeyboard) {
                // The keyboard closed, by its ✓ or by a swipe: that is the end of writing, and the text goes back
                // by itself instead of leaving the writer on a screen whose only job is one more button.
                typingEnded()
            }
            insets
        }
        field.requestFocus()
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = wordLanded()
        })
        // On a watch, the keyboard's ✓ (and closing it) reaches this window as "back". Back while the keyboard
        // was just showing means "done": the text goes back. Back with no keyboard up leaves without it.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { onBack() }
        }
    }

    private var imeSeenAt = 0L
    private var lostFocus = false
    private var lostAt = 0L
    private var sawKeyboard = false
    private lateinit var confirm: TextView

    private var waitingForWord = false
    private val leave = Runnable { finishWithText() }

    /**
     * Writing is over and the text goes back on its own, with no second screen to confirm on. The watch keyboard
     * keeps the word being written in its own window and hands it to the box only as it closes — sometimes after
     * this screen has already heard the closing — so the box is not read at once: a word that lands is taken
     * straight away, and if none lands, what is in the box goes back as it is (empty, when that is what was meant).
     */
    private fun typingEnded() {
        if (done) return
        waitingForWord = true
        field.removeCallbacks(leave)
        field.postDelayed(leave, 700)
    }

    private fun wordLanded() {
        if (done || !waitingForWord) return
        field.removeCallbacks(leave)
        field.postDelayed(leave, 200)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) { lostFocus = true; lostAt = System.currentTimeMillis() }
        else if (lostFocus) {
            lostFocus = false
            imeSeenAt = System.currentTimeMillis()
            // Some watch keyboards are a window of their own, so this screen has no focus while one is up and
            // never sees the insets: focus coming back is that keyboard closing. A flicker at the very start
            // (under half a second, before any keyboard was seen) is not.
            if (sawKeyboard || System.currentTimeMillis() - lostAt > 500) typingEnded()
        }
    }

    private fun onBack() {
        // Decided now, as the back arrives: the watch keyboard is a full-screen window over this one, so while it is
        // up this screen has no focus, and a back that comes just as focus returns is the keyboard closing with ✓.
        val keyboardJustClosed = !hasWindowFocus() || System.currentTimeMillis() - imeSeenAt < 1500 || isKeyboardUp()
        // The text itself is read a moment later: the keyboard commits it after its action.
        field.postDelayed({
            if (done) return@postDelayed
            if (keyboardJustClosed) finishWithText() else { done = true; setResult(RESULT_CANCELED); finish() }
        }, 150)
    }

    private fun isKeyboardUp(): Boolean = window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true

    @Deprecated("Back on older systems")
    override fun onBackPressed() = onBack()

    override fun onResume() {
        super.onResume()
        // Open the keyboard at once; tapping the field reopens it if it was put away.
        field.post { showKeyboard(field) }
        // Nothing came up after two seconds (a watch where the keyboard cannot open): then, and only then, this
        // screen has to offer a way to finish by hand.
        field.postDelayed({ if (!done && !sawKeyboard && !isKeyboardUp()) confirm.visibility = View.VISIBLE }, 2000)
    }

    private fun showKeyboard(v: View) {
        v.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
    }


    private var done = false
    private var raw = false

    private fun finishWithText() {
        if (done) return
        done = true
        val text = if (raw) field.text.toString() else field.text.toString().trim()
        // Confirmed is confirmed, empty or not: emptying the box and pressing 完成 means "leave it empty", and the
        // caller decides whether an empty answer is one it can use (2026-12-04, the user). Only a real back-out
        // (onBack below, with no keyboard closing) reports RESULT_CANCELED and changes nothing.
        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
        finish()
    }

    companion object {
        const val EXTRA_LABEL = "label"
        const val EXTRA_INITIAL = "initial"
        const val EXTRA_ACCENT = "accent"
        const val EXTRA_TEXT = "text"
        const val EXTRA_RAW = "raw"
    }
}
