# Agent companion app (voice input)

Minimal Android app: speak a command on the phone, the PC agent runs it.
First piece of the Phase 1 app (D18, D23). Plain Kotlin, no third-party libs.

```
phone: mic -> SpeechRecognizer (on-device if available) -> editable text -> Send
        -> http://127.0.0.1:8765  ==adb reverse==>  PC: executor.server -> AgentLoop
```

## Run

1. Phone connected over ADB (USB or wireless, see `executor/README.md`).
2. Start the bridge on the PC:
   ```powershell
   .venv\Scripts\python.exe -m executor.server
   ```
   It sets up `adb reverse tcp:8765 tcp:8765` itself and re-applies it every 20s
   (reverse is lost when wireless ADB reconnects).
3. Open **Agent** on the phone, tap **Speak**, check the text, tap **Send**.

## Build

Needs JDK 17+ and the Android SDK (platform 34, build-tools 34). `local.properties`
points at the SDK (gitignored).

```powershell
cd android; .\gradlew.bat assembleDebug
```

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## Design notes

- **Speech runs on the phone.** Android 13+ with an on-device recogniser uses
  `createOnDeviceSpeechRecognizer`; otherwise the system recogniser with
  `EXTRA_PREFER_OFFLINE`. Which one is used is shown in the app. Without an offline
  language pack the system recogniser may send audio to Google.
- **Nothing runs until you tap Send.** The transcript is editable, so a misheard
  command is fixed before it reaches the agent.
- **The app cannot approve sensitive steps.** It shows "approve or deny on the
  PC"; the gate stays on the PC terminal (D15). If the server has no terminal
  (e.g. started in the background), stdin is closed and sensitive steps are denied.
- **No network exposure.** The server binds `127.0.0.1`; the phone reaches it only
  through `adb reverse`. Cleartext HTTP is permitted for localhost only
  (`network_security_config.xml`).
