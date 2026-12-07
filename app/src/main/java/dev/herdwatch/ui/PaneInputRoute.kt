package dev.herdwatch.ui

/**
 * Splits IME output into literal text and control bytes for a controlled pane.
 *
 * The IME bridge ([TerminalInputView]) emits printable characters and terminal control sequences
 * through one callback. [dev.herdwatch.ssh.PaneStream] carries them differently — text as a text
 * line, control bytes base64-encoded — and a DEL or an escape sequence must never be "typed" as
 * characters, so each payload is classified before it is sent.
 */
internal fun paneInputIsPlainText(payload: String): Boolean =
    payload.isNotEmpty() && payload.none { it.isISOControl() }
