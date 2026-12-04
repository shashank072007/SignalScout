# SignalScout

SignalScout helps you find nearby places with promising historical mobile connectivity. It stores regional data in Room before you lose internet access. The bundled DSCE campus simulation includes labelled synthetic observations and a small offline road graph.

- [Project status, architecture & verification](PROJECT_STATUS.md)
- [Demo and phone test checklist](docs/demo.md)
- [Architecture, database setup and limitations](docs/development.md)
- [API reference](docs/api.md)

## Backend on Windows

From the repository root in PowerShell:

```powershell
Set-Location D:\Projects\SignalScout\backend
python -m venv .venv  # First-time setup only
.\.venv\Scripts\python.exe -m pip install --only-binary=:all: -r requirements.txt
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m app.database.session
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

In a second terminal, run `Invoke-RestMethod http://127.0.0.1:8000/health`. Expect `status: ok`. FastAPI serves the interactive API reference at `http://127.0.0.1:8000/docs`.

The backend creates its tables at startup in `backend/signalscout.db` by default. For PostgreSQL, see the [development notes](docs/development.md).

## Android on Windows

Use the project-local JDK 17 and SDK, or adjust the paths to an existing installation. For a fresh SDK, review the terms and obtain the Windows command-line tools from the [Android Studio downloads page](https://developer.android.com/studio#command-tools). Extract the bundle so `.local-tools/android-sdk/cmdline-tools/latest/bin/sdkmanager.bat` exists. SDK license acceptance and package installation are first-time setup.

From PowerShell:

```powershell
Set-Location D:\Projects\SignalScout
$root = (Get-Location).Path
$env:JAVA_HOME = (Get-ChildItem "$root\.local-tools" -Directory -Filter 'jdk-17*' | Select-Object -First 1).FullName
$env:ANDROID_HOME = "$root\.local-tools\android-sdk"
$env:GRADLE_USER_HOME = "$root\.local-tools\gradle-home"
$sdkManager = "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat"
& $sdkManager "--sdk_root=$env:ANDROID_HOME" --licenses
& $sdkManager "--sdk_root=$env:ANDROID_HOME" "platforms;android-36" "build-tools;35.0.0" "platform-tools"

Set-Location "$root\android"
.\gradlew.bat assembleDebug
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
& $adb devices -l
& $adb install -r .\app\build\outputs\apk\debug\app-debug.apk
& $adb reverse tcp:8000 tcp:8000
& $adb shell am start -n com.signalscout/.MainActivity
```

Use a single running emulator or connect a phone with USB debugging enabled and approve the on-device authorization prompt. Android Studio users can open the `android` directory and use SDK Manager and Device Manager. The app uses `http://localhost:8000/` through the ADB reverse tunnel. To use a remote backend, enter its HTTPS base URL in Settings.
