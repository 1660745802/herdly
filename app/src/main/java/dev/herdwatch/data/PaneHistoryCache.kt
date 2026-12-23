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
    private val maxChars: Int = MAX_CHARS,
    private val encrypt: ((String) -> String)? = null,
    private val decrypt: ((String) -> String)? = null,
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
                    val plain = serialize(latest)
                    val payload = encrypt?.let { "enc1\n" + it(plain) } ?: plain
                    tmp.writeText(payload, Charsets.UTF_8)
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

    /** Removes every memory and disk entry belonging to [hostId] (both shell and pane histories). */
    fun removeHost(hostId: String) {
        val prefix = "$hostId:"
        val hostDir = hostDirFor(hostId)
        synchronized(fileLock) {
            synchronized(lock) {
                val keys = entries.keys.filter { it == hostId || it.startsWith(prefix) }
                keys.forEach {
                    entries.remove(it)
                    queued.remove(it)
                }
            }
            hostDir?.deleteRecursively()
            // Also delete legacy flat file if one existed for hostId itself.
            legacyFileFor(hostId)?.delete()
        }
    }

    fun clear() {
        synchronized(fileLock) {
            synchronized(lock) {
                entries.clear()
                queued.clear()
            }
            dir?.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    private fun cap(entry: Entry): Entry {
        var text = entry.text
        if (text.isEmpty()) return entry
        if (maxChars > 0 && text.length > maxChars) {
            val cut = text.length - maxChars
            val nl = text.indexOf('\n', cut)
            text = if (nl in cut until text.length - 1) text.substring(nl + 1) else text.substring(cut)
        }
        if (maxLines <= 0) return if (text === entry.text) entry else entry.copy(text = text)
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
        if (totalLines <= maxLines) return if (text === entry.text) entry else entry.copy(text = text)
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
        val disk = file.readText(Charsets.UTF_8)
        val raw = if (disk.startsWith("enc1\n")) {
            val dec = decrypt ?: return null
            dec(disk.substring(5))
        } else {
            // If encryption is enabled, refuse stale plaintext files instead of reading unencrypted data.
            if (encrypt != null) {
                file.delete()
                return null
            }
            disk
        }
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

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun hostIdOf(key: String): String = key.substringBefore(':')

    private fun hostDirFor(hostId: String): File? =
        dir?.let { File(it, sha256Hex(hostId)) }

    private fun legacyFileFor(key: String): File? =
        dir?.let { File(it, "${sha256Hex(key)}.hist") }

    private fun fileFor(key: String): File? {
        val hostDir = hostDirFor(hostIdOf(key)) ?: return null
        return File(hostDir, "${sha256Hex(key)}.hist")
    }

    private fun pruneFiles() {
        val root = dir ?: return
        val files = root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".hist") }
            .toList()
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { it.delete() }
    }

    companion object {
        const val MAX_ENTRIES = 12
        const val MAX_LINES = 48_000
        const val MAX_FILES = 48
        /** Hard per-pane character ceiling (~2 MB UTF-8) to prevent OOM on minified single-line logs. */
        const val MAX_CHARS = 2 * 1024 * 1024
    }
}
