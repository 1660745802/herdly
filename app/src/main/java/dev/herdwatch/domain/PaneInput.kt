package dev.herdwatch.domain

/**
 * Who currently owns a pane's keyboard, as far as the page is concerned.
 *
 * Three states rather than a boolean, because "read-only" and "I asked for the keyboard and the
 * host has not answered yet" look identical on screen but mean opposite things to the user: the
 * first is a choice they can undo, the second is a request in flight. Collapsing them produced a
 * switch that said "off" while it was turning on.
 */
enum class PaneInput {
    /** The pane belongs to whoever is on the desktop; this phone only watches. */
    VIEW,

    /** The takeover request is in flight; the chip says so instead of guessing an outcome. */
    REQUESTING,

    /** This phone holds the pane's keyboard, and every keypress goes straight to the PTY. */
    OURS,
    ;

    val controls: Boolean get() = this == OURS

    /**
     * A failure always lands on [VIEW]: an established takeover whose stream dropped, and a
     * request the host refused, both mean this phone is not typing into the pane. Reporting
     * "控制中" while nothing reaches the PTY is the one state that makes the user type into
     * nothing — worse than admitting the takeover ended.
     */
    fun afterFailure(): PaneInput = VIEW

    companion object {
        fun of(takeover: Boolean): PaneInput = if (takeover) OURS else VIEW
    }
}

/**
 * A key the input strip can send, and the byte sequence the PTY expects for it.
 *
 * The sequence is authoritative — never a name. Terminal keys *are* bytes, and every alternative
 * ("send the name `esc` and let the far side translate") makes the app depend on a vocabulary it
 * cannot see. The SSH page has always sent bytes; the agent page sends the same bytes now, so one
 * key behaves the same way on both pages and on every bridge version.
 */
internal enum class ControlKey(val bytes: String) {
    ESCAPE("\u001B"),
    TAB("\t"),
    SHIFT_TAB("\u001B[Z"),
    BACKSPACE("\u007F"),
    UP("\u001B[A"),
    DOWN("\u001B[B"),
    RIGHT("\u001B[C"),
    LEFT("\u001B[D"),
    ENTER("\r"),
    CTRL_C("\u0003"),
    CTRL_D("\u0004"),
    CTRL_Z("\u001A"),
    CTRL_L("\u000C"),
    ;

    /**
     * A control letter as the single byte a PTY takes for it: ctrl-a is 0x01, ctrl-z is 0x1A.
     *
     * Anything that is not a letter has no control code, and returns null rather than guessing —
     * the Ctrl sheet only offers letters, so null here means a caller bug, not a user choice.
     */
    companion object {
        fun ctrl(letter: Char): String? {
            val lower = letter.lowercaseChar()
            if (lower !in 'a'..'z') return null
            return (lower - 'a' + 1).toChar().toString()
        }
    }
}
