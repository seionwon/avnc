/*
 * Copyright (c) 2026  AVNC Contributors.
 *
 * SPDX-License-Identifier:  GPL-3.0-or-later
 *
 * See COPYING.txt for more details.
 */

package com.gaurav.avnc.ui.vnc.input

import android.os.Build
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.gaurav.avnc.instrumentation
import com.gaurav.avnc.targetContext
import com.gaurav.avnc.util.AppPreferences
import com.gaurav.avnc.viewmodel.VncViewModel
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
class InputViewTest {
    private fun input(committedOnly: Boolean, block: InputView.InputConnection.() -> Unit): List<String> {
        val events = mutableListOf<String>()
        val handler = mockk<InputHandler>()
        val model = mockk<VncViewModel>()
        every { handler.isAppleSession } returns true
        every { handler.isRemoteSecureInput } returns false
        every { handler.prefersCommittedTextOnly } returns committedOnly
        every { handler.onTextInput(any(), any()) } answers {
            events.add("edit ${firstArg<Int>()} ${secondArg<String>()}")
            true
        }
        every { handler.onKeyEvent(any()) } answers {
            val key = firstArg<KeyEvent>()
            events.add("key ${key.keyCode} ${key.action}")
            true
        }
        instrumentation.runOnMainSync {
            val prefs = AppPreferences(targetContext)
            every { model.pref } returns prefs
            val view = InputView(targetContext)
            view.initialize(model, handler)
            view.onCreateInputConnection(EditorInfo()).block()
        }
        return events
    }

    private val enter = listOf("key ${KeyEvent.KEYCODE_ENTER} ${KeyEvent.ACTION_DOWN}",
                               "key ${KeyEvent.KEYCODE_ENTER} ${KeyEvent.ACTION_UP}")

    @Test
    fun submitInsideBatchSendsNewCommitOnceBeforeEnter() {
        for (committedOnly in listOf(true, false)) {
            val events = input(committedOnly) {
                commitText("앞선 요청", 1)
                performEditorAction(EditorInfo.IME_ACTION_DONE)
                beginBatchEdit()
                setComposingText("가", 1)
                commitText("갑", 1)
                performEditorAction(EditorInfo.IME_ACTION_DONE)
                endBatchEdit()
                commitText("새 요청", 1)
            }
            assertEquals(listOf("edit 0 앞선 요청") + enter + "edit 0 갑" + enter + "edit 0 새 요청", events)
        }
    }

    @Test
    fun enterKeyFlushesPendingCompositionWithoutRepeatingCommittedText() {
        val events = input(committedOnly = true) {
            commitText("한", 1)
            setComposingText("글", 1)
            sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            finishComposingText()
        }
        assertEquals(listOf("edit 0 한", "edit 0 글") + enter, events)
    }
}
