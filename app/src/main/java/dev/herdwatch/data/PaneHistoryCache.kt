package dev.herdwatch.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest

/**
 * Local history kept per host/pane across page visits, reconnects and process restarts.
 *
 * A host's `pane.read` only returns a tail, and a full-screen TUI usually has no host scrollback at
 * all, so every line the app managed to page back was lost the moment the reader left the page.
 * Keeping the merged buffer here makes the page reopen with its history and lets the fresh tail
 * splice into it through [dev.herdwatch.domain.PaneHistory].
 *
 * Memory is an access-ordered LRU; disk files are bounded by line count and pruned to a small
 * number of panes so old panes cannot grow without limit. Disk writes are asynchronous and always
 * write the latest in-memory entry, so two quick updates cannot leave the older one on disk.
 */
class PaneHistoryCache(
    private val dir: File? = null,
    private val scope: CoroutineScope? = null,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxLines: Int = MAX_LINES,
    private val maxFiles: Int = MAX_FILES,
) {
    data class Entry(
        val text: String,
        val historyEnded: Boolean = false,
        val historyLines: Int = 0,
        val historyFailed: Boolean = false,
    )

    private val lock = Any()
    private val fileLock = Any()
    private val ioMutex = Mutex()
    /** Keys with a queued write; the job reads the latest entry, so one queued write is enough. */
    private val queued = HashSet<String>()
    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    /** Memory-only read; null when the entry has not been loaded from disk yet. */
    fun peek(key: String): Entry? = synchronized(lock) { entries[key] }

    /**
     * Reads an entry, falling back to disk on a memory miss. Call off the main thread for panes
     * whose history may be several thousand lines.
     */
    fun load(key: String): Entry? {
        synchronized(lock) { entries[key] }?.let { return it }
        val file = fileFor(key) ?: return null
        // Read under the file lock so a concurrent remove/clear or atomic replace cannot be
        // observed half-way through a file write.
        val loaded = synchronized(fileLock) { runCatching { readFile(file) }.getOrNull() } ?: return null
        return synchronized(lock) { entries.getOrPut(key) { loaded } }
    }

    /**
     * Reads the stored copy without consulting or filling memory. [load] answers from memory first,
     * so once a fresh tail has been put the older lines on disk would never be seen by a caller that
     * wants to merge them in.
     */
    fun loadFromDisk(key: String): Entry? {
        val file = fileFor(key) ?: return null
        return synchronized(fileLock) { runCatching { readFile(file) }.getOrNull() }
    }

    fun put(key: String, entry: Entry) {
        val capped = cap(entry)
        synchronized(lock) {
            if (entries[key] == capped) return
            entries[key] = capped
        }
        val job: () -> Unit = job@{
            val file = fileFor(key) ?: return@job
            synchronized(fileLock) {
                // Re-check under the file lock: a remove/clear that happened after this job was
                // queued must win rather than having the job resurrect the deleted entry.
                val latest = synchronized(lock) { queued.remove(key); entries[key] } ?: return@synchronized
                runCatching {
                    file.parentFile?.mkdirs()
                    val tmp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
                    tmp.writeText(serialize(latest), Charsets.UTF_8)
                    if (!tmp.renameTo(file)) {
                        file.delete()
                        if (!tmp.renameTo(file)) {
                            tmp.copyTo(file, overwrite = true)
                            tmp.delete()
                        }
                    }
                    pruneFiles()
                }
            }
        }
        val s = scope
        if (s != null) {
            if (!synchronized(lock) { queued.add(key) }) return
            s.launch(Dispatchers.IO) { ioMutex.withLock { job() } }
        } else if (dir != null) {
            job()
        }
    }

    fun remove(key: String) {
        synchronized(fileLock) {
            synchronized(lock) { entries.remove(key) }
            fileFor(key)?.delete()
        }
    }

    fun clear() {
        synchronized(fileLock) {
            synchronized(lock) { entries.clear() }
            dir?.listFiles()?.forEach { it.delete() }
        }
    }

    private fun cap(entry: Entry): Entry {
        if (maxLines <= 0) return entry
        val text = entry.text
        if (text.isEmpty()) return entry
        var start = 0
        var i = 0
        val n = text.length
        // Find the first line of the last maxLines lines without splitting the string first.
        var newlineCount = 0
        while (i < n) {
            if (text[i] == '\n') newlineCount++
            i++
        }
        val hasTrailingNewline = text.endsWith('\n')
        val totalLines = newlineCount + if (hasTrailingNewline) 0 else 1
        if (totalLines <= maxLines) return entry
        val drop = totalLines - maxLines
        var seen = 0
        i = 0
        while (i < n && seen < drop) {
            if (text[i] == '\n') {
                seen++
                start = i + 1
            }
            i++
        }
        return entry.copy(text = text.substring(start))
    }

    private fun serialize(entry: Entry): String = buildString {
        append("v1\t")
        append(if (entry.historyEnded) 1 else 0)
        append('\t')
        append(entry.historyLines)
        append('\t')
        append(if (entry.historyFailed) 1 else 0)
        append('\n')
        append(entry.text)
    }

    private fun readFile(file: File): Entry? {
        if (!file.isFile) return null
        val raw = file.readText(Charsets.UTF_8)
        val newline = raw.indexOf('\n')
        if (newline < 0) return null
        val header = raw.substring(0, newline).split('\t')
        if (header.firstOrNull() != "v1") return null
        val ended = header.getOrNull(1) == "1"
        val lines = header.getOrNull(2)?.toIntOrNull() ?: 0
        val failed = header.getOrNull(3) == "1"
        return Entry(
            text = raw.substring(newline + 1),
            historyEnded = ended,
            historyLines = lines,
            historyFailed = failed,
        )
    }

    private fun fileFor(key: String): File? {
        val root = dir ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(root, "$digest.hist")
    }

    private fun pruneFiles() {
        val root = dir ?: return
        val files = root.listFiles { f -> f.isFile && f.name.endsWith(".hist") } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { it.delete() }
    }

    companion object {
        const val MAX_ENTRIES = 12
        const val MAX_LINES = 48_000
        const val MAX_FILES = 48
    }
}
