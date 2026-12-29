package com.iutraderai.log

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Logs locais completos. Nada sai do aparelho.
 *  Ao abrir, recarrega o arquivo da sessão anterior: se o processo for
 *  morto/crashar (ex.: janela flutuante some), o motivo continua
 *  disponível no botão GERAR LOGS -> COPIAR LOGS. */
object LogStore {
    private val lines = ArrayDeque<String>()
    private const val MAX_LINES = 4000
    @Volatile private var file: File? = null
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    @Volatile private var crashHandlerInstalled = false

    @Synchronized
    fun init(dir: File) {
        val f = File(dir, "iu-trader-ai.log")
        if (file?.absolutePath == f.absolutePath) return
        file = f
        try {
            if (f.exists()) {
                val previous = f.readLines().takeLast(MAX_LINES - 2)
                if (previous.isNotEmpty() && lines.isEmpty()) {
                    lines.addLast("---- logs da sessao anterior (recarregados) ----")
                    previous.forEach { lines.addLast(it) }
                }
            }
        } catch (_: Exception) { }
        installCrashHandler()
    }

    /** Registra crash não tratado no arquivo antes de o processo morrer. */
    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                logError("crash", "excecao nao tratada na thread ${thread.name}; processo vai encerrar", error)
            } catch (_: Throwable) { }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Log detalhado removido a pedido do usuário: não grava memória nem
     *  arquivo (antes cada chamada abria o arquivo e fazia append, várias
     *  por quadro, atrasando a leitura). Só erro grave é registrado. */
    fun log(tag: String, message: String) { /* no-op */ }

    @Synchronized
    private fun logLine(tag: String, message: String) {
        val line = "${fmt.format(Date())} [$tag] $message"
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        try { file?.appendText(line + "\n") } catch (_: Exception) { }
    }

    @Synchronized
    fun logError(tag: String, message: String, t: Throwable?) {
        logLine(tag, "ERRO: $message" + (t?.let { " :: ${it.javaClass.name}: ${it.message}\n${it.stackTraceToString()}" } ?: ""))
    }

    @Synchronized
    fun dump(): String = if (lines.isEmpty()) "Nenhum erro registrado." else lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        try { file?.writeText("") } catch (_: Exception) { }
    }
}
