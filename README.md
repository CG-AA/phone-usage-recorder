# Phone Usage Recorder

An Android app that saves which app was on screen, and when the phone was picked up, into one CSV file per day. The files are meant to be uploaded by hand to an assistant (Claude Duet) and compared with a hand-written time log.

Android already keeps a log of every app switch, screen-on and unlock, but only for about a week. This app wakes about every 12 hours, copies that log, and writes the day files. It has no background service, shows no notification, and has no network permission. Between runs it is not running.

## Install

1. Copy `app/build/outputs/apk/release/app-release.apk` to the phone and open it, or run `adb install -r app/build/outputs/apk/release/app-release.apk`. Android asks once to allow installing from this source.
2. Open **Usage Recorder**. Tap **Open usage-access settings** and turn the switch on for Usage Recorder. Go back to the app.
   If Android shows **App was denied access**: this is Android's "restricted settings" rule for apps installed from a file instead of an app store. Close the message, open Settings > Apps > Usage Recorder, tap the three-dot menu at the top right, tap **Allow restricted settings**, and confirm with your PIN or fingerprint. Then turn the usage-access switch on again. (An install with `adb install` does not get this block.)
3. Tap **Stop Android from pausing this app** and turn off **Pause app activity if unused**. Without this, Android stops the recorder if the app is not opened for a few months.

The first run saves every day Android still has (about a week back). After that nothing else is needed.

## Where the data is

`Documents/PhoneUsage/phone-usage-YYYY-MM-DD.csv` on the phone, one file per day. Each run rewrites today and the three days before it; older files are final.

To upload: use the attach button of the assistant's app and pick files from that folder. Or use **Export today**, **Export yesterday** or **Export last 7 days** in Usage Recorder; the last one puts 7 days into one file. Each export asks where the file goes:

- **Save to Downloads** puts it in the phone's Downloads folder, where any app's attach button finds it. A later save of the same name replaces the earlier one.
- **Send to an app** opens the Android share sheet.

**Export raw log, last 7 days** gives the unprocessed event log (`time,type,type_name,package,class`), for finding out why a day file looks wrong.

A day with no phone use still gets a file with only the header line. **A missing day file means the recorder did not run** (see "If files stop appearing").

## File format

```
start,end,seconds,kind,app,package,unlocked
2026-12-15T09:51:58+08:00,2026-12-15T09:58:10+08:00,372,screen,,,yes
2026-12-15T09:52:03+08:00,2026-12-15T09:55:41+08:00,218,app,Chrome,com.android.chrome,
```

| Column | Meaning |
|---|---|
| `start`, `end` | Local time with UTC offset (ISO 8601). |
| `seconds` | `end` minus `start`, rounded. |
| `kind` | `screen` or `app`. |
| `app`, `package` | For `app` rows: the app's name and its Android package id. The name falls back to the package id for apps with no launcher icon. |
| `unlocked` | For `screen` rows: `yes` if the phone was unlocked during this screen-on period, `no` if only the lock screen was seen. |

Rules:

- A `screen` row is one screen-on period: one pickup. Pickups per day = number of `screen` rows.
- An `app` row is one stretch with that app in front. Moving between screens of the same app (a gap of 2 seconds or less) is one row. App rows shorter than 1 second are left out.
- The home screen (launcher) and system screens appear as normal `app` rows.
- A row that would cross midnight is cut in two. A row that starts at exactly `00:00:00` is the rest of a row from the day before, not a new pickup.
- In split-screen, both apps have rows that overlap in time.
- When an app crashes or is killed while in front, its row ends at that moment.
- A screen-on that Android logs within 1.5 seconds of a screen-off, in which nothing is unlocked or opened, is left out. On a Pixel this follows about one screen-off in five and is not a pickup.
- If the log says the screen is on, the phone is locked, nothing is in front, and nothing happens for 2 minutes, the screen row is ended 10 seconds after its last event. Android sometimes fails to log the screen-off for the night; the next sign of use then starts a new screen row.
- If the phone's clock is corrected by more than 2 seconds, Android re-dates its own log by the same amount. The recorder follows Android, so times in the files of the last few days can move by that amount on the next run.
- Rows are sorted by `start`.

## What it cannot show

- What was done inside an app (which website, which chat).
- Audio with the screen off (music, podcasts). Only on-screen use is recorded.
- Apps in a work profile.
- Anything older than what Android still had at the first run, or from a gap longer than about a week in which the recorder did not run.

## If files stop appearing

Open the app and read the Status block.

- **Usage access: NOT GRANTED** — turn it on again with the button.
- **Next automatic run: not scheduled** — the app was force-stopped in Settings; opening it puts the schedule back.
- **Pausing when unused: ON** — turn it off with the button.

Opening the app always does a run, which fills in everything Android still has.

## Build

Needs a JDK (17 or newer; built with 25) and the Android SDK (platform 37.0, build-tools 37.0.0). The SDK path goes in `local.properties` as `sdk.dir=...`.

```
./gradlew testDebugUnitTest     # unit tests for the session logic and the CSV writer
./gradlew assembleRelease       # app/build/outputs/apk/release/app-release.apk
./gradlew connectedDebugAndroidTest   # export tests on a connected phone or emulator (grant usage access first)
```

### Testing on an emulator

The session rules were checked against events recorded on an Android 17 emulator (`system-images;android-37.0;google_apis;x86_64`). Useful commands:

```
adb shell appops set com.lamb.phoneusage GET_USAGE_STATS allow          # grant usage access without the Settings screen
adb shell am start -n com.lamb.phoneusage/.MainActivity                 # opening the app does a run
adb shell cat /sdcard/Documents/PhoneUsage/phone-usage-YYYY-MM-DD.csv
adb exec-out run-as com.lamb.phoneusage cat files/raw/events-YYYY-MM-DD.csv.gz | gunzip    # debug build only
adb shell cmd jobscheduler run -f -n androidx.work.systemjobscheduler com.lamb.phoneusage <job id>
```

The last command starts the scheduled job, but WorkManager refuses to work before the 12 hours are over; on an emulator, move the clock forward first. Note that `adb shell am force-stop` cancels the schedule, the same as "Force stop" in Settings.

### Signing key

To try a rule change on real data, export the raw log from the phone and run `PHONE_USAGE_RAW=/path/raw.csv ./gradlew testDebugUnitTest --tests '*RawReplayTest*'`; it writes `/path/raw.csv.replayed.csv` in the day-file format. After changing the rules, raise `RULES_VERSION` in `Harvester.kt` so that the next run rebuilds every day file.

`signing/` holds the signing key and its password and is not in git. **Keep a copy of it.** An update installs over the old version, and keeps its data, only if it is signed with the same key. Without the key the app must be uninstalled first; the CSV files in Documents stay, but the app's private raw copy is deleted, and Android will then write the newest days again under names ending in ` (1)`.

## How it works

| File | Job |
|---|---|
| `core/Sessionizer.kt` | Turns the event log into screen periods and app sessions. Pure Kotlin, unit-tested. |
| `core/DayCsv.kt` | Writes the CSV text. |
| `core/RawMerge.kt` | Decides how a new read of Android's log updates the raw copy (replace a day Android still holds in full; join when Android's log is poorer). |
| `Harvester.kt` | One run: read `UsageStatsManager.queryEvents`, add to the raw copy, rewrite the day files. |
| `RawStore.kt` | Raw copy of every event, `files/raw/events-YYYY-MM-DD.csv.gz` in the app's private storage (`timestamp_ms,event_type,package,class`). Day files can be rebuilt from it. |
| `ExportStore.kt` | Writes into `Documents/PhoneUsage` through MediaStore (no storage permission needed). Remembers the files it made, so a ` (1)` copy after a reinstall is made once and then reused. |
| `HarvestWorker.kt` | The 12-hour WorkManager schedule. Android picks the exact time and may delay a run while the phone is idle. |
| `MainActivity.kt` | The status screen and the export buttons. |

## License

MIT. See `LICENSE`.
