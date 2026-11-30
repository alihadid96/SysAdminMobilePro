package desk

/** Swing uses this class (via the sun.awt.exception.handler system property) when an event dispatch throws. */
class SwingExceptionHandler {
    fun handle(t: Throwable) {
        try {
            val f = java.io.File(com.sysadminpro.mobile.core.util.AppPaths.home, "crash.log")
            f.appendText("[${java.time.Instant.now()}] EDT: ${t.stackTraceToString().take(8000)}\n")
        } catch (_: Throwable) {}
        try { desk.ui.Toasts.show("Caught UI error (${t.javaClass.simpleName}) — the app kept running") } catch (_: Throwable) {}
    }
}
