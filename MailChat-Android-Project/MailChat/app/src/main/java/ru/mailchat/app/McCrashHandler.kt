package ru.mailchat.app

import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/** Captures fatal process crashes locally; upload is resumed on the next app start. */
class McCrashHandler(
    private val logger: McLogger,
    private val diagnostics: McDiagnostics,
    private val previous: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {

    companion object {
        private val handlingCrash = AtomicBoolean(false)

        fun install(logger: McLogger, diagnostics: McDiagnostics) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current !is McCrashHandler) {
                Thread.setDefaultUncaughtExceptionHandler(
                    McCrashHandler(logger, diagnostics, current)
                )
            }
        }
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (handlingCrash.compareAndSet(false, true)) {
            runCatching { diagnostics.markCrash() }
            runCatching {
                logger.error(
                    "FATAL: аварийное завершение потока " + thread.name + "\n" +
                        throwable.stackTraceToString().take(20000)
                )
            }
        }

        if (previous != null) {
            previous.uncaughtException(thread, throwable)
        } else {
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }
}
