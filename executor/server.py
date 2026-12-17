"""Companion-app bridge: the phone sends a spoken command, the PC agent runs it.

    .venv/Scripts/python.exe -m executor.server

The Android companion app (android/) does speech recognition ON THE PHONE and
POSTs the transcript here. The server runs the same AgentLoop as executor.cli
and exposes progress for the app to poll.

Transport is `adb reverse tcp:8765 tcp:8765`: the phone talks to its own
localhost:8765 and ADB tunnels it to this PC — over USB or wireless ADB alike.
The server binds 127.0.0.1 only, so nothing is exposed on the Wi-Fi network;
the only way in from the phone is through an authorised ADB connection.

Safety: the confirmation gate (D15) stays on THIS terminal. The app shows
"waiting for approval on PC" but cannot approve — a sensitive step is never
cleared by the phone, by voice, or by anything the screen says (D16).

Endpoints (JSON):
    GET  /health  -> {"ok": true, "busy": bool}
    POST /task    {"goal": "..."} -> 202 {"id": n} | 409 busy | 400 bad goal
    GET  /status  -> {"id", "goal", "state", "stopped", "steps": [...], "awaiting_confirmation",
                      "done_reply"}   (done_reply: what the phone says when done, D33)
"""

from __future__ import annotations

import argparse
import json
import logging
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Callable, Optional

log = logging.getLogger(__name__)

DEFAULT_PORT = 8765
MAX_GOAL_CHARS = 300

# loop_factory(confirm_cb, on_step) -> object with .run(goal) -> RunResult
LoopFactory = Callable[[Callable, Callable], object]


class AgentServer:
    """Runs one task at a time and records its progress. Transport-agnostic."""

    def __init__(self, loop_factory: LoopFactory, confirm: Callable) -> None:
        self._factory = loop_factory
        self._confirm = confirm
        self._lock = threading.Lock()
        self._task_id = 0
        self.state = {"id": 0, "goal": "", "state": "idle", "stopped": "",
                      "steps": [], "awaiting_confirmation": None, "done_reply": ""}

    @property
    def busy(self) -> bool:
        return self.state["state"] == "running"

    def submit(self, goal: str) -> Optional[int]:
        """Start a task in the background. None if one is already running."""
        with self._lock:
            if self.busy:
                return None
            self._task_id += 1
            self.state = {"id": self._task_id, "goal": goal, "state": "running",
                          "stopped": "", "steps": [], "awaiting_confirmation": None,
                          "done_reply": ""}
            tid = self._task_id
        threading.Thread(target=self._run, args=(tid, goal), daemon=True).start()
        return tid

    def snapshot(self) -> dict:
        with self._lock:
            return json.loads(json.dumps(self.state))

    # -- worker ---------------------------------------------------------------
    def _on_step(self, rec) -> None:
        with self._lock:
            self.state["steps"].append({
                "step": rec.step, "subgoal": rec.subgoal,
                "action": rec.action, "update": rec.update,
                "verdict": rec.verdict,
            })

    def _gate(self, subgoal) -> bool:
        with self._lock:
            self.state["awaiting_confirmation"] = subgoal.description
        try:
            return bool(self._confirm(subgoal))   # PC terminal, never the phone
        finally:
            with self._lock:
                self.state["awaiting_confirmation"] = None

    def _run(self, tid: int, goal: str) -> None:
        print(f"\n>>> task {tid} from phone: {goal!r}")
        done_reply = ""
        try:
            result = self._factory(self._gate, self._on_step).run(goal)
            final, stopped = "done", result.stopped
            plan = getattr(result, "plan", None)
            done_reply = getattr(plan, "done_reply", "") or ""
        except Exception as e:  # report, don't kill the server
            log.exception("task %d failed", tid)
            final, stopped = "failed", f"error: {e}"
        with self._lock:
            self.state["state"] = final
            self.state["stopped"] = stopped
            self.state["done_reply"] = done_reply
        print(f"<<< task {tid} ended: {stopped}")


def make_handler(server: AgentServer):
    class Handler(BaseHTTPRequestHandler):
        def _json(self, code: int, body: dict) -> None:
            data = json.dumps(body).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if self.path == "/health":
                self._json(200, {"ok": True, "busy": server.busy})
            elif self.path == "/status":
                self._json(200, server.snapshot())
            else:
                self._json(404, {"error": "not found"})

        def do_POST(self):
            if self.path != "/task":
                return self._json(404, {"error": "not found"})
            try:
                n = int(self.headers.get("Content-Length", 0))
                body = json.loads(self.rfile.read(min(n, 4096)) or b"{}")
                goal = str(body.get("goal", "")).strip()
            except (ValueError, json.JSONDecodeError):
                return self._json(400, {"error": "invalid JSON"})
            if not goal or len(goal) > MAX_GOAL_CHARS:
                return self._json(400, {"error": f"goal must be 1-{MAX_GOAL_CHARS} chars"})
            tid = server.submit(goal)
            if tid is None:
                return self._json(409, {"error": "a task is already running"})
            self._json(202, {"id": tid})

        def log_message(self, fmt, *a):  # keep the terminal for the agent
            log.debug("http: " + fmt, *a)

    return Handler


def _keep_reverse(adb, port: int, stop: threading.Event) -> None:
    """(Re)apply `adb reverse` periodically: it is lost when wireless ADB reconnects."""
    while not stop.is_set():
        try:
            adb._run(["reverse", f"tcp:{port}", f"tcp:{port}"])
        except Exception as e:
            log.warning("adb reverse failed: %s", e)
        stop.wait(20)


def main(argv: list[str] | None = None) -> int:
    from .cli import _confirm, add_agent_args, build_loop, connect_device

    ap = argparse.ArgumentParser(prog="executor.server",
                                 description="Accept voice commands from the companion app.")
    ap.add_argument("--port", type=int, default=DEFAULT_PORT)
    add_agent_args(ap)
    args = ap.parse_args(argv)
    logging.basicConfig(level=logging.INFO if args.verbose else logging.WARNING,
                        format="%(levelname)s %(name)s: %(message)s")

    adb = connect_device(args)
    if isinstance(adb, int):
        return adb

    confirm = (lambda _s: True) if args.yes else _confirm
    agent = AgentServer(lambda gate, on_step: build_loop(args, adb, confirm=gate, on_step=on_step),
                        confirm)

    stop = threading.Event()
    threading.Thread(target=_keep_reverse, args=(adb, args.port, stop), daemon=True).start()

    httpd = ThreadingHTTPServer(("127.0.0.1", args.port), make_handler(agent))
    print(f"listening on 127.0.0.1:{args.port} (phone reaches it via adb reverse). "
          "Open the Agent app and speak. Ctrl+C to stop.")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        stop.set()
        httpd.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
