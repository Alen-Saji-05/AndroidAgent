"""Wireless ADB: connect, reconnect-on-offline, screencap path. subprocess is stubbed."""

import subprocess
from types import SimpleNamespace

from executor.adb import SubprocessADB


def _proc(rc=0, out=b"", err=b""):
    return SimpleNamespace(returncode=rc, stdout=out, stderr=err)


def _adb(monkeypatch, responder, serial="192.168.1.5:5555"):
    calls = []

    def fake_run(cmd, **kw):
        calls.append(cmd[1:])
        return responder(cmd[1:])

    monkeypatch.setattr(subprocess, "run", fake_run)
    return SubprocessADB(serial=serial, adb_path="adb"), calls


def test_connect_success(monkeypatch):
    adb, calls = _adb(monkeypatch, lambda a: _proc(out=b"connected to 192.168.1.5:5555"))
    assert adb.connect() is True
    assert calls == [["connect", "192.168.1.5:5555"]]


def test_connect_failure(monkeypatch):
    adb, _ = _adb(monkeypatch, lambda a: _proc(out=b"failed to connect to 192.168.1.5:5555"))
    assert adb.connect() is False


def test_connect_noop_for_usb(monkeypatch):
    adb, calls = _adb(monkeypatch, lambda a: _proc(), serial="R58M123")
    assert adb.connect() is False and calls == []


def test_devices_lists_only_ready(monkeypatch):
    listing = b"List of devices attached\n192.168.1.5:5555\tdevice\nR58M\toffline\n"
    adb, calls = _adb(monkeypatch, lambda a: _proc(out=listing))
    assert adb.devices() == ["192.168.1.5:5555"]
    assert calls == [["devices"]]


def test_offline_reconnects_and_retries(monkeypatch):
    state = {"n": 0}

    def responder(a):
        if a[0] == "connect":
            return _proc(out=b"connected to 192.168.1.5:5555")
        state["n"] += 1
        if state["n"] == 1:
            return _proc(rc=1, err=b"error: device offline")
        return _proc(out=b"ok")

    adb, calls = _adb(monkeypatch, responder)
    assert adb.shell("echo") == "ok"
    assert ["connect", "192.168.1.5:5555"] in calls


def test_wireless_screencap_skips_exec_out(monkeypatch, tmp_path):
    png = b"\x89PNG\r\n\x1a\nxx"

    def responder(a):
        if "pull" in a:
            open(a[-1], "wb").write(png)
        return _proc()

    adb, calls = _adb(monkeypatch, responder)
    assert adb.screencap() == png
    assert not any("exec-out" in c for c in calls)
