# Agent instructions

See [README.md](README.md) for features, target devices, technical constraints and build commands.

## Testing on a device

After a change that affects the app's behaviour or UI, run the unit tests, then check it in the running app. You may install and test directly on a connected device without asking.

1. Run `adb devices -l` and pick the target:
   - A physical device in state `device`: use it
   - None, or it is `unauthorized` or `offline`: fall back to the emulator. Use a running one, or start one:
     - `<sdk.dir>/emulator/emulator -list-avds` (`sdk.dir` is in `local.properties`)
     - `<sdk.dir>/emulator/emulator -avd <name>` in the background, then wait until `adb -s <serial> shell getprop sys.boot_completed` prints `1`
   - Neither is available: say that the change was not tested on a device
2. Always pass `-s <serial>`: a tablet and an emulator are often attached together.
3. Build, install and start:
   - `./gradlew assembleDebug`
   - `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`
   - `adb -s <serial> shell am start -n dev.tabletdashboard/.MainActivity`
4. Check the result:
   - Screenshot: `adb -s <serial> exec-out screencap -p > <file outside the repo>.png`
   - Logs: `adb -s <serial> logcat -d -s Dashboard AndroidRuntime`
   - Admin panel on the emulator: `adb -s <serial> forward tcp:8080 tcp:8080`, then `http://localhost:8080`

Report which device and Android version you tested on. The emulator may run a much newer Android than the tablets (API 22 and 24), so a pass there does not prove that old-OS code works (certificates, `Compat.kt`).

### Keep the tablet as you found it

The tablet is in daily use and holds the real settings (STM API key, PIN, stops).

- Do not uninstall the app or clear its data. If `install -r` fails, ask first.
- Do not change the app's settings or the PIN, reboot the tablet, or change system settings, unless asked. If a test needs that, use the emulator.
- Undo temporary changes, such as `adb forward`, and leave the dashboard open.
