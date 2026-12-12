package com.example.hub.session

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded diagnostic reports on disk. A later successful launch does not
 * delete a failed launch. Reports omit save payloads.
 */
class DiagnosticHistory(private val directory: File) {
    private val sequence = AtomicInteger()

    fun store(report: String) {
        if (report.isBlank()) return
        directory.mkdirs()
        val stamp = System.currentTimeMillis().toString().padStart(16, '0')
        val turn = sequence.getAndIncrement().toString().padStart(4, '0')
        File(directory, "$stamp-$turn.txt").writeText(report.take(MAX_CHARS))
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".txt") }
            ?.sortedBy { it.name }
            ?: return
        val extra = files.size - LIMIT
        if (extra > 0) {
            files.take(extra).forEach { it.delete() }
        }
    }

    fun latest(): String? = files().lastOrNull()?.readText()

    fun all(): List<String> = files().map { it.readText() }

    private fun files(): List<File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".txt") }
            ?.sortedBy { it.name }
            ?: emptyList()

    companion object {
        const val LIMIT = 8
        const val MAX_CHARS = 48_000
    }
}
