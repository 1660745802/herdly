package dev.herdwatch.term

import java.util.Base64

/**
 * A VT100/xterm-compatible-enough screen buffer for an interactive SSH shell.
 *
 * Pure JVM: no Android types, so it can be exercised by `testDebugUnitTest`. All mutating
 * entry points are `@Synchronized`; a UI thread may call [snapshot] while the IO thread is
 * inside [feed].
 *
 * Colours are xterm palette indices 0..255, or `null` for "use the theme default". A
 * truecolour value is stored as `0x1000000 or (r shl 16) or (g shl 8) or b` — the high bit
 * cannot collide with a palette index in 0..255. Consumers must check
 * `value >= 0x1000000` before treating a colour as a palette index.
 *
 * Deliberately unsupported: reflow on resize, sixel/kitty graphics, mouse reporting
 * (DECSET 1000..1006 are swallowed) and focus events (1004) are tracked by nothing — the UI
 * layer decides those policies itself. Bracketed paste (DECSET 2004) *is* tracked and exposed
 * on [VtSnapshot.bracketedPaste] so the UI can wrap clipboard pastes in ESC[200~ .. ESC[201~.
 */
class VtScreen(
    cols: Int = 80,
    rows: Int = 24,
    private val maxScrollback: Int = 2000,
) {
    private var width = cols.coerceAtLeast(1)
    private var height = rows.coerceAtLeast(1)

    /** Active grid. While the alternate screen is up, [primaryGrid] holds the other one. */
    private var grid: Array<Row> = newGrid(height, width)
    private var primaryGrid: Array<Row>? = null
    private val scrollback = ArrayDeque<Row>()

    private var alternate = false
    private var cursorRow = 0
    private var cursorCol = 0
    private var wrapPending = false
    private var cursorVisible = true
    private var autowrap = true
    private var originMode = false
    private var appCursorKeys = false
    /** DECSET 2004: the remote wants clipboard pastes wrapped in ESC[200~ .. ESC[201~. */
    private var bracketedPaste = false

    /**
     * Name the running program asked the terminal to display (OSC 0/2).
     *
     * vim, tmux and ssh set this so the window can say what is running; without it a phone screen
     * shows the host name for a pane that is actually inside `vim .env`.
     */
    private var title: String? = null
    private val oscBuffer = StringBuilder(64)

    /**
     * Status the running program reported about itself (OSC 7501, the Herdr Program Status
     * Protocol). This is the only honest source for "what is the program doing": the client never
     * guesses from screen contents, which is why an unparsed state stays `null`.
     */
    private var programStatus: VtProgramStatus? = null
    /** Last reported state word, kept after `state=clear` so the turn counter can see the change. */
    private var programState: String? = null
    private var turn = 0L

    /**
     * How many BEL bytes have arrived. The screen does not beep; the page reads this counter and
     * gives the user the one signal a phone can give for "the program wants attention".
     */
    private var bellCount = 0L
    private var scrollTop = 0
    private var scrollBottom = height - 1
    private val pen = Pen()
    private var savedCursor: SavedCursor? = null
    private var alternatesReturn: SavedCursor? = null

    private var revision = 0L
    private var dirty = false

    @Synchronized
    fun applicationCursorKeys(): Boolean = appCursorKeys

    @Synchronized
    fun bracketedPaste(): Boolean = bracketedPaste

    // Parser state.
    private var state = S_GROUND
    private var params = IntArray(MAX_CSI_PARAMS)
    private var paramSub = BooleanArray(MAX_CSI_PARAMS)
    private var paramCount = 0
    private var digit = -1
    private var pendingSub = false
    private var prefix = 0
    private var intermediate = 0
    private var csiLength = 0
    private var carry = ByteArray(4)
    private var carryLen = 0

    @Synchronized
    fun resize(cols: Int, rows: Int) {
        val newWidth = cols.coerceAtLeast(1)
        val newHeight = rows.coerceAtLeast(1)
        if (newWidth == width && newHeight == height) return
        if (!alternate) {
            reflow(newWidth, newHeight)
        } else {
            val dropped = (grid.size - newHeight).coerceAtLeast(0)
            grid = resizedGrid(grid, newWidth, newHeight)
            primaryGrid = primaryGrid?.let { resizedGrid(it, newWidth, newHeight) }
            if (dropped > 0) cursorRow = (cursorRow - dropped).coerceAtLeast(0)
            width = newWidth
            height = newHeight
            cursorRow = cursorRow.coerceIn(0, height - 1)
            cursorCol = cursorCol.coerceIn(0, width - 1)
        }
        scrollTop = 0
        scrollBottom = height - 1
        wrapPending = false
        markDirty()
    }

    /**
     * Rewraps scrollback and the visible grid to [newWidth] without cutting any cell off.
     *
     * The grid keeps the bottom [newHeight] rows, with the cursor row kept visible. Rows that no
     * longer fit move into scrollback instead of being truncated; wide characters are never split
     * across the old/new right edge.
     */
    private fun reflow(newWidth: Int, newHeight: Int) {
        val source = ArrayList<Row>(scrollback.size + grid.size)
        source.addAll(scrollback)
        source.addAll(grid)
        val cursorSourceRow = scrollback.size + cursorRow

        data class Logical(
            val cells: ArrayList<Cell>,
            val sourceRows: MutableList<Int> = ArrayList(),
            val rowCellOffsets: MutableList<Int> = ArrayList(),
        )

        val logical = ArrayList<Logical>()
        var current = Logical(ArrayList())
        for ((index, row) in source.withIndex()) {
            // A soft-wrapped row was completely filled by the terminal, so its trailing spaces
            // are real content (e.g. indentation spanning the line break). Only the final row
            // of a logical line may have padding trimmed off.
            val kept = if (row.wrapped) row.cells.asList() else trimmedCells(row.cells)
            current.sourceRows.add(index)
            current.rowCellOffsets.add(current.cells.size)
            for (cell in kept) current.cells.add(copyCell(cell))
            if (!row.wrapped) {
                logical.add(current)
                current = Logical(ArrayList())
            }
        }
        if (current.sourceRows.isNotEmpty()) logical.add(current)

        // Cursor position in the old cell stream (logical line + cell offset inside that line).
        var cursorLogical = 0
        var cursorCellOffset = 0
        for ((li, line) in logical.withIndex()) {
            val at = line.sourceRows.indexOf(cursorSourceRow)
            if (at >= 0) {
                cursorLogical = li
                val rowOffset = line.rowCellOffsets[at]
                // A deferred wrap means the cursor logically sits after the last cell of the row.
                cursorCellOffset = rowOffset + cursorCol + if (wrapPending) 1 else 0
                break
            }
        }

        val rewrapped = ArrayList<Row>()
        var cursorAbsoluteRow = 0
        var cursorNewCol = 0
        for ((li, line) in logical.withIndex()) {
            val startRow = rewrapped.size
            val cells = line.cells
            if (cells.isEmpty()) {
                rewrapped.add(Row(newWidth))
            } else {
                var row = Row(newWidth)
                var col = 0
                var i = 0
                while (i < cells.size) {
                    val cell = cells[i]
                    if (cell.cont) {
                        i++
                        continue
                    }
                    // A two-column glyph cannot be represented by two cells on a one-column
                    // grid; keep the glyph as a single wide=false cell instead of emitting a
                    // half-written wide cell with no continuation column.
                    val cellWidth = if (cell.wide && newWidth >= 2) 2 else 1
                    if (col + cellWidth > newWidth) {
                        row.wrapped = true
                        rewrapped.add(row)
                        row = Row(newWidth)
                        col = 0
                    }
                    val target = row.cells[col]
                    target.copyFrom(cell)
                    target.cont = false
                    target.wide = cellWidth == 2
                    if (cellWidth == 2 && col + 1 < newWidth) {
                        val continuation = row.cells[col + 1]
                        continuation.reset()
                        continuation.cont = true
                        continuation.copyStyle(cell)
                    }
                    col += cellWidth
                    i++
                    if (i < cells.size && cells[i].cont) i++
                }
                rewrapped.add(row)
            }
            if (li == cursorLogical) {
                var absolute = startRow
                var consumed = 0
                for (r in startRow until rewrapped.size) {
                    val rowCells = rewrapped[r].cells
                    val next = consumed + rowCells.size
                    if (cursorCellOffset < next || r == rewrapped.size - 1) {
                        absolute = r
                        cursorNewCol = (cursorCellOffset - consumed).coerceIn(0, newWidth - 1)
                        break
                    }
                    consumed = next
                }
                cursorAbsoluteRow = absolute
            }
        }

        // Keep the cursor visible when possible, and otherwise keep the newest rows.
        // Rows below the cursor that still hold content (a TUI footer) must not be cut off the
        // bottom, so the window is anchored on the last non-blank row as well.
        var lastContentRow = cursorAbsoluteRow
        for (r in rewrapped.indices.reversed()) {
            if (r <= lastContentRow) break
            if (rewrapped[r].cells.any { !it.cont && !isPadding(it) }) {
                lastContentRow = r
                break
            }
        }
        val gridStart = (lastContentRow - (newHeight - 1))
            .coerceAtLeast(0)
            .coerceAtMost((rewrapped.size - newHeight).coerceAtLeast(0))
        val prefix = if (gridStart > 0) rewrapped.subList(0, gridStart) else emptyList()
        scrollback.clear()
        val keepFrom = (prefix.size - maxScrollback).coerceAtLeast(0)
        for (i in keepFrom until prefix.size) scrollback.addLast(prefix[i])

        val newGrid = Array(newHeight) { index ->
            val from = gridStart + index
            if (from < rewrapped.size) rewrapped[from] else Row(newWidth)
        }
        grid = newGrid
        if (cursorAbsoluteRow < gridStart) {
            cursorRow = 0
        } else if (cursorAbsoluteRow >= gridStart + newHeight) {
            cursorRow = newHeight - 1
        } else {
            cursorRow = cursorAbsoluteRow - gridStart
        }
        width = newWidth
        height = newHeight
        cursorRow = cursorRow.coerceIn(0, height - 1)
        cursorCol = cursorNewCol.coerceIn(0, width - 1)
    }

    private fun trimmedCells(cells: Array<Cell>): List<Cell> {
        var end = cells.size
        while (end > 0 && isPadding(cells[end - 1])) end--
        return if (end == cells.size) cells.asList() else cells.asList().subList(0, end)
    }

    private fun isPadding(cell: Cell): Boolean =
        cell.cp == SPACE && !cell.cont && !cell.wide && cell.combining == null &&
            cell.fg == DEFAULT_COLOR && cell.bg == DEFAULT_COLOR &&
            !cell.bold && !cell.dim && !cell.italic && !cell.underline && !cell.inverse

    private fun copyCell(cell: Cell): Cell = Cell().also { it.copyFrom(cell) }

    @Synchronized
    fun feed(bytes: ByteArray, length: Int = bytes.size) {
        val count = length.coerceIn(0, bytes.size)
        if (count == 0) return
        val data: ByteArray = if (carryLen > 0) {
            ByteArray(carryLen + count).also { merged ->
                System.arraycopy(carry, 0, merged, 0, carryLen)
                System.arraycopy(bytes, 0, merged, carryLen, count)
            }
        } else {
            bytes
        }
        var i = 0
        // `data` may be the caller's array (no carry), so the limit is the merged length we own.
        val end = if (data === bytes) count else data.size
        while (i < end) {
            val b0 = data[i].toInt() and 0xFF
            if (b0 < 0x80) {
                handleCodePoint(b0)
                i++
                continue
            }
            val size = when (b0) {
                in 0xC2..0xDF -> 2
                in 0xE0..0xEF -> 3
                in 0xF0..0xF4 -> 4
                else -> 0
            }
            if (size == 0) {
                handleCodePoint(REPLACEMENT)
                i++
                continue
            }
            if (i + size > end) break
            var cp = b0 and (0x7F shr size)
            var valid = true
            for (k in 1 until size) {
                val b = data[i + k].toInt() and 0xFF
                if (b and 0xC0 != 0x80) {
                    valid = false
                    break
                }
                cp = (cp shl 6) or (b and 0x3F)
            }
            if (!valid ||
                cp < when (size) { 2 -> 0x80; 3 -> 0x800; else -> 0x10000 } ||
                cp > 0x10FFFF || cp in 0xD800..0xDFFF
            ) {
                handleCodePoint(REPLACEMENT)
                i++
                continue
            }
            handleCodePoint(cp)
            i += size
        }
        carryLen = 0
        if (i < end) {
            carryLen = (end - i).coerceAtMost(carry.size)
            System.arraycopy(data, i, carry, 0, carryLen)
        }
        if (dirty) {
            dirty = false
            revision++
        }
    }

    @Synchronized
    fun snapshot(): VtSnapshot {
        val lines = ArrayList<VtLine>(scrollback.size + height)
        for (row in scrollback) lines.add(renderRowCached(row))
        for ((index, row) in grid.withIndex()) {
            val cursor = if (cursorVisible && index == cursorRow) cursorCol else null
            lines.add(if (cursor == null) renderRowCached(row) else renderRow(row, cursor))
        }
        return VtSnapshot(
            cols = width,
            rows = height,
            revision = revision,
            cursorRow = cursorRow,
            cursorCol = cursorCol,
            cursorVisible = cursorVisible,
            lines = lines,
            scrollbackCount = scrollback.size,
            alternateScreen = alternate,
            applicationCursorKeys = appCursorKeys,
            bracketedPaste = bracketedPaste,
            title = title,
            bellCount = bellCount,
            status = programStatus,
            turn = turn,
        )
    }

    /**
     * Every buffered row (scrollback and screen) as plain text, oldest first.
     *
     * Used to persist a shell's output across page changes and process restarts; attributes are
     * intentionally dropped, the replay is plain text at the restored width.
     */
    @Synchronized
    fun plainLines(): List<String> {
        val lines = ArrayList<String>(scrollback.size + height)
        for (row in scrollback) lines.add(plainRow(row))
        for (row in grid) lines.add(plainRow(row))
        return lines
    }

    /** Renders [row] once per version: an output frame usually changes only the bottom row. */
    private fun renderRowCached(row: Row): VtLine {
        val cached = row.cachedLine
        if (cached != null && row.cachedVersion == row.version) return cached
        val line = renderRow(row)
        row.cachedLine = line
        row.cachedVersion = row.version
        return line
    }

    private fun plainRow(row: Row): String {
        val out = StringBuilder(width)
        for (cell in row.cells) {
            if (cell.cont) continue
            out.appendCodePoint(cell.cp)
            cell.combining?.let { out.append(it) }
        }
        return out.toString().trimEnd()
    }

    /**
     * Fills the scrollback buffer with previously persisted plain lines (oldest first).
     *
     * Only used on a freshly created buffer before the shell has produced output, so there is no
     * live content to merge with. Lines wider than the current width are clipped at the edge.
     */
    @Synchronized
    fun restoreScrollback(lines: List<String>) {
        if (maxScrollback <= 0 || lines.isEmpty()) return
        scrollback.clear()
        val kept = lines.takeLast(maxScrollback)
        for (text in kept) {
            val row = Row(width)
            var col = 0
            var i = 0
            while (i < text.length && col < width) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                val cw = charWidth(cp)
                if (cw <= 0) {
                    if (col > 0) {
                        var prevCol = col - 1
                        if (row.cells[prevCol].cont && prevCol > 0) prevCol--
                        val prev = row.cells[prevCol]
                        val builder = prev.combining ?: StringBuilder(4).also { prev.combining = it }
                        if (builder.codePointCount(0, builder.length) < MAX_COMBINING) {
                            builder.appendCodePoint(cp)
                        }
                    }
                    continue
                }
                if (col + cw > width) break
                val cell = row.cells[col]
                cell.cp = cp
                cell.wide = cw == 2
                if (cw == 2 && col + 1 < width) {
                    val cont = row.cells[col + 1]
                    cont.cp = SPACE
                    cont.cont = true
                    cont.wide = false
                }
                col += cw
            }
            scrollback.addLast(row)
        }
        dirty = false
        revision++
    }

    // ------------------------------------------------------------------ parser

    private fun handleCodePoint(cp: Int) {
        when (state) {
            S_GROUND -> ground(cp)
            S_ESCAPE -> escape(cp)
            S_ESCAPE_SINGLE -> state = S_GROUND
            S_CSI -> csi(cp)
            S_CSI_IGNORE -> ignoreCsi(cp)
            S_OSC -> osc(cp)
            S_STRING -> string(cp)
            S_OSC_ESC -> when (cp) {
                ESC -> Unit // stay; a second ESC is just another sequence start
                BACKSLASH -> {
                    commitOsc()
                    state = S_GROUND
                }
                else -> {
                    state = S_GROUND
                    handleCodePoint(cp)
                }
            }
            S_STRING_ESC -> when (cp) {
                ESC -> Unit
                BACKSLASH -> state = S_GROUND
                else -> {
                    state = S_GROUND
                    handleCodePoint(cp)
                }
            }
            else -> state = S_GROUND
        }
    }

    private fun ground(cp: Int) {
        when (cp) {
            ESC -> {
                state = S_ESCAPE
                return
            }
            0x9B -> {
                beginCsi()
                return
            }
            0x9D -> {
                oscBuffer.setLength(0)
                state = S_OSC
                return
            }
            0x9C -> return
        }
        when {
            cp < 0x20 -> control(cp)
            cp == 0x7F -> Unit
            cp in 0x80..0x9F -> Unit
            else -> writeCodePoint(cp)
        }
    }

    private fun control(cp: Int) {
        when (cp) {
            BS -> {
                if (cursorCol > 0) cursorCol--
                wrapPending = false
                markDirty()
            }
            TAB -> {
                cursorCol = ((cursorCol / 8) + 1) * 8
                if (cursorCol > width - 1) cursorCol = width - 1
                wrapPending = false
                markDirty()
            }
            LF, 0x0B, 0x0C -> lineFeed()
            CR -> {
                cursorCol = 0
                wrapPending = false
                markDirty()
            }
            BEL -> bellCount++
            CAN, SUB -> state = S_GROUND
        }
    }

    private fun escape(cp: Int) {
        when (cp.toChar()) {
            '[' -> beginCsi()
            ']' -> {
                oscBuffer.setLength(0)
                state = S_OSC
            }
            'P', '_', '^', 'X' -> state = S_STRING
            '7' -> {
                saveCursor()
                state = S_GROUND
            }
            '8' -> {
                restoreCursor()
                state = S_GROUND
            }
            'D' -> {
                lineFeed()
                state = S_GROUND
            }
            'E' -> {
                cursorCol = 0
                lineFeed()
                state = S_GROUND
            }
            'M' -> {
                reverseLineFeed()
                state = S_GROUND
            }
            'c' -> {
                resetAll()
                state = S_GROUND
            }
            '(', ')', '*', '+', '-', '.', '/', '#', '%', 'N', 'O' -> state = S_ESCAPE_SINGLE
            '=', '>' -> state = S_GROUND // keypad modes: nothing to track
            else -> state = S_GROUND
        }
    }

    private fun beginCsi() {
        state = S_CSI
        paramCount = 0
        digit = -1
        pendingSub = false
        prefix = 0
        intermediate = 0
        csiLength = 0
    }

    private fun csi(cp: Int) {
        // Recovery controls take precedence even at the length boundary. ESC starts a new sequence;
        // CAN/SUB abort this one. Treating them as overflow would swallow the following command.
        if (cp == ESC) {
            state = S_ESCAPE
            return
        }
        if (cp == CAN || cp == SUB) {
            state = S_GROUND
            return
        }
        csiLength++
        if (csiLength > MAX_CSI_LENGTH) {
            state = if (cp in 0x40..0x7E) S_GROUND else S_CSI_IGNORE
            return
        }
        when {
            cp < 0x20 -> control(cp)
            cp == 0x7F -> Unit
            cp in '0'.code..'9'.code -> {
                val d = cp - '0'.code
                digit = if (digit < 0) d else (digit * 10 + d).coerceAtMost(65535)
            }
            cp == ';'.code || cp == ','.code -> pushParam(nextIsSub = false)
            cp == ':'.code -> pushParam(nextIsSub = true)
            cp in 0x3C..0x3F -> prefix = cp
            cp in 0x20..0x2F -> intermediate = cp
            cp in 0x40..0x7E -> {
                if (pushParam(nextIsSub = false)) dispatchCsi(cp)
                state = S_GROUND
                prefix = 0
                intermediate = 0
            }
        }
    }

    /** Swallow an overlong CSI until its final byte instead of rendering its tail as text. */
    private fun ignoreCsi(cp: Int) {
        when {
            cp == ESC -> state = S_ESCAPE
            cp == CAN || cp == SUB -> state = S_GROUND
            cp in 0x40..0x7E -> state = S_GROUND
        }
    }

    private fun osc(cp: Int) {
        when (cp) {
            BEL -> {
                commitOsc()
                state = S_GROUND
            }
            ESC -> state = S_OSC_ESC
            // A runaway OSC (a program that never terminates it) must not grow without bound.
            else -> if (oscBuffer.length < oscLimit()) oscBuffer.appendCodePoint(cp)
        }
    }

    /**
     * Status reports carry base64 payloads, so once the command is recognisable they get more room
     * than the 512 chars a window title needs; the runaway protection is the same, just later.
     */
    private fun oscLimit(): Int =
        if (oscBuffer.startsWith(OSC_PROGRAM_STATUS + ";")) MAX_STATUS_OSC_CHARS else MAX_OSC_CHARS

    /**
     * OSC 0 and OSC 2 set the window title; OSC 1 sets the icon name, which nothing shows.
     * OSC 7501 is the program status report, which is parsed into [VtProgramStatus].
     */
    private fun commitOsc() {
        val text = oscBuffer.toString()
        oscBuffer.setLength(0)
        val separator = text.indexOf(';')
        if (separator <= 0) return
        when (text.substring(0, separator)) {
            OSC_PROGRAM_STATUS -> applyProgramStatus(text.substring(separator + 1))
            "0", "2" -> {
                val value = text.substring(separator + 1).trim().take(96)
                title = value.ifBlank { null }
            }
        }
    }

    /**
     * Fields are colon-separated `key=value` pairs and the first one is always the state word.
     *
     * The state is stored verbatim, never mapped to an enum: these words are the program's own
     * vocabulary, and a new one must reach the header instead of being swallowed as "unknown".
     * Unknown keys are ignored so a newer sender cannot break an older parser.
     */
    private fun applyProgramStatus(fields: String) {
        var stateWord: String? = null
        var kind: String? = null
        var progress: Int? = null
        var app: String? = null
        var statusTitle: String? = null
        var message: String? = null
        var id: String? = null
        for ((position, field) in fields.split(':').withIndex()) {
            val equals = field.indexOf('=')
            if (equals <= 0) continue
            val key = field.substring(0, equals)
            val value = field.substring(equals + 1)
            if (position == 0) {
                // A report whose first field is not the state is malformed; keep the old record.
                if (key != "state") return
                stateWord = value.ifBlank { null }
                continue
            }
            when (key) {
                "kind" -> kind = value.ifBlank { null }
                "progress" -> progress = value.toIntOrNull()?.coerceIn(0, 100)
                "app" -> app = value.ifBlank { null }
                "title" -> statusTitle = decodeBase64Field(value)
                "msg" -> message = decodeBase64Field(value)
                "id" -> id = value.ifBlank { null }
            }
        }
        val word = stateWord ?: return
        // `state=?` asks the client what it thinks the state is; rendering the question as a status
        // would put a `?` chip on screen and answering is not this layer's job.
        if (word == "?") return
        // A turn ends the moment the program stops working, whether it went idle, blocked or cleared.
        if (programState == "working" && word != "working") turn++
        programState = word
        programStatus = if (word == "clear") {
            null
        } else {
            VtProgramStatus(
                state = word,
                kind = kind,
                progress = progress,
                app = app,
                title = statusTitle,
                message = message,
                id = id,
            )
        }
        markDirty()
    }

    /** Base64 UTF-8 field; undecodable text is dropped rather than shown as mojibake. */
    private fun decodeBase64Field(value: String): String? {
        if (value.isEmpty()) return null
        val bytes = try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            try {
                Base64.getUrlDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return String(bytes, Charsets.UTF_8).trim().take(MAX_STATUS_TEXT).ifBlank { null }
    }

    private fun string(cp: Int) {
        if (cp == ESC) state = S_STRING_ESC
    }

    private fun pushParam(nextIsSub: Boolean): Boolean {
        if (paramCount >= params.size) {
            state = S_CSI_IGNORE
            return false
        }
        params[paramCount] = digit
        paramSub[paramCount] = pendingSub
        paramCount++
        digit = -1
        pendingSub = nextIsSub
        return true
    }

    private fun param(index: Int, default: Int): Int {
        val value = if (index < paramCount) params[index] else -1
        return if (value < 0) default else value
    }

    private fun paramOr1(index: Int): Int = param(index, 1).coerceAtLeast(1)

    // ------------------------------------------------------------------ CSI dispatch

    private fun dispatchCsi(final: Int) {
        // Private-parameter prefixes (`>`, `<`, `=`, `?`) and intermediate bytes (` `, `!`, ...)
        // denote distinct sequences (e.g. `CSI > 4;2m` modifyOtherKeys, `CSI > 1u` Kitty keyboard,
        // `CSI 2 SP q` cursor style). Only dispatch the exact prefix/intermediate combinations we
        // emulate so modern terminal queries never corrupt SGR colors or cursor state.
        if (prefix != 0) {
            if (prefix == '?'.code && intermediate == 0) {
                when (final) {
                    'h'.code -> setModes(true)
                    'l'.code -> setModes(false)
                }
            }
            return
        }
        if (intermediate != 0) {
            if (intermediate == '!'.code && final == 'p'.code) softReset()
            return
        }
        when (final) {
            'A'.code -> cursorUp(paramOr1(0))
            'B'.code, 'e'.code -> cursorDown(paramOr1(0))
            'C'.code, 'a'.code -> cursorForward(paramOr1(0))
            'D'.code -> cursorBackward(paramOr1(0))
            'E'.code -> {
                cursorDown(paramOr1(0))
                cursorCol = 0
            }
            'F'.code -> {
                cursorUp(paramOr1(0))
                cursorCol = 0
            }
            'G'.code, '`'.code -> {
                cursorCol = (paramOr1(0) - 1).coerceIn(0, width - 1)
                wrapPending = false
                markDirty()
            }
            'H'.code, 'f'.code -> {
                val origin = if (originMode) scrollTop else 0
                val limit = if (originMode) scrollBottom else height - 1
                cursorRow = (origin + paramOr1(0) - 1).coerceIn(origin, limit)
                cursorCol = (paramOr1(1) - 1).coerceIn(0, width - 1)
                wrapPending = false
                markDirty()
            }
            'd'.code -> {
                val origin = if (originMode) scrollTop else 0
                val limit = if (originMode) scrollBottom else height - 1
                cursorRow = (origin + paramOr1(0) - 1).coerceIn(origin, limit)
                wrapPending = false
                markDirty()
            }
            'J'.code -> eraseDisplay(param(0, 0))
            'K'.code -> eraseLine(param(0, 0))
            'L'.code -> insertLines(paramOr1(0))
            'M'.code -> deleteLines(paramOr1(0))
            'P'.code -> deleteChars(paramOr1(0))
            '@'.code -> insertChars(paramOr1(0))
            'X'.code -> eraseChars(paramOr1(0))
            'S'.code -> scrollUp(scrollTop, scrollBottom, paramOr1(0))
            'T'.code -> scrollDown(scrollTop, scrollBottom, paramOr1(0))
            'm'.code -> selectGraphicRendition()
            'h'.code -> setModes(true)
            'l'.code -> setModes(false)
            'r'.code -> setScrollRegion()
            's'.code -> saveCursor()
            'u'.code -> restoreCursor()
            'g'.code, 'b'.code, 'n'.code, 't'.code, 'q'.code -> Unit
            'I'.code -> repeat(paramOr1(0)) { control(TAB) }
            'Z'.code -> repeat(paramOr1(0)) {
                cursorCol = if (cursorCol == 0) 0 else ((cursorCol - 1) / 8) * 8
                wrapPending = false
                markDirty()
            }
            // CSI c is a Device Attributes query. Input-only emulation cannot answer it, but it
            // must never be confused with RIS (ESC c), which is handled in [escape].
            'c'.code -> Unit
            'p'.code -> if (intermediate == '!'.code) softReset()
            'k'.code -> Unit
            else -> Unit
        }
    }

    private fun setModes(on: Boolean) {
        if (prefix != '?'.code) return
        for (i in 0 until paramCount) {
            when (params[i]) {
                1 -> appCursorKeys = on
                6 -> {
                    originMode = on
                    cursorRow = if (on) scrollTop else 0
                    cursorCol = 0
                    wrapPending = false
                }
                7 -> autowrap = on
                25 -> cursorVisible = on
                47, 1047 -> setAlternateScreen(on, clear = true, restoreCursor = false)
                1049 -> setAlternateScreen(on, clear = true, restoreCursor = true)
                2004 -> bracketedPaste = on
                12, 1000, 1002, 1003, 1004, 1005, 1006 -> Unit // not emulated
                else -> Unit
            }
        }
        markDirty()
    }

    private fun setScrollRegion() {
        val top = (paramOr1(0) - 1).coerceIn(0, height - 1)
        val bottom = (param(1, height) - 1).coerceIn(0, height - 1)
        if (bottom <= top) {
            scrollTop = 0
            scrollBottom = height - 1
        } else {
            scrollTop = top
            scrollBottom = bottom
        }
        cursorRow = if (originMode) scrollTop else 0
        cursorCol = 0
        wrapPending = false
        markDirty()
    }

    private fun selectGraphicRendition() {
        var i = 0
        if (paramCount == 0) {
            pen.reset()
            markDirty()
            return
        }
        while (i < paramCount) {
            // Skip stray subparameters belonging to an unrecognised/previous group so a subparam
            // like `:0` never triggers SGR 0 reset.
            if (paramSub[i]) {
                i++
                continue
            }
            val code = params[i].let { if (it < 0) 0 else it }
            val hasSub = i + 1 < paramCount && paramSub[i + 1]
            when (code) {
                0 -> pen.reset()
                1 -> pen.bold = true
                2 -> pen.dim = true
                3 -> pen.italic = true
                4 -> {
                    if (hasSub) {
                        val sub = params[i + 1].let { if (it < 0) 0 else it }
                        pen.underline = sub > 0
                        while (i + 1 < paramCount && paramSub[i + 1]) i++
                    } else {
                        pen.underline = true
                    }
                }
                7 -> pen.inverse = true
                22 -> {
                    pen.bold = false
                    pen.dim = false
                }
                23 -> pen.italic = false
                24 -> pen.underline = false
                27 -> pen.inverse = false
                39 -> pen.fg = DEFAULT_COLOR
                49 -> pen.bg = DEFAULT_COLOR
                in 30..37 -> pen.fg = code - 30
                in 40..47 -> pen.bg = code - 40
                in 90..97 -> pen.fg = code - 90 + 8
                in 100..107 -> pen.bg = code - 100 + 8
                38, 48 -> {
                    val isForeground = code == 38
                    if (hasSub) {
                        // ISO-8613-6 colon subparameters: `38:5:n`, `38:2:r:g:b`, `38:2::r:g:b`.
                        val subStart = i + 1
                        var subEnd = subStart
                        while (subEnd < paramCount && paramSub[subEnd]) subEnd++
                        val subCount = subEnd - subStart
                        when (params[subStart]) {
                            5 -> if (subCount >= 2) {
                                val n = params[subStart + 1].coerceIn(0, 255)
                                if (isForeground) pen.fg = n else pen.bg = n
                            }
                            2 -> {
                                // 5+ subparams carry an explicit/empty colorspace slot before R,G,B.
                                val off = if (subCount >= 5) subStart + 2 else subStart + 1
                                if (off + 2 < subEnd) {
                                    val r = params[off].coerceIn(0, 255)
                                    val g = params[off + 1].coerceIn(0, 255)
                                    val b = params[off + 2].coerceIn(0, 255)
                                    val rgb = TRUE_COLOR_FLAG or (r shl 16) or (g shl 8) or b
                                    if (isForeground) pen.fg = rgb else pen.bg = rgb
                                }
                            }
                        }
                        i = subEnd - 1
                    } else {
                        when (params.getOrNull(i + 1)) {
                            5 -> {
                                val n = params.getOrNull(i + 2) ?: 0
                                if (isForeground) pen.fg = n.coerceIn(0, 255) else pen.bg = n.coerceIn(0, 255)
                                i += 2
                            }
                            2 -> {
                                val r = (params.getOrNull(i + 2) ?: 0).coerceIn(0, 255)
                                val g = (params.getOrNull(i + 3) ?: 0).coerceIn(0, 255)
                                val b = (params.getOrNull(i + 4) ?: 0).coerceIn(0, 255)
                                val rgb = TRUE_COLOR_FLAG or (r shl 16) or (g shl 8) or b
                                if (isForeground) pen.fg = rgb else pen.bg = rgb
                                i += 4
                            }
                            else -> Unit
                        }
                    }
                }
                else -> {
                    while (i + 1 < paramCount && paramSub[i + 1]) i++
                }
            }
            i++
        }
        markDirty()
    }

    // ------------------------------------------------------------------ text output

    private fun writeCodePoint(cp: Int) {
        val cells = charWidth(cp)
        if (cells == 0) {
            appendCombining(cp)
            return
        }
        // At width 1 a wide glyph has no continuation cell; store it as a normal single cell.
        val cellWidth = if (cells == 2 && width < 2) 1 else cells
        if (wrapPending) {
            wrapPending = false
            grid[cursorRow].wrapped = true
            cursorCol = 0
            lineFeed()
        }
        if (cellWidth == 2 && cursorCol >= width - 1) {
            if (autowrap) {
                grid[cursorRow].wrapped = true
                cursorCol = 0
                lineFeed()
            } else {
                cursorCol = width - 1
            }
        }
        val row = grid[cursorRow]
        // Writing into a row means it is no longer a pristine soft-wrapped predecessor; a
        // stale flag here would make a later reflow splice unrelated rows into one line.
        row.wrapped = false
        clearWideNeighbour(row, cursorCol)
        val cell = row.cells[cursorCol]
        cell.reset()
        cell.cp = cp
        cell.wide = cellWidth == 2
        cell.styleFrom(pen)
        val last = cursorCol + cellWidth - 1
        if (cellWidth == 2 && cursorCol + 1 < width) {
            clearWideNeighbour(row, cursorCol + 1)
            val continuation = row.cells[cursorCol + 1]
            continuation.reset()
            continuation.cont = true
            continuation.styleFrom(pen)
        }
        if (last >= width - 1) {
            cursorCol = width - 1
            if (autowrap) wrapPending = true
        } else {
            cursorCol = last + 1
        }
        row.touch()
        markDirty()
    }

    private fun appendCombining(cp: Int) {
        var index = if (wrapPending) cursorCol else cursorCol - 1
        if (index < 0) return
        val row = grid[cursorRow]
        if (index < width && row.cells[index].cont && index > 0) index--
        val cell = row.cells[index]
        val builder = cell.combining ?: StringBuilder(4).also { cell.combining = it }
        if (builder.codePointCount(0, builder.length) >= MAX_COMBINING) return
        builder.appendCodePoint(cp)
        row.touch()
        markDirty()
    }

    /** Keep the two halves of wide characters from leaking into each other. */
    private fun clearWideNeighbour(row: Row, col: Int) {
        val cell = row.cells[col]
        if (cell.cont && col > 0) row.cells[col - 1].reset()
        if (cell.wide && col + 1 < width) row.cells[col + 1].reset()
    }

    private fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollUp(scrollTop, scrollBottom, 1)
        } else if (cursorRow < height - 1) {
            cursorRow++
        }
        wrapPending = false
        markDirty()
    }

    private fun reverseLineFeed() {
        if (cursorRow == scrollTop) {
            scrollDown(scrollTop, scrollBottom, 1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
        wrapPending = false
        markDirty()
    }

    private fun cursorUp(n: Int) {
        val limit = if (originMode) scrollTop else 0
        cursorRow = (cursorRow - n).coerceAtLeast(limit)
        wrapPending = false
        markDirty()
    }

    private fun cursorDown(n: Int) {
        val limit = if (originMode) scrollBottom else height - 1
        cursorRow = (cursorRow + n).coerceAtMost(limit)
        wrapPending = false
        markDirty()
    }

    private fun cursorForward(n: Int) {
        cursorCol = (cursorCol + n).coerceAtMost(width - 1)
        wrapPending = false
        markDirty()
    }

    private fun cursorBackward(n: Int) {
        cursorCol = (cursorCol - n).coerceAtLeast(0)
        wrapPending = false
        markDirty()
    }

    // ------------------------------------------------------------------ scrolling

    private fun scrollUp(top: Int, bottom: Int, count: Int) {
        if (bottom < top) return
        val lines = count.coerceIn(1, bottom - top + 1)
        repeat(lines) {
            val removed = grid[top]
            if (top == 0 && !alternate) pushScrollback(removed)
            for (i in top until bottom) grid[i] = grid[i + 1]
            grid[bottom] = blankRow()
        }
        markDirty()
    }

    private fun scrollDown(top: Int, bottom: Int, count: Int) {
        if (bottom < top) return
        val lines = count.coerceIn(1, bottom - top + 1)
        repeat(lines) {
            for (i in bottom downTo top + 1) grid[i] = grid[i - 1]
            grid[top] = blankRow()
        }
        markDirty()
    }

    private fun pushScrollback(row: Row) {
        if (maxScrollback <= 0) return
        while (scrollback.size >= maxScrollback) scrollback.removeFirst()
        scrollback.addLast(row)
    }

    // ------------------------------------------------------------------ erase / edit

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseCells(cursorRow, cursorCol, width)
                for (r in cursorRow + 1 until height) eraseCells(r, 0, width)
            }
            1 -> {
                eraseCells(cursorRow, 0, cursorCol + 1)
                for (r in 0 until cursorRow) eraseCells(r, 0, width)
            }
            2 -> for (r in 0 until height) eraseCells(r, 0, width)
            3 -> {
                scrollback.clear()
                for (r in 0 until height) eraseCells(r, 0, width)
            }
        }
        markDirty()
    }

    private fun eraseLine(mode: Int) {
        when (mode) {
            0 -> eraseCells(cursorRow, cursorCol, width)
            1 -> eraseCells(cursorRow, 0, cursorCol + 1)
            2 -> eraseCells(cursorRow, 0, width)
        }
        markDirty()
    }

    private fun eraseChars(n: Int) {
        eraseCells(cursorRow, cursorCol, cursorCol + n)
        markDirty()
    }

    private fun eraseCells(row: Int, from: Int, to: Int) {
        val line = grid[row]
        line.wrapped = false
        for (c in from.coerceAtLeast(0) until to.coerceAtMost(width)) {
            if (line.cells[c].cont && c > 0) line.cells[c - 1].reset()
            if (line.cells[c].wide && c + 1 < width) line.cells[c + 1].reset()
            line.cells[c].reset()
            line.cells[c].bg = pen.bg
        }
        line.touch()
    }

    private fun insertChars(n: Int) {
        val row = grid[cursorRow]
        val old = row.cells
        val shift = n.coerceIn(1, width - cursorCol)
        val fresh = Array(width) { Cell() }
        for (c in 0 until cursorCol) fresh[c] = old[c]
        if (cursorCol > 0 && old[cursorCol].cont) fresh[cursorCol - 1].reset()
        for (c in cursorCol until width) {
            val source = c - shift
            if (source < cursorCol) {
                fresh[c].bg = pen.bg
            } else {
                fresh[c] = old[source]
            }
        }
        if (cursorCol + shift < width && fresh[cursorCol + shift].cont) {
            fresh[cursorCol + shift].reset()
        }
        if (width > 0 && fresh[width - 1].wide) fresh[width - 1].reset()
        row.cells = fresh
        row.wrapped = false
        row.touch()
        markDirty()
    }

    private fun deleteChars(n: Int) {
        val row = grid[cursorRow]
        val old = row.cells
        val shift = n.coerceIn(1, width - cursorCol)
        val fresh = Array(width) { Cell() }
        for (c in 0 until cursorCol) fresh[c] = old[c]
        if (cursorCol > 0 && old[cursorCol].cont) fresh[cursorCol - 1].reset()
        for (c in cursorCol until width) {
            val source = c + shift
            if (source < width) {
                fresh[c] = old[source]
            } else {
                fresh[c].bg = pen.bg
            }
        }
        if (cursorCol < width && fresh[cursorCol].cont) fresh[cursorCol].reset()
        row.cells = fresh
        row.wrapped = false
        row.touch()
        markDirty()
    }

    private fun insertLines(n: Int) {
        if (cursorRow < scrollTop || cursorRow > scrollBottom) return
        val count = n.coerceIn(1, scrollBottom - cursorRow + 1)
        for (r in scrollBottom downTo cursorRow + count) grid[r] = grid[r - count]
        for (r in cursorRow until cursorRow + count) grid[r] = blankRow()
        markDirty()
    }

    private fun deleteLines(n: Int) {
        if (cursorRow < scrollTop || cursorRow > scrollBottom) return
        val count = n.coerceIn(1, scrollBottom - cursorRow + 1)
        for (r in cursorRow..scrollBottom - count) grid[r] = grid[r + count]
        for (r in scrollBottom - count + 1..scrollBottom) grid[r] = blankRow()
        markDirty()
    }

    // ------------------------------------------------------------------ screens & modes

    private fun setAlternateScreen(on: Boolean, clear: Boolean, restoreCursor: Boolean) {
        if (on == alternate) return
        scrollTop = 0
        scrollBottom = height - 1
        originMode = false
        if (on) {
            if (restoreCursor) alternatesReturn = captureCursor()
            primaryGrid = grid
            grid = newGrid(height, width)
            cursorRow = 0
            cursorCol = 0
            wrapPending = false
            alternate = true
        } else {
            alternate = false
            grid = primaryGrid ?: newGrid(height, width)
            primaryGrid = null
            if (restoreCursor) {
                alternatesReturn?.let { applyCursor(it) }
                alternatesReturn = null
            }
        }
        markDirty()
    }

    private fun saveCursor() {
        savedCursor = captureCursor()
    }

    private fun restoreCursor() {
        savedCursor?.let { applyCursor(it) }
        markDirty()
    }

    private fun captureCursor(): SavedCursor = SavedCursor(
        row = cursorRow,
        col = cursorCol,
        wrapPending = wrapPending,
        fg = pen.fg,
        bg = pen.bg,
        bold = pen.bold,
        dim = pen.dim,
        italic = pen.italic,
        underline = pen.underline,
        inverse = pen.inverse,
    )

    private fun applyCursor(saved: SavedCursor) {
        cursorRow = saved.row.coerceIn(0, height - 1)
        cursorCol = saved.col.coerceIn(0, width - 1)
        wrapPending = saved.wrapPending
        pen.fg = saved.fg
        pen.bg = saved.bg
        pen.bold = saved.bold
        pen.dim = saved.dim
        pen.italic = saved.italic
        pen.underline = saved.underline
        pen.inverse = saved.inverse
    }

    private fun softReset() {
        pen.reset()
        cursorVisible = true
        autowrap = true
        originMode = false
        appCursorKeys = false
        bracketedPaste = false
        scrollTop = 0
        scrollBottom = height - 1
        wrapPending = false
        markDirty()
    }

    private fun resetAll() {
        alternate = false
        primaryGrid = null
        savedCursor = null
        alternatesReturn = null
        grid = newGrid(height, width)
        scrollback.clear()
        scrollTop = 0
        scrollBottom = height - 1
        cursorRow = 0
        cursorCol = 0
        wrapPending = false
        softReset()
        state = S_GROUND
        carryLen = 0
    }

    // ------------------------------------------------------------------ rendering

    private fun renderRow(row: Row, cursorColumn: Int? = null): VtLine {
        val cursorCell = cursorColumn?.let { column ->
            if (row.cells[column].cont && column > 0) column - 1 else column
        }
        val runs = ArrayList<VtRun>(4)
        val text = StringBuilder(width)
        var fg = DEFAULT_COLOR
        var bg = DEFAULT_COLOR
        var bold = false
        var dim = false
        var italic = false
        var underline = false
        var inverse = false
        var started = false

        fun flush() {
            if (text.isEmpty()) return
            runs.add(
                VtRun(
                    text = text.toString(),
                    fg = if (fg == DEFAULT_COLOR) null else fg,
                    bg = if (bg == DEFAULT_COLOR) null else bg,
                    bold = bold,
                    dim = dim,
                    italic = italic,
                    underline = underline,
                    inverse = inverse,
                )
            )
            text.setLength(0)
        }

        for ((index, cell) in row.cells.withIndex()) {
            if (cell.cont) continue
            val cellInverse = cell.inverse xor (index == cursorCell)
            if (!started) {
                started = true
                fg = cell.fg
                bg = cell.bg
                bold = cell.bold
                dim = cell.dim
                italic = cell.italic
                underline = cell.underline
                inverse = cellInverse
            } else if (
                cell.fg != fg || cell.bg != bg || cell.bold != bold || cell.dim != dim ||
                cell.italic != italic || cell.underline != underline || cellInverse != inverse
            ) {
                flush()
                fg = cell.fg
                bg = cell.bg
                bold = cell.bold
                dim = cell.dim
                italic = cell.italic
                underline = cell.underline
                inverse = cellInverse
            }
            text.appendCodePoint(cell.cp)
            cell.combining?.let { text.append(it) }
        }
        flush()
        return VtLine(runs)
    }

    // ------------------------------------------------------------------ grid helpers

    private fun newGrid(rows: Int, cols: Int): Array<Row> = Array(rows) { Row(cols) }

    private fun blankRow(): Row = Row(width)

    /** Resizes [source] and keeps the bottom [newHeight] rows; the caller handles the rest. */
    private fun resizedGrid(source: Array<Row>, newWidth: Int, newHeight: Int): Array<Row> {
        for (row in source) row.resize(newWidth)
        val dropped = (source.size - newHeight).coerceAtLeast(0)
        return Array(newHeight) { index ->
            val from = index + dropped
            if (from < source.size) source[from] else Row(newWidth)
        }
    }

    private fun markDirty() {
        dirty = true
    }

    // ------------------------------------------------------------------ data

    private class Cell {
        var cp: Int = SPACE
        var combining: StringBuilder? = null
        var cont: Boolean = false
        var wide: Boolean = false
        var fg: Int = DEFAULT_COLOR
        var bg: Int = DEFAULT_COLOR
        var bold: Boolean = false
        var dim: Boolean = false
        var italic: Boolean = false
        var underline: Boolean = false
        var inverse: Boolean = false

        fun reset() {
            cp = SPACE
            combining = null
            cont = false
            wide = false
            fg = DEFAULT_COLOR
            bg = DEFAULT_COLOR
            bold = false
            dim = false
            italic = false
            underline = false
            inverse = false
        }

        fun styleFrom(other: Pen) {
            fg = other.fg
            bg = other.bg
            bold = other.bold
            dim = other.dim
            italic = other.italic
            underline = other.underline
            inverse = other.inverse
        }

        fun copyFrom(other: Cell) {
            cp = other.cp
            combining = other.combining?.let { StringBuilder(it) }
            cont = other.cont
            wide = other.wide
            fg = other.fg
            bg = other.bg
            bold = other.bold
            dim = other.dim
            italic = other.italic
            underline = other.underline
            inverse = other.inverse
        }

        fun copyStyle(other: Cell) {
            fg = other.fg
            bg = other.bg
            bold = other.bold
            dim = other.dim
            italic = other.italic
            underline = other.underline
            inverse = other.inverse
        }
    }

    private class Row(cols: Int) {
        var cells: Array<Cell> = Array(cols) { Cell() }
        /** True when this row soft-wrapped into the next row (its last cell overflowed). */
        var wrapped: Boolean = false
        /** Bumped on every cell mutation; lets [snapshot] reuse this row's rendered line. */
        var version: Long = 0L
        var cachedLine: VtLine? = null
        var cachedVersion: Long = -1L

        fun touch() {
            version++
        }

        fun resize(cols: Int) {
            if (cells.size == cols) return
            val previous = cells
            val next = Array(cols) { index -> if (index < previous.size) previous[index] else Cell() }
            // Never leave half of a wide character at either edge.
            if (cols > 0 && next[cols - 1].wide) next[cols - 1].reset()
            if (cols > 0 && next[0].cont) next[0].reset()
            cells = next
            touch()
        }
    }

    private class Pen {
        var fg: Int = DEFAULT_COLOR
        var bg: Int = DEFAULT_COLOR
        var bold: Boolean = false
        var dim: Boolean = false
        var italic: Boolean = false
        var underline: Boolean = false
        var inverse: Boolean = false

        fun reset() {
            fg = DEFAULT_COLOR
            bg = DEFAULT_COLOR
            bold = false
            dim = false
            italic = false
            underline = false
            inverse = false
        }
    }

    private class SavedCursor(
        val row: Int,
        val col: Int,
        val wrapPending: Boolean,
        val fg: Int,
        val bg: Int,
        val bold: Boolean,
        val dim: Boolean,
        val italic: Boolean,
        val underline: Boolean,
        val inverse: Boolean,
    )

    companion object {
        const val DEFAULT_COLOR = -1
        const val TRUE_COLOR_FLAG = 0x1000000
        const val SPACE = 0x20
        const val REPLACEMENT = 0xFFFD

        const val ESC = 0x1B
        const val BEL = 0x07
        const val BS = 0x08
        const val TAB = 0x09
        const val LF = 0x0A
        const val CR = 0x0D
        const val CAN = 0x18
        const val SUB = 0x1A
        const val BACKSLASH = 0x5C

        const val S_GROUND = 0
        const val S_ESCAPE = 1
        const val S_ESCAPE_SINGLE = 2
        const val S_CSI = 3
        const val S_OSC = 4
        const val S_STRING = 5
        const val S_OSC_ESC = 6
        const val S_STRING_ESC = 7
        const val S_CSI_IGNORE = 8

        const val MAX_CSI_PARAMS = 32
        const val MAX_CSI_LENGTH = 256

        const val OSC_PROGRAM_STATUS = "7501"
        const val MAX_OSC_CHARS = 512
        const val MAX_STATUS_OSC_CHARS = 4096
        const val MAX_STATUS_TEXT = 200
        /** Upper bound on combining marks per cell to prevent Zalgo/combining-mark rendering DoS. */
        const val MAX_COMBINING = 16

        /**
         * Terminal cell width of a code point: 0 for combining/format characters, 2 for
         * East-Asian wide and emoji presentation, otherwise 1.
         */
        fun charWidth(cp: Int): Int {
            if (cp == 0 || cp < 0x20 || cp in 0x7F..0x9F) return 0
            if (cp in 0x200B..0x200F || cp == 0x2060 || cp == 0xFEFF) return 0
            if (cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF) return 0
            when (Character.getType(cp)) {
                Character.NON_SPACING_MARK.toInt(),
                Character.ENCLOSING_MARK.toInt(),
                Character.COMBINING_SPACING_MARK.toInt(),
                -> return 0
            }
            return if (isWide(cp)) 2 else 1
        }

        fun isWide(cp: Int): Boolean = when (cp) {
            in 0x1100..0x115F -> true
            in 0x2E80..0x303E -> true
            in 0x3041..0x33FF -> true
            in 0x3400..0x4DBF -> true
            in 0x4E00..0x9FFF -> true
            in 0xA000..0xA4CF -> true
            in 0xA960..0xA97F -> true
            in 0xAC00..0xD7A3 -> true
            in 0xF900..0xFAFF -> true
            in 0xFE10..0xFE19 -> true
            in 0xFE30..0xFE6F -> true
            in 0xFF00..0xFF60 -> true
            in 0xFFE0..0xFFE6 -> true
            in 0x2600..0x27BF -> true
            in 0x1F300..0x1FAFF -> true
            in 0x20000..0x3FFFD -> true
            else -> false
        }
    }
}

/**
 * Status a program reported about itself over OSC 7501 (the Herdr Program Status Protocol).
 *
 * [state] is the program's own word (`idle`, `working`, `blocked`, ...) and is deliberately a
 * String: new states appear without a client update, and an enum would drop them.
 */
data class VtProgramStatus(
    val state: String,
    val kind: String? = null,
    val progress: Int? = null,
    val app: String? = null,
    val title: String? = null,
    val message: String? = null,
    val id: String? = null,
)

data class VtSnapshot(
    val cols: Int,
    val rows: Int,
    val revision: Long,
    val cursorRow: Int,
    val cursorCol: Int,
    val cursorVisible: Boolean,
    /** Scrollback followed by the visible viewport, oldest first. */
    val lines: List<VtLine>,
    /** Number of leading [lines] entries that are above the viewport. */
    val scrollbackCount: Int,
    val alternateScreen: Boolean,
    val applicationCursorKeys: Boolean,
    /** DECSET 2004 is on: clipboard pastes should be wrapped in bracketed-paste markers. */
    val bracketedPaste: Boolean = false,
    /** Window title the running program set with OSC 0/2, if any. */
    val title: String? = null,
    /** Monotonic count of BEL bytes; a change means the program asked for attention. */
    val bellCount: Long = 0L,
    /** Latest OSC 7501 report from the running program, or null when it reports nothing. */
    val status: VtProgramStatus? = null,
    /** Number of times the program went from `working` to any other state. */
    val turn: Long = 0L,
)

data class VtLine(val runs: List<VtRun>)

data class VtRun(
    val text: String,
    /** 0..255 xterm index, or `0x1000000 or RGB` for truecolour, or null for the default. */
    val fg: Int?,
    val bg: Int?,
    val bold: Boolean,
    val dim: Boolean,
    val italic: Boolean,
    val underline: Boolean,
    val inverse: Boolean,
)
