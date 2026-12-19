/*
 * Copyright (c) 2026  AVNC Contributors.
 *
 * SPDX-License-Identifier:  GPL-3.0-or-later
 *
 * See COPYING.txt for more details.
 */

package com.gaurav.avnc.vnc

import com.gaurav.avnc.ui.vnc.input.MacKeyboardSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacKeyboardSyncTest {

    private val han = RemoteKeyboardSource("org.youknowone.inputmethod.Gureum.han2")
    private val qwerty = RemoteKeyboardSource("org.youknowone.inputmethod.Gureum.qwerty")
    private val korean = RemoteKeyboardSource("com.apple.inputmethod.Korean.2SetKorean")
    private val abc = RemoteKeyboardSource("com.apple.keylayout.ABC")
    private val us = RemoteKeyboardSource("com.apple.keylayout.US")
    private val japanese = RemoteKeyboardSource("com.apple.inputmethod.Kotoeri.RomajiTyping.Japanese")
    private val shortcuts = mutableListOf<RemoteKeyboardSource>()
    private val sync = MacKeyboardSync { shortcuts.add(it) }

    @Test
    fun remoteKeyboardSourceClassification() {
        assertFalse(abc.isInputMethod)
        assertTrue(abc.isEnglish)
        assertFalse(abc.isKorean)
        assertTrue(abc.matches(InputLanguage.ENGLISH))
        assertFalse(abc.matches(InputLanguage.KOREAN))

        assertFalse(us.isInputMethod)
        assertTrue(us.isEnglish)

        assertTrue(korean.isInputMethod)
        assertTrue(korean.isKorean)
        assertFalse(korean.isEnglish)
        assertTrue(korean.matches(InputLanguage.KOREAN))

        assertTrue(han.isKorean)
        assertTrue(han.isInputMethod)

        assertTrue(qwerty.isEnglish)
    }

    @Test
    fun localeTagAndScriptDetection() {
        assertEquals(InputLanguage.KOREAN, MacKeyboardSync.detectLanguageFromLocaleTag("ko"))
        assertEquals(InputLanguage.KOREAN, MacKeyboardSync.detectLanguageFromLocaleTag("ko-KR"))
        assertEquals(InputLanguage.KOREAN, MacKeyboardSync.detectLanguageFromLocaleTag("ko_KR"))
        assertEquals(InputLanguage.ENGLISH, MacKeyboardSync.detectLanguageFromLocaleTag("en"))
        assertEquals(InputLanguage.ENGLISH, MacKeyboardSync.detectLanguageFromLocaleTag("en-US"))
        assertEquals(InputLanguage.ENGLISH, MacKeyboardSync.detectLanguageFromLocaleTag("en_GB"))
        assertNull(MacKeyboardSync.detectLanguageFromLocaleTag(""))
        assertNull(MacKeyboardSync.detectLanguageFromLocaleTag("ja-JP"))

        assertEquals(InputLanguage.KOREAN, MacKeyboardSync.detectScriptLanguage("ㅎ"))
        assertEquals(InputLanguage.KOREAN, MacKeyboardSync.detectScriptLanguage("안녕"))
        assertEquals(InputLanguage.KOREAN, MacKeyboardSync.detectScriptLanguage("hello 안녕"))
        assertEquals(InputLanguage.ENGLISH, MacKeyboardSync.detectScriptLanguage("a"))
        assertEquals(InputLanguage.ENGLISH, MacKeyboardSync.detectScriptLanguage("안녕 hello"))
        assertNull(MacKeyboardSync.detectScriptLanguage("1234 !@# "))
    }

    @Test
    fun shouldUsePasteTextDecisions() {
        val secure = RemoteKeyboardSource("com.apple.keylayout.ABC", secureInput = true)

        // Confirmed non-IME keylayout (ABC) or unreported (null): both English and Hangul BMP
        // use fast direct 0x04 Unicode so phone keyboards that compose words never freeze silently.
        assertFalse(MacKeyboardSync.shouldUsePasteText("hello", abc))
        assertFalse(MacKeyboardSync.shouldUsePasteText("한글", abc))
        assertFalse(MacKeyboardSync.shouldUsePasteText("한글", null))
        assertFalse(MacKeyboardSync.shouldUsePasteText("hello", null))
        // Non-BMP emoji always uses PasteText (macOS 0x04 posts 16-bit UniChar)
        assertTrue(MacKeyboardSync.shouldUsePasteText("😀", abc))
        assertTrue(MacKeyboardSync.shouldUsePasteText("😀", null))
        // Even a delayed input source report must not turn typing into Cmd+V.
        assertFalse(MacKeyboardSync.shouldUsePasteText("hello", korean))
        assertFalse(MacKeyboardSync.shouldUsePasteText("한글", korean))
        // Whitespace/control and secureInput password fields always use 0x04 KeyEvents
        assertFalse(MacKeyboardSync.shouldUsePasteText(" ", korean))
        assertFalse(MacKeyboardSync.shouldUsePasteText("\n", korean))
        assertFalse(MacKeyboardSync.shouldUsePasteText("pass123", secure))
    }

    @Test
    fun gureumUsesItsOwnShortcutInBothDirections() {
        sync.onConnected()
        sync.onRemoteSourceChanged(han)
        assertEquals(listOf(han), shortcuts)
        assertTrue(shortcuts.single().isGureum)
        sync.onRemoteSourceChanged(qwerty)
        sync.onSoftKeyboardText()
        sync.requestLanguage(InputLanguage.ENGLISH)
        assertEquals(1, shortcuts.size)

        sync.toggleLanguage()
        assertEquals(listOf(han, qwerty), shortcuts)
        assertTrue(shortcuts.last().isGureum)
        sync.onRemoteSourceChanged(han)
        sync.requestLanguage(InputLanguage.KOREAN)
        assertEquals(2, shortcuts.size)
        sync.requestLanguage(InputLanguage.ENGLISH)
        assertEquals(listOf(han, qwerty, han), shortcuts)
    }

    @Test
    fun noReportOrEmptyReportNeverGuessesAnInputSource() {
        sync.onConnected()
        sync.onSoftKeyboardText()
        sync.onRemoteSourceChanged(RemoteKeyboardSource())
        sync.onSoftKeyboardText()
        sync.toggleLanguage()
        assertTrue(shortcuts.isEmpty())
        sync.onRemoteSourceChanged(han)
        assertEquals(listOf(han), shortcuts)
    }

    @Test
    fun ordinaryMacKoreanUsesTheSystemShortcutOnlyOnce() {
        sync.onConnected()
        sync.onRemoteSourceChanged(korean)
        assertEquals(listOf(korean), shortcuts)
        assertFalse(shortcuts.single().isGureum)
        sync.onRemoteSourceChanged(abc)
        sync.onSoftKeyboardText()
        sync.requestLanguage(InputLanguage.KOREAN)
        assertEquals(listOf(korean, abc), shortcuts)
    }

    @Test
    fun sourceReceivedDuringHandshakeIsHandledOnce() {
        sync.onRemoteSourceChanged(han)
        assertTrue(shortcuts.isEmpty())
        sync.onConnected()
        sync.onConnected()
        sync.onRemoteSourceChanged(han.copy())
        assertEquals(listOf(han), shortcuts)
    }

    @Test
    fun noAckAndRepeatedInputNeverTriggerAnotherAutomaticSwitch() {
        sync.onConnected()
        sync.onRemoteSourceChanged(han)
        repeat(100) {
            sync.onRemoteSourceChanged(han.copy())
            sync.onSoftKeyboardText()
        }
        assertEquals(listOf(han), shortcuts)
        // User can explicitly retry a shortcut the Mac ignored.
        sync.requestLanguage(InputLanguage.ENGLISH)
        assertEquals(listOf(han, han), shortcuts)
    }

    @Test
    fun englishAndUnrelatedLayoutsAreLeftAlone() {
        for (source in listOf(abc, us, qwerty, japanese,
                RemoteKeyboardSource("org.youknowone.inputmethod.Gureum.system"),
                RemoteKeyboardSource("org.youknowone.inputmethod.Gureum.dvorak"),
                RemoteKeyboardSource("org.youknowone.inputmethod.Gureum.colemak"))) {
            sync.reset()
            sync.onConnected()
            sync.onRemoteSourceChanged(source)
            sync.onSoftKeyboardText()
            assertTrue(source.sourceId, shortcuts.isEmpty())
        }
    }

    @Test
    fun thirdLayoutAfterSwitchDoesNotTriggerAnotherShortcut() {
        sync.onConnected()
        sync.onRemoteSourceChanged(korean)
        sync.onRemoteSourceChanged(japanese)
        sync.onSoftKeyboardText()
        sync.onRemoteSourceChanged(us)
        sync.onSoftKeyboardText()
        assertEquals(listOf(korean), shortcuts)
    }

    @Test
    fun localSwitchIsRespectedUntilActualAndroidTextInput() {
        sync.onConnected()
        sync.onRemoteSourceChanged(qwerty)
        sync.onRemoteSourceChanged(han)
        sync.onRemoteSourceChanged(han)
        assertTrue(shortcuts.isEmpty())
        sync.onSoftKeyboardText()
        sync.onSoftKeyboardText()
        assertEquals(listOf(han), shortcuts)
        sync.onRemoteSourceChanged(qwerty)
        sync.onRemoteSourceChanged(han)
        assertEquals(1, shortcuts.size)
        sync.onSoftKeyboardText()
        assertEquals(2, shortcuts.size)
    }

    @Test
    fun secureFieldsDoNotSwitchOrReplayOnExit() {
        sync.onConnected()
        val secure = han.copy(secureInput = true)
        sync.onRemoteSourceChanged(secure)
        sync.requestLanguage(InputLanguage.ENGLISH)
        sync.toggleLanguage()
        sync.onSoftKeyboardText()
        assertFalse(MacKeyboardSync.shouldUsePasteText("한글😀", secure))
        sync.onRemoteSourceChanged(han)
        assertTrue(shortcuts.isEmpty())
        sync.onSoftKeyboardText()
        assertEquals(listOf(han), shortcuts)
    }

    @Test
    fun resetForgetsAllPreviousSessionState() {
        sync.onConnected()
        sync.onRemoteSourceChanged(han)
        sync.reset()
        sync.toggleLanguage()
        sync.onSoftKeyboardText()
        sync.onConnected()
        sync.onSoftKeyboardText()
        assertEquals(listOf(han), shortcuts)
        sync.onRemoteSourceChanged(han)
        assertEquals(listOf(han, han), shortcuts)
    }

    @Test
    fun typingNeverPastesThePreviousMacClipboard() {
        for (source in listOf(qwerty, han, korean, abc, us, japanese, RemoteKeyboardSource(), null)) {
            for (text in listOf("", "a", "ㅎ", "하", "한글", "새 요청입니다. abc 123!", "\n", "\t")) {
                assertFalse(MacKeyboardSync.shouldUsePasteText(text, source))
            }
        }
    }

    @Test
    fun pasteFallbackRequiresAnActualSupplementaryCharacterAndANonSecureField() {
        for (source in listOf(qwerty, han, abc)) {
            assertFalse(MacKeyboardSync.shouldUsePasteText("\uD83C", source))
            assertFalse(MacKeyboardSync.shouldUsePasteText("\uDF4E", source))
            assertTrue(MacKeyboardSync.shouldUsePasteText("사과 🍎", source))
            assertFalse(MacKeyboardSync.shouldUsePasteText("사과 🍎", source.copy(secureInput = true)))
        }
    }
}
