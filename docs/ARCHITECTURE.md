# Architecture

WakeNudge is a single-module Android app written in Kotlin with Jetpack Compose, using MVVM with a small domain layer.
Hilt wires it together, Room stores alarms and history, DataStore stores settings, and coroutines/Flow connect them.

```
ui (Compose, ViewModels)  ─▶  domain (models, policies, use cases)  ◀─  data (Room, DataStore, backup)
            │                          ▲
            └────────────▶  engine (scheduler, ring, audio, wake-check, timers, recovery)
```

The domain layer is plain Kotlin. The scheduling maths, snooze policy, sleep planner and edit-lock policy have no
Android dependencies and are tested on the JVM.

## One rule: every trigger is identified by (kind, id, index)

All OS alarms go through `PendingAlarms`. A trigger is a `PendingIntent` whose data URI encodes
`kind` (`ALARM`, `SNOOZE`, `BACKUP`, `SUNRISE`, `UPCOMING`, `WAKE_CHECK_PROMPT`, `WAKE_CHECK_DEADLINE`, `TIMER`,
`BEDTIME`, `WATCHDOG`, `RING_RETRY`, `BATTERY_CHECK`, `RING_SENTINEL`, `SMART_WAKE`), the owner `id` and an `index` (for example, which backup ring). Two triggers can therefore
never overwrite each other by accident, and any of them can be found and cancelled later. A new kind is added after the
ones before it, so nothing already stored changes meaning (`DurableRingTest` pins the order).

- Wake-up alarms, snoozes, backup rings, the "still awake?" deadline and smart wake's early ring use
  `AlarmManager.setAlarmClock`: exempt from Doze, shown by the system as the next alarm, and allowed to start the ring UI.
- Timers, bedtime, lead-in notices and similar use `setExactAndAllowWhileIdle`.
- A 6-hour inexact **watchdog** re-validates everything. It is armed by `rescheduleAll` and by the first saved alarm.
- `PendingAlarms` wraps every OS call: `SecurityException`, `IllegalStateException` (the OS limit of 500 alarms per app)
  and others become a `false` return plus `lastFailure`, never a crash. If `setAlarmClock` itself is refused, an exact and
  then an inexact wake-up is tried instead (`lastFallback`): a slightly imprecise alarm beats none.
- `RING_RETRY` rings an alarm again that was cut off (see "When things go wrong"). Its index carries the ring kind and the
  attempt number (`RingRetry`), so a retry of a retry cannot loop for ever.
- `RING_SENTINEL` is pushed 30 seconds ahead while a ring that keeps coming back is on (see "A ring outlives its process").
- `BATTERY_CHECK` is the evening check before the next alarm (index 0) and a silent re-arm 30 minutes before it (index 1);
  see "Tonight check and ring ledger".
- `SMART_WAKE` is smart wake asking for an alarm's ring before its time: an alarm-clock trigger set for "now" that
  carries the alarm's own time as its payload. The alarm's own `ALARM` trigger is left registered (see "Smart wake"
  below). `PendingAlarms.sendNow`, which used to deliver the alarm's own `PendingIntent` from the app, is gone.

## Scheduling

`NextTriggerCalculator` is a pure function from an alarm, "now" and a context (vacation, skip, exceptions) to the next
instant. It works in local date-time and converts at the end, so daylight-saving changes behave: a time that falls in a
spring-forward gap is moved forward by the length of the gap, and a time that occurs twice in a fall-back overlap rings
at its first occurrence only.

`AlarmSchedulerImpl.rescheduleAll(reason)` is the one place that rebuilds the world (boot, update, time-zone change,
exact-alarm permission change, restore, watchdog, tile). It is:

- **Fault-isolated**: each alarm is planned in its own `try/catch`, so one corrupt row (say, hour 99) cannot stop the others.
- **Safety-first**: arming the alarms comes first and depends on as little as possible. Settings, vacation, the stale-skip
  cleanup, follow-up restoration, timers, bedtime and the watchdog each run in their own guarded step, so a full disk or an
  unreadable settings file can never stop alarms from being armed. If the OS refuses or runs out of room the user gets an
  "An alarm may not ring" notification and an Alarm Health entry (`RuntimeState.lastSchedulingProblem`).
- **Budgeted**: alarms are sorted soonest-first and at most 440 are armed. Lead-in and heads-up triggers are a bonus for
  alarms in the next 36 hours, within a total budget of 470, leaving headroom below the OS limit for snoozes, backups,
  timers and the watchdog.
- **Idempotent**: running it twice is the same as running it once.

**An occurrence that already rang is passed over.** The calculator only knows the clock, so after smart wake rang 07:00
at 06:35 it would name 07:00 again until 07:00 came. `rescheduleAll`, `schedule`, `nextAlarm` and `nextTriggerOf` go
through `AlarmSchedulerImpl.nextRing`, which asks the calculator and then, for a repeating alarm only, looks the time up
in the history (`findOccurrence`). If its trigger would be turned away as a duplicate anyway (the occurrence is closed,
on screen, or snoozed: the same test as `RingController.onAlarmFired`), the next occurrence after it is taken, so the
widgets, the tile and the system's next-alarm icon show the following ring and no sunrise glow or heads-up is armed for
one that will not happen. It never takes a ring away: a ring that was cut off and is not on keeps its time armed, a
one-time alarm is left alone (one that is on was switched on again and is meant to ring), and an unreadable history
leaves the time standing. The alarm list's cards work out their own next time from the calculator
(`ui/alarms/AlarmsViewModel`), so a card can still show today's time until it has passed.

### Repeat patterns: every N weeks, days on and days off

A repeating alarm has four more fields: `repeatEveryWeeks` (1), `cycleOnDays` (0), `cycleOffDays` (0) and
`repeatAnchorEpochDay` (null), whose defaults mean "every week". `RepeatRule` (`domain/scheduling/`, pure) reads them once
with `RepeatRule.of(alarm)` as `Weekly`, `EveryWeeks(weeks, anchor)` or `Cycle(on, off, anchor)`, and `allows(pattern,
date)` says whether the pattern lets a day ring. Every N weeks counts 7-day blocks from the start date, so the "week
starts on" setting has no effect; days on, days off counts `on + off`-day cycles from the first day on; before the start
date nothing rings. `NextTriggerCalculator` reads the pattern once per call and skips a day the pattern does not allow,
right after the weekday check; skip next, exception days, holidays and vacation still apply on top, and do not shift a
rota. Everything that asks when an alarm rings next (the scheduler, skip-next, `suppressionOfNaturalNext`, the widgets,
the tile, `rescheduleAll`) goes through the calculator, so it follows the pattern with no code of its own. A days-on,
days-off alarm keeps `repeatDaysMask = EVERY_DAY_MASK`, so it is an ordinary repeating alarm everywhere else.

**Invalid data rings weekly.** A missing start date, one outside 1970 to 2200, a week count outside 2 to 4, a cycle
outside 1 to 14 or only half set (on without off) all read as `Weekly` in `RepeatRule.of`. A corrupt or half-written row
then rings more often, never less, which is the safe way round for an alarm clock; inventing a narrower schedule (say,
turning "every 9 weeks" into "every 4") would ring on days nobody chose. A complete cycle wins over a stray week count, and
a one-time alarm ignores every pattern field. The calculator, the summaries (`Formatters.repeatSummary`,
`RepeatSummary`, `SurfaceText.repeat`), `MissionRotation`, `BackupSanitizer` and `AlarmActions.save` (which stores
`RepeatRule.normalized`) all use that one reading, so they cannot disagree. In a backup, anything but a complete,
in-range pattern restores as every week and is reported through the existing "adjusted value" warning; an older file has
none of the fields and restores as every week. A new pattern or start date counts as a schedule change for skip-next and
the edit lock, like new days.

`MissionRotation` counts an alarm's turns in the pattern's own rings from the start date (`RepeatRule.ringIndex`), so
rotating missions change ring by ring; counted by weekday, a Monday alarm every 2 weeks would always land on the same one
of two missions. Weekly alarms count exactly as before. The start date can be a year back or a year ahead, which keeps
the first ring inside the calculator's 400-day horizon even for every 4 weeks or 14 on, 14 off. The editor's Pattern row
(`ui/edit/RepeatPatternRows.kt`) appears only for a repeating alarm and shows "Next rings", the next five from
`upcoming()` with vacation, exception days and skip applied, for any pattern other than every week.

## Ringing

`RingController` is a mutex-guarded state machine. `RingSessionStore` is a `StateFlow<RingSession?>` that both the
`RingService` (foreground, `systemExempted` on Android 14+ with `mediaPlayback` as the fallback and below that) and the
UI observe.

- **Collisions**: if two alarms fire together, or an alarm and a timer, an alarm outranks a timer (the timer returns to
  idle) and otherwise the newcomer is queued and rung after the first is handled. Sunrise sessions are replaced.
- **Duplicates**: the same occurrence delivered twice (the OS can replay a broadcast) is ignored if it is already
  handled, on screen or snoozed, so a repeating alarm never rings twice for one occurrence. A one-time alarm is the
  exception once its ring is over: it switches itself off as it fires, so one that is on when its trigger arrives for a
  time it already rang at was switched on again by the user (after the clock was set back, or after smart wake rang it
  early) and rings, as a ring of its own. While that first ring is still on or snoozed a replay is ignored as before.
- **Outcomes** are written to history (`RINGING`, `DISMISSED`, `SNOOZED`, `MISSED`, …) with the follow-ups they own.
- **Commands**: everything that can end or quiet a ring (snooze, dismiss, hold stop, way out, timeout, key silence, mission
  mute, emergency pause) asks one pure function, `RingPolicy.decide(session, command, proof)`. Only the ring screen has
  proof to offer (a gesture, a hold, finished missions); a notification action, a key or a stale button has none, and
  `RingTarget` carries the event id so a button from an earlier ring of the same alarm matches nothing. `RingController`
  counts missions itself, one step at a time, and that count is what "missions complete" is checked against and what
  history records. "Missions complete" is refused (`DenyReason.NoMissions`) for a dismissal of a ring that has no
  missions and for a snooze of one with no snooze missions: missions that do not exist cannot have been done. Slide,
  hold, notification and key work as before. Safe mode (below) is the one remaining shortcut.
- **Ring timeout**: an ignored ring ends after `ringTimeoutMinutes`. 0 is "Never": only a dismissal, a snooze or an
  way out ends it (a backup firing just upgrades it). Timers and the test alarm carry their own fixed timeouts. Two
  things stop the count. A ring that a call keeps quiet has not been heard: the service tells the controller every
  second (`RingController.noteCallQuiet`), and while it is quiet the ring neither times out nor counts as ignored (no
  escalation); when the call ends `lastInteractionAt` is set to now, so the whole timeout is still ahead, as after an
  Emergency pause. This holds for timers too. And a ring that began before the alarm's own time (smart wake, up to
  `SmartWake.MAX_WINDOW_MINUTES` plus a minute of slack) cannot time out before that time: nothing before it counts
  (`ignoredFor`), and its backups are counted from the alarm's own time, not from the early moment. A time further ahead
  than that is a changed clock, and such a ring is judged by the last touch alone.
- **One write a second**: a touch or a sign of mission progress stamps `lastInteractionAt`. While nothing else would
  change, that is written at most once a second (`calmed`), also for a ring that stays escalated (a backup ring, one
  back from a restart), which used to be written on every accelerometer sample of a Shake or Squats mission. A touch
  that calms an escalated ring is still written at once.
- **The way out** (`RingPolicy.wayOut`) exists only for an alarm with a mission and is worked out from its settings: a
  10-second hold (`emergencyStopEnabled`), or a chain of `wayOutCount` tasks that opens `wayOutDelayMinutes` after the ring
  first started, counted on the wall clock so a restart does not reset it. The controller counts the chain one task at a
  time (`noteWayOutStep`, saved in `DurableRingRecord.wayOutProgress`) and `WayOutDone` needs the full count. Both are
  recorded as an emergency stop. `wayOutRemoved` (the owner's explicit choice) leaves neither; Emergency, the backup
  mission and the restart cap stay.
- **Emergency** (`pauseForEmergency`) never ends a ring: it pauses it for 3 minutes so a call can be made (the ring screen
  then opens the phone app, or on a locked phone the unlock screen with its Emergency call button). The first two pauses of
  a ring also silence it; later ones only keep the alarm out of the way. `CallWatcher` reads `AudioManager.getMode` (and its
  change listener on Android 12+), with no phone permission: a phone call, or one ringing in, keeps the ring quiet for as
  long as it lasts; a call in an app at most 10 minutes for one occurrence of an alarm (`CallPause`). That budget is
  keyed by the history row (`CallPause.keyOf`), so the first ring, its backups, a snooze coming back and a ring back from
  a restart share it; a ring with no row (a timer, the test alarm, a ring whose history could not be written) has its
  own. Every pause is counted in the history.
- **Silence is one rule** (`RingSilence`, `engine/RingVoice.kt`): `paused` (an Emergency pause that silences, or a call)
  stops the sound and the vibration; `silenced` adds a mute in a mission and a volume key set to silence, which stop the
  sound only. The tone, the vibration and the voice all ask it. Text-to-speech plays at the alarm stream's volume whatever
  the player is doing, so the announcement loop (`AnnouncementLoop`) skips its turn while the ring is silenced, without
  saving it up, and what is being said is cut off when the ring goes quiet: `VoiceAnnouncer` cannot stop one utterance,
  so the service shuts it down and makes a new one for the first word after.

### Coming back to the ring screen

`RingService` looks four times a second (and on `SCREEN_OFF`) and asks `ResurfacePolicy`, which is pure and tested on a
fake clock. "In front" (`RingSessionStore.isUiInFront`, decided by the pure `RingScreenFront`) is the ring screen resumed,
the top resumed activity, not in multi-window and not behind the Overview. Resumed alone is not enough: on a Pixel with
gesture navigation the Overview opened over the ring screen leaves it resumed and on top as far as the app is told (the
live tile), and only its window loses input to the launcher. The system announces the Overview
(`ACTION_CLOSE_SYSTEM_DIALOGS` with reason `recentapps`, for the Recents key and the swipe-up gesture alike), so a window
that loses input around that announcement is behind the Overview. Input lost without it (the shade, the power menu with its
Emergency button, the ring screen's own dialogs) still counts as in front, so the screen is never pulled back over them.
`RingActivity` and `SafeRingActivity` report their lifecycle and focus, the service the announcement; the screen that
resumed last owns the state. `RingActivity` is also `resizeableActivity="false"`, so on a phone it cannot share the screen.
A ring screen that resumes removes any other ring screen task of the app (`RingTasks`), so one ring has one card in the
Overview. A pull-back is counted, and logged with its time, only once the screen is really in front; a start that leaves it
elsewhere is logged as such and retried on the backoff.

- Left while unlocked (Home, Recents, a swiped card, Clear all, split screen, another app, or a ring that came back from a
  kill or a restart and never had a screen): an alarm with `forceReturn` is started again by the service 1 s later, then
  with a backoff of 1, 1, 5 and 10 s that resets after a minute on the ring screen. The first start of a ring that never had
  a screen does not count towards the backoff. Android allows a background start only
  with "Display over other apps" (`SYSTEM_ALERT_WINDOW`); without it, or without `forceReturn`, the notification alerts
  again every 20 s as a heads-up, and Alarm Health says the screen cannot come back. Each pull-back is counted.
- Locked: only that heads-up, never a full-screen launch, so the lock screen's Emergency call is never covered.
- Screen switched off: lit again after 3 s, with the full-screen notification. Three screen-offs within 6 s look like an
  emergency SOS and stop everything for 60 s.
- Never during a call or one ringing in, an Emergency pause, or for 30 s after a mission opened a permission dialog or a
  settings screen (`LocalExpectSystemDialog`, `RingSessionStore.expectSystemDialog`).
- Opening the app during a ring (`MainActivity.onResume`) shows the ring screen.

### Ring screen

The one thing to do comes first and biggest (the mission, the slide or the hold), snooze below it and smaller, then the way
out and Emergency. With `fullBrightness` the window is at full brightness while it rings (the system setting is never
touched). An alarm whose way out opens late gets `FLAG_SECURE`. With `calmOnlyOnProgress` a touch or key does not calm an
escalated alarm (`noteInteraction`); only mission input does (`noteProgress`). Each alarm's `volumeKeyAction` decides what
the keys do. The mute in a mission spends the alarm's `muteBudget` of `muteSeconds` mutes (a key set to silence spends the
same), ends early after 20 s without mission progress, is saved with the ring and never comes back after a restart. A
dismissal from the screen shows "You're up" for a moment, saying whether a still-awake check follows.

**One screen, one ring.** A queued alarm or timer begins the moment the ring before it ends, on the same activity, and
the store can go from one ring to the next within a frame, so Compose never sees the gap. `RingScreen` therefore keys
everything it remembers (the chain it is in, a hold in progress, an open dialog) by `RingTarget.of(session)`: another
ring starts from the alarm itself. `RingMode.shown` (pure, `ui/ring/RingMode.kt`) shows a mission chain only for a ring
that has it (missions to dismiss, snooze missions on a ring that can still snooze, a way out that is a chain) and falls
back to Home otherwise, so an empty chain is never on screen. Two more layers stand behind that, each enough on its
own: `MissionChain.finished` (see "Missions") and `RingPolicy`'s `NoMissions` (see "Commands"). `HoldButton` sets its
gesture up once, so it calls the `onComplete` and haptics of the latest composition (`rememberUpdatedState`), never
those of the ring it was first drawn for.

**Closing the screen** is `RingScreenExit` (`ui/ring/RingScreenExit.kt`, free of the activity). Just before the
controller is asked to end a ring from the screen, `RingActivity` calls `expect(session, youreUp, app)`; `refused()`
clears it when the controller says no. What was noted belongs to that ring's `RingTarget` only and is never used for the
ring that took over. When the session goes away: "You're up" for 1.8 s if it was noted, then the store is read again,
and only if no ring is on does the alarm's app open and the screen close. It collects with `collectLatest`, so a ring
that begins during "You're up" ends the wait and keeps the screen.

**A picture behind the ring screen** (`Alarm.ringBackground`, `ui/ring/RingPicture.kt`). The editor imports the chosen
image with `RingPictureStore.import`: decoded at a power-of-two step, scaled to at most 1600 px on its long side, turned
upright from its EXIF orientation and written as a JPEG (quality 85) to `filesDir/ring_backgrounds/` under a random
32-hex-digit name, first as `<name>.tmp` and then renamed, so a copy cut short is never taken for a picture. The copy
carries none of the original's metadata. The column holds only that name, which `RingBackgrounds.isValidName` checks
everywhere it is read. On the ring screen the first frame is the ordinary screen; the picture is decoded afterwards on
`Dispatchers.IO` at screen size (`RingPictureRules.sampleSize`, cropped to fill) and only then shown. While it shows, the
screen uses its dark colours (AMOLED stays AMOLED) under a dark scrim (`RingScrim`, black at 78 %, a very dark red while
the alarm is intensified), present from the first frame the picture is ready; only the picture fades in (700 ms, none with
reduced motion). `RingScrimTest` checks WCAG AA for every ring-screen text colour over a white pixel under both scrims.
Timers, the silent sunrise glow and Safe mode never show it. A missing file, storage still locked before the first unlock
(the pictures are in credential-encrypted `filesDir` on purpose, as personal data), or a file that does not decode leaves
the ordinary screen; any failure is caught and logged, so the picture can never stand between the ring and its screen.
It is decorative and not announced by TalkBack. Clean-up: the editor deletes copies it made and never saved, and after a
save the picture it replaced unless another alarm still uses it; `RingPictureJanitor`, started from `WakeNudgeApp` on
`Dispatchers.IO`, deletes pictures that were in use and no longer are, once at start and then 3 minutes after the alarm
list last changed (longer than any Undo snackbar), and keeps a file no alarm has ever used for a day. A file any alarm
uses is never deleted (`RingPictureRules.toDelete`).

**Opening an app after dismissing** (`Alarm.afterDismissApp`, `engine/policy/AfterDismissPolicy`). The pure policy says
which endings open the app: a dismissal on the ring screen (slide, hold, missions, a volume key set to dismiss), the way
out, and a dismissed still-awake re-ring do; a snooze, a ring timeout, an Emergency pause, timers, test alarms, a
dismissal from the notification and Safe mode do not. `RingActivity` notes the app just before it asks the controller to
dismiss (`RingScreenExit.expect`, as for "You're up") and clears it if the controller refuses (`refused`); once the
session has ended, after the "You're up" moment, `RingScreenExit` has it start the app's launch intent with
`FLAG_ACTIVITY_NEW_TASK` and close the screen. The ring
is over by then, so nothing waits on the app and `RingController` is unchanged; starting it from the ring screen while it
is still visible is what Android allows, where a background start would be refused. It opens only if the screen is still
at least started, the app still has a launch intent and no other ring is on (a queued alarm's screen comes first);
otherwise the diagnostics log says why, naming the alarm and never the package. On a locked phone the app starts behind
the lock screen; the ring screen does not ask for the unlock itself. The app list comes from the launcher `<queries>`
entry (`AppChoices`: one entry per package, sorted by name, WakeNudge left out).

### Audio

`AlarmAudioEngine` plays with `USAGE_ALARM`, saves the alarm-stream volume on start and restores it on stop (for the
route in use at the end; see "Route changes" below). While it
rings, the heartbeat holds the alarm's floor (`volumeFloorPercent`, or the whole stream with `useMaxSystemVolume`): turned
down by the keys, the shade slider or Settings, the stream is back within a second; it is only ever raised, and on a
headset the hearing cap wins (`VolumePlanner.floorIndex`). An alarm with `forceSpeaker` (or the phone-speaker route) is
checked against where the sound really goes (`MediaPlayer.routedDevice`), not only where it was asked to go.
`VolumePlanner` computes the ramp (up to 10 minutes), the Extra Loud boost (`LoudnessEnhancer`) and the 40-second
intensify. On headphones a hearing-safety cap applies. An alarm on "use system volume" has no level of its own, so its
plan for a calm ring is "leave the stream alone"; escalation still raises the stream to the top. When such a ring is
calmed, `VolumePlanner.calmedIndex` puts the stream back to the level the route had before the ring touched it: never
under the alarm's floor, never over the hearing cap on a headset, and an audible level, not silence, for a phone whose
alarm stream was muted. It applies only on the change from escalated to calm, so a level the user raised by hand is not
pulled down later, and it is null when there is nothing to undo (nothing saved for the route, or an alarm that does not
get louder when ignored).

Once started, the engine looks after itself:

- **Fallback chain**: the chosen sound, then the bundled default tone, then the system alarm tone, then an emergency
  `ToneGenerator` beeper on the alarm stream. A sound that takes longer than 4 s to open (a song on a cloud drive, a
  stalled card) is abandoned for the next candidate; a late arrival is released, never played.
- **Generation guard**: every `start`/`stop` bumps a counter, so a sound that finishes loading after its ring ended is
  discarded instead of playing for an alarm that is over.
- **Heartbeat** (1 s): if the player is not playing (paused by another app, interrupted by a call, dead) it is resumed, or
  rebuilt from the fallback chain when it will not resume. A `MediaPlayer` error does the same. More than four rebuilds in
  30 s go straight to the beeper, so a player that dies on start cannot cause a rebuild storm; real playback is retried
  every 15 s while the beeper sounds.
- **Focus**: the engine asks for transient-exclusive focus but never gives way. A loss (call, assistant, music app) is
  logged and only triggers a check that nothing paused the player.
- **Route changes**: an `AudioDeviceCallback` re-applies the volume plan when headphones are plugged or pulled (the alarm
  stream keeps one volume per output). The hearing cap applies only while a headset is really the route (not when the
  alarm is pinned to the phone speaker). The level each route had before the ring touched it is saved per route
  (`originalIndexByRoute`), and at the end the route in use gets its level back: Android only sets the volume of the
  route in use. A route first used mid-ring that still reports exactly the level the ring last set (`lastSetIndex`) has
  no level of its own, so it inherits the level saved before (`VolumePlanner.originalForNewRoute`); a route that brings
  its own level keeps it. What is left: on a phone that keeps a separate alarm volume per output, a route left mid-ring
  cannot be reset at stop and stays at the ring's level. There is no
  "becoming noisy" pause: an alarm must not behave like a music player.
- **Playlists**: a track that cannot be opened is skipped; if none can, the fallback chain takes over.
- **Announcements**: the lowered volume while text-to-speech talks expires after 15 s in case the engine never reports
  that it finished.
- Whenever a fallback was needed, `RuntimeState.lastAudioProblem` records it and Alarm Health says so.

Android 17 logs `AudioHardening ... would be ignored/muted ... level: full` when a ring starts. Because WakeNudge is an
alarm-clock app holding `USE_EXACT_ALARM` and plays `USAGE_ALARM` from a foreground service, real playback is unmuted and
volume changes work (seen on a Pixel 6; `dumpsys audio`: `mutedState:none`). This is platform behaviour to keep watching.

### When things go wrong

One rule: **persistence, the notification and the ring screen never decide whether an alarm rings or stops.**

- **Storage.** Reading or writing the database or settings can fail (full disk, locked or corrupt file). `RingController`
  treats history, follow-up bookkeeping and settings as best effort around the sound: the ring starts with safe defaults,
  a snooze is armed with the OS before it is recorded, a dismissal cancels the OS triggers first and always ends the
  session. A trigger for an alarm that the OS holds but the database lost (`RuntimeState.registeredTriggers`) rings from
  its saved copy if it is an alarm a plain one would soften (`AlarmSnapshots`), otherwise as a plain "Alarm"; a trigger whose engine path throws still rings with what the trigger itself carries
  (`TriggerHandler.ringing`). `begin` never throws (it falls back to an emergency session). Housekeeping at process start
  cannot crash the process that an alarm woke. DataStore replaces a corrupt settings file by defaults.
  If Room has to delete a corrupt database the alarm definitions are gone; keep an exported backup.
- **The ring service.** `RingService` returns `START_REDELIVER_INTENT`, so after the OS kills the process mid-ring the
  service is started again with the original request. Its coroutine scope has an exception handler and every step
  (notification, sound, vibration, voice, escalation) is guarded separately. Wake locks live in `RingWakeLocks`: every one
  is timed (the service renews the ring lock while it runs, because a ring can outlast the timeout), a short "handoff"
  lock bridges the gap between the trigger receiver and the service. Destroyed while still
  ringing, the service arms a `RING_RETRY` and drops its orphaned session (otherwise later alarms would queue behind it).
  A ring that ends must not stop the service under another ring's start. `startForegroundService` returns at once and
  `onStartCommand` runs later on the main thread, so a start is counted from the moment `RingServiceLauncher` asks for it
  (`RingStarts.asked`, a token sent with the intent) until it reaches `onStartCommand` or Android refuses it
  (`settled`); from there the service's own list (`starting`) holds it until `begin` returns. `shutdown()` stays up while
  either says a ring is on its way. A start only counts for 10 s (`RingStarts.GRACE_MS`) and the service looks again
  after that, so one that never arrives cannot keep it up; tokens are per process, so a redelivered start settles
  nothing. In `onDestroy`, a ring whose start had arrived but had not begun (cancelling the scope takes its `begin` with
  it) gets a retry of its own (`RingCrashGuard.retrySoon`), which rings only what is still unhandled.
  If the system refuses `startForeground` the service carries on as best it can and lines up a `RING_RETRY` too.
  `onTimeout` (Android 15+ foreground-service time limits) moves the ring to the other service type in the same service,
  so the sound does not stop; with no other type to move to the service stops and rings again from its saved state.
- **The ring screen shares the process with the sound**, so a crash in it would silence the alarm. `RingCrashGuard` chains
  in front of the platform's uncaught-exception handler: if a ring is on it arms a `RING_RETRY` two seconds ahead
  (alarm-clock trigger, exempt from background-start limits) and the platform handler then ends the process. The new
  process rings the same event again (`RingController.onRetry` refuses if it was handled meanwhile or something already
  rings). After two crashes in ten minutes (`RingSession.safeMode`) the notification's full-screen and content intents open
  `SafeRingActivity` instead of the screen that kept crashing: plain Views, no camera, no sensors. An alarm that ends with
  one tap keeps its buttons there and on the notification; any other is ended with `RingPolicy.safeSums` plain sums on a
  keypad, counted by the controller (`noteSafeSum`), so safe mode is never a one-tap way out of a mission. After five it stops rescuing, except for an alarm that keeps coming back
  (`AntiOversleepSettings.keepsComingBack`), whose rescues back off to once a minute instead.
- **The OS refuses to start the service** (Android 15 forbids media foreground services from boot-completed receivers, which
  `systemExempted` avoids; vendors differ): `RingServiceLauncher` posts a fallback notification that sounds the alarm tone by itself (`ring_fallback_v1`,
  insistent) and retries from a `RING_RETRY` trigger up to three times.
- **Notifications blocked, channel muted or full-screen permission revoked**: the sound does not depend on any of them. The
  service opens the ring screen itself (best effort where Android allows it) and lights the display for a few seconds.
- **The OS refuses an alarm or a snooze**: see `PendingAlarms` above; a snooze that cannot be armed leaves the alarm
  ringing instead of silencing it.
- **The clock changes** (`SystemEventHandler`): the time or time zone being set reschedules everything and then replays the
  boot-time check, so an alarm that the jump made overdue rings (as late as `MissedAlarmRecovery` below allows) or is recorded as missed, instead
  of silently moving to tomorrow. An occurrence of a repeating alarm that already rang is never repeated
  (`findOccurrence`).
- **The clock was wrong** (`ClockJumps`, in `MissedAlarmRecovery.kt`). A phone whose battery ran flat can boot with its
  clock years back; everything is armed for that old date, and when the real time arrives all of it is "overdue". A time
  more than 7 days in the past (`IMPLAUSIBLY_LATE_MS`) is therefore taken as a wrong clock, in two places: recovery
  neither rings nor reports it, and `onAlarmFired` does not ring a trigger that arrives that late and arms the alarm
  again from now instead of treating it as the occurrence (which would switch a one-time alarm off). Anything up to a
  week late behaves as before, so a phone that was off for a few days still has its missed alarms reported. Alarms that
  really fell due while the phone was dead with a reset clock are not found: their true times were overwritten at boot.
- **Timers, snoozes and backups are armed on the wall clock** (`TimerController`, `RingController`,
  `AlarmSchedulerImpl`): a duration stored as an instant. The clock set back while one is pending makes it ring that
  much later; set forward, it rings at once. Time-zone and daylight-saving changes do not move them. Left as it is: a
  fix needs an anchor on the elapsed clock for each snooze, backup and timer, through arming and restoring.

### A ring outlives its process

`DurableRingRecord` holds what a ring must not lose: the alarm as it fired and everything counted so far. It is JSON in
`RuntimeState` rather than Room, so it is readable before the first unlock and survives a corrupt database, and it is not
part of a backup. It is written when a ring begins and at each mission step (mute and pause when they arrive), not on
every touch, and removed when the ring ends, whichever way. Timers and test alarms have none. The rings queued behind it are saved
next to it. Reading it never throws: a corrupt record counts as no record, and storage trouble never affects the sound.

- **Killed** (the system, Stop in Active apps): a `RING_SENTINEL` trigger is pushed 30 seconds ahead while an alarm that keeps
  coming back rings, or while anything is queued, and it only fires if the process is gone. `RingController.begin` picks
  up the record, so strictness and progress return with the sound. `START_REDELIVER_INTENT` takes the same path. An alarm
  without a sentinel comes back only when something else starts the app, and is reported as missed after an hour. On the
  test Pixel 6, Stop in Active apps mid-ring had the sound back after 17 s.
- **Restarted**: the boot broadcast, the app start and the watchdog all call `reviveDurableRing`. A new boot (`Settings.Global.BOOT_COUNT`,
  or elapsed time going backwards when that is unavailable) uses up one of the alarm's `maxResumes` (3 unless changed, never
  more than 20) and must be within its `resumeWindowMinutes` of when the ring first started (`ResumePolicy`). The ring starts
  from a sentinel armed 2 seconds ahead, not from the receiver, because an alarm trigger is where the system allows the service
  to start. A ring back from a restart stays at full volume with no ramp (`RingSession.soundAlarm`; only a headset's hearing
  cap still applies) and `RingPolicy` refuses it a snooze, so restarting never buys a quieter alarm or more sleep. On the
  test Pixel 6 the sound was back 21 to 23 s after the boot completed.
- **Past the limit or the window**: no ring. The event closes as missed with its backups cleared, and a notification says so.
- **Force-stopped**: Android cancels every trigger and starts nothing. At the next app start the watchdog being gone in the
  same boot, on the same version, marks this case. A force-stop is a way to silence a ring, so it doesn't end one: the
  ring comes back when the app next runs (Android allows nothing sooner), within the alarm's window or an hour, whichever
  is longer, even for an alarm that otherwise keeps coming back. Past that, the rule (`ResumePolicy`,
  `GiveUpReason.ForceStopped`) reports it as missed. Opening a force-stopped app on Android 15+ also delivers the boot
  broadcast, and both paths now give the same answer; on the test Pixel 6 the ring came back as the app opened.
- **Another alarm arrives after a kill, before the ring is back**: it waits behind the ring that was on, as it would have
  if the process had lived, so its saved progress is not overwritten.

The engine reads concrete settings, never a level. Inactivity, silence and mute timing use `TimeSource.elapsedMillis`, so
changing the clock neither ends nor extends them. `ExitPostMortem` logs how the last process ended when that was a user stop or
a memory kill during a ring. Restoring a backup is refused while a record exists.

### Follow-ups survive everything

Snooze, backup rings and the wake-up check are **persisted** (`AlarmEvent.snoozeUntil`, `pendingBackups`,
`WakeCheck` rows), not just held as OS alarms. After a reboot, app update or process kill, `restoreFollowUps`,
`restoreWakeChecks` and `restoreTimers` re-arm them, and skip follow-ups whose alarm no longer exists. One that came due
while the phone was off still rings within an hour, or within the alarm's own resume window if that is longer.
Disabling or deleting an alarm cancels its snooze, backups and wake-check (`cancelFollowUps`), except that a ring or snooze
of an alarm with a mission is locked (see "Edit protection").

### Still awake?

`WakeCheckController` keeps the check in the database and in triggers. With `requireProof` it cannot be answered by a
sleeper: the notification has no buttons, `answer` ignores an answer without a `WakeProof`, `cancelByUser` refuses, and
`WakeCheckActivity` shows one round of Focus Tap instead of its button, with a tone on the alarm stream every 15 s while it
waits. At the dismissal the hardware step counter's total is kept (`StepTotal`, `RuntimeState.wakeProofBaseline`); when the
prompt is due, 30 steps more pass the check without a prompt (`WakeProofPolicy`). Only the counter is used: the step
detector counts only while listened to, and the accelerometer is what shaking fools. The prompt comes up to 3 minutes after
the delay, at random. A re-ring passes its count to `MissionRotation`, so it asks for the next mission.

`MissedAlarmRecovery` runs after boot, app updates, app start, a clock or time-zone change, and in the watchdog pass. Each
of them reads what was armed (`RuntimeState.registeredTriggers`) before `rescheduleAll` moves it on and hands that to
`process(before, dueBy)`. The watchdog did not, so an alarm whose trigger was lost while the watchdog survived (Android
12's "Alarms & reminders" switched off, a delivery that died before anything was written) slipped to its next ring with
no history row and no notice. For an alarm that fell due unseen it rings now if
the alarm was due within the last 10 minutes or its `resumeWindowMinutes`, whichever is longer (from its saved copy if the
database cannot be read); that ring is an ordinary first ring. Otherwise it records the alarm as missed, posts a "missed alarm"
notification and turns a one-time alarm off. A time more than 7 days back is a wrong clock and is left alone (see "The
clock was wrong" above). A separate pass resets timers stuck in `RINGING`.

## Edit protection

`EditLockPolicy.lockOf` is pure: an alarm inside its `editLockMinutes` window before its next ring (up to 12 hours) is
locked, unless it was saved less than 10 minutes ago (`updatedAt`, so a typo in a just-saved alarm can be fixed). A ring
or snooze locks it too, and for an alarm with a mission even with no window; that lock has no override. `AlarmActions`
refuses switching off, skipping, editing and deleting a locked alarm; proving to be awake (three sums, or the alarm's own
mission with `lockOverrideMission`) lifts a window, never a ring or snooze lock. It writes only real changes, so switching
on an alarm that is on, or clearing a skip that is not there, cannot restart the grace. A skip is not an edit of the
alarm: `AlarmDao.setSkipDay` writes `skipEpochDay` and leaves `updatedAt` alone, so "Clear skip", switching on an alarm
that carries a skip, and the scheduler tidying away a skip whose day has passed cannot open the grace either.

Changes that reach beyond one alarm go through `GlobalChanges`, which asks `AlarmActions.guardGlobalChange` whether any
alarm the change would stop or soften is locked: starting or lengthening a vacation (also from the tile), switching a
group or profile off, deleting a group, an exception day on a locked ring's date, calendar exceptions, and a restore
(`BackupManager.import`). Changes that only bring alarms back are never refused.
Every refusal shows `LockText.message`, the same words wherever it was tried. `LockCoverageTest` lists every public method
of these classes and the view models in front of them, so a new way to change an alarm has to be classified. Below that,
`AlarmScheduler.cancel` and `cancelFollowUps` with `byUser` leave a ring or snooze of an alarm with a mission as it is, so a
future path that forgets the lock still cannot close one as dismissed.

## Protection setup

Settings, Protection (also linked from the editor) walks a sideloaded install to full protection. `ProtectionPolicy` is the
pure part: the steps, how many are left ("Fully protected" or "N steps left"), and the device
admin row. `ProtectionViewModel` reads everything again from Android (`HealthChecker.snapshot`, `DeviceAdmin`) each time the
screen comes back to the front, since every step happens in a Settings screen the app cannot watch.

1. "Display over other apps", which bringing the ring screen back needs. On Android 13 and later a sideloaded app's grant can
   be blocked until "Allow restricted settings" is used in App info, which nothing can detect, so after the setting was
   opened without the grant the screen walks through App info and back (the stage is kept in `SavedStateHandle`).
2. to 4. Battery unrestricted, notifications, full-screen alarms, each with its Settings shortcut (`HealthFix`).
5. "Try it now", a rehearsal (`Rehearsals`): a copy of the alarm (`RingKind.TEST`, `RuntimeState.testAlarmJson`) rung 5 s
   later through the real trigger, service, ring screen and `RingPolicy`, with no snooze, no backup, nothing saved to come
   back after a restart, its way out always there, and a 10-minute timeout. It counts (`RehearsalRecord`, kept in
   `RuntimeState`, not in a backup) only when ended with its missions, and only for the missions it had: changing them needs
   another. The editor offers it after saving a Hard or No mercy alarm (or a Custom one that kept their slow way out) with a
   mission never rehearsed (`HardnessPresets.isStrict`). Under Hard and No mercy the editor's "How hard?" card shows
   `ProtectionPolicy.stepsLeft` as "Fully protected" or "N steps left to stop you leaving the alarm", read again each time
   the editor comes back, and opens this screen.
6. Device admin (`WakeNudgeAdminReceiver`, `res/xml/device_admin.xml` with an empty `<uses-policies/>`), locked until one
   rehearsal has finished. While active, Android refuses uninstall, and App info's Force stop button looks enabled but
   does nothing (seen on a Pixel 6 with Android 17). The Turn off row is always shown; it is
   refused only while an alarm rings or is snoozed (storage that cannot be read counts as "not snoozed"), and the system
   route, Settings, Security, Device admin apps, is always named next to it.

There is no power-off protection (the plan's optional Power Guard add-on was dropped, and the unused `powerGuard` field
is all that is left of it): the screen says plainly that holding the power button, the power menu or a voice
assistant can switch the phone off or restart it, and that the alarm rings again after a restart (see "A ring outlives its
process"). Extreme Battery Saver and Do Not Disturb set to Total Silence are named as what it cannot override.

Removing the way out ("No way out without the mission", `wayOutRemoved`) is offered in the editor only for an alarm with a
mission and only after a finished rehearsal of those missions, with a warning that names the restart cap and Safe mode as
the only exits left. Saving an alarm whose missions changed since its rehearsal puts the way out back.

On saving, `PreflightPolicy` (sharing `MissionChecks` with the evening check) warns, never refuses: a mission whose phone
lacks the hardware, one not set up, the camera not allowed, NFC off, the steps mission without the physical-activity
permission, a motion mission while a screen reader is on. Permissions are asked for right there.

## Direct Boot

Room, DataStore and SharedPreferences live in **device-protected storage**, and the receivers, ring service and ring
activity are `directBootAware`, so alarms can ring after a restart before the first unlock. Habits and their reminder
receivers are too, so reminders are re-armed on a locked boot. Sleep tracking is the deliberate exception: see below.

## Receivers and DI

Receivers are not `@AndroidEntryPoint`; they reach singletons through a Hilt `EntryPoint`. Starting the ring
service goes through a one-method interface, `RingStarter`, so trigger handling can be tested without starting a
foreground service. `SystemEventHandler` holds what the system-event receiver does (each step guarded on its own) so it can
be tested without a real broadcast.

## Missions

`MissionHost` runs a list of `MissionConfig`s in order and reports progress. Each mission (`math`, `memory`, `typing`,
`scan`, `nfc`, `sensors` for shake/steps/squats, `puzzle`, `photo`, `focus` for Focus Tap, `light` for Turn on the light) has a pure core (problem generation, matching,
rep counting) tested on the JVM and a thin Compose UI. `MissionChain.finished(completed, total)` says when a chain is
done, and a chain of no missions is never finished: nothing was asked for, so nothing was done, and `MissionHost` neither
calls `onComplete` nor shows "all done" for an empty list.

A mission is never passed for free. During a ring, `MissionHost` gets a `MissionBackup`, and a mission that cannot be done
reports a `FallbackReason` through `LocalMissionFallback`: no hardware, never set up, a setup that cannot be read, a camera
that fails or shows only black for a minute with the torch tried (`DarkFrameWatch`), a sensor silent for 30 s
(`SensorLiveness`; a step sensor is only judged while the phone moves), a refused permission, NFC off. `FallbackChain` turns
the reason into a backup mission of one-step Focus Tap, typing and MEDIUM sum missions in turn: `fallbackCount` steps for
bad luck, the way-out length for a cause the user could fix (offered as a button next to the fix). A camera that shows
only black for a minute counts as bad luck (`CAMERA_DARK`), so covering the lens, or leaving the phone on its back, for a
minute of ringing swaps a QR or photo mission for the short backup. That is known and left: counting it as user-caused
would give 10 to 20 tasks to someone whose camera really is dead or whose room really is dark, with no way back to the
scan. The step that failed
counts as done only when its backup is, and the ring records `fallbackUsed`. No step is harder than the HARD sums, and
none multiplies a multi-digit number.

An alarm with "Change the mission each morning" (`rotateMissions`) and two or more missions asks for one of them per
occurrence: `MissionRotation.pick` takes the next in turn, counted in the alarm's own ring days, plus one for each
still-awake re-ring. `RingController.begin` puts only that mission in the session, so the policy, the mission count, the
saved ring and the history need nothing else; a snooze coming back, a backup and a restart ask for the same one.

**Turn on the light** (`MissionType.LIGHT`, appended after `FOCUS_TAP` so stored missions keep their meaning; missions
are JSON in `missionsJson`, so no schema change). `missions/light/LightGate` holds the whole mission without Android. The
starting light is the brightest reading of the first second; the target is `clamp(2 × start, floor, cap)` with floors of
30, 80 and 150 lux, caps of 250, 400 and 600 lux and holds of 2, 3 and 5 s for Easy, Medium and Hard, so a dark room needs
the floor, a lit room needs twice its light, and a very bright room passes after the hold. Coming into the light needs the
full target; while bright, the reading may dip to 75 % of it (a hand, a head) without ending the hold. Hold time and sensor
silence count only while the mission is resumed, from 100 ms ticks capped at 1 s each, as `SensorLiveness` does. Light
sensors report only on change, so after 2 s without a reading the listener is registered again (Android sends an on-change
sensor's last value to a new listener); only after 6 s with no reading at all, asked twice, does the sensor count as dead,
which during a ring gives the backup mission (`FallbackReason.SENSOR_SILENT`). Negative, NaN and infinite readings are
ignored. A phone without `TYPE_LIGHT` is not offered the mission (`MissionInfo.isSupported`); an alarm that has it anyway
gets the backup mission through `MissionGate`, and `MissionProbe` reports it. The mission's count is always 1, also after
a restore (`BackupSanitizer`). It stays offered with "I can't do timed or physical missions", and is not in the Mixed
rotation, which must need nothing a phone may lack. A change of at least 5 lux and 20 % counts as wake-up activity.

A machine is not a person: `CadenceGuard` stops the shake and accelerometer-step counts once the last ten strokes or steps
keep a rhythm no person keeps. Shakes are judged from each main stroke's peak, placed between samples; their bar is a
coefficient of variation of 0.08, or a pattern repeating every 2 to 5 intervals to within 0.04. Steps are judged against
0.01, since people walk evenly (step intervals vary by 2 to 4 %): the shake bar would stop real walkers.

"I can't do timed or physical missions" (`AppSettings.noTimedMissions`, copied at start into
`MissionAccessibility.noTimedMissions` so missions read it without the settings at hand) leaves shake, steps, squats, Focus
Tap and Memory out of the picker, gives every mission its screen-reader form, makes the backup and way-out chains sums and
typing (`ChainStyle.forUser`) and the still-awake check's proof three sums (`WakeProof.SUMS`). The screen-reader form is
also used when a screen reader, Switch Access or Voice Access is on (`MissionAccessibility.assistiveServiceOn`); other
accessibility services do not count.

The torch flashes for an alarm with `torchWhenIgnored` (`engine/audio/TorchFlasher.kt`): once a ring is intensified for
being ignored, on and off every half second (never faster than 1 Hz), never during an Emergency pause or a mute, and off
while a mission has the camera (`CameraInUse`). It watches the ring session from app start, so the ring service does not
know about it, and it only ever switches off a torch it switched on. The rate does not depend on how often the session
changes: the flash loop starts over only when the ring's permission to flash (`mayFlash`) or the camera changes, both
behind `distinctUntilChanged`, and reads the session inside the loop every half period. The times the torch last came on
and last changed are kept outside the loop, and `TorchFlashPolicy.waitBeforeOn` holds every restart (a ring handing over
to the next, a camera mission opening and closing) to a full period after it last came on and half a period after it
went off. Switching off never waits. A photo mission without a match for 30 s offers the
torch.

"How it went" on the Morning screen (`HowItWent`) counts from the history kept on the phone: the backup mission used, way
outs, missed rings, Emergency pauses, restarts, pull-backs and mutes, this morning and over the last seven days.

## Health

`HealthChecker` reads the system (notifications, full-screen intent, exact alarms, battery optimisation, DND, audio
route, scheduler state) into a `HealthSnapshot`; `HealthEvaluator` is a pure function that turns it into
errors/warnings with fixes. The test alarm goes through the real trigger path. Besides the system state it reports what
the engine itself noticed in the last three days: alarms armed the second-best way or not at all, a sound that needed a
fallback (including the emergency beeper), a ring that was cut short by a crash, and Battery Saver.

### Tonight check and ring ledger

About 8 hours before the next alarm (or straight away if it is sooner, and again with the bedtime reminder) `TonightCheck`
asks whether it will really work: its trigger is registered, notifications and the ring channel, full-screen permission,
exact alarms, background restriction, Do Not Disturb, the battery, and every mission the alarm has, not just the one a
rotation would pick (permission, NFC on, code set, sensor; `MissionProbe`). `TonightCheckPolicy` is the pure part. All fine:
nothing is shown. Otherwise one notification names the worst problem with a button for its fix (opened through
`MainActivity`, so `HealthFix.launch` can fall back to a nearby Settings screen) and says how many more there are. A
missing trigger is put back silently with `AlarmScheduler.rearm`, which registers the main trigger again for the time it
is already set for and changes nothing else; a second, silent re-arm runs 30 minutes before the alarm. The check writes
no alarm, does nothing at all while a ring is on, and remembers which alarm time it looked at
(`RuntimeState.tonightCheckedFor`), so reschedules and restarts add no wake-ups. Without notifications the notice cannot
be posted; Alarm Health shows that problem instead. The "Warn me the night before" switch on the Sleep screen turns the
notices off (not the re-arm).

`RingLedger` compares, at each process start and when Alarm Health opens, when recent alarms were due with when they
rang, and explains what it can from the history, how the app's last processes ended (`ExitPostMortem.exits`) and when
the phone last started: force stopped, phone off, closed by Android, delivered more than a minute late, restarted or
stopped while it rang, a backup sound used. A cause is settled when first seen (the boot time changes later) and kept
for a week in `RuntimeState`, not in a backup. An alarm that did not ring on time in the last day gets one notification
in place of its plain "missed" notice; Alarm Health lists the rest.

## Offline guarantee

`app/build.gradle.kts` registers `verifyOfflineManifest<Variant>` for every variant: it fails the build when the merged
manifest declares `ACCESS_NETWORK_STATE` or `ACCESS_WIFI_STATE`. The app holds `INTERNET` and no other network
permission; see "Update check" below. `ACCESS_NETWORK_STATE`, which some libraries add, is removed in the manifest with `tools:node="remove"`.

## UI

Material 3 (stable 1.4) with an "expressive" layer built in-house, because the Material 3 Expressive APIs are not public
in the stable artifact: spring specs (`WakeMotion`), blob/cookie shapes from `graphics-shapes`, a custom animated time
picker, wavy progress, and an expressive switch and day chips. Navigation uses type-safe Navigation-Compose routes and a
`NavigationSuiteScaffold` that adapts between bottom bar and rail.

## Update check

`UpdateManager` (`update/`) asks `api.github.com` for the latest release (at most once an hour, on app open and when
onboarding finishes, never during a ring) and offers a popup that opens the release page in the browser. The user can
switch it off in About, then Updates; debug builds never check by themselves. The main screen only knows the
`UpdateChecker` interface, so its view model is tested without the network, and UI tests swap the GitHub client for a
scripted one (`TestUpdateModule`). A JVM test (`OfflineClaimsTest`) checks that no user-facing text claims the app
cannot go online, and that text about going online names the update check and says it can be switched off.
`HonestClaimsTest` does the same for strictness: no string, README or store text may claim the alarm can't be escaped or
that power off is blocked, and the README must keep its "What it can't stop" section.

## Database migrations

Room's schema is exported to `app/schemas/`. Every schema change bumps `WakeNudgeDatabase.version`, adds an explicit
`Migration` in `data/db/Migrations.kt` and is covered by `DatabaseMigrationTest`, which builds a real database of the
previous version, migrates it and checks that no alarm is lost. There is deliberately no destructive fallback:
an alarm clock must never lose alarms because the app updated. (Settings live in DataStore as one JSON document; new
fields only need a default.) The sleep, habit and sleep-sounds databases are separate files at version 1 with exported
schemas; the same rule applies to them from their first change.

`WakeNudgeDatabase` is at **version 7**. `Migrations.V6_TO_V7` adds the repeat pattern to `alarms`: three
`INTEGER NOT NULL` columns, `repeatEveryWeeks` (default 1), `cycleOnDays` (0) and `cycleOffDays` (0), and the nullable
`INTEGER` `repeatAnchorEpochDay`; nothing else changes, and with those defaults every existing alarm reads as every week.
The schema is exported as `app/schemas/.../7.json`. `MigrationDefaultsTest` checks on the JVM that the migration adds
exactly those four columns, that their SQL defaults match a new Kotlin `Alarm`, and that the history table gains nothing.
`DatabaseMigrationTest.version6To7KeepsEveryAlarmRepeatingEveryWeek` and `anInstallFromVersion1ReachesVersion7` migrate a
real database (instrumented; passed on a Pixel 6).

Before that, `Migrations.V5_TO_V6` adds two nullable `TEXT` columns to `alarms`,
`afterDismissApp` and `ringBackground`, and changes nothing else; every alarm keeps its values and gets neither.
`MigrationDefaultsTest` checks on the JVM that the exported schemas differ by exactly those two columns, and
`DatabaseMigrationTest.version5To6KeepsEveryAlarmWithNoAppAndNoPicture` migrates a real version-5 database (instrumented; passed
on a Pixel 6). In a backup file both are only names: `BackupSanitizer` keeps a package name that
passes `AppPackages.isValid` and a picture name that passes `RingBackgrounds.isValidName` and drops anything else, so a
hostile file cannot point at a path outside `ring_backgrounds/`; an older file without them restores with neither.

## Sleep tracking, sleep sounds and habits: kept apart from the alarm

Three features live next to the alarm engine without becoming part of it, and later ones follow the same arrangement:
smart wake, the automation events, sleep debt, Breathe, the alarm-sound recorder's use of the microphone, the bedtime tag
and sleep from Health Connect (see the end of this section). The rule they follow is that a bug in any
of them must not be able to stop, delay or quieten a ring.

**Their own storage.** Each has its own Room database, provided by its own Hilt module, with its schema exported under
`app/schemas/` at version 1: `sleep.db` (`data/sleep/SleepDatabase`: sessions, one row per 30-second epoch, snore clip
metadata, cascading deletes), `habits.db` (`data/habits/HabitDatabase`: habits, and check-ins keyed by habit and local
day) and `sleep_sounds.db` (`engine/sounds/SleepSoundsDatabase`: the last mix). `WakeNudgeDatabase`, its migrations and
`DataModule` are untouched, so a failed open or a future migration of one of these cannot touch the alarms. `sleep.db`
and the clip files (`noBackupFilesDir/sleep_clips/`) are in credential-encrypted storage on purpose: nothing opens them at
app start, so a process woken by an alarm before the first unlock never reaches them, and every sleep component is
`directBootAware="false"`. `habits.db` is device-protected so locked-boot re-arming can read it.

**Their own services and receivers.** `SleepTrackService` (`engine/sleeptrack/`, types `health|microphone`), its
`SleepCleanupReceiver` (an inexact, non-waking alarm that deletes expired clips) and `SleepClipProvider`;
`SleepSoundsService` (`engine/sounds/`, `mediaPlayback`, `USAGE_MEDIA`); and `HabitReminderReceiver` and
`HabitSystemEventsReceiver` (`engine/habits/`, reminders with `AlarmManager.setWindow`, never `setAlarmClock`). None is
exported, none shares `RingService`, the ring receivers, the alarm stream or the ring locks, and each keeps to its own
notification ids and request codes, clear of the engine's (notification ids 1001–1005 and 20000 + alarm id; request codes
0–5): sleep tracking 7001 and 7101–7103, sleep sounds 730001 and 730001–730002, habits 140000 + the habit id's low 16
bits and 700000–724095. `SleepServiceTypesTest` and `HabitReminderHandlerTest` check those ranges.

**Read-only observation of the ring.** Sleep tracking and sleep sounds only read `RingSessionStore.session`. They never
call `RingController`, never take its lock, and never touch `STREAM_ALARM` or the ring service. The
sleep tracker and `SleepSoundsService` collect it on `Dispatchers.Main` (dispatched, not `Main.immediate`), so none of
their code runs inside the call that changed the ring. Sleep sounds used to collect on `Main.immediate`: the ring service
runs on the main thread too, so their whole teardown (`MediaPlayer.release()`, which can block, among it) ran inside the
ring controller's own call, before the ring had started its sound. The teardown's Android calls are now guarded and the
service's scope has an exception handler that logs. The sleep tracker and the automation broadcaster also read the
history (`HistoryRepository`), never write it. `RingObserversGuardTest` reads the sources and fails if either observer
writes the history or the ring or reaches `RingController`, or if sleep sounds go back to stopping inside the ring's
call. Habits do not watch the ring at all.

**Stopping on a ring.**
- Sleep tracking: any ring in the `RINGING` phase (alarm, test alarm or timer; the silent sunrise glow does not count)
  stops the microphone at once and for the rest of the session; the service drops its `microphone` type. Movement keeps
  being tracked. 1.5 s after the ring goes away its outcome is read from the history (`RingWatchPolicy.endsSession`): a
  dismissal, an Emergency stop or a test alarm ends the night, a snooze or an unanswered timeout keeps tracking, a timer
  never ends it, and unreadable history counts as dismissed. A ring that went away without ending the night (snoozed,
  most often) can still be dismissed with no ring to show it: Dismiss on the snoozed notification ends the alarm through
  `RingController.dismissSnoozed`, with no session. So its history row is followed (`observeRecent`, the 20 newest rows,
  read-only) until it is closed, and `RingWatchPolicy.later` ends the night when the row turns dismissed or Emergency
  stopped with no ring on screen; a missed row, a row that is gone or one that now describes another ring ends the
  watching, and a timer or test alarm has no row to follow. Listening to a clip stops on any focus loss and when a ring
  starts, and refuses to start during one.
- Sleep sounds: any ring (including a test, the sunrise glow or a timer) stops playback and gives up focus; the session is
  checked before each PCM write and before the user's file starts, so no sound is added to a ring although the
  collector that stops the service is dispatched. They also stop on permanent focus loss and on
  `AUDIO_BECOMING_NOISY`, duck to 15 % on a transient loss, and never resume by themselves after a ring. The service is not
  sticky.
- Habit reminders are ordinary notifications on `habit_reminders_v1`, never full screen, so there is nothing to stop.

**A night's life cycle** (`engine/sleeptrack/`). Track my sleep asks, as needed, for physical activity (Android 14+), the
microphone (only with Record snoring on) and notifications, then starts the service from that tap
(`ContextCompat.startForegroundService`); one session runs at a time. If the night's row cannot be created (no room
left, or `sleep.db` will not open) tracking stops at once with the notice `TrackNotice.NOT_SAVED`, which the tracking
screen shows as "this night couldn't be saved"; it used to run on with nothing stored and the microphone open. The
16-hour limit is also checked when there is no row, as a net under that. While tracking, the screen is black with a dimmed
clock that moves 8 dp a minute against burn-in; only the window's brightness is lowered, never the system setting, and
leaving the screen does not stop tracking. The notification (`sleep_tracking_v1`, low importance, silent) has a
chronometer, says whether the microphone is on, has I'm up, and opens the sleep planner (`MainActivity.ACTION_SHOW_SLEEP`).
`onTimeout` (Android 15+) ends the night cleanly, `onDestroy` from outside ends it with what was recorded, and
`START_NOT_STICKY` means a restart by the system stops at once; a session left open by a dead process is closed at its
last stored epoch the next time sleep tracking opens. A night belongs to the day it ended; nights under an hour are kept
as short and do not count in the week. The microphone is not started again after a ring, even after a snooze: Android does
not allow starting microphone use from the background, and it is the more private choice. A ring already on when Start is
tapped is not treated as part of the session. Logging uses `android.util.Log` (tags `SleepTracker`, `SleepTrackService`),
never the alarm database's diagnostics table.

**How a night is estimated** (`domain/sleep/`, pure Kotlin; every rule is in `SleepStageEstimator` and `SnoreDetector`).
The accelerometer runs at 10 Hz with a 20 s batch, a wake-up sensor when the phone has one. `EpochAccumulator` folds the
readings into 30-second epochs (count, mean and largest change between readings, changes of at least 0.1 m/s²); raw
samples are never stored. Each epoch is still, twitch or restless relative to the night's own noise floor; awake needs 3
of the 5 epochs around it restless; sleep starts at the first 10 minutes in a row with nothing restless; deep is inside
long still runs, REM needs twitches an hour or more after falling asleep, and the rest is light. Too little data (under
10 minutes of readings, or readings for under half the time) or no movement at all gives no estimate rather than a guess.
Snoring is a run of low-pitched frames 8 dB or more above the room's quiet level, lasting 0.3 to 3.5 s, counted only as the
third of a regular series 2 to 12 s apart. Sound comes from `AudioRecord`, mono 16-bit at 16 kHz (44.1 kHz if refused),
from the `UNPROCESSED` source where the phone has it, else `VOICE_RECOGNITION`, so no automatic gain makes a quiet room look
loud. Once snoring is confirmed (at most once a minute) the last 10 s are cut and offered to `ClipPolicy`, which keeps the
3 loudest a night, 5 minutes apart; they are encoded on the phone to AAC-LC 32 kbit/s `.m4a` (about 40 kB) with
`MediaCodec` and `MediaMuxer`, and shown as Soft, Loud or Very loud (under 15, 15 to 25, 25 dB or more above the room).
Sharing copies one clip to `cache/sleep_share/`, deleted at the next clean-up or share. These thresholds are reasoned, not
tuned on real nights, and two people or a pet in the bed, a soft mattress or a phone on the nightstand blur them; the snore
detector can take a cough or a partner for snoring, which is what Listen is for.

**The sleep score** (`domain/sleep/SleepScore.kt`) sums four parts of that estimate into 0 to 100: time asleep (40 points,
full from 7 to 9 h, none at 4 h or less, 4 points lost per hour above 9 h down to 28), time to fall asleep (15, full at
20 min or less, none at 60), awake after falling asleep (20, full at 20 min or less, none at 90) and the share of time in
bed spent asleep (25, full at nine tenths, none at six tenths), each a straight line between its ends. Stages are left out:
they are the least certain part. Bands: Great from 85, Good from 70, Fair from 50, else Poor. A night with no estimate, a
short night or one with no sleep found gets no score; the week's average leaves those out. The Sleep screen shows the
latest scored night of the last 7 days, so a nap after a night does not hide it; "My sleep report" opens the Report tab on
Sleep through `ReportTabRequest`. The gauge's text grows with the font size only up to 1.3 times so it stays inside the
ring; TalkBack reads the gauge as one sentence and each part with its points.

**Sounds.** The eight alarm music tracks are synthesized by `tools/generate_tones.py` like the other bundled tones (no
samples or third-party audio; Vorbis quality 3, bit-exact encoder flags and fixed seeds, so the same ffmpeg version
regenerates identical files; `python3 tools/generate_tones.py app/src/main/res/raw --music-only` rebuilds only them, and
`tools/tones_report.json` holds the loudness of all 22 assets). Sleep sounds are not files: `SleepDsp` generates them at
24 kHz from a seeded generator whose filter state carries across buffers, with a 250 ms start ramp, bounded sample slew,
a third of the headroom per layer and a 30-second linear fade on a monotonic deadline. "Until my next alarm" takes the
next enabled alarm from `AlarmScheduler` when playback starts; later edits do not move it, and with no alarm it refuses
to start. Sounds can be added, removed and levelled while playing; the personal file and the timer change only when
stopped. The personal file loops, and a revoked grant or a decode error stops playback. The tracks are 32-second miniatures that loop with their note tails overlapped.

**Habits** (`domain/habits/`, `data/habits/`, `engine/habits/`, `ui/habits/`). Up to 30 habits, each with a name (at most
40 UTF-16 units), an icon, one of eight colours, a weekday mask, an optional reminder time, a creation date and an order. A
habit row is never written with `INSERT OR REPLACE`: that deletes the old row first, and the cascade on
`habit_check_ins` then deletes every check-in of the habit. Saving is an `@Upsert`, which updates the row in place, a
reorder is a plain `@Update` of the rows, and only a restore inserts, into the two tables it has just cleared.
`habits.db` stays at version 1. `HabitDaoGuardTest` reads the DAO and fails if a habit row is replaced again. A
check-in is one row per habit and local day; a due day can be changed from its creation through today, within today and
the six days before, by the screen and the notification's Done alike. A streak counts consecutive completed due days;
non-due days are skipped, and an unfinished today breaks it only once it is past. **Schedule edits apply to the whole
history** (no schedule revisions are stored): check-ins on days no longer due are kept but do not count. Week completion is
completed due days over due days from the week's first day to today (or its last day for an earlier week), rounded down. Reminders use
`AlarmManager.setWindow(RTC_WAKEUP, …, 10 minutes)`, so they can come late; only the next due one is armed, and its
delivery arms the following one. A habit already done that day is not notified. Boot, locked boot, an app update, a manual
clock change and a time-zone change re-arm them all. `HabitNotificationActivity`, opened by Open, is not Direct Boot aware.
There are no habit widgets or tile.

**The wake-up report** (`ui/report/`, `domain/stats/WakeReportStats.kt`) needs no isolation of its own: it reads the
history through `HistoryRepository.observeSince` (120 days) and changes no schema, database or engine code. A day's
wake-up is the earliest ring that first fired between 03:00 and 15:00 and ended in a real dismissal; time to wake up is
the epoch difference from that occurrence's first ring to the dismissal, so snoozes count and DST does not distort it.
Rows sharing alarm and scheduled time are one occurrence, so a backup ring extends the same wake-up. A day with only
missed or Emergency-stopped morning rings has no wake-up, a ring still going is "still ringing" until it is decided, rings
outside the window appear in the daily report but never make a wake-up, and test alarms and timers never reach the
history. A dismissal whose still-awake check failed still counts as the wake-up; the failed check is shown and still
breaks the streak in `WakeStats`, which is unchanged. The average wake-up time is a circular mean of clock times (23:50 and
00:10 give 00:00; opposite times give none). The chart's axis fits the week's times (30 minutes or 15 % padding, at least
two hours, wrapping past midnight when it must). Days are assigned in the zone in force when the report is built, except
where the calculator's per-ring zone resolver is used; durations are always epoch differences. Weeks go back as far as the
120 days observed. The three Report sections share `ReportWeekPicker`, and all three, with the Habits screen, start their
weeks on the "week starts on" setting (`AppSettings.firstDayOfWeek`, the locale's first day by default).

**Backups.** The backup file (format version still 1) gains an optional top-level `habits` object holding `habits`
(`id`, `name`, `icon`, `colorIndex`, `daysMask`, `reminderMinutes`, `createdEpochDay`, `sortOrder`) and `checkIns`
(`habitId`, `epochDay`). `WakeJson` ignores unknown keys, so older versions read a new file. A file without `habits` leaves
habits alone; one with it replaces all habits and check-ins, even with an empty list. Sanitising bounds counts, text,
palette indices, masks, reminder minutes, dates and order, assigns safe ids, relinks check-ins, drops orphan, duplicate and
pre-creation ones, and reports what it changed through the usual backup warnings; reminders are re-armed after a restore. Restore rolls each database back on failure where it
can, but there is no transaction spanning `wakenudge.db` and `habits.db`. Sleep data and the sleep-sounds mix are never
exported, and the app's `allowBackup="false"` and exclude rules already cover the new files.

Two rules of `BackupSanitizer` apply to the whole file. **Ids** are taken from a file only from 1 to 1,000,000,000
(`MAX_ID`), far above anything the app numbers itself. `alarms`, `alarm_groups`, `alarm_events` and `habits` are
`AUTOINCREMENT` tables: once one has held the largest 64-bit id, SQLite refuses every later insert that needs a new id,
and remembers that after the row is deleted. An alarm, group or habit with an id outside the range is renumbered like a
duplicate (check-ins follow their habit; an alarm that pointed at a renumbered group loses its group with the usual
warning), a fresh id stays inside the range, and a history row outside it gets 0, which lets the database number it.
**The new-alarm defaults** are copied (`s.defaults.copy(...)`), not rebuilt field by field, so the default level
(`AlarmDefaults.level`) survives a restore and a field added later is carried over; a level that names none (Custom,
only possible in an edited file) restores as Normal and counts as an adjusted value.

**Smart wake: the one path from sleep tracking to the alarm** (`domain/sleep/SmartWake.kt`, `engine/sleeptrack/SmartWaker.kt`).
Off by default; the choice (0, 10, 20 or 30 minutes) is `SleepPrefs.smartWakeMinutes`, with sleep tracking's other
setting and not in a backup. After each 30-second epoch is stored, `SleepTracker.tick` asks `SmartWake` whether the next
alarm (`AlarmScheduler.nextAlarm`) is due within the window, not past it, and whether the sleeper is stirring: the
night's estimate must have found sleep onset (its ten calm minutes), those ten minutes must be over, and since then there
must be a restless epoch in the last minute or two twitches in the last two minutes, judged against the night's own noise
floor, with readings in the newest epoch so a silent sensor decides nothing. That is the same movement rule of thumb as
the night's estimate, not a measurement of sleep stages. It acts at most once a night (`smartWakeDone`), never once the
night is ending, and never while a ring, a timer or another alarm's sunrise glow is on. The next alarm's own silent glow
is not in the way (`SmartWaker.unobstructed`): it is on for the very minutes smart wake is for, so with a lead-in as long
as the window smart wake could never act, and the engine already turns a glow into the ring when the alarm fires. Every
check runs inside `runCatching`; a failure is logged and the alarm rings at its time.

Why it is safe: `SmartWaker` never calls `RingController` and takes none of its locks. `ringNow(alarmId, at)` checks that
the alarm is armed for exactly the time the tracker looked at (`RuntimeState.registeredTriggers`, and its `ALARM` trigger
registered) and then asks `AlarmManager` for an alarm-clock trigger of kind `SMART_WAKE` for "now", carrying the alarm's
own time. It goes through `AlarmManager` because that is how a ring may start: the delivery of an alarm-clock trigger
carries the system's leave to start a foreground service from the background (Android 12 and later), which a
`PendingIntent` sent by the app itself does not. Sent that way (`PendingAlarms.sendNow`, now removed), the early ring
could begin with the fallback notification's tone and a start-failure warning and reach the ring service only through
the retry. Android delivers a trigger set for "now" a few seconds later (not timed on a phone).

`TriggerHandler` hands it to `onAlarmFired(id, at, early = true)`, which rings it only if the alarm is still armed for
exactly that time; a request that arrives after the alarm was moved, switched off, skipped or rung does nothing. From
there the engine decides as for the alarm's own trigger: it ignores a disabled or deleted alarm, re-arms the next
occurrence (or switches a one-time alarm off), and `history.findOccurrence(alarmId, scheduledAt)` turns a second
delivery of the same occurrence into a duplicate. The history records the alarm's scheduled time, as for any ring. The
alarm's own registration is not touched by the request, so if the early trigger is lost or refused the alarm rings at
its time: the alarm's own time stays the latest it can ring. That holds for a ring that is slept through as well. An
early ring cannot time out before the alarm's own time, its timeout counts from that time and so do its backups (see
"Ring timeout"), so it is one continuous ring from the early moment through the alarm's time, not a ring that ends and
another that starts. After it, the scheduler passes over the occurrence that already rang (see "Scheduling"). For all
this the tracker also keeps tonight's epochs in memory (at most 16 hours of them, under 2,000).

**Automation events: a read-only observer** (`engine/automation/`). `AutomationBroadcaster` is started once by
`WakeNudgeApp` on the app scope, like the torch flasher. Only while `AppSettings.automationEvents` is on (off by default)
it collects `RingSessionStore.session` read-only on `Dispatchers.Default`, so none of its code runs inside the call that
changed the ring. It never calls `RingController`, never takes its lock, never writes anything, and catches everything,
logging with `android.util.Log` (tag `Automation`), never the alarm database's diagnostics table. Which change sends what
is plain Kotlin in `AutomationEvents.kt`: `RingTransitions` turns session values into steps, treating one (alarm id,
timer id, history row) as one ring however often it updates, never announcing the sunrise glow or timers; `RingOutcome`
reads the ring's history row 1.5 s after the ring went away (once more after 5 s if it still says ringing with no snooze)
and maps it to `ALARM_DISMISSED` (with `emergency_stop` for Emergency stop), `ALARM_SNOOZED` or `ALARM_MISSED`, sending
nothing when the row is unreadable, missing, of another alarm or never catches up, since a wrong event is worse than none;
`WakeCheckWatch` follows the 20 most recent history rows (`HistoryRepository.observeRecent`) and sends a pending
still-awake check once it passes or fails, taking the first list it sees only as its starting point so switching the
feature on never replays old checks. `SnoozeDismissalWatch` follows the same list for what no ring session shows: a
snoozed alarm dismissed with no ring on screen (Dismiss on the snoozed notification, or the alarm switched off or deleted
while its snooze waits). When a row that was ringing with a snooze turns dismissed or Emergency stopped it sends
`ALARM_DISMISSED`; a missed row, or a row that now describes another ring, sends nothing. The ring's own outcome read and
the history can both see one dismissal, so each asks `claim(eventId)` and it is sent once; a ring of that row being
announced again makes its next dismissal a new one. Its first list is only a starting point too, except that when the
feature was already on as the process started, a snoozed alarm dismissed since then is sent, because the tap on Dismiss
may be what started the process. The broadcasts are implicit, unprotected `sendBroadcast` calls with the actions
`com.riyadm.wakenudge.action.ALARM_RINGING`, `ALARM_SNOOZED`, `ALARM_DISMISSED`, `ALARM_MISSED`, `WAKE_CHECK_PASSED` and
`WAKE_CHECK_FAILED` (the same in every build) and the extras `alarm_id` (long), `label` (String, empty when none),
`scheduled_at` (epoch ms; the original time for a snooze or backup ring), `test` (boolean), `ring_kind` on
`ALARM_RINGING` (`primary`, `snooze_return`, `backup`, `wake_check_rering` or `test`), `snooze_until` on `ALARM_SNOOZED`
and `emergency_stop` on `ALARM_DISMISSED`. Test alarms are sent with `test=true`; one that goes away is always sent as
`ALARM_DISMISSED`. Since Android 8 an implicit broadcast reaches only receivers registered at runtime, not ones declared in
a manifest; Tasker's "Intent Received" event, MacroDroid's "Intent Received" trigger and the Home Assistant companion
app's intent sensor are documented to register at runtime (not checked on a phone). The setting describes this installation, so,
like the update-check fields, a backup does not record it and a restore keeps the phone's value
(`withUpdateStateOf` / `withoutUpdateState`). Limits: a ring that comes back after a restart is announced again; an
outcome is lost if the process dies in the 1.5 s before it is read; a still-awake result can be missed if the process was
ended while the check was pending; a snoozed alarm's dismissal from its notification is lost if the process dies
before the history is read.

**Sleep export** (`domain/sleep/SleepCsv.kt`). Export my nights writes, to the document the user creates through
`ActivityResultContracts.CreateDocument("text/csv")` (named `wakenudge-sleep-YYYY-MM-DD.csv`), one header row and one row
per finished night, oldest first: the date the night ended, start and end in ISO 8601 with each moment's own offset,
time in bed, asleep, to fall asleep and awake after falling asleep, deep, light, REM and awake minutes, the score, and
`yes` columns for short, no estimate and microphone used, plus the snore clips still kept. Durations are whole minutes
rounded half up; estimated columns are empty, not 0, when there is no estimate. RFC 4180 quoting and CRLF line ends, text
starting with `=`, `+`, `-` or `@` written as text, a fixed English header and plain ASCII. No audio, epochs or raw
movement. It reads `sleep.db` and writes nothing back.

**Sleep debt** (`domain/sleep/SleepDebt.kt`, `ui/sleep/SleepDebtCard.kt`). `SleepDebt.of(nights, needMinutes, today,
zone)` looks at today and the 13 days before it. A night belongs to the day it ended (`SleepWeeks.nightDate`, as in the
weekly report). A day is tracked when it has a session that is not short, has an estimate and has sleep found in it
(`latencyMs` not null: the estimator saw the ten calm minutes of sleep onset); naps with an estimate on
that day are added to it, and a day with only a nap is left out, so a 40-minute nap cannot read as a day of 40 minutes'
sleep. A session of an hour or more in which no sleep was found still has an estimate, with zero time asleep; it says
the tracker saw no sleep, not that there was none, so like the sleep score it does not make its day a tracked one.
Untracked days are left out, never counted as no sleep. The debt is the sum over tracked days of (need − asleep),
floored at zero only as a total, so a long night pays back some of a short one. Fewer than 5 tracked days gives no number,
only the count so far. The need is the existing `BedtimeSettings.sleepGoalMinutes` (already in the backup, sanitised to 2
to 18 hours); the card's stepper writes it in 15-minute steps from 5 to 11 hours, and a stored value off that grid is
shown as it is and comes back onto it with the first step. Nothing else reads that field, so the stepper does not
re-plan the bedtime reminder. The card reads `sleep.db` and writes nothing to it; the window starts from the day the Sleep
screen was opened.

**Breathe** (`domain/sleep/BreathPacer.kt`, `ui/breathe/BreatheScreen.kt`, `BreatheRoute`). The pacing is
`BreathPacer.phaseAt(elapsedMs, rhythm)`, pure arithmetic on the time since Start (`SystemClock.elapsedRealtime`), so a
slow frame or a recomposition cannot put it out of step. A session is a whole number of breaths, the number closest to
the chosen 1, 3 or 5 minutes, so it always ends after an out-breath or the hold after it. Its life cycle:
- **Screen on only during a session**: `View.keepScreenOn` on the Compose view, set while a session runs and cleared when
  it ends, is stopped or the page goes. No window flag, no wake lock, no service.
- **Leaving ends it**: on `ON_STOP` (Home, another app, the power button, a ring screen on top) the session is reset to
  the start page, so nothing runs or vibrates in the background. `MainActivity` handles rotation itself, so turning the
  phone does not stop it.
- **A ring closes it**: `BreatheViewModel` reads `RingSessionStore.session` and nothing else of the alarm engine, and the
  page closes as soon as it is non-null, also when it was opened during a ring. That collection is deliberately not
  lifecycle-bound, so the page closes behind the ring screen; the route's `onClose` pops only its own back-stack entry,
  and no `dropUnlessResumed` is used, which would drop the close while the ring screen covers the app.
- **No sound**, so it works over sleep sounds; a `WakeHaptics.click` on each phase change and at the end, following the
  app's Haptic feedback setting. With reduced motion or a screen reader on (read when a session starts) the circle stays
  still and a text countdown is shown; the phase word is a polite live region, the countdown is not.
- If Android ends the process in the background during a session, the restored page can show "Done. Good night." briefly
  and close, since its saved start time is in the past.

**The microphone's second user: the alarm-sound recorder** (`data/extras/MicTake.kt`, `ui/edit/SoundRecorderViewModel.kt`).
Apart from sleep tracking's `SoundMonitor`, the only code that opens the microphone is `MicTake`, one take for a recorded
alarm sound: `AudioRecord` from the `MIC` source, mono 16-bit at 44.1 kHz (48 or 16 kHz if refused), at most 30 s. It is
used only by the recorder sheet's view model, in the foreground: no service and no foreground-service type, `ON_STOP` ends
a take and keeps nothing, and closing the sheet stops the microphone. A take is used once and `stop()` is final whenever
it comes: before `open()` the microphone is not opened at all, and a stop that arrives while it is still opening on the
IO thread (that takes a moment) has the microphone that has just opened released instead of used. The hand-over is
guarded by a lock, so the stop and the open cannot pass each other; before, such a take listened for its full 30 s with
the samples thrown away. The `AudioRecord` sits behind a small `Mic`/`MicSource` interface in `MicTake.kt`, so this is
tested on the JVM. `RecordedSoundRules.micRefusal` refuses to start a
take while any ring session exists (the silent sunrise glow included) or sleep tracking runs (`SleepTracker.status` is
`Running`); a running take stops the moment either starts and is thrown away, and a ring also stops the take's playback.
The view model only reads `RingSessionStore.session`, collected on `Dispatchers.Main` (dispatched), like sleep tracking.
`RecordedSoundGuardTest` pins all of this: only `SoundMonitor` and `MicTake` construct an `AudioRecord`, only
`SoundRecorderViewModel` uses `MicTake`, and the recorder and its clean-up never write the ring or reach
`RingController`. Where the recording goes is under "Recorded alarm sounds" in "Alarm options" below.

**The bedtime tag** (`domain/sleep/BedtimeTag.kt`, `engine/sleeptrack/BedtimeTagStore.kt`, `ui/sleeptrack/BedtimeTag*.kt`).
A tag carries one NDEF external record, `<application id>:sleep`, with a version byte and a random 128-bit token, and,
where it fits, an application record so that no other app is offered it. Android opens `BedtimeTagActivity` for it. That
activity is exported, so any app can send the same intent with anything in it: it compares the token in constant time and
passes only a yes or no to Track my sleep through `BedtimeTagInbox`, in memory, never in an intent, and dropped after 30
seconds. `BedtimeTagPolicy` then decides, and has no outcome that stops tracking: an alarm that is on comes first
(nothing opens), then the token, then a running night, then a pending snooze, then 15 minutes after a night or an alarm
ended by hand (Android reads a tag again when a phone lying on it is unlocked), then the same permissions the Start button
asks for. Tracking starts from the visible screen, as the button does. The token is in no backup, so a restored phone has
no bedtime tag. The NFC mission keeps reader mode on until its screen is gone and lets go of a tag with
`NfcAdapter.ignore`, so a mission tag that is the bedtime tag too does not start tracking as the alarm ends.

**Sleep from Health Connect** (`domain/sleep/HealthSleep.kt`, `data/sleep/HealthSleepSource.kt`, `HealthConnectSource.kt`,
`SleepNights.kt`). `HealthConnectSource` is the only code that touches the library, behind an interface with a fake in the
tests. It can only read, and only sleep. `HealthNights` drops impossible sessions, picks one app per night (stages first,
then the longest sleep) and joins a night this phone tracked too: times and stages from the other app, sounds and clips
from the phone, unless the other app saw less than half of the sleep the phone did. The screens show the phone's own
nights at once and add the others when they arrive. Nothing read is stored, exported or backed up. A night's
`notRecorded` lists the score parts it has no data for; `SleepScore` leaves those out and scales the rest to 100, and
gives a night of the phone's own the same score as before. Smart wake never sees any of this, and
`HealthConnectGuardTest` keeps the export, the backup and the engine away from it.

**The world clock widget** (`widget/WorldClock*.kt`). Time and date are `TextClock`s with the city's zone, so the launcher
ticks them. Only the "Tomorrow, +5 h" line is text of the app's own: `WorldClocks.nextChange` works out when it can next
become untrue (midnight in a city, a clock change there or here) and `SurfaceRollover` redraws then, with an alarm that
does not wake the phone. Without a world clock widget no such moment is armed. What each widget shows is kept by widget id
in `WorldClockChoices`, with the zone and the name, so a clock deleted in the app stays on the widget.

**Release builds.** `verifyReflectiveConstructorsRelease` also checks the constructors of `SleepDatabase_Impl`,
`HabitDatabase_Impl` and `SleepSoundsDatabase_Impl` (the last also has a keep rule in `app/proguard-rules.pro`). It
checks the widgets' too. Glance creates a widget button's `ActionCallback` by name with its no-argument constructor when
the button is tapped, and its own consumer rule keeps the class but names no members, so R8 removed the constructors of
`SkipNextCallback`, `UndoSkipCallback` and `ToggleAlarmCallback`: in a minified build Skip next, Undo skip and the alarm
list widget's switches did nothing, and Glance caught and logged the `NoSuchMethodException`. `proguard-rules.pro` now
has `-keep class * extends androidx.glance.appwidget.action.ActionCallback { public <init>(); }`, and the check list
holds the three callbacks (it failed on them before the rule) and the four widget receivers
(`NextAlarmWidgetReceiver`, `ClockWidgetReceiver`, `AlarmListWidgetReceiver`, `WorldClockWidgetReceiver`), which Glance
also creates by name and the manifest keeps today. Debug builds are not minified, so only a release build shows this.

## Alarm options, as the user sees them

**Levels.** Each alarm is Easy, Normal, Hard or No mercy, or Custom when its details differ from all four. The level is
never stored: `HardnessPresets.levelOf` works it out from the concrete settings, and `HardnessPresets.apply` sets every
field a level owns (`OWNED_FIELDS`) and leaves the rest (`NOT_OWNED_FIELDS`: sound, time, rules, which missions, the
rotation, the torch). The engine never reads a level. Easy has no mission; picking it puts the alarm's missions aside in
the editor so a harder level gives them back. A level that needs a mission keeps the alarm's own, or gets the Mixed
rotation (Focus Tap, Memory and three sums, one each morning). Adding a mission to an Easy alarm moves it to Normal,
removing the last one moves Normal to Easy, and Hard and No mercy refuse to lose their last mission
(`HardnessPresets.afterMissionChange`). Picking No mercy asks once, the first time ever (`AppSettings.noMercyConfirmed`).

**Editor** (`ui/edit/`): label, time, repeat, "How hard?" (`HowHardRow.kt`), mission, sound, then More options, which holds
the collapsible groups of `EditCategories.kt`: volume and vibration, snooze, stopping it, if I try to get out of it, voice
and light, still up?, and schedule rules (with the group). Every per-alarm field has a plain control there except
`powerGuard`, which belongs to a feature that was not built and is shown nowhere. "Use the phone's alarm volume" is its
own switch, not the slider's lowest position, and "Keep ringing until I finish the mission" is a switch, not a step below 1
minute. Sliders exclude themselves from the system back gesture (`systemGestureExclusion`), since they sit near the edge.

**New alarm defaults** are only a level (`AlarmDefaults.level`, Normal unless changed), a sound (Surprise me on a new
install) and the vibration; `AlarmDefaults.newAlarm` applies the level. An alarm set by voice without the editor is Easy.
A voice request (`SET_ALARM`, `SET_TIMER`) is acted on once. When a task is started again from Recents after its
activity finished, Android hands it the intent that first opened it, extras included, marked
`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`; `MainViewModel.handleLaunchIntent` takes the launch intent as a request only when
the activity is not restored from saved state and the intent is not such a replay (an intent that cannot be read is not
acted on), so a voice timer is not started, or a `SKIP_UI` alarm saved, a second time. A request that reaches the open
app (`onNewIntent`) is always acted on. A task reopened from Recents therefore opens on the normal start page.
How an alarm behaves while it rings (volume keys, coming back to the screen) is set per alarm; Settings has no page for it.

Choosing a tone in the sound picker plays it immediately (`SoundPreviewer`, alarm stream, stopped whenever the picker goes
away).

**Recorded alarm sounds** (`domain/extras/RecordedSoundRules.kt`, `data/extras/RecordedSoundStore.kt`,
`data/extras/RecordedSoundJanitor.kt`, `ui/edit/SoundRecorderSheet.kt`). "Record my own…" sits under "More sounds" in the
alarm editor's and the new-alarm defaults' sound picker (`SoundRow` passes `allowRecording = true`); the timer sound
picker does not offer it.
- **Quality gate and levelling** (pure, `RecordedSoundRules`): the first and last 150 ms (the taps on Record and Stop)
  are cut; under 2 s is "Too short", a loudest 50 ms below -40 dBFS is "Too quiet"; otherwise it is peak-normalised to
  29,000 with the gain capped at 16x (+24 dB), so a quiet room's hiss is never boosted into the alarm. It is encoded with
  `ClipEncoder` (AAC-LC `.m4a`, 64 kbit/s for recordings), written as `.tmp`, synced, then renamed.
- **Storage**: credential-protected `filesDir/recorded_sounds/<32 hex>_<seconds>.m4a`, like the ring pictures (a voice
  is personal data). The length is in the file name, so the label needs no file read.
- **URI**: the alarm keeps it as an ordinary custom sound, `SoundSource.CUSTOM` with a `file://` URI in
  `SoundSettings.uri`. `AlarmAudioEngine.prepare` opens it with `MediaPlayer.setDataSource(context, uri)` inside the app's
  process, so the ring engine has no special case for recordings and no provider is needed; nothing passes the URI out of
  the process. `RecordedSoundRules` accepts as a recording only a `file://` URI whose last folder is `recorded_sounds` and
  whose name is one it makes.
- **Fallback**: when the file cannot be opened (before the first unlock after a restart, deleted, or a restore on another
  phone) `prepare` returns null and the usual fallback chain plays the bundled default tone, then the system alarm tone,
  then the beeper, and Alarm Health reports that a backup sound was used. The editor reads "Recording missing" when the
  file has gone (`RecordedSoundStore.isPresent`, off the main thread). `RecordedSoundGuardTest` fails if the engine starts
  special-casing recordings or loses the default-tone fallback. Device-protected storage would let a recording play before
  the first unlock; credential-protected was chosen for privacy.
- **Clean-up**: `RecordedSoundJanitor`, modelled on `RingPictureJanitor`, runs from `WakeNudgeApp` on `Dispatchers.IO`
  once at start and 3 minutes after the alarms or settings last changed (longer than any Undo). It keeps every recording
  used by any alarm (enabled or not, a single sound kept while another mode is picked, or a playlist entry), the new-alarm
  default sound, the timer sound and the alarm ringing now; a recording no longer used goes at the next sweep, one never
  used (and a `.tmp`) after a day, one dated in the future is kept. Locked storage lists nothing, so nothing is deleted
  before the first unlock, and any error deletes nothing. The recorder deletes its own unused takes.
- **Backup**: never the file, only the URI, which `BackupSanitizer` keeps unchanged so a restore on the same phone still
  finds it; the restore warning about sounds from the old device counts recordings too.

**Nap alarm** (`domain/scheduling/NapAlarm.kt`, `ui/alarms/NapSheet.kt`). The Nap button beside Add opens a sheet of
lengths (15 to 90 minutes, 20 picked) and Start sets an **ordinary one-time alarm**: nothing new in the engine, database
or backup. `NapAlarm.create` builds it from the new-alarm defaults as the editor does: the time is now plus the length
rounded up to a whole minute, pinned to that date (`oneTimeEpochDay`), labelled "Nap", `deleteAfterUse` on,
`ignoreVacation` on and `respectExceptions` off, so vacation and exception days cannot swallow it. The level is the
default level capped at Normal (`NapAlarm.levelFor`: Easy stays Easy, everything else is Normal), so a Hard default
cannot edit-lock a 90-minute nap for its whole length or take away Emergency stop. `AlarmsViewModel.startNap` saves it
through `AlarmActions.save`, the editor's path (store, `AlarmScheduler.schedule`, `SurfaceRefresher.refreshAll`), in the
non-cancellable `persist` scope; Undo is `AlarmActions.delete`. A dismissal deletes it as for any `deleteAfterUse` alarm;
an Emergency stop, a timeout or a miss leaves it switched off in the list. In the repeated hour of a fall-back an alarm's
wall time cannot name the second occurrence, so `NapAlarm.ringAt` picks the closest storable minute, earlier rather than
later, and the sheet and snackbar show the minute actually stored. `LockCoverageTest` classifies `startNap`, `undoNap`
and `napRingsAt`. Extra Loud is a strength (`VolumeSettings.extraLoudPercent`) that `VolumePlanner` turns into a proportion of the full
boost, and it is never applied on headphones while hearing protection is on.
