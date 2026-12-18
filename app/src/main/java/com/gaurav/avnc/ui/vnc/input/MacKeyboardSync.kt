/*
 * Copyright (c) 2026  AVNC Contributors.
 *
 * SPDX-License-Identifier:  GPL-3.0-or-later
 *
 * See COPYING.txt for more details.
 */

package com.gaurav.avnc.ui.vnc.input

import com.gaurav.avnc.vnc.InputLanguage
import com.gaurav.avnc.vnc.RemoteKeyboardSource

/**
 * A keyboard report (1109) describes the current source, not the list of enabled
 * sources. Selecting a source by ID can enable it globally on the Mac, even if the
 * user previously removed it. Only use the shortcut for the observed input method.
 *
 * Called on the main thread. No timeout, focus change or late acknowledgement can
 * trigger a second toggle or start a search for a different layout.
 */
class MacKeyboardSync(private val toggleSource: (RemoteKeyboardSource) -> Unit) {
    private var connected = false
    private var awaitingInitialSource = false
    private var currentSource: RemoteKeyboardSource? = null
    private var attemptedEnglish = false

    fun onConnected() {
        if (connected) return
        connected = true
        awaitingInitialSource = true
        // A report may already have arrived during the handshake.
        handleInitialSource()
    }

    fun onRemoteSourceChanged(source: RemoteKeyboardSource) {
        if (currentSource != source) attemptedEnglish = false
        currentSource = source
        handleInitialSource()
    }

    private fun handleInitialSource() {
        if (!awaitingInitialSource) return
        val source = currentSource ?: return
        if (source.sourceId.isBlank() && !source.secureInput) return
        awaitingInitialSource = false
        // A secure field consumes the initial request. Do not replay it on exit.
        onSoftKeyboardText()
    }

    /** Prepare for Android-composed text only when the Mac confirms Hangul mode. */
    fun onSoftKeyboardText() {
        val source = currentSource ?: return
        if (!connected || source.secureInput || !source.isKorean || attemptedEnglish) return
        attemptedEnglish = true
        toggleSource(source)
    }

    /** Explicit hardware key requests can retry even if a previous shortcut was ignored. */
    fun requestLanguage(language: InputLanguage) {
        val source = currentSource ?: return
        if (source.matches(language)) return
        toggleLanguage()
    }

    fun toggleLanguage() {
        val source = currentSource ?: return
        if (!connected || source.secureInput || source.sourceId.isBlank()) return
        if (source.isKorean) attemptedEnglish = true
        toggleSource(source)
    }

    fun reset() {
        connected = false
        awaitingInitialSource = false
        currentSource = null
        attemptedEnglish = false
    }

    companion object {
        /**
         * Maps an Android IME subtype locale / BCP-47 language tag (e.g. "ko-KR",
         * "ko_KR", "en-US", "en_GB") to [InputLanguage].
         */
        fun detectLanguageFromLocaleTag(tag: String?): InputLanguage? {
            if (tag.isNullOrBlank()) return null
            val primary = tag.trim().lowercase().split('-', '_').firstOrNull() ?: return null
            return when (primary) {
                "ko", "kor" -> InputLanguage.KOREAN
                "en", "eng" -> InputLanguage.ENGLISH
                else -> null
            }
        }

        /**
         * Inspects text emitted by the soft keyboard (Samsung Keyboard, Gboard, etc.)
         * and returns the language of the most recent Hangul or Latin character.
         * Digits, spaces, punctuation, and emoji return null (neutral).
         */
        fun detectScriptLanguage(text: CharSequence?): InputLanguage? {
            if (text.isNullOrEmpty()) return null
            for (i in text.length - 1 downTo 0) {
                val c = text[i]
                if (isHangulChar(c)) return InputLanguage.KOREAN
                if ((c in 'A'..'Z') || (c in 'a'..'z')) return InputLanguage.ENGLISH
            }
            return null
        }

        fun isHangulChar(c: Char): Boolean {
            return (c in '\uAC00'..'\uD7A3') || // Hangul Syllables
                   (c in '\u3130'..'\u318F') || // Hangul Compatibility Jamo
                   (c in '\u1100'..'\u11FF')    // Hangul Jamo
        }

        /**
         * Decides whether [text] should be delivered via transient Apple 0x1f PasteText
         * (`true`) or directly via atomic 0x04 KeyEvents (`false`).
         *
         * Matches macOS `ScreensharingAgent`'s verified behavior:
         * - Password fields (`secureInput == true`): always KeyEvents.
         * - Whitespace / control-only (`" "`, `"\n"`, `"\t"`): always KeyEvents.
         * - Non-BMP (surrogate pairs, e.g. emoji): always PasteText (macOS 0x04 posts 16-bit UniChar).
         * - macOS confirmed on a non-IME keylayout (`com.apple.keylayout.ABC` / `US`) or
         *   unreported (`remoteSource == null`): direct 0x04 KeyEvents (`0x01000000 | codepoint`)
         *   deliver BOTH English and Hangul BMP cleanly with zero clipboard latency or Cmd+V races.
         * - macOS confirmed in an Input Method (`remoteSource != null && remoteSource.isInputMethod`,
         *   e.g. `2SetKorean`): atomic PasteText so macOS TSM never drops Hangul or turns English
         *   into Korean jamo (`ㅁㅠㅊ`). This path works even if the shortcut is disabled.
         */
        fun shouldUsePasteText(text: String, remoteSource: RemoteKeyboardSource?): Boolean {
            if (text.isEmpty()) return false
            if (remoteSource?.secureInput == true) return false

            var onlyWhitespaceControl = true
            for (c in text) {
                if (Character.isSurrogate(c)) return true
                if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
                    onlyWhitespaceControl = false
                }
            }
            if (onlyWhitespaceControl) return false
            return remoteSource != null && remoteSource.isInputMethod
        }
    }
}
