"""Standard-library tests; no listener, external process, or SSH daemon needed."""
import base64
import concurrent.futures
import contextlib
import io
import json
import socket
import tempfile
import threading
import types
import unittest
from unittest.mock import Mock, patch

try:
    from . import dev_fake_ssh as fake
except ImportError:
    import dev_fake_ssh as fake


class _FakeChannel:
    """Just the two calls `_stream_observe` makes: collect bytes, then report an exit status."""

    def __init__(self):
        self.sent = b""
        self.status = None

    def sendall(self, data):
        self.sent += data

    def send_exit_status(self, status):
        self.status = status


class ScenarioTests(unittest.TestCase):
    def call(self, session, method, **params):
        return fake.canned_reply(json.dumps({"id": "test-id", "method": method,
                                            "params": params}).encode(), session)

    def result(self, session, method, **params):
        reply, rc = self.call(session, method, **params)
        self.assertEqual(rc, 0, reply)
        self.assertEqual(reply["id"], "test-id")
        return reply["result"]

    def read(self, session, pane="w1:p1"):
        return self.result(session, "pane.read", pane_id=pane)["read"]

    def pointer_row(self, session, pane="w1:p1"):
        text = self.read(session, pane)["text"]
        return next(line for line in text.splitlines() if "\u276f" in line)

    def test_integration_list_reports_every_state_the_sheets_render(self):
        """The start sheets read this list, so the fixture must cover current/outdated/missing."""
        session = fake.CannedSession()
        reply = self.result(session, "integration.list")
        self.assertEqual(reply["type"], "integration_list")
        rows = {row["target"]: row for row in reply["integrations"]}
        self.assertEqual(rows["codex"]["state"], "outdated")
        self.assertFalse(rows["grok"]["available"])
        self.assertEqual(rows["grok"]["state"], "not_installed")
        # `kiro` is not in the app's old hard-coded list and its binary differs from its target;
        # both are what the client's alias matching exists for.
        self.assertEqual(rows["kiro"]["command"], "kiro-cli")
        self.assertEqual(set(rows["kiro"]), {"target", "label", "command", "available", "state"})

    def test_a_new_tab_offers_a_shell_the_app_may_start_an_agent_in(self):
        """The structure page only offers a pane it can prove is an idle shell.

        Before the fixture reported shells at all, this path could not be exercised: every pane it
        knew about already ran an agent.
        """
        session = fake.CannedSession()
        created = self.result(session, "tab.create", workspace_id="w1", label="herdly-live")
        pane_id = created["root_pane"]["pane_id"]
        self.assertEqual(created["tab"]["workspace_id"], "w1")
        panes = {p["pane_id"]: p for p in self.result(session, "pane.list")["panes"]}
        self.assertIn(pane_id, panes)
        shell = panes[pane_id]
        self.assertIsNone(shell["agent"])
        self.assertEqual(shell["agent_status"], "idle")

    def test_starting_an_agent_fills_the_shell_and_removes_it_from_the_shell_list(self):
        session = fake.CannedSession()
        pane_id = self.result(session, "tab.create", workspace_id="w1")["root_pane"]["pane_id"]
        started = self.result(session, "agent.start", pane_id=pane_id, name="live", kind="pi")
        self.assertEqual(started["agent"]["name"], "live")
        panes = {p["pane_id"]: p for p in self.result(session, "pane.list")["panes"]}
        self.assertEqual(panes[pane_id]["agent"], "pi")
        raw = session._view()
        self.assertTrue(any(a["pane_id"] == pane_id for a in raw["agents"]))
        # Internal bookkeeping: the shell must be gone, and `session.snapshot` must not publish the
        # list at all, because a real bridge does not have this key.
        self.assertFalse(any(s["pane_id"] == pane_id for s in raw["shells"]))
        self.assertNotIn("shells", self.result(session, "session.snapshot"))

    def test_the_fixture_refuses_to_close_a_pane_that_runs_an_agent(self):
        """A fixture that closed somebody's session would let that bug pass its own test."""
        session = fake.CannedSession()
        reply, rc = self.call(session, "pane.close", pane_id="w1:p1")
        self.assertNotEqual(rc, 0)
        self.assertEqual(reply["error"]["code"], "pane_has_agent")
        self.assertTrue(any(a["pane_id"] == "w1:p1"
                            for a in self.result(session, "session.snapshot")["agents"]))

    def test_a_shell_can_be_closed_and_is_then_gone_from_the_snapshot(self):
        session = fake.CannedSession()
        pane_id = self.result(session, "tab.create", workspace_id="w1")["root_pane"]["pane_id"]
        self.result(session, "pane.close", pane_id=pane_id)
        self.assertFalse(any(p["pane_id"] == pane_id
                             for p in self.result(session, "pane.list")["panes"]))

    def test_splitting_a_pane_adds_a_shell_beside_it_and_leaves_the_agent_alone(self):
        session = fake.CannedSession()
        split = self.result(session, "pane.split", target_pane_id="w1:p1", direction="down")
        panes = {p["pane_id"]: p for p in self.result(session, "pane.list")["panes"]}
        self.assertIsNone(panes[split["pane"]["pane_id"]]["agent"])
        self.assertEqual(panes["w1:p1"]["agent"], "claude")

    def test_selector_moves_the_pointer_and_only_enter_answers(self):
        """The app drives a menu with arrow keys, so the fixture has to behave like one."""
        for form in fake.MENU_FORMS:
            with self.subTest(form=form):
                session = fake.CannedSession(fake.Scenario(ask_form=form))
                self.assertIn("1.", self.pointer_row(session))
                before = self.read(session)["revision"]
                self.result(session, "pane.send_input", pane_id="w1:p1", keys=["down", "down"])
                moved = self.read(session)
                self.assertIn("3.", self.pointer_row(session))
                self.assertGreater(moved["revision"], before)
                self.assertEqual(self.result(session, "session.snapshot")["agents"][0]["agent_status"],
                                 "blocked")
                self.result(session, "pane.send_input", pane_id="w1:p1", keys=["enter"])
                self.assertIn("denied", self.read(session)["text"])

    def test_selector_accepts_the_first_row_and_refuses_other_keys(self):
        session = fake.CannedSession(fake.Scenario(ask_form="boxed"))
        with self.assertRaises(AssertionError):
            self.result(session, "pane.send_input", pane_id="w1:p1", keys=["x"])
        self.result(session, "pane.send_input", pane_id="w1:p1", keys=["enter"])
        self.assertIn("accepted", self.read(session)["text"])
        with self.assertRaises(AssertionError):
            self.result(session, "pane.send_input", pane_id="w1:p1", keys=["enter"])

    def test_approval_changes_revision_text_status_and_keeps_other_pane(self):
        session = fake.CannedSession()
        before = self.read(session)
        other = self.read(session, "w1:p2")
        self.assertIn("Always allow", other["text"])
        self.result(session, "agent.send_keys", target="w1:p1", keys=["1", "enter"])
        after = self.read(session)
        self.assertEqual(after["revision"], before["revision"] + 1)
        self.assertNotEqual(after["text"], before["text"])
        self.assertNotIn("Do you want to proceed?", after["text"])
        snapshot = self.result(session, "session.snapshot")
        agents = snapshot["agents"]
        self.assertEqual(agents[0]["agent_status"], "done")
        self.assertGreater(agents[0]["state_change_seq"], 4412)
        self.assertEqual(agents[0]["completion_seq"], 4)
        self.assertEqual(agents[1]["agent_status"], "blocked")
        self.assertEqual(self.read(session, "w1:p2"), other)
        self.assertEqual(snapshot["panes"][0]["revision"], after["revision"])
        self.assertEqual(snapshot["panes"][0]["tab_id"], snapshot["tabs"][0]["tab_id"])

    def test_stale_approval_same_question_options_different_command_context(self):
        session = fake.CannedSession(fake.Scenario(mode="stale-approval"))
        before, after = self.read(session), self.read(session)
        self.assertEqual(after["revision"], before["revision"] + 1)
        self.assertIn("Command: npm test", before["text"])
        self.assertIn("Command: npm run deploy -- --dry-run", after["text"])
        question = "Do you want to proceed?"
        self.assertEqual(before["text"].split(question)[1], after["text"].split(question)[1])
        self.assertEqual(self.read(session), after)  # Change happens only once.

    def test_unchanged_output_reports_ok_without_changing_state(self):
        for method, params in (("agent.send_keys", {"keys": ["1"]}),
                               ("agent.prompt", {"text": "new task"})):
            with self.subTest(method=method):
                session = fake.CannedSession(fake.Scenario(mode="unchanged-output"))
                before = self.read(session)
                snapshot = self.result(session, "session.snapshot")
                self.assertEqual(self.result(session, method, target="w1:p1", **params), {"type": "ok"})
                self.assertEqual(self.read(session), before)
                self.assertEqual(self.result(session, "session.snapshot"), snapshot)

    def test_accepted_mutation_then_exactly_one_failed_postread(self):
        for method, params in (("agent.send_keys", {"keys": ["1"]}),
                               ("agent.prompt", {"text": "new task"})):
            with self.subTest(method=method):
                session = fake.CannedSession(fake.Scenario(mode="accepted-read-fail"))
                before = self.read(session)
                self.result(session, method, target="w1:p1", **params)
                self.read(session, "w1:p2")  # Other pane does not consume the failure.
                reply, rc = self.call(session, "pane.read", pane_id="w1:p1")
                self.assertEqual(rc, 1)
                self.assertEqual(reply["error"]["code"], "fixture_read_failure")
                after = self.read(session)
                self.assertEqual(after["revision"], before["revision"] + 1)
                self.assertNotEqual(after["text"], before["text"])
                self.assertEqual(self.read(session), after)

    def test_ask_forms_and_denial(self):
        for form, allow, deny, marker in (("numbered", "1", "3", "❯ 1. Yes"),
                                          ("yes-no", "y", "n", "[y/N]"),
                                          ("enter-esc", "enter", "esc", "Press Enter to confirm")):
            for key, status in ((allow, "done"), (deny, "idle")):
                with self.subTest(form=form, key=key):
                    session = fake.CannedSession(fake.Scenario(ask_form=form))
                    self.assertIn(marker, self.read(session)["text"])
                    self.result(session, "agent.send_keys", target="w1:p1", keys=[key])
                    self.assertEqual(self.result(session, "session.snapshot")["agents"][0]["agent_status"], status)

    def test_prompt_has_new_parseable_approval_and_does_not_echo_secret(self):
        session = fake.CannedSession()
        before = self.read(session)
        self.result(session, "agent.prompt", target="w1:p1", text="secret task password")
        after = self.read(session)
        self.assertGreater(after["revision"], before["revision"])
        self.assertIn("Review the new task?", after["text"])
        self.assertIn("Press Enter to confirm, Esc to cancel", after["text"])
        self.assertNotIn("secret task password", after["text"])
        self.result(session, "agent.send_keys", target="w1:p1", keys=["enter"])
        self.assertIn("complete", self.read(session)["text"])

    def test_rpc_failure_and_latency(self):
        session = fake.CannedSession(fake.Scenario(mode="rpc-failure", fail_method="agent.send_keys", latency_ms=25))
        with patch.object(fake.time, "sleep") as sleep:
            before = self.read(session)
            reply, rc = self.call(session, "agent.send_keys", target="w1:p1", keys=["1"])
            self.assertEqual(rc, 1)
            self.assertEqual(reply["error"]["code"], "fixture_failure")
            self.assertEqual(self.read(session), before)
            self.assertEqual(sleep.call_count, 3)
            sleep.assert_called_with(0.025)

    def test_method_specific_delay_does_not_delay_ping_or_snapshot(self):
        session = fake.CannedSession(fake.Scenario(latency_ms=3000, delay_method="pane.read"))
        with patch.object(fake.time, "sleep") as sleep:
            self.result(session, "ping")
            self.result(session, "session.snapshot")
            sleep.assert_not_called()
            self.read(session)
            sleep.assert_called_once_with(3)
        self.assertEqual(session.status._counts["pane_reads"], 1)

    def test_lost_reply_commits_once_and_only_first_mutation_drops(self):
        for method, params in (("agent.send_keys", {"keys": ["1", "enter"]}),
                               ("agent.prompt", {"text": "private prompt"})):
            with self.subTest(method=method):
                session = fake.CannedSession(fake.Scenario(mode="accepted-response-lost"))
                # Invalid mutations must not consume the one-shot fault.
                self.assertEqual(self.call(session, "agent.prompt", target="missing", text="x")[1], 1)
                with self.assertRaises(fake.DropTransport):
                    self.call(session, method, target="w1:p1", **params)
                self.assertEqual(self.read(session)["revision"], 13)
                self.assertEqual(self.result(session, "session.snapshot")["agents"][0]["state_change_seq"], 4413)
                self.assertEqual(session.status._counts["drops"], 1)
                self.assertEqual(session.status._counts["mutations"], 1)
                # A later valid mutation succeeds normally; the fault was consumed.
                self.result(session, "agent.prompt", target="w1:p1", text="another task")
                self.assertEqual(self.read(session)["revision"], 14)
                self.assertEqual(session.status._counts["drops"], 1)
                self.assertEqual(session.status._counts["mutation_requests"], 3)

    def test_lost_reply_fault_is_atomic_between_concurrent_clients(self):
        session = fake.CannedSession(fake.Scenario(mode="accepted-response-lost"))
        def prompt(index):
            try:
                self.call(session, "agent.prompt", target="w1:p1", text=f"task {index}")
                return False
            except fake.DropTransport:
                return True
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            self.assertEqual(sum(pool.map(prompt, range(20))), 1)
        self.assertEqual(self.read(session)["revision"], 32)
        self.assertEqual(session.status._counts["mutations"], 20)
        self.assertEqual(session.status._counts["drops"], 1)

    def test_control_file_retries_transient_windows_sharing_violation(self):
        from pathlib import Path
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "ready.json"
            replace = fake.os.replace
            with patch.object(fake.os, "replace", side_effect=[PermissionError(), None]) as publish, patch.object(fake.time, "sleep") as sleep:
                fake.write_json(path, {"port": 12345})
                self.assertEqual(publish.call_count, 2)
                sleep.assert_called_once_with(0.005)
            replace(str(path) + ".tmp", path)
            self.assertEqual(json.loads(path.read_text(encoding="utf-8")), {"port": 12345})

    def test_status_file_contains_only_aggregate_counters(self):
        from pathlib import Path
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "status.json"
            status = fake.FixtureStatus(path)
            session = fake.CannedSession(status=status)
            self.result(session, "agent.prompt", target="w1:p1", text="private prompt")
            self.read(session)
            counts = json.loads(path.read_text(encoding="utf-8"))
            self.assertEqual(counts, {"active_transports": 0, "auth_attempts": 0,
                                      "requests": 2, "pane_reads": 1,
                                      "mutation_requests": 1, "mutations": 1, "drops": 0})
            self.assertEqual(list(Path(directory).iterdir()), [path])

    @unittest.skipUnless(fake.paramiko, "Paramiko unavailable")
    def test_lost_reply_closes_whole_transport_without_reply_or_shell(self):
        session = fake.CannedSession(fake.Scenario(mode="accepted-response-lost"))
        server = fake.Server("user", "password", canned=True, session=session)
        channel = Mock()
        channel.recv.return_value = b'{"id":"x","method":"agent.prompt","params":{"target":"w1:p1","text":"private prompt"}}\n'
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr), patch.object(fake.subprocess, "run") as run:
            server._run(channel, b"private command")
            run.assert_not_called()
        channel.get_transport.return_value.close.assert_called_once_with()
        channel.sendall.assert_not_called()
        channel.sendall_stderr.assert_not_called()
        channel.send_exit_status.assert_not_called()
        channel.close.assert_called_once_with()
        self.assertEqual(self.read(session)["revision"], 13)
        self.assertEqual(stdout.getvalue() + stderr.getvalue(), "")

    def test_isolation_detached_results_and_compatibility(self):
        first, second = fake.CannedSession(), fake.CannedSession()
        snapshot = self.result(first, "session.snapshot")
        snapshot["agents"][0]["name"] = "changed externally"
        self.assertEqual(self.result(first, "session.snapshot")["agents"][0]["name"], "fix/login")
        self.result(first, "agent.send_keys", target="w1:p1", keys=["1"])
        self.assertEqual(self.read(second)["revision"], 12)
        self.assertEqual(fake.canned_reply(b'{"method":"ping"}')[1], 0)

    def test_structure_queries_and_second_waiting_agent(self):
        session = fake.CannedSession()
        workspaces = self.result(session, "workspace.list")["workspaces"]
        tabs = self.result(session, "tab.list", workspace_id="w1")["tabs"]
        panes = self.result(session, "pane.list", tab_id=tabs[0]["tab_id"])["panes"]
        self.assertEqual(workspaces[0]["workspace_id"], tabs[0]["workspace_id"])
        self.assertEqual(len(panes), 4)
        self.assertEqual(self.result(session, "pane.list", workspace_id="missing")["panes"], [])
        first = self.read(session)
        self.result(session, "agent.send_keys", target="w1:p2", keys=["2"])
        self.assertEqual(self.read(session), first)
        agents = self.result(session, "session.snapshot")["agents"]
        self.assertEqual(next(a for a in agents if a["pane_id"] == "w1:p2")["agent_status"], "done")
        self.assertEqual(self.read(session, "w1:p2")["revision"], 13)

    def test_bad_requests_and_unknown_target_do_not_mutate(self):
        session = fake.CannedSession()
        for raw in (b"{", b"\xff", b"[]", b"null", b'{"method":7}', b'{"method":"ping","params":[]}'):
            with self.subTest(raw=raw):
                self.assertEqual(session.reply(raw)[1], 1)
        for method, params in (("pane.read", {"pane_id": "missing"}),
                               ("agent.send_keys", {"target": "missing", "keys": ["1"]}),
                               ("agent.send_keys", {"target": "w1:p1", "keys": ["wrong"]}),
                               ("agent.prompt", {"target": "w1:p1", "text": ""}),
                               ("not.a.method", {})):
            self.assertEqual(self.call(session, method, **params)[1], 1)
        self.assertEqual(self.read(session)["revision"], 12)

    def test_concurrent_clients_share_atomic_state(self):
        session = fake.CannedSession()
        def prompt(index):
            return self.call(session, "agent.prompt", target="w1:p1", text=f"task {index}")
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            replies = list(pool.map(prompt, range(40)))
        self.assertTrue(all(rc == 0 for _, rc in replies))
        self.assertEqual(self.read(session)["revision"], 52)
        self.assertEqual(self.result(session, "session.snapshot")["agents"][0]["state_change_seq"], 4452)

    def test_loopback_only_and_explicit_exec_opt_in(self):
        for host in ("127.0.0.1", "127.0.0.2", "::1"):
            self.assertTrue(fake.loopback_address(host).is_loopback)
        for host in ("0.0.0.0", "::", "192.168.1.1", "localhost"):
            with self.assertRaises(ValueError):
                fake.loopback_address(host)
        if fake.paramiko:
            with self.assertRaises(ValueError):
                fake.Server("user", "password")

    @staticmethod
    def observe_command(pane_id, cols, rows, binary="herdr"):
        """The command line `PaneStream.streamCommand()` builds, quoting and all.

        `shellQuote` is `"'" + value.replace("'", "'\\''") + "'"`, so the wrapper nests two levels
        of single quotes. Writing it out by hand got the escape wrong once already — a Python
        `'\\''` is a backslash-quote, not the shell splice — and the resulting command only
        looked correct because the fixture strips quotes when parsing.
        """

        def quote(value):
            return "'" + value.replace("'", "'\\''") + "'"

        inner = (binary + " terminal session observe " + quote(pane_id) +
                 " --cols " + str(cols) + " --rows " + str(rows))
        return "bash -lc " + quote(inner)

    @unittest.skipUnless(fake.paramiko, "Paramiko unavailable")
    def test_an_observe_exec_streams_without_sending_a_request_first(self):
        """The exec's command decides it is a stream; nothing is written to it first.

        `_run` used to block on `channel.recv()` before it ever looked at the command, so an
        observe channel — which by design sends nothing — parked forever in that read loop. No
        frame was ever emitted, `PaneStream` fell back out of `streaming`, and the takeover chip
        flickered in and out depending on whether a poll happened to catch it. The failure looked
        exactly like a UI bug, so this test opens the channel and reads without writing a byte.
        """
        session = fake.CannedSession()
        host_key = fake.paramiko.RSAKey.generate(2048)
        server_socket, client_socket = socket.socketpair()
        worker = threading.Thread(target=fake.serve_client,
                                  args=(server_socket, host_key, "user", "password", True, session),
                                  daemon=True)
        worker.start()
        client = fake.paramiko.Transport(client_socket)
        try:
            client.connect(username="user", password="password", hostkey=host_key)
            channel = client.open_session(timeout=3)
            channel.settimeout(5)
            # Send the exec request without `exec_command`'s wait for its acknowledgement. The
            # server writes its frames and closes the channel in the same breath (that is what a
            # short-lived observe stream does), so the ack can lose the race to the close and
            # `exec_command` raises "Channel closed" for a stream that arrived perfectly. The app
            # never waits for that ack either — JSch's `setCommand` + `connect` returns and it
            # reads — so this is the same shape, not a workaround.
            from paramiko.message import Message as ParamikoMessage
            from paramiko.common import cMSG_CHANNEL_REQUEST as MSG_CHANNEL_REQUEST

            request = ParamikoMessage()
            request.add_byte(MSG_CHANNEL_REQUEST)
            request.add_int(channel.remote_chanid)
            request.add_string("exec")
            request.add_boolean(True)
            request.add_string(self.observe_command("w1:p1", 38, 21))
            channel.transport._send_user_message(request)
            output = channel.makefile("rb")
            first = json.loads(output.readline())
            self.assertIn("frame", first["type"])
            self.assertEqual("w1:p1", first["pane_id"])
            self.assertEqual((38, 21), (first["cols"], first["rows"]))
            self.assertEqual(1, session._observers)
            channel.close()
        finally:
            client.close()
            worker.join(timeout=3)
            self.assertFalse(worker.is_alive())

    def test_observe_reads_the_geometry_the_client_asked_for(self):
        """The last flag sits against the wrapper's closing quote, and used to read as absent.

        `_flag` compared the whole split token to `--rows`, so `--rows 21'` never matched, every
        fixture stream silently ran at the default height, and a client asking for a phone-sized
        window was answered in a size it never requested.
        """
        wrapped = self.observe_command("w1:p1", 38, 21)
        self.assertEqual(("w1:p1", 38, 21),
                         (fake._pane_id_of(wrapped), fake._flag(wrapped, "--cols"),
                          fake._flag(wrapped, "--rows")))
        bare = "herdr terminal session observe w1:p2 --cols 80 --rows 24"
        self.assertEqual((80, 24), (fake._flag(bare, "--cols"), fake._flag(bare, "--rows")))

    @unittest.skipUnless(fake.paramiko, "Paramiko unavailable")
    def test_two_live_transports_share_state_without_a_listening_server(self):
        session = fake.CannedSession()
        host_key = fake.paramiko.RSAKey.generate(2048)
        clients, workers = [], []
        try:
            for _ in range(2):
                server_socket, client_socket = socket.socketpair()
                worker = threading.Thread(target=fake.serve_client,
                                          args=(server_socket, host_key, "user", "password", True, session),
                                          daemon=True)
                workers.append(worker)
                worker.start()
                client = fake.paramiko.Transport(client_socket)
                clients.append(client)
                client.connect(username="user", password="password", hostkey=host_key)
            # Keep the first transport alive while the second issues requests.
            def request(client, method, params):
                channel = client.open_session(timeout=3)
                channel.settimeout(3)
                try:
                    channel.exec_command("ignored fixture command")
                    channel.sendall((json.dumps({"id": "live", "method": method, "params": params}) + "\n").encode())
                    with channel.makefile("rb") as output:
                        reply = json.loads(output.readline())
                    self.assertEqual(channel.recv_exit_status(), 0)
                    return reply["result"]
                finally:
                    channel.close()
            self.assertEqual(request(clients[1], "agent.send_keys", {"target": "w1:p1", "keys": ["1"]}), {"type": "ok"})
            read = request(clients[0], "pane.read", {"pane_id": "w1:p1"})["read"]
            self.assertEqual(read["revision"], 13)
            self.assertIn("complete", read["text"])
        finally:
            for client in clients:
                client.close()
            for worker in workers:
                worker.join(timeout=3)
                self.assertFalse(worker.is_alive())

    @unittest.skipUnless(fake.paramiko, "Paramiko unavailable")
    def test_canned_channel_shares_state_and_does_not_log_payload(self):
        session = fake.CannedSession()
        servers = [fake.Server("user", "password", canned=True, session=session) for _ in range(2)]
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr), patch.object(fake.subprocess, "run") as run:
            for server, method, params in ((servers[0], "agent.prompt", {"target": "w1:p1", "text": "private prompt"}),
                                           (servers[1], "pane.read", {"pane_id": "w1:p1"})):
                channel = Mock()
                channel.recv.return_value = (json.dumps({"id": "x", "method": method, "params": params}) + "\n").encode()
                server._run(channel, b"private command")
                channel.send_exit_status.assert_called_once_with(0)
                if method == "pane.read":
                    self.assertEqual(json.loads(channel.sendall.call_args.args[0])["result"]["read"]["revision"], 13)
            run.assert_not_called()
        self.assertEqual(stdout.getvalue() + stderr.getvalue(), "")


    def test_pane_send_keys_records_the_bytes_the_client_chose(self):
        """The sandbox has no cursor, so a key is proven by its name, not by its effect.

        `pane.send_keys` used to answer `unknown_method`, which made every key on the Agent page
        unverifiable in the sandbox: the phone could send `esc` and the fixture could not tell it
        apart from a byte that never left.
        """
        session = fake.CannedSession()
        for keys in (["escape"], ["up"], ["ctrl-c"], ["enter"]):
            result = self.result(session, "pane.send_keys", pane_id="w1:p1", keys=keys)
            self.assertEqual("ok", result["type"])
        self.assertEqual(["escape", "up", "ctrl-c", "enter"],
                         self.result(session, "fixture.keys")["keys"])

    def test_pane_send_input_records_the_bytes_the_key_strip_sends_as_text(self):
        """The strip sends `ESC` and `^C` as text, with `keys` empty.

        Recording only `keys` made `fixture.keys` blind to the strip's own path, so a press that
        never reached the host was indistinguishable from one that did.
        """
        session = fake.CannedSession()
        for text in ("\u001b", "\u0003"):
            reply, rc = self.call(session, "pane.send_input", pane_id="w1:p1", text=text, keys=[])
            self.assertEqual(0, rc)
            self.assertEqual("pane_send_input", reply["result"]["type"])
        self.assertEqual(["ESC", "^C"], self.result(session, "fixture.keys")["keys"])

    def test_observe_frames_answer_the_width_the_client_asked_for(self):
        """`terminal session observe` must stream frames, not a request/response reply.

        The client opens this exec expecting newline-delimited records. Answering with a JSON
        object made `PaneStream` end with zero frames and report `unsupported`, which silently
        hid the takeover control — it is only offered while the stream is live.
        """
        session = fake.CannedSession()
        frames = session.observe_frames("w1:p1", 38, 21)
        self.assertEqual(2, len(frames))
        for frame in frames:
            self.assertIn("frame", frame["type"])
            self.assertEqual("w1:p1", frame["pane_id"])
            self.assertEqual(38, frame["cols"])
            self.assertEqual(21, frame["rows"])
        body = base64.b64decode(frames[0]["data"]).decode("utf-8")
        self.assertIn("\r\n", body)
        self.assertEqual("", base64.b64decode(frames[1]["data"]).decode("utf-8"))

    def test_observe_writes_frames_to_the_channel_and_leaves_other_execs_alone(self):
        """Drives the branch the device check depends on.

        `_stream_observe` returns False for every exec that is not an observe, so the ordinary
        reply path still runs; for an observe it writes the frames itself and reports success.
        """
        session = fake.CannedSession()
        channel = _FakeChannel()
        self.assertFalse(fake.Server._stream_observe(
            types.SimpleNamespace(session=session), channel, "herdr remote-api-bridge"))
        self.assertEqual(b"", channel.sent)

        handled = fake.Server._stream_observe(
            types.SimpleNamespace(session=session), channel,
            "bash -lc 'herdr terminal session observe '\\''w1:p1'\\'' --cols 38 --rows 21'")
        self.assertTrue(handled)
        lines = [json.loads(line) for line in channel.sent.decode("utf-8").splitlines() if line]
        self.assertTrue(lines)
        self.assertIn("frame", lines[0]["type"])
        self.assertEqual(38, lines[0]["cols"])
        self.assertEqual(1, session._observers)

    def test_observe_for_a_missing_pane_closes_instead_of_streaming(self):
        session = fake.CannedSession()
        channel = _FakeChannel()
        handled = fake.Server._stream_observe(
            types.SimpleNamespace(session=session), channel,
            "herdr terminal session observe 'w9:pX' --cols 80 --rows 24")
        self.assertTrue(handled)
        self.assertEqual("terminal.closed", json.loads(channel.sent.decode("utf-8").splitlines()[0])["type"])

    def test_pane_send_keys_refuses_a_pane_that_does_not_exist(self):
        session = fake.CannedSession()
        reply, rc = self.call(session, "pane.send_keys", pane_id="w9:p9", keys=["a"])
        self.assertEqual(1, rc)
        self.assertEqual("invalid_params", reply["error"]["code"])


    def test_a_new_workspace_pane_belongs_to_the_workspace_it_was_made_in(self):
        """The wire must add up: a pane's workspace_id is the workspace whose tab holds it.

        It used to be the literal "w1", so a second workspace's shell claimed the first
        workspace, and the summary stayed at "1 个工作区 · 1 个标签页 · 4 个分屏" while the
        workspace really had five panes. Counts that disagree with their own payload are worse
        than a missing row: nothing looks broken and the tree quietly lies.
        """
        session = fake.CannedSession()
        created = self.result(session, "workspace.create")
        self.assertEqual("w2", created["workspace"]["workspace_id"])
        wire = session._wire()
        tab_of = {t["tab_id"]: t["workspace_id"] for t in wire["tabs"]}
        for pane in wire["panes"]:
            if pane["pane_id"] == created["root_pane"]["pane_id"]:
                self.assertEqual("w2", pane["workspace_id"])
                self.assertEqual("w2", tab_of[pane["tab_id"]])
                break
        else:
            self.fail("the new workspace's pane never reached the wire")


    def test_an_unknown_key_name_is_refused_the_way_a_bridge_refuses_it(self):
        """An unknown key NAME must fail, because that is the bug the 停 button shipped.

        The strip used to send the name `ctrl-c` for stop; this fixture used to accept the name
        and log nothing, so the sandbox went green while the real pane received no ^C at all.
        """
        session = fake.CannedSession()
        reply, rc = self.call(session, "pane.send_keys", pane_id="w1:p1", keys=["ctrl-C"])
        self.assertEqual(1, rc)
        self.assertEqual("invalid_keys", reply["error"]["code"])
        reply, rc = self.call(session, "pane.send_keys", pane_id="w1:p1", keys=["enter"])
        self.assertEqual(0, rc)
        self.assertEqual("ok", reply["result"]["type"])


if __name__ == "__main__":
    unittest.main()
