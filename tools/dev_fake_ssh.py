#!/usr/bin/env python3
"""Loopback-only development SSH bridge with deterministic, stateful fixtures."""
import argparse
import base64
import copy
import ipaddress
import json
import logging
import os
import shlex
import socket
import subprocess
import tempfile
import threading
import time
from dataclasses import dataclass

try:
    import paramiko
except ImportError:  # The scenario and its tests use only the standard library.
    paramiko = None


MODES = ("normal", "stale-approval", "unchanged-output", "accepted-read-fail",
         "accepted-response-lost", "rpc-failure")
ASK_FORMS = ("numbered", "yes-no", "enter-esc", "colour", "boxed")


def approval_text(command="npm test", form="numbered"):
    context = "Claude Code\nCommand: " + command + "\n"
    if form == "yes-no":
        return context + "Do you want to proceed? [y/N]\n"
    if form == "enter-esc":
        return context + "Do you want to proceed?\nPress Enter to confirm, Esc to cancel\n"
    if form == "colour":
        # What a real TUI writes: the pointer sits behind an escape sequence, so a parser that
        # matches raw bytes sees no menu at all.
        return context + (
            "\x1b[1mDo you want to proceed?\x1b[0m\n"
            "\x1b[36m\x1b[1m❯\x1b[0m 1. Yes\n"
            "  2. Yes, and don't ask again for this session\n"
            "\x1b[90m  3. No, and tell Claude what to do differently (esc)\x1b[0m\n"
        )
    if form == "boxed":
        return context + (
            "╭──────────────────────────────────────╮\n"
            "│ Do you want to proceed?                    │\n"
            "│ ❯ 1. Yes                                   │\n"
            "│   2. Yes, and don't ask again              │\n"
            "│   3. No, and tell Claude what to do        │\n"
            "╰──────────────────────────────────────╯\n"
        )
    return context + (
        "Do you want to proceed?\n"
        "❯ 1. Yes\n"
        "  2. Yes, and don't ask again for this session\n"
        "  3. No, and tell Claude what to do differently (esc)\n"
    )


MENU_FORMS = ("numbered", "colour", "boxed")
MENU_LABELS = [
    "Yes",
    "Yes, and don't ask again for this session",
    "No, and tell Claude what to do differently (esc)",
]
P2_LABELS = ["Allow once", "Always allow for this session", "Deny"]


def render_menu(menu):
    """Draw a selector with its pointer where the app last moved it.

    The forms differ only in what surrounds the rows, because that is exactly what a parser has
    to survive: escape sequences, a box, or nothing.
    """
    labels, cursor, form = menu["labels"], menu["cursor"], menu["form"]
    rows = []
    for i, label in enumerate(labels):
        pointer = "❯" if i == cursor else " "
        rows.append((pointer, "%d. %s" % (i + 1, label)))
    if form == "colour":
        body = "\x1b[1mDo you want to proceed?\x1b[0m\n"
        for pointer, label in rows:
            mark = "\x1b[36m\x1b[1m%s\x1b[0m" % pointer if pointer == "❯" else pointer
            body += "%s %s\n" % (mark, label)
        return "Claude Code\nCommand: npm test\n" + body
    if form == "boxed":
        inner = 44
        lines = ["Do you want to proceed?"] + ["%s %s" % (p, l) for p, l in rows]
        body = "╭" + "─" * inner + "╮\n"
        for line in lines:
            body += "│ " + line.ljust(inner - 2) + " │\n"
        return "Claude Code\nCommand: npm test\n" + body + "╰" + "─" * inner + "╯\n"
    body = "Do you want to proceed?\n"
    for pointer, label in rows:
        body += "%s %s\n" % (pointer, label)
    return "Claude Code\nCommand: npm test\n" + body


# Every state the start sheets have to render, in one row each: installed, outdated, and known
# but missing. `kiro` is here on purpose — it is not one of the five CLIs the app once hard-coded,
# and its binary is `kiro-cli`, so it is also the alias case. `grok` is the reverse: the bridge
# offers it, the app's fallback list knows the name, and the fixture says this host has no binary
# for it, which is what an entry with `available: false` must look like on screen.
# The key names a real bridge accepts. Anything else answers `invalid_keys`, so a client that
# invents a name fails here instead of silently doing nothing on a real host.
def _flag(command: str, name: str):
    """The integer after `--cols`/`--rows` in an observe command, or None when absent.

    The last flag in the client's command line sits inside the `bash -lc '...'` wrapper, so its
    value arrives glued to the wrapper's closing quote (`--rows 21'`). Comparing the split token
    against the bare flag name therefore found `--cols 38` only by luck — it happened to be
    followed by another token — and reported `--rows` as absent, which quietly resized every
    fixture stream to the default 24 rows and made the client's own geometry look wrong.
    """
    parts = command.split()
    for index, part in enumerate(parts):
        if part.strip("'\"") != name or index + 1 >= len(parts):
            continue
        try:
            return int(parts[index + 1].strip("'\""))
        except ValueError:
            return None
    return None


def _pane_id_of(command: str) -> str:
    """The pane a `terminal session observe` exec was opened for.

    The client wraps the CLI in `bash -lc '...'`, and that wrapper is itself shell-quoted, so the
    pane id arrives as `'\\''w1:p1'\\'''`. Splitting on whitespace and stripping quote characters
    leaves the backslash escapes in place, which is how the first version of this looked up a pane
    called `\\'\\'w1:p1\\'\\''` and then reported `terminal.closed` for a pane that existed. Unquote
    the wrapper, then let `shlex` do the inner parsing it already knows how to do.
    """
    tail = command.split("terminal session observe", 1)[-1]
    inner = tail.strip()
    # The shell-quoted wrapper ends with `'` after the options, so only a leading quote is
    # stripped here; a trailing one is just as likely to be the last pane-id quote as the wrapper's.
    if inner.startswith("'"):
        inner = inner[1:]
        if inner.endswith("'"):
            inner = inner[:-1]
        inner = inner.replace("'\\''", "'")
    try:
        tokens = shlex.split(inner)
    except ValueError:
        tokens = inner.split()
    for token in tokens:
        if token.startswith("--"):
            continue
        cleaned = token.strip("'\"")
        if cleaned:
            return cleaned
    return ""


def _visible_bytes(text: str) -> str:
    """How a raw byte payload reads in `fixture.keys`: `ESC`, `^C`, `ESC[Z`, or the text itself.

    The key strip sends escape sequences as text, so a record of bare control characters would be
    unreadable in a test. Naming them is how a press becomes assertable.
    """
    out = []
    for char in text:
        code = ord(char)
        if code == 0x1B:
            out.append("ESC")
        elif code < 0x20 or code == 0x7F:
            out.append("^" + chr(code ^ 0x40) if code != 0x7F else "^?")
        else:
            out.append(char)
    return "".join(out)


ACCEPTED_KEY_NAMES = frozenset(
    {"enter", "return", "tab", "backtab", "escape", "space", "backspace", "delete", "insert",
     "home", "end", "pageup", "pagedown", "up", "down", "left", "right"}
    | {f"ctrl-{letter}" for letter in "abcdefghijklmnopqrstuvwxyz"}
)

INTEGRATIONS = [
    {"target": "claude", "label": "Claude Code", "command": "claude", "available": True,
     "state": "current"},
    {"target": "codex", "label": "Codex", "command": "codex", "available": True,
     "state": "outdated"},
    {"target": "pi", "label": "Pi", "command": "pi", "available": True, "state": "current"},
    {"target": "gemini", "label": "Gemini", "command": "gemini", "available": True,
     "state": "current"},
    {"target": "kiro", "label": "Kiro", "command": "kiro-cli", "available": True,
     "state": "current"},
    {"target": "grok", "label": "Grok", "command": "grok", "available": False,
     "state": "not_installed"},
]


SNAPSHOT = {
    "type": "session_snapshot", "version": "0.9.5", "protocol": 22,
    "workspaces": [{"workspace_id": "w1", "label": "herdr-mobile", "number": 1,
                    "focused": True, "tab_count": 1, "pane_count": 4}],
    "tabs": [{"tab_id": "w1:t1", "workspace_id": "w1", "label": "Development",
              "number": 1, "focused": True, "pane_count": 4, "agent_status": "blocked"}],
    # Shells, not agents: these are what `pane.list` reports for a pane with nothing running in it,
    # and the app's "start an agent here" control only offers a pane that is one of these and has no
    # agent reported for it. The fixture starts with none — a host can legitimately have all four of
    # its panes occupied — so the structural methods below are the only way to obtain one.
    "shells": [],
    "agents": [
        {"pane_id": "w1:p1", "name": "fix/login", "display_agent": "claude",
         "agent_status": "blocked", "state_change_seq": 4412, "completion_seq": 3,
         "cwd": "C:/repo/herdr-mobile", "workspace_id": "w1", "focused": True},
        {"pane_id": "w1:p2", "name": "api-retry", "display_agent": "codex",
         "agent_status": "blocked", "state_change_seq": 4410,
         "cwd": "C:/repo/gateway", "workspace_id": "w1"},
        {"pane_id": "w1:p3", "name": "docs", "display_agent": "pi",
         "agent_status": "done", "state_change_seq": 4408, "completion_seq": 1,
         "cwd": "C:/repo/herdr-mobile", "workspace_id": "w1"},
        {"pane_id": "w1:p4", "name": "watch", "display_agent": "gemini",
         "agent_status": "idle", "state_change_seq": 4401,
         "cwd": "C:/repo/gateway", "workspace_id": "w1"},
    ],
}
# Claude Code prints the permission mode it is in on a short footer line under its input box.
# A pane page can read that line and nothing else, so the fixture has to be able to print one:
# there is no other way to test the mode capsule without driving a real agent.
CLAUDE_MODE_LINES = {
    "accept": "⏵⏵ accept edits on (shift+tab to cycle)",
    "plan": "⏸ plan mode on (shift+tab to cycle)",
    "bypass": "⏵⏵ bypass permissions on (shift+tab to cycle)",
}

PANE = {
    "w1:p1": approval_text(),
    "w1:p2": "codex\nCommand: npm run release -- --dry-run\nAllow this command?\n"
             "❯ 1. Allow once\n  2. Always allow for this session\n  3. Deny\n",
    "w1:p3": "Documentation updated. Simulated task complete.\n",
    "w1:p4": "gemini\nWatching for changes...\n",
}


@dataclass(frozen=True)
class Scenario:
    mode: str = "normal"
    latency_ms: int = 0
    fail_method: str = "pane.read"
    ask_form: str = "numbered"
    delay_method: str = ""

    def __post_init__(self):
        if self.mode not in MODES or self.ask_form not in ASK_FORMS:
            raise ValueError("unknown scenario or ask form")
        if not 0 <= self.latency_ms <= 60000:
            raise ValueError("latency_ms must be between 0 and 60000")


class RpcError(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


class DropTransport(Exception):
    """A canned mutation committed, but its reply must never reach the client."""


def write_json(path, value):
    """Publish complete control data; never write requests or credentials."""
    with open(str(path) + ".tmp", "w", encoding="utf-8") as output:
        json.dump(value, output)
    # Windows readers briefly open the destination without delete sharing.
    # Keep publication atomic, retrying only that transient sharing violation.
    for attempt in range(100):
        try:
            os.replace(str(path) + ".tmp", path)
            return
        except PermissionError:
            if attempt == 99:
                raise
            time.sleep(0.005)


class FixtureStatus:
    """Optional aggregate counters for synchronizing subprocess transport tests."""
    def __init__(self, path=None):
        self.path = path
        self._lock = threading.Lock()
        self._counts = dict.fromkeys(("active_transports", "auth_attempts", "requests",
                                     "pane_reads", "mutation_requests", "mutations", "drops"), 0)
        self.add()

    def add(self, **changes):
        with self._lock:
            for key, delta in changes.items():
                self._counts[key] += delta
            if self.path:
                write_json(self.path, self._counts)


class CannedSession:
    """One server's state, shared by all its transports and exec channels.

    Request handling is atomic. Returned objects are detached from live state.
    Stale approval changes p1's command just before its second pane.read.
    Accepted/read-fail fails exactly the next read of each mutated pane.
    """
    def __init__(self, scenario=None, status=None, claude_mode=None):
        self.scenario = scenario or Scenario()
        self.status = status or FixtureStatus()
        self._dropped_reply = False
        self._lock = threading.RLock()
        self._snapshot = copy.deepcopy(SNAPSHOT)
        self._text = dict(PANE)
        self._text["w1:p1"] = approval_text(form=self.scenario.ask_form)
        if claude_mode:
            self._text["w1:p3"] = "Documentation updated. Simulated task complete.\n" + CLAUDE_MODE_LINES[claude_mode] + "\n"
        self._revision = dict.fromkeys(PANE, 12)
        self._reads = dict.fromkeys(PANE, 0)
        # How many `terminal session observe` attaches arrived. The takeover control is only
        # offered while the stream is live, so this count is what proves the phone asked for it.
        self._observers = 0
        # Every key name the client has sent, oldest first. No terminal exists behind this
        # fixture, so a key cannot be observed by its effect: recording the name is the only way
        # to prove the phone sent ESC rather than a key called "esc".
        self._key_log = []
        self._fail_reads = set()
        self._forms = {"w1:p1": self.scenario.ask_form, "w1:p2": "numbered"}
        # A selector the app can drive with arrow keys, the way a real TUI works: the pointer
        # moves, the screen repaints, and only Enter answers. Without this the menu path had no
        # end-to-end exercise at all.
        self._menus = {
            "w1:p1": {"cursor": 0, "labels": MENU_LABELS, "form": self.scenario.ask_form},
            "w1:p2": {"cursor": 0, "labels": P2_LABELS, "form": "numbered"},
        }
        for pane_id, menu in self._menus.items():
            if menu["form"] in MENU_FORMS:
                self._text[pane_id] = render_menu(menu)
        self._seq = 4412
        for agent in self._snapshot["agents"]:
            agent["tab_id"] = "w1:t1"

    def reply(self, raw):
        rid = "0"
        try:
            req = json.loads(raw)
            if not isinstance(req, dict):
                raise RpcError("invalid_request", "request must be an object")
            rid = req.get("id", "0")
            method = req.get("method")
            params = req.get("params", {})
            if not isinstance(method, str) or not isinstance(params, dict):
                raise RpcError("invalid_request", "method and params required")
            mutation = method in ("agent.send_keys", "agent.prompt", "pane.send_input")
            self.status.add(requests=1, pane_reads=int(method == "pane.read"),
                            mutation_requests=int(mutation))
            if (self.scenario.latency_ms and
                    (not self.scenario.delay_method or method == self.scenario.delay_method)):
                time.sleep(self.scenario.latency_ms / 1000)
            with self._lock:
                if self.scenario.mode == "rpc-failure" and method == self.scenario.fail_method:
                    raise RpcError("fixture_failure", "simulated RPC failure")
                result = self._dispatch(method, params)
                if (mutation and self.scenario.mode == "accepted-response-lost"
                        and not self._dropped_reply):
                    self._dropped_reply = True
                    self.status.add(drops=1)
                    raise DropTransport()
                return {"id": rid, "result": copy.deepcopy(result)}, 0
        except (ValueError, UnicodeError):
            return {"id": rid, "error": {"code": "parse", "message": "bad json"}}, 1
        except RpcError as exc:
            return {"id": rid, "error": {"code": exc.code, "message": str(exc)}}, 1

    def _agent(self, pane_id):
        if not isinstance(pane_id, str):
            raise RpcError("invalid_params", "pane id must be a string")
        for agent in self._snapshot["agents"]:
            if agent["pane_id"] == pane_id:
                return agent
        raise RpcError("not_found", "unknown pane")

    def _change(self, pane_id, text, status):
        agent = self._agent(pane_id)
        self._text[pane_id] = text
        self.status.add(mutations=1)
        self._revision[pane_id] += 1
        self._seq += 1
        agent["state_change_seq"] = self._seq
        agent["agent_status"] = status
        if status == "done":
            agent["completion_seq"] = agent.get("completion_seq", 0) + 1

    def _snapshot_result(self):
        return copy.deepcopy(self._wire())

    def observe_frames(self, pane_id, cols, rows):
        """Frames for one `terminal session observe` attach, in the protocol the client parses.

        `parseFrameLine` accepts the payload under any of `data`/`bytes`/`frame`/`chunk`, base64
        encoded, with the window size as `cols`/`rows`; the type only has to mention "frame". The
        first frame is the pane's current text, the second its cursor, so a client that renders
        either shows something true. Line endings are CRLF because that is what a PTY produces.
        """
        text = self._text.get(pane_id, "")
        body = "".join(line + "\r\n" for line in text.split("\n") if line)
        self._observers += 1
        return [
            {
                "type": "terminal.frame",
                "pane_id": pane_id,
                "cols": cols,
                "rows": rows,
                "data": base64.b64encode(body.encode("utf-8")).decode("ascii"),
            },
            {
                "type": "terminal.frame",
                "pane_id": pane_id,
                "cols": cols,
                "rows": rows,
                "data": base64.b64encode(b"").decode("ascii"),
            },
        ]

    def _view(self):
        """The fixture's own state, including the `shells` bookkeeping list."""
        return copy.deepcopy(self._snapshot)

    def _wire(self):
        """What `session.snapshot` actually answers with: the state minus fixture-only keys."""
        snapshot = copy.deepcopy(self._snapshot)
        # Every pane, agent or shell. Reporting only the agent panes was convenient and wrong: the
        # structure page then could not see an empty shell, so "start an agent" had nothing to
        # offer on a fixture that was supposed to be able to demo exactly that.
        # Field-for-field the same shape as a real `pane.list` row, and `agent` is what the app
        # filters on to decide a pane is free. These agent rows used to carry only the agent's own
        # fields, which is why the fixture was fine for years: everything the app read happened to
        # be there. It was not a valid pane row, and the moment the structure page started asking
        # for one, it could not tell a shell from an agent. `tab_id` has to be real too — the app
        # groups panes by tab, and the canned agents carry it as w1:t1.
        # `agent` and `display_agent` list what the pane is RUNNING, so a pane running an agent has
        # them and a shell has null. A shell that echoed a kind here would read as occupied, which is
        # the opposite of the state the structure page is looking for.
        panes = [dict(a, agent=a.get("display_agent"), display_agent=a.get("display_agent"),
                      terminal_id=a["pane_id"], terminal_title=a["name"], title=a["name"],
                      label=a["name"], tab_id=a.get("tab_id", "w1:t1"),
                      workspace_id="w1", agent_session=None,
                      interactive_ready=True, foreground_cwd=a.get("cwd"),
                      restore_error=None, scroll=None,
                      revision=self._revision[a["pane_id"]])
                 for a in snapshot["agents"]]
        panes += [dict(shell, revision=self._revision[shell["pane_id"]])
                  for shell in snapshot["shells"]]
        snapshot["panes"] = panes
        # `shells` is how this fixture remembers which panes have no agent; it is not part of the
        # protocol and a real bridge never sends it. A client that started reading it would be
        # reading the fixture's shape, not the bridge's.
        snapshot.pop("shells", None)
        pane_tabs = {pane.get("tab_id") for pane in panes}
        pane_workspaces = {pane.get("workspace_id") for pane in panes}
        for tab in snapshot["tabs"]:
            tab["pane_count"] = sum(1 for pane in panes if pane.get("tab_id") == tab["tab_id"])
        for workspace in snapshot["workspaces"]:
            workspace["tab_count"] = sum(
                1 for tab in snapshot["tabs"] if tab["workspace_id"] == workspace["workspace_id"])
            workspace["pane_count"] = sum(
                1 for pane in panes if pane.get("workspace_id") == workspace["workspace_id"])
        del pane_tabs, pane_workspaces
        for tab in snapshot["tabs"]:
            statuses = [a["agent_status"] for a in snapshot["agents"]
                        if a.get("tab_id", "w1:t1") == tab["tab_id"]]
            tab["agent_status"] = next(
                (s for s in ("blocked", "working", "idle", "done") if s in statuses), "idle")
        return snapshot

    # --- structure: the calls that create and remove panes -------------------------------
    #
    # They exist because the app can now create a tab and start an agent in it, and a fixture that
    # answers "unsupported method" cannot prove that path at all. Each reply has the shape
    # HerdrClient already parses (`root_pane.pane_id`, `tab.tab_id`, `workspace.workspace_id`), so a
    # real bridge and this one are interchangeable as far as the client is concerned.
    def _new_id(self, prefix, taken):
        index = 1
        while f"{prefix}{index}" in taken:
            index += 1
        return f"{prefix}{index}"

    def _create_tab(self, params):
        workspace_id = params.get("workspace_id") or self._snapshot["workspaces"][0]["workspace_id"]
        if not any(w["workspace_id"] == workspace_id for w in self._snapshot["workspaces"]):
            raise RpcError("not_found", "unknown workspace")
        taken = {t["tab_id"] for t in self._snapshot["tabs"]}
        tab_id = self._new_id(f"{workspace_id}:t", taken)
        taken_panes = {a["pane_id"] for a in self._snapshot["agents"]}
        taken_panes |= {s["pane_id"] for s in self._snapshot["shells"]}
        pane_index = 1
        while f"{workspace_id}:p{pane_index}" in taken_panes:
            pane_index += 1
        pane_id = f"{workspace_id}:p{pane_index}"
        tab = {"tab_id": tab_id, "workspace_id": workspace_id,
               "label": params.get("label") or f"Tab {len(taken) + 1}",
               "number": len(taken) + 1, "focused": False, "pane_count": 1,
               "agent_status": "idle"}
        self._snapshot["tabs"].append(tab)
        self._add_shell(pane_id, tab_id, params.get("cwd"), workspace_id)
        return {"type": "tab_created", "tab": tab,
                "root_pane": {"pane_id": pane_id, "tab_id": tab_id, "workspace_id": workspace_id}}

    def _create_workspace(self, params):
        taken = {w["workspace_id"] for w in self._snapshot["workspaces"]}
        index = 2
        while f"w{index}" in taken:
            index += 1
        workspace_id = f"w{index}"
        taken_tabs = {t["tab_id"] for t in self._snapshot["tabs"]}
        tab_id = f"{workspace_id}:t1"
        if tab_id in taken_tabs:
            raise RpcError("fixture_state", "tab id already taken")
        taken_panes = {a["pane_id"] for a in self._snapshot["agents"]}
        taken_panes |= {s["pane_id"] for s in self._snapshot["shells"]}
        pane_id = f"{workspace_id}:p1"
        if pane_id in taken_panes:
            raise RpcError("fixture_state", "pane id already taken")
        workspace = {"workspace_id": workspace_id,
                     "label": params.get("label") or f"Workspace {len(taken) + 1}",
                     "number": len(taken) + 1, "focused": False, "tab_count": 1,
                     "pane_count": 1, "active_tab_id": tab_id, "agent_status": "idle"}
        tab = {"tab_id": tab_id, "workspace_id": workspace_id, "label": "Development",
               "number": 1, "focused": False, "pane_count": 1, "agent_status": "idle"}
        self._snapshot["workspaces"].append(workspace)
        self._snapshot["tabs"].append(tab)
        self._add_shell(pane_id, tab_id, params.get("cwd"), workspace_id)
        return {"type": "workspace_created", "workspace": workspace, "tab": tab,
                "root_pane": {"pane_id": pane_id, "tab_id": tab_id, "workspace_id": workspace_id}}

    def _split_pane(self, params):
        target = params.get("target_pane_id")
        known = {a["pane_id"]: a.get("tab_id", "w1:t1") for a in self._snapshot["agents"]}
        known |= {s["pane_id"]: s["tab_id"] for s in self._snapshot["shells"]}
        if target not in known:
            raise RpcError("not_found", "unknown pane")
        direction = params.get("direction")
        if direction not in ("right", "down"):
            raise RpcError("invalid_params", "direction must be right or down")
        tab_id = known[target]
        taken = set(known)
        index = 1
        while f"w1:p{index}" in taken:
            index += 1
        pane_id = f"w1:p{index}"
        # A split lands in its tab's own workspace, looked up rather than assumed.
        owner = next((t.get("workspace_id") for t in self._snapshot["tabs"] if t["tab_id"] == tab_id), "w1")
        self._add_shell(pane_id, tab_id, params.get("cwd"), owner)
        return {"type": "pane_split", "pane": {"pane_id": pane_id, "tab_id": tab_id}}

    def _add_shell(self, pane_id, tab_id, cwd, workspace_id="w1"):
        # A shell belongs to the workspace its tab belongs to. Hardcoding "w1" here made every new
        # workspace's pane claim workspaces[0], so the client grouped it under the wrong root while
        # the counts still added up — a lie that looked consistent.
        shell = {"pane_id": pane_id, "tab_id": tab_id, "workspace_id": workspace_id,
                 "agent": None, "agent_status": "idle", "agent_session": None,
                 "terminal_id": pane_id, "terminal_title": "shell", "title": "shell",
                 "label": None, "display_agent": None, "restore_error": None, "scroll": None,
                 "interactive_ready": True, "focused": False,
                 "cwd": cwd or "C:/repo/herdr-mobile",
                 "foreground_cwd": cwd or "C:/repo/herdr-mobile"}
        self._snapshot["shells"].append(shell)
        self._revision[pane_id] = 1
        self._text[pane_id] = ""
        return shell

    def _close_pane(self, params):
        pane_id = params.get("pane_id")
        # Refuse loudly rather than pretend: a fixture that closed an agent pane would let a bug
        # that closes somebody's session pass its own test.
        if any(a["pane_id"] == pane_id for a in self._snapshot["agents"]):
            raise RpcError("pane_has_agent", "refusing to close a pane with an agent")
        before = len(self._snapshot["shells"])
        self._snapshot["shells"] = [s for s in self._snapshot["shells"] if s["pane_id"] != pane_id]
        if len(self._snapshot["shells"]) == before:
            raise RpcError("not_found", "unknown pane")
        return {"type": "pane_closed", "pane_id": pane_id}

    def _close_tab(self, params):
        tab_id = params.get("tab_id")
        if not any(t["tab_id"] == tab_id for t in self._snapshot["tabs"]):
            raise RpcError("not_found", "unknown tab")
        if any(a.get("tab_id", "w1:t1") == tab_id for a in self._snapshot["agents"]):
            raise RpcError("tab_has_agent", "refusing to close a tab with an agent")
        self._snapshot["tabs"] = [t for t in self._snapshot["tabs"] if t["tab_id"] != tab_id]
        self._snapshot["shells"] = [s for s in self._snapshot["shells"] if s["tab_id"] != tab_id]
        return {"type": "tab_closed", "tab_id": tab_id}

    def _close_workspace(self, params):
        workspace_id = params.get("workspace_id")
        if not any(w["workspace_id"] == workspace_id for w in self._snapshot["workspaces"]):
            raise RpcError("not_found", "unknown workspace")
        tab_ids = {t["tab_id"] for t in self._snapshot["tabs"] if t["workspace_id"] == workspace_id}
        if any(a.get("tab_id", "w1:t1") in tab_ids for a in self._snapshot["agents"]):
            raise RpcError("workspace_has_agent", "refusing to close a workspace with an agent")
        self._snapshot["workspaces"] = [w for w in self._snapshot["workspaces"]
                                        if w["workspace_id"] != workspace_id]
        self._snapshot["tabs"] = [t for t in self._snapshot["tabs"] if t["tab_id"] not in tab_ids]
        self._snapshot["shells"] = [s for s in self._snapshot["shells"] if s["tab_id"] not in tab_ids]
        return {"type": "workspace_closed", "workspace_id": workspace_id}

    def _start_agent(self, params):
        pane_id = params.get("pane_id")
        name = params.get("name")
        kind = params.get("kind")
        if not isinstance(name, str) or not name or not isinstance(kind, str) or not kind:
            raise RpcError("invalid_params", "name and kind are required")
        if any(a["pane_id"] == pane_id for a in self._snapshot["agents"]):
            raise RpcError("pane_has_agent", "pane already runs an agent")
        shell = next((s for s in self._snapshot["shells"] if s["pane_id"] == pane_id), None)
        if shell is None:
            raise RpcError("not_found", "unknown pane")
        args = params.get("args") or []
        if not isinstance(args, list) or any(not isinstance(a, str) for a in args):
            raise RpcError("invalid_params", "args must be a list of strings")
        agent = {"pane_id": pane_id, "name": name, "display_agent": kind,
                 "agent_status": "working", "state_change_seq": self._seq,
                 "cwd": shell.get("cwd"), "workspace_id": "w1", "tab_id": shell["tab_id"]}
        self._seq += 1
        self._snapshot["agents"].append(agent)
        self._snapshot["shells"] = [s for s in self._snapshot["shells"] if s["pane_id"] != pane_id]

        # A screen that is deliberately too wide for a phone, so the renderer's horizontal pan and
        # its clipping of a wide glyph at the edge are exercised by the same start the structure
        # page triggers — and a coloured rule, so the run splitting is visible on a real device.
        self._text[pane_id] = "\n".join(
            f"\u001B[32m{pane_id}\u001B[0m  {kind}  started as {name}  " + "─" * 46
            for _ in range(40)) + "\n"
        self._revision[pane_id] += 1
        return {"type": "agent_started", "agent": dict(agent, args=args)}

    def _dispatch(self, method, params):
        if method == "ping":
            return {"type": "pong", "version": "0.9.5", "protocol": 22,
                    "capabilities": {"live_handoff": False, "detached_server_daemon": True}}
        if method == "session.snapshot":
            return self._snapshot_result()
        if method == "integration.list":
            return {"type": "integration_list", "integrations": [dict(row) for row in INTEGRATIONS]}
        if method == "agent.explain":
            return {"type": "agent_explain", "explain": True}
        if method == "tab.create":
            return self._create_tab(params)
        if method == "workspace.create":
            return self._create_workspace(params)
        if method == "pane.split":
            return self._split_pane(params)
        if method == "pane.close":
            return self._close_pane(params)
        if method == "tab.close":
            return self._close_tab(params)
        if method == "workspace.close":
            return self._close_workspace(params)
        if method == "agent.start":
            return self._start_agent(params)
        if method == "fixture.wire":
            # The served payload after fixture-only bookkeeping is removed, so a shape bug (a pane
            # whose workspace_id disagrees with its tab's) can be read without guessing.
            return {"type": "fixture_wire", "snapshot": self._wire()}
        if method == "fixture.keys":
            return {"type": "fixture_keys", "keys": list(self._key_log)}
        if method == "fixture.observers":
            # The takeover control only appears while the observe stream is live, so a device run
            # needs to know whether the phone attached at all — and a stream that ends after its
            # first frames looks identical on screen to one the app refused to open.
            return {"type": "fixture_observers", "count": self._observers}
        if method == "fixture.state":
            # Test-only introspection so a device run can ask what actually reached the server,
            # instead of trusting the snackbar the app showed itself.
            view = self._view()
            return {"type": "fixture_state",
                    "agents": [[a["pane_id"], a["name"], a.get("display_agent")] for a in view["agents"]],
                    "shells": [[s["pane_id"], s.get("tab_id")] for s in view.get("shells", [])],
                    "tabs": [t["tab_id"] for t in view["tabs"]],
                    "workspaces": [w["workspace_id"] for w in view["workspaces"]]}
        if method in ("workspace.list", "tab.list", "pane.list"):
            key = {"workspace.list": "workspaces", "tab.list": "tabs", "pane.list": "panes"}[method]
            rows = self._snapshot_result()[key]
            for field in ("workspace_id", "tab_id"):
                if field in params:
                    rows = [row for row in rows if row.get(field) == params[field]]
            return {"type": method.replace(".", "_"), key: rows}
        if method == "pane.read":
            pane_id = params.get("pane_id", "w1:p1")
            self._agent(pane_id)
            if pane_id in self._fail_reads:
                self._fail_reads.remove(pane_id)
                raise RpcError("fixture_read_failure", "mutation accepted; simulated postread failure")
            self._reads[pane_id] += 1
            if (self.scenario.mode == "stale-approval" and pane_id == "w1:p1"
                    and self._reads[pane_id] == 2):
                self._change(pane_id, approval_text("npm run deploy -- --dry-run",
                                                   self.scenario.ask_form), "blocked")
            return {"type": "pane_read", "read": {"pane_id": pane_id,
                    "text": self._text[pane_id], "revision": self._revision[pane_id],
                    "truncated": False}}
        if method == "pane.send_input":
            pane_id = params.get("pane_id")
            if not isinstance(pane_id, str) or pane_id not in self._text:
                raise RpcError("invalid_params", "pane_id must name a pane")
            text = params.get("text")
            keys = params.get("keys") or []
            if not isinstance(keys, list) or not all(isinstance(k, str) for k in keys):
                raise RpcError("invalid_params", "keys must be a string array")
            # An unknown key NAME is refused the way a real bridge refuses it (`invalid_keys`).
            # Accepting anything would let a client ship `ctrl-c` as a name and pass its own test
            # while the real pane never receives a byte.
            for key in keys:
                if key not in ACCEPTED_KEY_NAMES:
                    raise RpcError("invalid_keys", f"unsupported key name: {key}")
            self._key_log.extend(keys)
            # The key strip sends its bytes as `text`, not as key names, so an Esc or a ^C arrives
            # here with `keys` empty. Recording only `keys` made `fixture.keys` blind to exactly the
            # path the strip uses, which is how a press that never reached the host looked identical
            # to one that did.
            if isinstance(text, str) and text:
                self._key_log.append(_visible_bytes(text))
            if isinstance(text, str) and text.strip():
                self._change(pane_id, "New simulated task received.\n", "working")
                return {"type": "pane_send_input", "ok": True}
            menu = self._menus.get(pane_id)
            if menu is None or menu["form"] not in MENU_FORMS:
                raise RpcError("invalid_keys", "this pane is not drawing a selector")
            if self._agent(pane_id)["agent_status"] != "blocked":
                raise RpcError("invalid_keys", "nothing is waiting for an answer")
            for key in keys:
                k = key.lower()
                if k == "up":
                    menu["cursor"] = max(0, menu["cursor"] - 1)
                elif k == "down":
                    menu["cursor"] = min(len(menu["labels"]) - 1, menu["cursor"] + 1)
                elif k == "enter":
                    accepted = menu["cursor"] < len(menu["labels"]) - 1
                    answer = "Approval accepted. Simulated task complete.\n" if accepted else \
                             "Approval denied. Waiting for a new task.\n"
                    if self.scenario.mode != "unchanged-output":
                        self._change(pane_id, answer, "done" if accepted else "idle")
                    return {"type": "pane_send_input", "ok": True}
                else:
                    raise RpcError("invalid_keys", "unsupported key " + key)
            # Moving the pointer repaints the screen without answering it.
            self._text[pane_id] = render_menu(menu)
            self._revision[pane_id] += 1
            return {"type": "pane_send_input", "ok": True}
        if method == "pane.send_keys":
            pane_id = params.get("pane_id")
            if not isinstance(pane_id, str) or pane_id not in self._text:
                raise RpcError("invalid_params", "pane_id must name a pane")
            keys = params.get("keys") or []
            if not isinstance(keys, list) or not all(isinstance(k, str) for k in keys):
                raise RpcError("invalid_params", "keys must be a string array")
            # An unknown key NAME is refused the way a real bridge refuses it (`invalid_keys`).
            # Accepting anything let the 停 button ship the name `ctrl-c`, pass its own test, and
            # send nothing to a real pane.
            for key in keys:
                if key not in ACCEPTED_KEY_NAMES:
                    raise RpcError("invalid_keys", f"unsupported key name: {key}")
            self._key_log.extend(keys)
            return {"type": "ok"}
        if method in ("agent.send_keys", "agent.prompt"):
            pane_id = params.get("target")
            if not isinstance(pane_id, str):
                raise RpcError("invalid_params", "target must be a pane id")
            agent = self._agent(pane_id)
            if method == "agent.prompt":
                if not isinstance(params.get("text"), str) or not params["text"].strip():
                    raise RpcError("invalid_params", "text must be nonempty")
                text = "New simulated task received.\nReview the new task?\nPress Enter to confirm, Esc to cancel\n"
                status = "blocked"
            else:
                keys = params.get("keys")
                self._key_log.extend(k for k in keys if isinstance(k, str))
                if not isinstance(keys, list) or not keys or not all(isinstance(k, str) for k in keys):
                    raise RpcError("invalid_params", "keys must be a nonempty string array")
                form = self._forms.get(pane_id)
                choices = {"numbered": ({"1", "2"}, {"3", "esc"}),
                           "yes-no": ({"y"}, {"n"}),
                           "enter-esc": ({"enter"}, {"esc"})}
                allow, deny = choices.get(form, (set(), set()))
                # The app may append enter to a numbered/yes-no answer.
                answer = keys[0].lower()
                if agent["agent_status"] != "blocked" or answer not in allow | deny:
                    raise RpcError("invalid_keys", "no matching approval option")
                if any(k.lower() != "enter" for k in keys[1:]):
                    raise RpcError("invalid_keys", "unexpected trailing keys")
                accepted = answer in allow
                text = "Approval accepted. Simulated task complete.\n" if accepted else "Approval denied. Waiting for a new task.\n"
                status = "done" if accepted else "idle"
            if self.scenario.mode != "unchanged-output":
                self._change(pane_id, text, status)
                if method == "agent.prompt":
                    self._forms[pane_id] = "enter-esc"
                if self.scenario.mode == "accepted-read-fail":
                    self._fail_reads.add(pane_id)
            return {"type": "ok"}
        raise RpcError("unknown_method", "unsupported fixture method")


def canned_reply(raw: bytes, session=None):
    """Compatibility helper; pass a CannedSession to retain state between calls.

    Without a session this remains an isolated one-request fixture.
    """
    return (session if session is not None else CannedSession()).reply(raw)


def loopback_address(host):
    """Use a literal address so DNS cannot turn a local bind into a public one."""
    address = ipaddress.ip_address(host)
    if not address.is_loopback:
        raise ValueError("fake SSH requires a literal loopback address")
    return address


class Server(paramiko.ServerInterface if paramiko else object):
    def __init__(self, user: str, password: str, canned: bool = False,
                 session=None, allow_local_exec=False):
        if paramiko is None:
            raise RuntimeError("Paramiko is required to serve SSH")
        if not canned and not allow_local_exec:
            raise ValueError("local shell execution requires explicit opt-in")
        self.user = user
        self.password = password
        self.canned = canned
        self.session = session if session is not None else CannedSession()

    def check_auth_password(self, username, password):
        self.session.status.add(auth_attempts=1)
        return paramiko.AUTH_SUCCESSFUL if (username == self.user and password == self.password) else paramiko.AUTH_FAILED

    def get_allowed_auths(self, username):
        return "password"

    def check_channel_request(self, kind, chanid):
        return paramiko.OPEN_SUCCEEDED if kind == "session" else paramiko.OPEN_FAILED_ADMINISTRATIVELY_PROHIBITED

    def check_channel_exec_request(self, channel, command):
        threading.Thread(target=self._run, args=(channel, command), daemon=True).start()
        return True

    def _stream_observe(self, channel, command):
        """Emits frames for `herdr terminal session observe`, the way a real CLI does.

        The client opens this exec expecting newline-delimited records, not a request/response
        reply: `pane.read` is the polling path and this is the streaming one. Answering it with a
        JSON object would leave `PaneStream` reporting `unsupported` (an exit with no frame), which
        is exactly what happened before this method existed, and which hid the takeover control —
        it is only offered while the stream is live.

        The geometry comes from the request's own `--cols`/`--rows`, so a client that asked for a
        narrow phone screen is answered in that width and any assertion about wrapping stays honest.
        Returns False for every other exec so the normal reply path is untouched.
        """
        if isinstance(command, bytes):
            command = command.decode("utf-8", errors="replace")
        if "terminal session observe" not in command:
            return False
        pane_id = _pane_id_of(command)
        cols = _flag(command, "--cols") or 80
        rows = _flag(command, "--rows") or 24
        # `_view()` keeps agents and shells apart and has no combined `panes` list — that list is
        # assembled only in `_wire()` for `session.snapshot`. A pane exists if either half names it.
        view = self.session._view()
        known = {row.get("pane_id") for row in view.get("agents", [])}
        known |= {row.get("pane_id") for row in view.get("shells", []) if isinstance(row, dict)}
        if pane_id not in known:
            channel.sendall((json.dumps({"type": "terminal.closed", "reason": "no_such_pane"}) + "\n").encode())
            channel.send_exit_status(1)
            return True
        for frame in self.session.observe_frames(pane_id, cols, rows):
            channel.sendall((json.dumps(frame) + "\n").encode())
        channel.send_exit_status(0)
        return True

    def _run(self, channel, command):
        streamed = False
        try:
            channel.settimeout(15)
            # The streaming exec is decided by its command line, not by a request: `pane.read`
            # sends a line and waits for one answer, while `terminal session observe` sends
            # nothing and waits for a stream. Reading first meant this loop parked forever on an
            # observe channel, so the frames below were never written and the client sat at
            # `connecting` with `observers` stuck at 0.
            if self.canned and self._stream_observe(channel, command):
                streamed = True
                return
            data = b""
            while b"\n" not in data:
                chunk = channel.recv(65536)
                if not chunk:
                    break
                data += chunk
                if len(data) > 1024 * 1024:
                    raise ValueError("request too large")
            if self.canned:
                reply, rc = self.session.reply(data.split(b"\n", 1)[0])
                channel.sendall((json.dumps(reply) + "\n").encode())
                channel.send_exit_status(rc)
                return
            if isinstance(command, bytes):
                command = command.decode("utf-8", errors="replace")
            proc = subprocess.run(command, shell=True, input=data, stdout=subprocess.PIPE,
                                  stderr=subprocess.PIPE, timeout=60)
            if proc.stdout:
                channel.sendall(proc.stdout)
            if proc.stderr:
                channel.sendall_stderr(proc.stderr)
            channel.send_exit_status(proc.returncode)
        except DropTransport:
            # Close the whole SSH connection, not just this exec channel. No reply
            # or exit status is sent after the already committed mutation.
            channel.get_transport().close()
        except Exception:  # Never include request, command, credentials or exception text.
            # A stream that has already been written should not be turned into a failure just
            # because the reader went away: the client closes an observe channel as soon as it
            # has what it needs, and the resulting EOF is the client hanging up, not a fault.
            if not streamed:
                try:
                    channel.sendall_stderr(b"fake-ssh: request failed\n")
                    channel.send_exit_status(1)
                except Exception:
                    pass
        finally:
            channel.close()


def serve_client(client, host_key, user, password, canned, session, allow_local_exec=False):
    transport = paramiko.Transport(client)
    try:
        session.status.add(active_transports=1)
        transport.add_server_key(host_key)
        transport.start_server(server=Server(user, password, canned, session, allow_local_exec))
        # Paramiko keeps weak channel references; retain accepted channels until
        # workers finish, including the interval before the exec request arrives.
        channels = []
        while transport.is_active():
            channel = transport.accept(timeout=1)
            channels = [active for active in channels if not active.closed]
            if channel is not None:
                channels.append(channel)
    except Exception:
        print("fake-ssh: connection ended", flush=True)
    finally:
        transport.close()
        client.close()
        session.status.add(active_transports=-1)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=2222)
    ap.add_argument("--user", default="root")
    ap.add_argument("--password", default="secret")
    ap.add_argument("--key", default=os.path.join(tempfile.gettempdir(), "herdwatch_fake_ssh_rsa"))
    mode = ap.add_mutually_exclusive_group(required=True)
    mode.add_argument("--canned", action="store_true", help="serve simulated Herdr JSON")
    mode.add_argument("--allow-local-exec", action="store_true", help="explicitly allow local shell execution")
    ap.add_argument("--scenario", choices=MODES, default="normal")
    ap.add_argument("--latency-ms", type=int, default=0)
    ap.add_argument("--fail-method", default="pane.read")
    ap.add_argument("--ask-form", choices=ASK_FORMS, default="numbered")
    ap.add_argument("--delay-method", default="", help="delay only this method; default delays all")
    ap.add_argument("--claude-mode", choices=sorted(CLAUDE_MODE_LINES),
                    help="print a Claude Code permission-mode footer in pane w1:p3")
    ap.add_argument("--ready-file", help="publish bound port and SHA256 host fingerprint as JSON")
    ap.add_argument("--status-file", help="publish aggregate fixture counters as JSON")
    args = ap.parse_args()
    try:
        address = loopback_address(args.host)
        scenario = Scenario(args.scenario, args.latency_ms, args.fail_method, args.ask_form,
                            args.delay_method)
        if not 0 <= args.port <= 65535:
            raise ValueError("port must be between 0 and 65535")
        if not args.canned and (args.ready_file or args.status_file or args.delay_method
                                or args.scenario != "normal"):
            raise ValueError("transport test controls require --canned")
    except ValueError as exc:
        ap.error(str(exc))
    if paramiko is None:
        ap.error("Paramiko is unavailable; install it in a project virtual environment")
    if not os.path.exists(args.key):
        paramiko.RSAKey.generate(2048).write_private_key_file(args.key)
    host_key = paramiko.RSAKey(filename=args.key)
    # Paramiko may otherwise print handshake traceback details during expected
    # auth/pin failures. Keep subprocess diagnostics fixed and payload-free.
    logger = logging.getLogger("paramiko")
    logger.handlers = [logging.NullHandler()]
    logger.propagate = False
    session = CannedSession(scenario, FixtureStatus(args.status_file), args.claude_mode)
    family = socket.AF_INET6 if address.version == 6 else socket.AF_INET
    with socket.socket(family, socket.SOCK_STREAM) as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind((str(address), args.port))
        sock.listen(16)
        port = sock.getsockname()[1]
        if args.ready_file:
            write_json(args.ready_file, {"port": port, "fingerprint": host_key.fingerprint})
        print(f"fake ssh listening on {address}:{port} canned={args.canned}", flush=True)
        while True:
            client, _ = sock.accept()
            threading.Thread(target=serve_client,
                             args=(client, host_key, args.user, args.password, args.canned,
                                   session, args.allow_local_exec), daemon=True).start()


if __name__ == "__main__":
    main()
