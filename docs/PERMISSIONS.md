# Permissions

WakeNudge asks for as little as an alarm clock can work with. Nothing here is used for anything but the stated purpose.

The only network permission is `INTERNET`, used at most once an hour (when the app is opened) to ask `api.github.com`
whether a newer release exists (on by default, switch it off in About, under Updates). It sends nothing about you or
your alarms and only opens the release page in your browser. No in-app installing, so no `REQUEST_INSTALL_PACKAGES`.

The `verifyOfflineManifest*` Gradle tasks (part of `check` and CI) fail the build if the **merged** manifest declares any
other network permission (`ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`) or any `android.permission.health.*` permission
but `READ_SLEEP`, and `ReleaseReadinessTest` checks the source
manifest (`app/src/main/AndroidManifest.xml`) too.

## Always granted at install (normal permissions)

| Permission | Why |
|---|---|
| `USE_EXACT_ALARM` (Android 13+) | An alarm clock is the core use. Lets `AlarmManager.setAlarmClock` fire on time and cannot be revoked by the user, so a restrictive setting cannot silently break a wake-up alarm |
| `SCHEDULE_EXACT_ALARM` (Android 12L and lower only, `maxSdkVersion=32`) | Same job on releases before `USE_EXACT_ALARM` existed. Android 12 and 12L grant it by default but the user can revoke it in Special app access, which Alarm health detects |
| `RECEIVE_BOOT_COMPLETED` | Re-arm alarms, snoozes, timers and follow-ups after a restart or app update; habit reminders are re-armed by their own receiver (`HabitSystemEventsReceiver`) |
| `WAKE_LOCK` | Keep the CPU awake while an alarm is ringing. Sleep tracking holds one partial wake lock (`WakeNudge:sleep-track`) for the night only on phones without a wake-up accelerometer, so batched movement is not lost while the CPU sleeps |
| `VIBRATE` | Vibration patterns |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | The ring service plays the alarm sound as a foreground service (`foregroundServiceType="mediaPlayback\|systemExempted"`). `systemExempted`, open to exact-alarm apps on Android 14+, is what lets a ring come back right after a restart; `mediaPlayback` is the fallback and what older Android uses. Sleep sounds use `mediaPlayback` too, in a service of their own (`SleepSoundsService`) on the media stream |
| `FOREGROUND_SERVICE_HEALTH` | Sleep tracking keeps reading the accelerometer with the screen off, as a `health` foreground service (`SleepTrackService`, Android 14+). Android 14+ lets it start only once `ACTIVITY_RECOGNITION` is granted (see below) |
| `FOREGROUND_SERVICE_MICROPHONE` | The `microphone` type of the same sleep-tracking service, passed only while "Record snoring" is on and only until an alarm rings |
| `MODIFY_AUDIO_SETTINGS` | Raise the alarm stream to the configured level while ringing, and put it back afterwards; used by the loudness-enhancer effect of Extra Loud mode |
| `NFC` | The NFC mission, and the bedtime tag that starts sleep tracking: writing it and being opened by it (the feature is optional: `required=false`) |

## Special access

| Permission | Why | How it is requested |
|---|---|---|
| `USE_FULL_SCREEN_INTENT` | Show the ring screen over the lock screen. On Android 14+ the system grants it to alarm-clock apps | Shown in onboarding and the Alarm health screen with a shortcut to the system setting if it is ever turned off |
| `SYSTEM_ALERT_WINDOW` ("Display over other apps") | Bring the ring screen back when you leave it while an alarm rings (Home, Recents, another app). Android lets a background service start an activity only with this permission. **Nothing is drawn over other apps**: it only starts WakeNudge's own ring screen, never over the lock screen's Emergency call, a call or a permission dialog | Never asked on its own. Step 1 of Settings, Protection opens the system setting; on Android 13 and later, where a sideloaded app's grant can be blocked, it then walks through App info, the three-dot menu and "Allow restricted settings", and back to the setting. Alarm health also shows it when an alarm is set to come back. Without it the alarm keeps ringing and its notification reappears |
| Device admin (`BIND_DEVICE_ADMIN` on `WakeNudgeAdminReceiver`, `res/xml/device_admin.xml`) | **No policies at all**: no wipe, no lock, no password rules, no camera control. While it is active Android refuses uninstall (`DELETE_FAILED_DEVICE_POLICY_MANAGER`), and App info's Force stop button still looks enabled but does nothing (seen on a Pixel 6 with Android 17), so an alarm cannot be removed half asleep. It does not block power off | Opt-in, step 6 of Settings, Protection, offered only after one finished rehearsal, through Android's own confirmation screen. Turned off in the same screen whenever no alarm rings or is snoozed (the row is always there), or at any time in Settings, Security, Device admin apps. On the test phone `adb shell dpm remove-active-admin` could not remove it |

## Runtime permissions (asked only when needed)

| Permission | Feature | When |
|---|---|---|
| `POST_NOTIFICATIONS` | The ring notification with Snooze and Dismiss, timer and bedtime notifications; the sleep-tracking and sleep-sounds notifications; habit reminders | Onboarding, final step. Also when a habit reminder is saved, and optionally when sleep tracking starts, if not yet granted |
| `CAMERA` | QR/barcode mission, photo mission | First time you set up or run one of those missions |
| `ACTIVITY_RECOGNITION` | Steps mission (hardware step counter); a "Still awake?" check that asks for proof reads the counter's total when it starts and when it is due, to pass on its own after 30 steps. Sleep tracking on Android 14+: Android requires it before a `health` foreground service may start. There it is only used to feel movement in bed, on the phone | First time you set up or run the steps mission. Declining is fine: the steps mission can count with the motion sensor instead, and the check is then answered with a round of Focus Tap. For sleep tracking, when Start is tapped on Android 14+; declined, a dialog explains why and opens App info, and tracking does not start |
| `RECORD_AUDIO` | Sleep tracking's optional "Record snoring" (off by default): the room's sound level and snore detection on the phone, and at most 3 clips of 10 s or less a night, deleted after 7 days. Used only while tracking runs, stopped the moment any ring starts, and not used again that night. Also the sound picker's "Record my own…" (`MicTake`): a take of at most 30 s, only while the recorder is on screen and after a tap on Record, never while anything rings or sleep tracking runs, stopped the moment a ring starts or the app leaves the foreground; no service, no foreground-service type | When Record snoring is switched on, or on the first tap of Record in the sound recorder; declined, the switch stays off with a message (or the recorder says so and offers App settings). Never otherwise |
| `READ_CALENDAR` | Optional: treat all-day events in calendars you pick (for example public holidays) as exception days. Only event start and end are read, never titles or descriptions | When you switch on calendar exceptions in Settings |
| `android.permission.health.READ_SLEEP` | Optional: "Use sleep from Health Connect" (off by default) shows the nights a watch or another app recorded, next to the phone's own. Read-only, sleep only, only while a sleep screen is open, kept in memory only. No write, background, history or other health permission | When you turn the switch on (Report, Sleep or Track my sleep), through Health Connect's own question. Declined, the switch stays off and the row leads to Health Connect's settings, since Android stops asking after two refusals. Taken back later, the row says so and only this phone's own nights are shown |

If you decline a permission, the feature that needs it explains what is missing, and during an alarm a mission that can no
longer be completed offers a longer backup mission (a few short tasks) next to the fix, so it can never block you from
stopping an alarm, and is never skipped for free either.

## Hardware is never required

`uses-feature android:required="false"` is declared for `camera`, `camera.autofocus`, `microphone`, `nfc`,
`sensor.accelerometer`, `sensor.stepcounter` and `touchscreen` (`RECORD_AUDIO` would otherwise imply a microphone is
required), so the app installs on every device, whatever
hardware it lacks. During an alarm, a mission whose hardware is missing is replaced by a short backup mission
(`MissionInfo.isSupported`, `MissionGate`, `FallbackChain`).

The **light sensor** (`Sensor.TYPE_LIGHT`), used only by the Turn on the light mission, is optional hardware too. No
permission implies it and it is not declared as a `uses-feature`, so it is never required. A phone without one sees the
mission greyed out in the picker ("This phone has no light sensor"); an alarm that has it anyway (a restored backup) gets
the backup mission when it rings, and the evening check and the save check report the missing sensor. A light sensor
that stops reporting during a ring hands over to the backup mission after 6 seconds. Reading it needs no permission.

## Not used

No location, contacts, storage/media, phone, SMS, accounts, Bluetooth, `QUERY_ALL_PACKAGES`,
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `AD_ID` (no advertising ID), or
`REQUEST_INSTALL_PACKAGES`. Custom alarm sounds and the sleep-sounds audio file are picked with Android's document
picker, which grants access to the single file you choose. A ring picture is chosen with the system photo picker
(`PickVisualMedia`, images only; on phones without it, the document picker), and the sleep export is written to a file
the user creates with the document picker (`CreateDocument("text/csv")`); neither needs a storage permission.

There are three `<queries>` entries, which only make other apps visible on Android 11+:
- Health Connect itself (`com.google.android.apps.healthdata`), an app of its own before Android 14, to see whether it is
  there. The names of the apps a night came from are shown only when the home-screen entry below already makes them visible;
- the text-to-speech service (`android.intent.action.TTS_SERVICE`), to find the speech engine for spoken announcements;
- apps on the home screen (`android.intent.action.MAIN` with `android.intent.category.LAUNCHER`), for "Open an app when
  I dismiss it": to list the apps to choose from, show the chosen one's name and icon, and open it. Only apps with a
  launcher icon are visible this way, not every installed package, and `QUERY_ALL_PACKAGES` is not declared. The alarm
  stores the package name; opening it uses the app's own launch intent with `FLAG_ACTIVITY_NEW_TASK` from the ring screen
  while it is still in front, which needs no permission.

**Events for automation apps** (off by default) are sent with `sendBroadcast`, which needs no permission. The broadcasts
are implicit and unprotected, so any app on the phone that registers a receiver for them can read them; that is stated
in the switch's text. The actions are `com.riyadm.wakenudge.action.ALARM_RINGING`, `ALARM_SNOOZED`, `ALARM_DISMISSED`,
`ALARM_MISSED`, `WAKE_CHECK_PASSED` and `WAKE_CHECK_FAILED`. They add no receiver and no exported component to the app.

Smart wake, the light mission, the picture and app per alarm, the automation events and the sleep export added **no
permission** to the manifest; the launcher `<queries>` entry is their only manifest change.

Rotating repeats, the recorded alarm sound, sleep debt, Breathe and the nap alarm added **no permission and no
component**. The recorder reuses `RECORD_AUDIO` in the foreground only (above), and the manifest changed only in a
comment. A recorded sound is a file in the app's own `files/recorded_sounds/`, played by the ring engine from a `file://`
URI inside the app's process, so it needs no storage permission and no `FileProvider`. Breathe keeps the screen on with
`View.keepScreenOn` during a session only, which needs no permission and takes no wake lock.

Checks on the microphone: `ReleaseReadinessTest` fails if any service other than sleep tracking gains the
`microphone` type, and `RecordedSoundGuardTest` fails if any code other than sleep tracking's `SoundMonitor` and the
recorder's `MicTake` opens the microphone (constructs an `AudioRecord`), or if anything but the recorder's view model uses
`MicTake`.

The bedtime tag added **no permission** (`NFC` was there already) and one exported activity (below).

## Exported components and who can call them

Only these components are exported; each was reviewed for a hostile or spoofed caller. `ReleaseReadinessTest` fails if the
list changes, so a new exported component forces a conscious review.

| Component | Why exported | Hostile-caller notes |
|---|---|---|
| `MainActivity` (launcher, `SET_ALARM`, `SHOW_ALARMS`, `SET_TIMER`, `SHOW_TIMERS`) | Launcher and the standard clock intents used by voice assistants and other apps | Extras are clamped (hour 0-23, minute 0-59, label 60 characters, timer 1 second to 24 h). `EXTRA_SKIP_UI` creates an alarm with the user's defaults without the editor, as the platform intends. The caller must be foreground to launch it, so the app visibly opens |
| `TilePreferencesAlias` | Android opens it on a long-press of the Quick Settings tile | Only navigates to the alarm list |
| `SystemEventsReceiver` | Boot, app update, clock and time-zone changes | All actions are system-protected broadcasts except the vendor action `QUICKBOOT_POWERON`, which any app can send. It only triggers an idempotent re-registration of alarms |
| Four widget receivers | App-widget updates | `APPWIDGET_UPDATE` is a protected broadcast, so only the system can send it |
| `NextAlarmTileService` | Quick Settings tile | Protected by `android.permission.BIND_QUICK_SETTINGS_TILE`, which only the system holds |
| `ui.sleeptrack.BedtimeTagActivity` | Android's NFC service opens it when a bedtime tag (an NDEF record of type `<application id>:sleep`) is touched | Any app can send the same intent, so it trusts nothing in it: it compares the record's 128-bit random token with this phone's and hands over a yes or no in memory, never in an intent. Without the right token all it does is open Track my sleep with a message. It shows nothing itself, does nothing while an alarm is on, and can never stop a night. The token is not logged and is in no backup. Whoever can hold the tag against a phone can read and copy it, like a key |
| `engine.protection.WakeNudgeAdminReceiver` | Device admin, which the system binds | Protected by `android.permission.BIND_DEVICE_ADMIN`, which only the system holds. It declares no policies and its only code returns the warning shown when it is switched off |
| `ui.sleeptrack.HealthRationaleActivity` (`androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE`) | Health Connect opens it to show why the app reads sleep, and does not ask for the permission without it | Shows fixed text and a Close button. It reads nothing from the intent and no health data |
| `HealthPermissionUsageAlias` (`VIEW_PERMISSION_USAGE`, Android 14+) | The same page, opened by Android itself | Protected by `android.permission.START_VIEW_PERMISSION_USAGE`, which only the system holds |

Everything else of the app's own (`RingActivity`, `SafeRingActivity`, `WakeCheckActivity`, `WorldClockConfigActivity`, `RingService`, `AlarmReceiver`,
`ActionReceiver`, and for the features apart from the alarm `SleepTrackService`, `SleepCleanupReceiver`,
`SleepClipProvider`, `SleepSoundsService`, `HabitNotificationActivity`, `HabitReminderReceiver` and
`HabitSystemEventsReceiver`) is not exported. All `PendingIntent`s are created with `FLAG_IMMUTABLE`. The app's one content
provider, `SleepClipProvider` (a `FileProvider`), is not exported: it shares a single snore clip the user chose to share,
from a cache copy, with read access granted to the chosen app only. The app defines no custom permission of its own
(AndroidX adds one signature-level permission for non-exported dynamic receivers). Its two runtime receivers, one following the NFC adapter switching on and off during the NFC mission and on Track my sleep, and one
following the screen going off while an alarm rings, are registered with `RECEIVER_NOT_EXPORTED`.

Libraries add five more exported components. The Health Connect client's `HealthDataSdkService` has no permission; its code
checks the caller and refuses every app but Health Connect itself (`com.google.android.apps.healthdata`), which uses it before
Android 14 to pass this app its permission token; it hands out no health data. The other four are each protected by a permission
that only the system can hold, which is the documented pattern: Glance's `GlanceRemoteViewsService` (`BIND_REMOTEVIEWS`), WorkManager's `SystemJobService`
(`BIND_JOB_SERVICE`), and `DiagnosticsReceiver` and `ProfileInstallReceiver` (`DUMP`). They are visible in the merged
manifest and are not ours to remove.

## Backup and device transfer

`allowBackup="false"` plus explicit exclude rules for every storage domain in both `data_extraction_rules.xml` (Android
12+, cloud backup **and** device-to-device transfer) and `backup_rules.xml` (Android 6-11). Alarms live in
device-protected storage and a raw copy would show alarms that Android has not been told to ring, would carry the
"onboarding done" flag without the permissions, and would carry a camera fingerprint that belongs to the old phone.
The in-app backup file (validated, then re-armed on restore) is the supported way to move to a new phone. It carries
alarms, settings and habits (`habits.db`), never sleep nights and clips (`sleep.db` and `noBackupFilesDir/sleep_clips/`),
the nights read from Health Connect (which are never stored at all) or the last sleep-sounds mix (`sleep_sounds.db`), and
never a recorded alarm sound (`files/recorded_sounds/`): an alarm
carries only the recording's URI, which works only on the phone that made it; elsewhere the ring falls back to the
built-in tone. Ring pictures (`files/ring_backgrounds/`) are not in it either: an
alarm carries only the picture's file name and the package name of the app it opens, each dropped on restore when it is
not well formed (`RingBackgrounds.isValidName`, `AppPackages.isValid`), so a hostile file cannot point outside that
folder. The automation setting is not in the backup, so a restore cannot switch it on.

## Related behaviour worth knowing

- Sleep tracking's foreground-service types by Android version: 14 and later, `health`, plus `microphone` while Record
  snoring is on; 11 to 13, `microphone` while recording, else none; 8 to 10, none. It starts only from the user's tap
  with the app in front; refused, it tries again without the microphone, then tells the user instead of crashing.
  `ReleaseReadinessTest` fails if any other service gains the `microphone` or `health` type, or if this one is exported or
  Direct Boot aware.
- `ACTIVITY_RECOGNITION` is the prerequisite chosen for the `health` type. Declaring `HIGH_SAMPLING_RATE_SENSORS`
  (granted at install) would avoid the prompt, but would claim a sampling rate the app does not use.
- When a ring starts, sleep tracking drops the `microphone` type and stops recording at once, and sleep sounds stop and
  give up audio focus. Neither touches the alarm stream, the ring service or its lock.

- The Emergency button on the ring screen opens the phone app with `ACTION_DIAL` (no number, no permission), or on a locked
  phone the unlock screen and its Emergency call button. Whether a call is going on is read from the audio mode
  (`AudioManager.getMode`), which needs no phone permission.
- Android 17 added hardening around background audio: an app in the background must run a foreground service and also
  hold the exact-alarm permission while using `USAGE_ALARM` audio. WakeNudge does all three. On the test Pixel 6
  running Android 17 the system logs `AudioHardening ... would be ignored/muted ... level: full` when a ring starts, yet
  the volume changes and the alarm plays (`USAGE_ALARM` with `mutedState:none`; the `USE_EXACT_ALARM` alarm-clock
  exemption applies). Platform behaviour could
  tighten in a later update; Alarm health is the place that would surface it.
- "Flash the torch if I ignore it" uses `CameraManager.setTorchMode`, which needs no permission and does not open the
  camera.
- Power off and restart are not blocked by any permission WakeNudge holds, and no accessibility service is used. A ring
  cut short by a restart rings again when the phone starts, through `RECEIVE_BOOT_COMPLETED` and the alarm trigger.
- Battery optimisation exemption is **not** requested automatically and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is not
  declared. A shortcut to the system battery settings page is offered on the Alarm health screen.
