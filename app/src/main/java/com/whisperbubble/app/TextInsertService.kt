package com.whisperbubble.app

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Copies text to the clipboard. Used as the fallback when typing isn't possible. */
fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Whisper Bubble", text))
}

/**
 * Two jobs:
 *
 * 1. Tells the bubble whether a text field currently has input focus, so the bubble can
 *    appear when you start typing and fade away when you stop.
 * 2. Inserts dictated text into that field.
 *
 * Insert order of attempts:
 * 1. Set the field's text with the new words spliced in at the cursor.
 * 2. Copy to the clipboard and ask the field to paste.
 * 3. Leave the text on the clipboard so the user can paste it by hand.
 */
class TextInsertService : AccessibilityService() {

    enum class InsertResult { TYPED, PASTED, CLIPBOARD_ONLY }

    companion object {
        @Volatile
        var instance: TextInsertService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())

    private val focusCheck = Runnable {
        BubbleService.instance?.onTypingFocusChanged(hasEditableFocus())
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        BubbleService.instance?.refreshVisibility()
        scheduleFocusCheck()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        handler.removeCallbacks(focusCheck)
        if (instance === this) instance = null
        // With no way to detect text fields, the bubble falls back to "always visible".
        BubbleService.instance?.refreshVisibility()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(focusCheck)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> scheduleFocusCheck()
        }
    }

    override fun onInterrupt() {}

    /** Re-checks focus now (used when the bubble starts while a field is already focused). */
    fun refreshFocusState() = scheduleFocusCheck()

    // Events arrive in bursts; wait a moment and check once.
    private fun scheduleFocusCheck() {
        handler.removeCallbacks(focusCheck)
        handler.postDelayed(focusCheck, 120)
    }

    private fun hasEditableFocus(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return focused != null && focused.isEditable
    }

    fun insertText(text: String): InsertResult {
        val node = findTargetField()
        if (node == null) {
            copyToClipboard(this, text)
            return InsertResult.CLIPBOARD_ONLY
        }

        // 1) Splice the text in at the cursor.
        val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        var start = node.textSelectionStart
        var end = node.textSelectionEnd
        if (start < 0 || end < 0) {
            start = current.length
            end = current.length
        }
        if (start > end) {
            val tmp = start
            start = end
            end = tmp
        }
        start = start.coerceIn(0, current.length)
        end = end.coerceIn(start, current.length)

        val before = current.substring(0, start)
        val after = current.substring(end)
        val needsSpace = before.isNotEmpty() && !before.last().isWhitespace()
        val inserted = (if (needsSpace) " " else "") + text

        val setArgs = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                before + inserted + after
            )
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
            val cursor = before.length + inserted.length
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return InsertResult.TYPED
        }

        // 2) Clipboard + paste (this also leaves the text on the clipboard as a safety net).
        copyToClipboard(this, text)
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            return InsertResult.PASTED
        }

        // 3) Nothing worked; the text is on the clipboard.
        return InsertResult.CLIPBOARD_ONLY
    }

    private fun findTargetField(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        return findEditableFocused(root)
    }

    private fun findEditableFocused(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableFocused(child)
            if (found != null) return found
        }
        return null
    }
}
