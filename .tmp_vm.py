import io

# --- repository: the window becomes a parameter -------------------------------
rp = "app/src/main/java/dev/herdwatch/data/HerdRepository.kt"
s = io.open(rp, encoding="utf-8").read()

old_sig = "    suspend fun readTranscript(hostId: String, ref: TranscriptSource.Ref?, cwd: String?): Transcript {"
new_sig = """    suspend fun readTranscript(
        hostId: String,
        ref: TranscriptSource.Ref?,
        cwd: String?,
        maxBytes: Int = TRANSCRIPT_BYTES,
    ): Transcript {"""
assert s.count(old_sig) == 1, "readTranscript signature"
s = s.replace(old_sig, new_sig)

old_cmd = "        val command = TranscriptSource.commandFor(ref, cwd, TRANSCRIPT_BYTES)"
new_cmd = "        val command = TranscriptSource.commandFor(ref, cwd, maxBytes)"
assert s.count(old_cmd) == 1, "commandFor call"
s = s.replace(old_cmd, new_cmd)

old_exec = "            useHost(hostId) { it.execCaptured(command, TRANSCRIPT_BYTES, capTail = false) }.let { out ->"
new_exec = "            useHost(hostId) { it.execCaptured(command, maxBytes, capTail = false) }.let { out ->"
assert s.count(old_exec) == 1, "execCaptured call"
s = s.replace(old_exec, new_exec)

io.open(rp, "w", encoding="utf-8", newline="").write(s)

# --- parser: say whether the reading reached the start of the log -------------
pp = "app/src/main/java/dev/herdwatch/domain/TranscriptParser.kt"
s = io.open(pp, encoding="utf-8").read()
old = "    fun parse(text: String, source: String): Transcript {"
new = "    fun parse(text: String, source: String, whole: Boolean = false): Transcript {"
assert s.count(old) == 1, "parse signature"
s = s.replace(old, new)
old_ret = """            Transcript(emptyList(), source, failure = "日志里没有可读的对话")
        } else {
            Transcript(turns, source)
        }"""
new_ret = """            Transcript(emptyList(), source, failure = "日志里没有可读的对话", whole = whole)
        } else {
            Transcript(turns, source, whole = whole)
        }"""
assert s.count(old_ret) == 1, "parse return"
s = s.replace(old_ret, new_ret)
io.open(pp, "w", encoding="utf-8", newline="").write(s)

# --- Transcript: carry `whole` ------------------------------------------------
tp = "app/src/main/java/dev/herdwatch/domain/AgentTranscript.kt"
s = io.open(tp, encoding="utf-8").read()
old = """data class Transcript(
    val turns: List<Turn>,
    val source: String,
    val failure: String? = null,
) {"""
new = """data class Transcript(
    val turns: List<Turn>,
    val source: String,
    val failure: String? = null,
    /**
     * Whether this reading reached the beginning of the log.
     *
     * The log is read from its tail, so the first turn on screen is usually not the agent's first
     * turn. Only a reading that came back shorter than the window it asked for proves the reader has
     * arrived at the start; a full window may or may not have cut one.
     */
    val whole: Boolean = false,
) {"""
assert s.count(old) == 1, "Transcript data class"
s = s.replace(old, new)
io.open(tp, "w", encoding="utf-8", newline="").write(s)
print("ok")
