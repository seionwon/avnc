package com.gaurav.avnc.vnc

import androidx.annotation.Keep
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * This is a thin wrapper around native client.
 *
 *
 * -       +------------+                                    +----------+
 * -       | Public API |                                    | Observer |
 * -       +------------+                                    +-----A----+
 * -              |                                                |
 * -              |                                                |
 * -   JNI -------|------------------------------------------------|-----------
 * -              |                                                |
 * -              |                                                |
 * -      +-------v--------+       +--------------+       +--------v---------+
 * -      | Native Methods |------>| LibVNCClient |<----->| Native Callbacks |
 * -      +----------------+       +--------------+       +------------------+
 *
 *
 * For every new instance of [VncClient], we create a native 'rfbClient' and
 * store its pointer in [nativePtr]. Parameters for connection can be setup using
 * [configure]. Connection is then started using [connect]. Then incoming
 * messages are handled by [processServerMessage].
 *
 * To release the resources you must call [cleanup] after you are done with
 * this instance.
 */
class VncClient(private val observer: Observer) {

    /**
     * Interface for event observer.
     */
    interface Observer {
        fun getVncPassword(): String
        fun getVncCredentials(): UserCredential
        fun verifyVncServerCertificate(certificate: X509Certificate): Boolean
        fun onCutTextReceived(text: String)
        fun onFramebufferUpdated()
        fun onFramebufferSizeChanged(width: Int, height: Int)
        fun onPointerMoved(x: Int, y: Int)
        fun onBell()
        fun onDisplaysChanged(state: RemoteDisplayState) {}
        fun onKeyboardSourceChanged(source: RemoteKeyboardSource) {}
    }

    /**
     * Value of the pointer to native 'rfbClient'. This is passed to all native methods.
     */
    private val nativePtr: Long

    init {
        nativePtr = nativeClientCreate()
        if (nativePtr == 0L)
            throw RuntimeException("Could not create native rfbClient!")
    }

    @Volatile
    var connected = false
        private set

    @Volatile
    var isAppleKeyboardSyncSupported = false
        private set

    // Receiver and sender run on separate threads. Keep the same snapshot for
    // repeated reports so an intervening change can invalidate a queued shortcut.
    @Volatile
    private var latestKeyboardSource: RemoteKeyboardSource? = null

    private var destroyed = false

    /**
     * Lock protecting access to [connected] & [destroyed] state.
     */
    private val stateLock = ReentrantReadWriteLock()

    /**
     * If true, all input to remote server is disabled
     */
    private val inputDisabled = AtomicBoolean(false)

    /**
     * If true, client stops sending framebuffer update requests to server
     */
    val frameBufferUpdatesPaused = AtomicBoolean(false)


    /**
     * Latest pointer position. See [moveClientPointer].
     */
    var pointerX = 0; private set
    var pointerY = 0; private set

    /**
     * Cursor info, used by Renderer
     */
    @Volatile
    var cursorInfo = CursorInfo()

    /**
     * Client-side cursor rendering creates a synchronization issue.
     * Suppose if pointer is moved to (50,10) by client. A PointerEvent is sent
     * to the server and cursor is immediately rendered on (50,10).
     * Some servers (e.g. Vino) will send back a PointerPosition event for (50, 10).
     * But, by the time that event is received from server, pointer on client
     * might have already moved to (60,20) (this is almost guaranteed to happen
     * with touchpad/relative action mode). So the cursor will probably 'jump back'
     * depending on the order of these events.
     *
     * This flags works around the issue by temporarily ignoring serer-side updates.
     */
    @Volatile
    var ignorePointerMovesByServer = false


    /**
     * Value of the most recent cut text sent/received from server
     */
    @Volatile
    private var lastCutText: String? = null

    /**
     * Setup different properties for this client.
     *
     * @param securityType RFB security type to use.
     */
    fun configure(securityType: Int, useLocalCursor: Boolean, imageQuality: Int, useRawEncoding: Boolean) {
        stateLock.read {
            if (!connected && !destroyed) {
                nativeConfigure(nativePtr, securityType, useLocalCursor, imageQuality, useRawEncoding)
            }
        }
    }

    fun configureAppleDisplay(displayMode: Int, initialDisplay: Int, viewOnly: Boolean = false) {
        stateLock.read {
            if (!connected && !destroyed) {
                nativeConfigureAppleDisplay(nativePtr, displayMode, initialDisplay)
                nativeSetViewOnly(nativePtr, viewOnly)
            }
        }
    }

    fun setupRepeater(serverId: Int) {
        stateLock.read {
            if (!connected && !destroyed)
                nativeSetDest(nativePtr, "ID", serverId)
        }
    }

    /**
     * Initializes VNC connection.
     */
    fun connect(host: String, port: Int, certificateHost: String = host, authenticatedTunnel: Boolean = false) {
        stateLock.read {
            check(!connected) { "Already connected" }
            check(!destroyed) { "Client has been destroyed" }

            val name = certificateHost.removeSurrounding("[", "]")
            val expectedHost = try {
                if (':' in name) name.substringBefore('%') else java.net.IDN.toASCII(name)
            } catch (e: IllegalArgumentException) {
                throw IOException("Invalid server hostname", e)
            }
            if (!nativeInit(nativePtr, host, port, expectedHost, authenticatedTunnel))
                throw IOException(nativeGetLastErrorStr())
        }
        stateLock.write {
            if (!destroyed) {
                connected = true
                isAppleKeyboardSyncSupported = nativeIsAppleKeyboardSyncSupported(nativePtr)
            }
        }
    }

    /**
     * Waits for incoming server message, parses it and then invokes appropriate callbacks.
     */
    fun processServerMessage() {
        stateLock.read {
            if (connected && nativeProcessServerMessage(nativePtr))
                return
        }

        // Either not connected or an error occurred when processing message
        stateLock.write {
            connected = false
            throw IOException(nativeGetLastErrorStr())
        }
    }

    /**
     * Name of remote desktop
     */
    fun getDesktopName(): String {
        ifConnected {
            return nativeGetDesktopName(nativePtr)
        }
        return ""
    }

    /**
     * Sends Key event to remote server.
     *
     * @param keySym    Key symbol
     * @param xtCode    Key code from [XTKeyCode]
     * @param isDown    true for key down, false for key up
     */
    fun sendKeyEvent(keySym: Int, xtCode: Int, isDown: Boolean) = ifConnectedAndInteractive {
        nativeSendKeyEvent(nativePtr, keySym, xtCode, isDown)
    }

    /**
     * Sends pointer event to remote server.
     *
     * @param x    Horizontal pointer coordinate
     * @param y    Vertical pointer coordinate
     * @param mask Button mask to identify which button was pressed.
     */
    fun sendPointerEvent(x: Int, y: Int, mask: Int) = ifConnectedAndInteractive {
        nativeSendPointerEvent(nativePtr, x, y, mask)
    }

    /**
     * Updates client-side pointer position.
     * No event is sent to server.
     *
     * Primary use-case is to update pointer position during gestures.
     * This way we can immediately render the cursor on new position without
     * waiting for Network IO.
     *
     * It also helps with servers which don't send pointer-position updates
     * if pointer was moved by the client.
     *
     * @param x    Horizontal pointer coordinate
     * @param y    Vertical pointer coordinate
     */
    fun moveClientPointer(x: Int, y: Int) = ifConnected {
        pointerX = x
        pointerY = y
        observer.onPointerMoved(x, y)
    }


    /**
     * Sends text to remote desktop's clipboard.
     */
    fun sendCutText(text: String) = ifConnectedAndInteractive {
        if (text != lastCutText) {
            val sent = if (nativeIsUTF8CutTextSupported(nativePtr))
                nativeSendCutText(nativePtr, text.toByteArray(StandardCharsets.UTF_8), true)
            else
                nativeSendCutText(nativePtr, text.toByteArray(StandardCharsets.ISO_8859_1), false)
            if (sent)
                lastCutText = text
        }
    }

    /**
     * Set remote desktop size to given dimensions.
     * This needs server support to actually work.
     * Non-positive [width] & [height] are ignored.
     */
    fun setDesktopSize(width: Int, height: Int) = ifConnected {
        if (width > 0 && height > 0)
            nativeSetDesktopSize(nativePtr, width, height)
    }

    /**
     * Select a single remote display by ID (1 of up to 6 displays).
     * Supported on macOS Screen Sharing servers (RFB 3.889).
     */
    fun selectDisplay(displayId: Long) = ifConnected {
        if (displayId != RemoteDisplayState.ALL_DISPLAYS && displayId != 0L) {
            nativeSelectDisplay(nativePtr, displayId)
        }
    }

    fun toggleInputSource(expected: RemoteKeyboardSource) = ifConnectedAndInteractive {
        if (latestKeyboardSource === expected && !expected.secureInput && expected.sourceId.isNotBlank())
            nativeToggleInputSource(nativePtr, expected.isGureum)
    }

    fun sendTextDiff(backspaces: Int, text: String) = ifConnectedAndInteractive {
        if (backspaces > 0 || text.isNotEmpty()) {
            val bytes = if (text.isNotEmpty()) text.toByteArray(StandardCharsets.UTF_8) else null
            nativeSendTextDiff(nativePtr, backspaces, bytes)
        }
    }

    fun sendUnicodeText(text: String) = ifConnectedAndInteractive {
        if (text.isNotEmpty())
            nativeSendUnicodeText(nativePtr, text.toByteArray(StandardCharsets.UTF_8))
    }

    fun pasteText(text: String) = ifConnectedAndInteractive {
        // The receiving thread can report a password field while this paste waits in the queue.
        if (text.isNotEmpty() && latestKeyboardSource?.secureInput != true)
            nativePasteText(nativePtr, text.toByteArray(StandardCharsets.UTF_8))
    }

    fun restoreClipboard() = ifConnectedAndInteractive {
        nativeRestoreClipboard(nativePtr)
    }

    fun setInputDisabled(disabled: Boolean) {
        inputDisabled.set(disabled)
    }

    /**
     * Sends frame buffer update request to remote server.
     */
    fun refreshFrameBuffer() = ifConnected {
        if (!frameBufferUpdatesPaused.get())
            nativeRefreshFrameBuffer(nativePtr)
    }

    /**
     * Change framebuffer update status.
     * If paused, client will effectively stop asking for framebuffer updates from server.
     * This will do network IO when resuming, so must not be called from Main thread.
     */
    fun setFrameBufferUpdatesPaused(pause: Boolean) {
        stateLock.read {
            if (destroyed || !frameBufferUpdatesPaused.compareAndSet(!pause, pause))
                return

            nativePauseFramebufferUpdates(nativePtr, pause)
            refreshFrameBuffer()
        }
    }


    /**
     * Updates the bound GL texture from the revision it holds. A new texture starts at zero.
     * Returns the uploaded revision, or zero if the texture needs initializing on the next draw.
     */
    fun uploadFrameTexture(uploadedRevision: Long = 0L): Long {
        ifConnected { return nativeUploadFrameTexture(nativePtr, uploadedRevision) }
        return 0L
    }

    /**
     * Upload cursor contents in currently active OpenGL texture
     */
    fun uploadCursorTexture(): Boolean {
        ifConnected { return nativeUploadCursorTexture(nativePtr) }
        return false
    }

    /**
     * Release all resources allocated by the client.
     * DO NOT use this client after [cleanup].
     */
    fun cleanup() {
        stateLock.write {
            if (!destroyed) {
                nativeCleanup(nativePtr)
                connected = false
                destroyed = true
            }
        }
    }

    private inline fun ifConnected(block: () -> Unit) = stateLock.tryRead {
        if (connected && !destroyed)
            block()
    }

    private inline fun ifConnectedAndInteractive(block: () -> Unit) = ifConnected {
        if (!inputDisabled.get())
            block()
    }

    /**
     * Non-blocking variant of [ReentrantReadWriteLock.read].
     *
     * In normal situation, we will always be able to acquire read-lock immediately
     * because write-lock is only used to update the state. Moreover, write-lock is
     * only held for very small duration.
     *
     * But it is possible for the following situation:
     * 1. Thread A is holding read-lock to do a long running network IO (e.g. [sendCutText])
     * 2. Thread B want to acquire write-lock (most probably in [processServerMessage])
     * 3. Thread C, which can be the Main thread, wants to acquire read-lock (e.g. [moveClientPointer])
     *
     * Thread C can't acquire read-lock until both A & B are done. This can lead to
     * ANRs. [tryRead] can be used in such scenarios because if Thread B is waiting for
     * write-lock that most likely means connection has been closed, and action of
     * thread C will fail anyway.
     */
    private inline fun <T> ReentrantReadWriteLock.tryRead(block: () -> T) {
        if (this.readLock().tryLock(0, TimeUnit.SECONDS)) {
            try {
                block()
            } finally {
                this.readLock().unlock()
            }
        }
    }

    private external fun nativeClientCreate(): Long
    private external fun nativeConfigure(clientPtr: Long, securityType: Int, useLocalCursor: Boolean, imageQuality: Int, useRawEncoding: Boolean)
    private external fun nativeConfigureAppleDisplay(clientPtr: Long, displayMode: Int, initialDisplay: Int)
    private external fun nativeInit(clientPtr: Long, host: String, port: Int, certificateHost: String, authenticatedTunnel: Boolean): Boolean
    private external fun nativeSetDest(clientPtr: Long, host: String, port: Int)
    private external fun nativeProcessServerMessage(clientPtr: Long): Boolean
    private external fun nativeSendKeyEvent(clientPtr: Long, keySym: Int, xtCode: Int, isDown: Boolean): Boolean
    private external fun nativeSendPointerEvent(clientPtr: Long, x: Int, y: Int, mask: Int): Boolean
    private external fun nativeSendCutText(clientPtr: Long, bytes: ByteArray, isUTF8: Boolean): Boolean
    private external fun nativeIsUTF8CutTextSupported(clientPtr: Long): Boolean
    private external fun nativeIsAppleKeyboardSyncSupported(clientPtr: Long): Boolean
    private external fun nativeToggleInputSource(clientPtr: Long, useShift: Boolean): Boolean
    private external fun nativeSendTextDiff(clientPtr: Long, backspaces: Int, utf8Bytes: ByteArray?): Boolean
    private external fun nativeSendUnicodeText(clientPtr: Long, utf8Bytes: ByteArray): Boolean
    private external fun nativePasteText(clientPtr: Long, utf8Bytes: ByteArray): Boolean
    private external fun nativeRestoreClipboard(clientPtr: Long): Boolean
    private external fun nativeSetDesktopSize(clientPtr: Long, width: Int, height: Int): Boolean
    private external fun nativeSelectDisplay(clientPtr: Long, displayId: Long): Boolean
    private external fun nativeSetViewOnly(clientPtr: Long, viewOnly: Boolean)
    private external fun nativeRefreshFrameBuffer(clientPtr: Long): Boolean
    private external fun nativePauseFramebufferUpdates(clientPtr: Long, pause: Boolean)
    private external fun nativeGetDesktopName(clientPtr: Long): String
    private external fun nativeGetWidth(clientPtr: Long): Int
    private external fun nativeGetHeight(clientPtr: Long): Int
    private external fun nativeIsEncrypted(clientPtr: Long): Boolean
    private external fun nativeUploadFrameTexture(clientPtr: Long, uploadedRevision: Long): Long
    private external fun nativeUploadCursorTexture(clientPtr: Long): Boolean
    private external fun nativeGetLastErrorStr(): String
    private external fun nativeCleanup(clientPtr: Long)

    @Keep
    private fun cbGetPassword() = observer.getVncPassword()

    @Keep
    private fun cbGetCredential() = observer.getVncCredentials()

    @Keep
    private fun cbVerifyServerCertificate(der: ByteArray): Boolean {
        val cert = ByteArrayInputStream(der).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        return observer.verifyVncServerCertificate(cert as X509Certificate)
    }

    @Keep
    private fun cbGotXCutText(bytes: ByteArray, isUTF8: Boolean) {
        (if (isUTF8) StandardCharsets.UTF_8 else StandardCharsets.ISO_8859_1).let {
            val cutText = it.decode(ByteBuffer.wrap(bytes)).toString()
            if (cutText != lastCutText) {
                lastCutText = cutText
                observer.onCutTextReceived(cutText)
            }
        }
    }

    @Keep
    private fun cbFinishedFrameBufferUpdate() = observer.onFramebufferUpdated()

    @Keep
    private fun cbFramebufferSizeChanged(w: Int, h: Int) = observer.onFramebufferSizeChanged(w, h)


    @Keep
    private fun cbBell() = observer.onBell()

    @Keep
    private fun cbHandleCursorPos(x: Int, y: Int) {
        if (!ignorePointerMovesByServer)
            moveClientPointer(x, y)
    }

    @Keep
    private fun cbHandleCursorInfo(width: Int, height: Int, xHot: Int, yHot: Int) {
        cursorInfo = CursorInfo(width, height, xHot, yHot)
        cbFinishedFrameBufferUpdate() // Fake call to trigger rendering
    }

    @Keep
    private fun cbDisplaysChanged(currentDisplayId: Long, supportsSelection: Boolean,
                                  ids: LongArray, widths: IntArray, heights: IntArray, flags: IntArray) {
        val displays = ids.indices.map { i ->
            val f = flags[i]
            RemoteDisplay(
                    id = ids[i],
                    index = i + 1,
                    width = widths[i],
                    height = heights[i],
                    isMain = (f and RemoteDisplay.FLAG_MAIN) != 0,
                    isMirrored = (f and RemoteDisplay.FLAG_MIRRORED) != 0,
                    isVirtual = (f and RemoteDisplay.FLAG_VIRTUAL) != 0
            )
        }
        observer.onDisplaysChanged(RemoteDisplayState(currentDisplayId, displays, supportsSelection))
    }

    @Keep
    private fun cbKeyboardSourceChanged(sourceId: String, secureInput: Boolean) {
        val source = RemoteKeyboardSource(sourceId, secureInput)
        if (latestKeyboardSource == source) return
        latestKeyboardSource = source
        observer.onKeyboardSourceChanged(source)
    }


    /**
     * Native library initialization
     */
    companion object {
        fun loadLibrary() {
            System.loadLibrary("native-vnc")
        }

        @JvmStatic
        private external fun initLibrary()

        init {
            loadLibrary()
            initLibrary()
        }
    }
}
