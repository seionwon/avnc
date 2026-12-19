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

        // A successful clipboard write on the socket does not mean the Mac has
        // installed it yet. Cmd+V could paste an earlier prompt. Reserve this
        // fallback for characters the 16-bit macOS key path cannot represent.
        fun shouldUsePasteText(text: String, remoteSource: RemoteKeyboardSource?): Boolean {
            if (remoteSource?.secureInput == true) return false
            for (i in 1 until text.length) {
                if (Character.isSurrogatePair(text[i - 1], text[i])) return true
            }
            return false
        }
    }
}
