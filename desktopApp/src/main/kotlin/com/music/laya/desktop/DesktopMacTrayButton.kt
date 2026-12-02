package com.music.laya.desktop

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer

/**
 * Lets macOS dim Laya's menu-bar icon on an inactive display, as it does every other status item.
 *
 * The JDK's TrayIcon (CTrayIcon.m, JDK 21 and current mainline) draws the item through its own
 * NSStatusBarButton subclass, AWTTrayIconView, and never clears that button's `bordered` flag. A
 * bordered status-bar button keeps its full brightness on a display whose menu bar is inactive, so
 * Laya's icon stayed white while its neighbours greyed out. Measured with the same template image:
 * bordered 232 → 233 (unchanged) on the inactive bar, unbordered 240 → 142, like the system's own
 * items. Clicks and the menu stay the JDK's: only that one flag on the JDK's own view changes.
 */
internal object DesktopMacTrayButton {

    private interface DispatchFn : Callback {
        fun invoke(context: Pointer?)
    }

    private val objc: NativeLibrary? by lazy {
        if (!DesktopPlatform.isMac) null else runCatching { NativeLibrary.getInstance("objc") }.getOrNull()
    }
    private val msgSend: Function? by lazy { objc?.getFunction("objc_msgSend") }

    /** Held so JNA does not collect the callback while AppKit still has it queued. */
    private val onMain = object : DispatchFn {
        override fun invoke(context: Pointer?) {
            runCatching { unborderTrayViews() }
                .onFailure { DesktopTrackLog.log("tray button: ${it.message}") }
        }
    }

    /** Queues the change on AppKit's main thread; call after the tray icon is added or its image changes. */
    fun unborder() {
        if (!DesktopPlatform.isMac) return
        runCatching {
            val system = NativeLibrary.getInstance("System")
            val mainQueue = system.getGlobalVariableAddress("_dispatch_main_q")
            system.getFunction("dispatch_async_f").invoke(Void::class.java, arrayOf(mainQueue, null, onMain))
        }.onFailure { DesktopTrackLog.log("tray button dispatch: ${it.message}") }
    }

    private fun unborderTrayViews() {
        val viewClass = objcClass("AWTTrayIconView") ?: return
        val app = send(objcClass("NSApplication") ?: return, "sharedApplication") ?: return
        val windows = send(app, "windows") ?: return
        val count = sendLong(windows, "count")
        for (i in 0 until count) {
            val window = send(windows, "objectAtIndex:", i) ?: continue
            findViews(send(window, "contentView"), viewClass, depth = 0).forEach { view ->
                if (sendBool(view, "isBordered")) {
                    send(view, "setBordered:", 0.toByte())
                    send(view, "setNeedsDisplay:", 1.toByte())
                }
            }
        }
    }

    /** The status item's window holds the JDK's view as its content view, or just under it. */
    private fun findViews(view: Pointer?, viewClass: Pointer, depth: Int): List<Pointer> {
        if (view == null || depth > 3) return emptyList()
        if (sendBool(view, "isKindOfClass:", viewClass)) return listOf(view)
        val subviews = send(view, "subviews") ?: return emptyList()
        return (0 until sendLong(subviews, "count")).flatMap { i ->
            findViews(send(subviews, "objectAtIndex:", i), viewClass, depth + 1)
        }
    }

    private fun objcClass(name: String): Pointer? =
        objc?.getFunction("objc_getClass")?.invoke(Pointer::class.java, arrayOf(name)) as Pointer?

    private fun selector(name: String): Pointer? =
        objc?.getFunction("sel_registerName")?.invoke(Pointer::class.java, arrayOf(name)) as Pointer?

    private fun args(target: Pointer, name: String, extra: Array<out Any?>): Array<Any?> {
        val all = arrayOfNulls<Any?>(extra.size + 2)
        all[0] = target
        all[1] = selector(name)
        extra.forEachIndexed { i, value -> all[i + 2] = value }
        return all
    }

    private fun send(target: Pointer, name: String, vararg extra: Any?): Pointer? =
        msgSend?.invoke(Pointer::class.java, args(target, name, extra)) as Pointer?

    private fun sendLong(target: Pointer, name: String, vararg extra: Any?): Long =
        (msgSend?.invoke(Long::class.javaObjectType, args(target, name, extra)) as Long?) ?: 0L

    /** BOOL comes back in the low byte of the return register on arm64 and x86_64. */
    private fun sendBool(target: Pointer, name: String, vararg extra: Any?): Boolean =
        (sendLong(target, name, *extra) and 0xFF) != 0L
}
