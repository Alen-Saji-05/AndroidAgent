"""Companion-app bridge: HTTP contract, one-task-at-a-time, gate stays on the PC."""

import json
import threading
import time
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer
from types import SimpleNamespace

import pytest

from executor.loop import StepRecord
from executor.server import AgentServer, make_handler


class FakeLoop:
    def __init__(self, gate, on_step, *, sensitive=False, hold=None):
        self.gate, self.on_step, self.sensitive, self.hold = gate, on_step, sensitive, hold

    def run(self, goal):
        if self.hold:
            self.hold.wait(5)
        self.on_step(StepRecord(1, "s0", "open chrome", "launch app", "advance"))
        if self.sensitive and not self.gate(SimpleNamespace(description="Pay now")):
            return SimpleNamespace(stopped="denied")
        return SimpleNamespace(stopped="done", plan=SimpleNamespace(done_reply="Chrome is open."))


@pytest.fixture
def serve():
    servers = []

    def start(factory, confirm=lambda s: False):
        agent = AgentServer(factory, confirm)
        httpd = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(agent))
        threading.Thread(target=httpd.serve_forever, daemon=True).start()
        servers.append(httpd)
        return agent, f"http://127.0.0.1:{httpd.server_address[1]}"

    yield start
    for s in servers:
        s.shutdown()
        s.server_close()


def _post(url, body):
    req = urllib.request.Request(url, data=json.dumps(body).encode(), method="POST",
                                 headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=5) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def _get(url):
    with urllib.request.urlopen(url, timeout=5) as r:
        return json.loads(r.read())


def _wait_done(base):
    for _ in range(100):
        s = _get(base + "/status")
        if s["state"] != "running":
            return s
        time.sleep(0.02)
    raise AssertionError("task never finished")


def test_task_runs_and_reports_steps(serve):
    _, base = serve(lambda g, s: FakeLoop(g, s))
    assert _get(base + "/health") == {"ok": True, "busy": False}
    code, body = _post(base + "/task", {"goal": "open chrome"})
    assert code == 202 and body["id"] == 1
    s = _wait_done(base)
    assert s["state"] == "done" and s["stopped"] == "done"
    assert s["goal"] == "open chrome" and s["steps"][0]["update"] == "advance"
    assert s["done_reply"] == "Chrome is open."


def test_rejects_bad_goal(serve):
    _, base = serve(lambda g, s: FakeLoop(g, s))
    assert _post(base + "/task", {"goal": "  "})[0] == 400
    assert _post(base + "/task", {"goal": "x" * 301})[0] == 400


def test_one_task_at_a_time(serve):
    hold = threading.Event()
    _, base = serve(lambda g, s: FakeLoop(g, s, hold=hold))
    assert _post(base + "/task", {"goal": "a"})[0] == 202
    assert _post(base + "/task", {"goal": "b"})[0] == 409
    hold.set()
    _wait_done(base)
    assert _post(base + "/task", {"goal": "c"})[0] == 202


def test_gate_uses_pc_confirm_and_denies_by_default(serve):
    asked = []
    _, base = serve(lambda g, s: FakeLoop(g, s, sensitive=True),
                    confirm=lambda sg: asked.append(sg.description) or False)
    _post(base + "/task", {"goal": "pay the bill", "approve": True})  # phone can't approve
    s = _wait_done(base)
    assert asked == ["Pay now"] and s["stopped"] == "denied"


def test_loop_error_reported_not_fatal(serve):
    def boom(g, s):
        raise RuntimeError("no screen")
    _, base = serve(boom)
    _post(base + "/task", {"goal": "x"})
    s = _wait_done(base)
    assert s["state"] == "failed" and "no screen" in s["stopped"]
    assert _get(base + "/health")["ok"] is True
