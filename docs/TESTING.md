# Testing

An alarm clock is judged on the one morning it fails, so testing is split by what can be proven where.

| Layer | Where it runs | What it proves |
|---|---|---|
| **JVM unit tests** (1517, from the result XML) | Your computer | Scheduling maths (including DST), snooze/edit-lock/sleep-planner policies, volume and hearing-safety planning, stats and the weekly wake-up report, every mission's core logic, backup encode/decode/sanitise (habits included), health evaluation, widget/tile text, and the ring state machine, trigger handling, scheduler, system-event handling and crash rescue against storage that fails (full disk, unreadable database, OS that refuses); sleep stage estimation and snore detection, sleep-sound synthesis, habit streaks and reminder planning; smart wake, the light mission, the after-dismiss app and ring-picture rules, automation events and the sleep CSV; repeat patterns, recorded-sound rules, sleep debt, breathing pacing and the nap alarm; and the fixes from the bug hunt (a ring kept quiet by a call, a ring whose start is on its way, smart wake's early ring, a wrong clock, the ring screen handed from one ring to the next); and the world clock widget's words, layout and redraw times, the bedtime tag's token and rules, and nights from Health Connect |
| **Fuzz tests** (14, part of the JVM tests) | Your computer | 20,000 seeded random alarm/clock/zone combinations never crash the scheduler or yield a time in the past; corrupted and hostile backup files are rejected or sanitised, never half-applied; random commands from stale buttons, keys and forged claims never end a ring whose missions are unfinished |
| **Instrumented engine tests** (183, with the migration, update-state and widget tests, the 10 sleep and habit storage tests, the 4 smart wake tests, the 3 of `RecordedSoundInstrumentedTest` and the version 6 to 7 and 1 to 7 migration tests; and the 4 of `WidgetsDrawInstrumentedTest`) | A real device | The real `AlarmManager`, Room, DataStore and audio stack: registration, firing, snooze, wake-check, timers, collisions, recovery, concurrency; plus the reliability audit: real playback attacked (focus stolen, player paused/killed/erroring, slow or missing sound, playlists, headphones), the real `RingService` without any ring screen, and failing storage, a refusing OS, clock changes and crashes mid-ring |
| **Instrumented UI tests** (110, 22 of them for the update popup and the About screen, one for sleep sounds, `RingPictureUiTest`, the 4 of `BreatheUiTest`, and the 6 of `RingTakeoverUiTest`, the 4 of `BedtimeTagUiTest` and the 5 of `HealthConnectUiTest`) | A real device | Ring screen, mission flow, slide-to-dismiss (incl. RTL), font scales 0.85–2.0, hostile labels, unusable missions getting a backup mission (never Continue), Emergency and the way out by click action at font scale 2.0 |

Run the JVM tests with `./gradlew :app:testDebugUnitTest`. For the instrumented tests see the warning in the README:
**target exactly one device**.

## "How will real people break it?" suites

`AbuseFuzzTest`, `AbuseInstrumentedTest` and `RealWorldInstrumentedTest` encode the ways alarms actually fail. Each test
began life as a question; the ones that found real bugs are marked ✱ and were fixed.

- ✱ Deleting or disabling an alarm while it is snoozed or has backup rings pending left a **ghost snooze** that rang later.
- ✱ **One corrupt alarm** (hour 99 in a restored file) aborted scheduling of every alarm.
- ✱ **More than 500 alarms** crashed the app on the OS alarm limit.
- ✱ **Two alarms in the same minute**, or an alarm and a timer together, hijacked each other.
- ✱ A timer stuck in `RINGING` after the process died stayed stuck.
- ✱ An **expired vacation mode** flag persisted and silently kept alarms off.
- ✱ **Slide to dismiss was impossible in right-to-left languages.**
- ✱ The editor **re-enabled** an alarm the user had switched off; label truncation could **split an emoji**.
- ✱ After a reboot or app update, **snoozes and backup rings were lost** (found by reinstalling on the device mid-snooze).
- ✱ A replayed trigger for an occurrence that is already on screen or snoozed rang again.
- ✱ A fresh install had no safety-net watchdog until the first reboot.
- ✱ Reliability audit (found by reading the engine, then pinned by tests; the JVM ones were checked by breaking the fix and watching the test fail):
  - A **ring that ended while its sound was still loading** started playing afterwards for an alarm that was already over.
  - A **MediaPlayer error on the default tone** left the alarm silent; a **player paused by another app, or dead**, stayed that way.
  - A **playlist track that had been deleted** ended the sound when the previous one finished.
  - A **song that never finishes opening** (cloud drive, stalled card) delayed the alarm for as long as it blocked.
  - **Headphones plugged or pulled mid-ring** left the volume (and the hearing cap) as it was for the old output.
  - A **full disk or unreadable database** at the moment an alarm fired, snoozed or was dismissed could stop it from ringing
    (or from stopping); an alarm the OS held but the database had lost was ignored.
  - A **corrupt settings file** failed every read, and with it the ring.
  - A **snooze the OS refused** silenced the alarm and never brought it back.
  - A **crash in the ring screen** took the sound down with it, and a ring service destroyed mid-ring left an orphaned session
    that made every later alarm wait behind it.
  - A **refused foreground-service start** left only a silent notification.
  - An alarm **made overdue by the clock being set forward** was moved to tomorrow by the reschedule instead of ringing.
  - A **refused `setAlarmClock`** left the alarm unarmed with nobody told.
- ✱ Second audit: every engine path and screen read again as a half-awake user would break it (each fix has a test):
  - **A force-stop** (or a phone maker's "clean up") made Android forget every alarm, and nothing re-armed them until a
    reboot. The next app start now notices and re-registers everything.
  - Switching on one alarm of a **switched-off group** armed only that alarm, although the whole group came back on;
    **deleting a switched-off group** made its alarms ring.
  - A **typed time** was saved as another one: the wheels reported every row they glided past (06:45 typed over 07:00
    was saved as 06:55, reproduced on the device before the fix). A locked editor's wheels still turned.
  - An editor left open while its alarm rang **re-enabled** the finished one-time alarm on save, undid a skip, or
    re-created an alarm that had deleted itself; a double-tapped Save created **two alarms**.
  - **"Skip next" tapped twice** skipped the following day too; moving an alarm later kept a skip meant for the old time.
  - A **Stop or Dismiss that arrived just after another ring took over** ended that ring (missions skipped); volume keys
    during the **silent sunrise glow** armed a snooze, or deleted a delete-after-use alarm before it rang.
  - The **ring timeout and the backup** fall due in the same second by default: the timeout could end the ring the
    backup had just taken over, and stopping the service could drop the backup's start.
  - A **queued second alarm** kept the first alarm's sound, vibration and voice after the first was dismissed.
  - After a crash, Android **redelivered rings the user had already handled**, and they rang again.
  - A timer **started again while it rang** was reset to idle when the ring ended, so its countdown never rang.
  - **Delete-after-use** alarms never got their still-awake check.
  - **Rotating, or tapping Back,** mid-way through a chain of missions started it over; in landscape on a large screen
    the mission area had no height.
  - A QR or photo mission whose **camera was refused, broken or busy** had no Continue button.
  - A **restore** could bring back an old alarm's snooze and ring a restored alarm with the same id.
  - After a **reboot**, an alarm due in the second before the reschedule was lost; after an **app update**, one due
    during the install was never rung or reported.
  - On **Android 12** with "Alarms & reminders" off, alarms became inexact (up to an hour late) while Alarm Health said
    they were not affected.
  - Missions that were **too hard to be fair half asleep**: maths (easy was 87 + 56), a fully shuffled 15-puzzle,
    pattern lines that pass 5 dp from other dots, 90-character typing phrases, a photo match that failed when the
    reference was taken under a lamp and the alarm rang in daylight.
- ✱ Third audit (JVM tests in `ThirdAuditFixesTest`, each watched failing first; not yet run on a device):
  - A **snooze across a restart or force-stop** stayed silent if the alarm first rang more than an hour earlier: start-up
    housekeeping, which runs before the reschedule, closed the ring as missed and the restored snooze found nothing to ring.
  - An **ignored "Still awake?" re-ring** rang again hours later, when the next reschedule re-armed a spent deadline.
  - **"Wake now"** on a snoozed test alarm did nothing and stuck its notification; with an unreadable history it cancelled
    a real snooze without ringing.
  - **Dismiss on a snoozed alarm's notification** skipped the still-awake check and did not delete a delete-after-use alarm.
  - A **timer finishing with a full disk or an unreadable database** stayed silent.
- `HardnessPresetsTest`: each level sets exactly the plan's level table, which the test holds a second time as literal
  data, so a typo in `HardnessPresets` fails; fields no level owns are kept; a round trip for each level; every owned field
  changed gives Custom and changed back gives the level again; today's default `Alarm()` is Easy; a new alarm is Normal
  with the Mixed rotation and a new install's sound is Surprise me; settings saved before levels read as Normal; the
  mission rule (a mission on Easy moves to Normal, the last one off Normal moves to Easy, Hard and No mercy refuse) and
  Easy putting missions aside. A reflection test over `AntiOversleepSettings`, `VolumeSettings`, `WakeCheckSettings` and
  `SnoozeSettings` fails when a field is added that is neither owned by the levels nor listed as not owned. The table
  check was watched failing with one value changed. `MainViewModelTest`: an alarm set by voice without the editor is Easy.
- ✱ Found running every instrumented class on a Pixel 6: **timer commands arriving together** (start, pause and add a
  minute from the notification and the screen at once) could leave a running timer with no trigger, or a paused one with
  a trigger still armed. Commands now run one at a time (`TimerCommandRaceTest`, which fails without the lock, and the
  instrumented `parallelTimerCommandsNeverLeaveAnOrphanTrigger`).
- `RingTrapTest` takes each level's settings (taken from `HardnessPresets`, plus a Custom one at a restored file's
  extremes) and every mission through its real exits after any number of restarts, and every
  limit a restored file can hold through restarts to the end: it fails if a ring has no way to end. It also takes every
  level, every mission and every reason a mission can fail (`FallbackReason`) through the backup mission; every level's way
  out (hold, or the chain after its delay, also after a restart); safe mode, where a mission alarm ends only with the plain
  screen's sums; six Emergency pauses; and, with the way out removed, says explicitly that the only exits left are the
  backup mission for a detected failure and the restart cap. Each level exactly as the editor makes it, Mixed rotation and
  backup ring included, ends with its missions and by its way out, also after a restart.
- `SensorDetectorsTest`: shaking and walking are synthetic streams whose every cycle varies like a person's; a machine
  (the same streams without variation) stops counting once its rhythm is known, at every difficulty and pace tried, also at
  rates faster than the shake detector's dead time, and a person shaking or walking evenly still counts in full.
  `CadenceGuardTest`: nothing judged before ten events, an alternating but exact pattern caught, a pause starting over. The
  machine tests were watched failing before the guard. `TorchFlasherTest` (virtual time): once a second and never faster,
  never touched with the setting off, before the ring is ignored, for a timer or a sunrise, off for a camera mission, a pause
  or a mute, and put out when the ring ends; changing the rate or dropping the "ignored" condition was watched failing.
  `StatsTest` adds "How it went". `MissionInfoTest`: "I can't do timed or physical missions" hides exactly those missions and
  makes chains sums and typing. `NoTimedMissionsUiTest` (passes on the Pixel 6): the picker and the still-awake
  check's sums.
- `CategoriesAndPickerUiTest` and `LevelsEditorUiTest` (pass on the Pixel 6): picking each level sets and names
  it, a changed detail shows Custom, the protection line under Hard opens the setup, the slider never reaches "use the phone's
  alarm volume", "Keep ringing until I finish the mission" is a switch and "Stop ringing after" stops at 1 minute, the way out
  is Hold, Tasks or (after a rehearsal and a warning) None, every level and option fits 360 dp at font scale 2.0, the real
  editor saves each level as that level, and an old alarm opened and saved without edits is unchanged.
- `FallbackChainTest`: the backup length for every reason at every level, never empty or endless whatever a file says, no
  step harder than MEDIUM, no multi-digit multiplication over 2,000 seeds. `WayOutAndEmergencyTest`: the hold, the chain
  opening after its delay and counted one task at a time across a restart, the way out removed, pause counting (two silent,
  then the sound stays) and its expiry. `CallPauseTest`, `SensorAndCameraWatchTest` (silent sensors, a black camera with
  the torch tried, a dark room that is not a dead camera). `NoContinueTest` fails if a Continue string or `MissionWayOut`
  comes back.
- `ResurfacePolicyTest`: the pull-back table second by second (1, 1, 1, 5, 10 s backoff and its reset after a minute, a
  ring that never had a screen, only a heads-up without the permission or while locked, nothing over a call, a pause or a
  permission dialog, the screen lit 3 s after it goes off, an SOS of three presses holding everything off for a minute,
  the first showing of a ring's screen not spending the backoff). `RingScreenFrontTest`: what "in front" means, in the order
  a Pixel 6 reported its callbacks (the Overview over a resumed screen only takes its input away and is announced; the
  shade, the power menu and the screen's own dialogs are not leaving; split screen; resumed but not on top), and an older
  ring screen being taken down not marking the new one as gone.
  `VolumeFloorTest`: the floor against the hearing cap (the cap wins). `MuteAndCalmTest`: the mute budget spent one at a
  time and saved through a restart without the mute coming back, a mute that ends after 20 s without progress however much
  the screen is touched, a key silence spending the same budget, and touches that no longer calm an alarm.
- `LockCoverageTest`: a Hard alarm at 23:30 for a 07:00 ring cannot be switched off, skipped, edited or deleted, nor
  defused by a vacation (app or tile), a group or profile switch, a deleted group, an exception day, calendar exceptions
  or a restore, each refused with the same lock; all of it works before the
  window; a just-saved alarm stays editable for 10 minutes and a write that changes nothing does not reopen that; a ring or
  snooze of an alarm with a mission is locked with no window and no override. It also lists every public method of the
  classes that change alarms, groups, vacation and exception days, so a new one fails until it is classified. Each fix was
  broken on purpose and the test watched failing. `SchedulerResilienceTest` adds that a change from outside never closes a
  snoozed mission alarm as dismissed, while the engine's own clean-up still does. `AbuseInstrumentedTest`
  (`aSnoozedStrictAlarmSurvivesEverySideDoorAndStillRings`, passes on the Pixel 6) does the same against the
  real database and `AlarmManager`.
- `WakeProofTest`: a "Still awake?" check that asks for proof ignores a plain answer and Cancel, passes on its own after 30
  steps on the counter and not after 29, takes no proof from a missing counter or one reset by a restart, counts the steps
  of each check from its own start, and comes 0 to 3 minutes after its delay (a check without proof stays on time).
- `ProtectionPolicyTest`: over every combination of what Android can report, the "steps left" count, device admin locked
  until a rehearsal has finished, the Turn off row present in every state and refused only during a ring or snooze, the
  restricted-settings help only after the setting was tried on Android 13 and later, and no Power Guard step.
  `RehearsalAndPreflightTest`: a rehearsal's copy (no snooze, no backup, its way out, a timeout), only a finished rehearsal
  counting and only for the missions it had, a plain test alarm never counting, an unreadable record; the check on saving
  for each problem, sharing its mission checks with the evening check. `RingTrapTest` adds that a rehearsal of every level
  and every mission ends, with its way out even where the alarm removed it, by its timeout and at a restart, and that only
  its missions count. `ReleaseReadinessTest`: the device admin receiver is the one new exported component, behind
  `BIND_DEVICE_ADMIN`, and its policy list is empty. `ProtectionUiTest` (passes on the Pixel 6) draws the screen
  from a faked state as it is after each return from Settings.
- `HonestClaimsTest`, next to `OfflineClaimsTest`: no app string, README text or store listing text may say the alarm
  "can't be escaped", "cannot be turned off", "no escape", "impossible to", "unstoppable" or "guaranteed" (any apostrophe),
  or offer Power Guard or blocking power off, which were not built; the README must keep its "What it can't stop" section,
  naming power off, restarts, Safe mode, force stop and Emergency, and the Protection screen must say power off isn't
  blocked.
- The app force-killed mid-ring (chaos test): the backup alarm still rings.
- Rapid snooze/dismiss mashing, double-delivered triggers, concurrent settings writes, missions that cannot be completed
  on this phone, permission revoked mid-flow, huge and hostile labels, 200 % font, RTL, time-zone jumps, DST gaps.

## Sleep tracking, sleep sounds, habits and the wake-up report

All of these run on the JVM except where marked instrumented. The instrumented ones compile
(`:app:compileDebugAndroidTestKotlin`) and passed on the Pixel 6 with the rest of the suite; they use in-memory databases and scratch
folders, so the phone's own nights and habits are not touched.

- **Sleep tracking** (62 JVM tests). `SleepScoreTest` (8): a long calm night scores 100, the parts add up, each part's
  straight line and its ends, long sleep losing at most 12 points, no score without an estimate, for a short night or with
  no sleep found, the bands, and the week's average leaving unscored nights out. `SleepStageEstimatorTest` (13): a typical night's latency, deep only inside the long
  still run, REM only an hour after falling asleep, an exact 3-minute awake bout, the same result for a noisier sensor,
  the 10-minute and half-coverage thresholds, gaps, no movement, never settling, a single turn staying sleep, short
  sessions, snoring ruling out REM, and a loud sound that is not a snore with a twitch counting as awake.
  `EpochAccumulatorTest` (8): batching, late and early readings, gaps, energy averaging. `SnoreDetectorTest` (10):
  synthetic sines through the frame analyser; regular, varying, too long, too short, high-pitched and irregular sound.
  `SleepPoliciesTest` (16): clip choice and expiry, loudness words, which rings end a night, the 16-hour limit, closing a
  session left open, weeks, the main night of a day, averages. `ClipEnvelopeTest` (3). `SleepServiceTypesTest` (4): the
  service types per Android version, and notification ids and request codes clear of the engine's.
  `ReleaseReadinessTest` now allows `RECORD_AUDIO` and fails unless `SleepTrackService` is the only service with the
  `microphone` or `health` type, typed `health|microphone`, not exported and not Direct Boot aware; `microphone` joins
  the optional hardware. Instrumented: `SleepStorageInstrumentedTest` (5): a night stored, estimated and deleted with its
  clips; 7-day and 1-year retention and stray files with real files; a session left open closed after its last epoch;
  deleting all clips keeps the nights; the real AAC encoder writes a track of about 2 s.
- **Sleep sounds and alarm music**. `SleepDspTest` (2): seeded output is reproducible and continuous however the buffers
  are split, samples are finite and bounded with a limited jump between neighbours, each source's level falls in a
  calibrated RMS range (0.06 to 0.22 over 11 s after warm-up), and the fade ends in silence. `AudioPoliciesTest`'s count of
  selectable tones went from 12 to 20. Instrumented: `SleepSoundsUiTest` (1), the three-source limit at a large font and
  in RTL. The eight music files regenerate to byte-identical files with the same encoder, each decodes to exactly 32 s,
  and they add 865,660 bytes to the minified release APK.
- **Habits** (33 JVM tests). `HabitRulesTest` (6): only today and the six days before can change, non-due days and days
  before creation cannot, and the report's done, open (today, not ticked yet), missed, not-due and future states. `HabitStreakCalculatorTest` (9):
  current and best streaks, an unfinished today not breaking a streak, non-due days skipped, mid-week creation, unticking,
  a schedule edit applied to the whole history, DST days and a time-zone change. `HabitReminderPlannerTest` (6): today or
  the next due day, no catching up, DST gaps and overlaps, a zone change. `HabitReminderHandlerTest` (6): posting and
  arming the next one, nothing for a habit already done, a stale trigger, a deleted habit, Done using the notification's
  date, ids clear of the engine's. `HabitBackupTest` (6): a round trip, an old file without habits, an empty habits list,
  hostile values bounded and check-ins relinked, too many habits and malformed entries, unknown keys. Instrumented:
  `HabitRepositoryInstrumentedTest` (2): the seven-day window, future days refused, unticking, cascading delete,
  reordering and replacing through real Room. Neither edited or reordered a habit that had check-ins, which is how
  editing a habit came to delete them unnoticed; the three tests that do are under "Fixes from a bug hunt".
- **Wake-up report**. `WakeReportStatsTest` (19): week starts, empty and single-morning weeks, the earliest dismissal
  winning, snoozes and backup rings grouped as one occurrence, missed and Emergency-only days, a ring still ringing, timers
  and test alarms left out, the 03:00 and 15:00 edges, rings after midnight, circular averages near midnight, a DST
  spring-forward day, a fall-back morning inside the window (Pacific/Chatham), a mid-week time-zone change, and the chart
  scale adapting and wrapping past midnight. `StatsTest` still passes.
- ✱ **`BackupManagerTest`** checked that an exported file did not contain the skipped update version "1.0.9", which is a
  prefix of the app's own version from 1.0.90 on, and the file records that version, so every build from 1.0.90 failed
  it. It uses a marker no real version contains now.

## Smart wake, the light mission, the picture and app per alarm, automation events and sleep export

102 new JVM tests, from 1064 to 1166 (counted from the result XML). Each class was written first and seen failing against
a stub before the implementation. The instrumented tests of this round (`RingPictureUiTest`, the version 5 to 6
migration and `SmartWakeInstrumentedTest`) passed on the Pixel 6 with the whole suite: 28 classes, 242 tests. A contrast
check was added after the device run (`RingScrimTest`, 5), taking the JVM count to 1167.

- **Smart wake**. `SmartWakeTest` (7): the window is only the minutes before the alarm (not past it, not further, off at
  0); turning over after having slept is stirring; two small movements within two minutes are, one is not; lying still is
  not; restlessness before sleep onset never counts; a sensor that went quiet decides nothing; it wakes only when the
  window and the stirring agree. The path through the trigger has a device test, `SmartWakeInstrumentedTest` (3): the early
  trigger rings the alarm's own occurrence once, arms the next day or switches a one-time alarm off, and leaves an
  alarm without a trigger alone. (The path changed with the bug-hunt fixes and the class has 4 tests now; see "Fixes
  from a bug hunt".) The call from `SleepTracker` during a real night is on the device list below.
- **Turn on the light**. `LightGateTest` (21; 17 of 21 failed against the stub): the levels and their order, the target
  from a dark and a lit start and the cap, the measuring second and its brightest reading, passing after the hold, a steady
  lit room with no further readings, the shadow margin and the restart, time only while on screen, long tick gaps, a
  sensor that never reports, probing keeping a working sensor alive, a sensor dying mid-mission, nonsense readings, done
  staying done, a notable change against noise, spoken percent steps, seconds left, and save and restore.
  `MissionInfoTest` (+1): no setup, no permission, a note, its own missing-sensor reason, neither physical nor timed, and
  still offered with "I can't do timed or physical missions". `BackupSanitizerTest` (+1): a restored light mission keeps
  its level and has count 1. `MissionPickerTest` (in `FocusGameTest.kt`) now checks the whole order of `MissionType`, with
  `LIGHT` last. `RingTrapTest` already runs every mission type through every level and restart count, so it covers the
  light mission too.
- **Opening an app after dismissing and the ring picture**. `AfterDismissPolicyTest` (8): which ring kinds and endings
  open the app, malformed package names opening nothing, needing a visible screen, a launchable app and no other ring,
  and log lines naming no package. `AppChoicesTest` (4): one entry per package, sorted by name, this app and malformed
  packages left out, blank names, search by name or package ignoring case and spaces, a 2,000-app list.
  `RingPictureRulesTest` (9): random names valid and distinct, the stored size (at most 1600 px, shape kept, never
  enlarged, at least 1 px), the decode step for storing and for the screen, and clean-up (dropped pictures go, unused new
  files stay a day, a shared picture is never deleted, half-written files, a clock moved back). `RingScrimTest` (4): the
  WCAG ratio, blending, AA for every ring-screen text colour over a white picture under both scrims (it first failed with
  the red scrim too light, which was darkened), and the picture staying visible. Instrumented: `RingPictureUiTest` (1),
  the ring screen in the dark theme over an all-white picture at font scale 2.0 still shows the label and Emergency and
  dismisses through the screen-reader action.
- **Database version 6**. `MigrationDefaultsTest` (+1): the migration adds exactly `afterDismissApp` and `ringBackground`
  to `alarms`, the history table gains nothing, and a new alarm has neither. `BackupSanitizerTest` (+2): both kept when
  well formed and dropped when not (path traversal, absolute paths, wrong extensions, overlong or dot-less package names),
  and an older backup without them restoring with neither. Instrumented: `DatabaseMigrationTest` (+1),
  `version5To6KeepsEveryAlarmWithNoAppAndNoPicture`.
- **Automation events and sleep export**. `AutomationEventsTest` (27): action and extra names and types, every ring
  transition (sunrise, timers, a replaced ring, a backup taking over in place, a snooze coming back, tests, an empty
  label), every outcome (dismissed, Emergency stop, snoozed, missed, undecided, unreadable, another alarm's row, test),
  and the still-awake watch. `AutomationSettingsTest` (3): off by default, also for settings stored before the field
  existed, not recorded in a backup, and a restore keeping the phone's value. `SleepCsvTest` (14): the header, a scored
  night, ISO times across a DST change, seconds kept and milliseconds dropped, no-estimate, short and no-sleep nights,
  rounding, order, CRLF, RFC 4180 escaping, the formula guard, the file name, plain ASCII.

## Rotating repeats, the recorded alarm sound, sleep debt, Breathe and the nap alarm

104 new JVM tests, from 1167 to 1271 (counted from the result XML). The repeat, recorded-sound and nap tests were
written before the code they test and seen failing first (against a stub, or before the code existed). The instrumented tests of this round passed on the
Pixel 6 with the whole suite (30 classes, 251 tests), after two fixes the first run led to (see "Verified on a real device").

- **Rotating repeats**. `RepeatRuleTest` (13): blocks counted from the start date, cycles, nothing before the start date,
  15 corrupt combinations reading as weekly, the limits, `normalized`, `ringIndex` counting rings one by one (including a
  start date in the middle of a week), `samePattern` and the editor helpers. `NextTriggerCalculatorTest` (+12): the
  default fields give exactly the old weekly result for all 127 masks from four starting points (a year end, a leap year,
  a DST week in New York) over the whole 400-day horizon, compared with a separate copy of the old rule, and `next()` day
  by day for 400 days for three masks; 12 corrupt alarms give exactly the weekly list; every 2, 3 and 4 weeks across the
  new year, start dates in the future and the past, days on and days off across the new year, the longest patterns inside
  the horizon even after 3 weeks of exception days, the spring-forward gap and fall-back overlap in New York, skip next,
  exception days, vacation ending on an off day, and a one-time alarm with stray fields. `MissionRotationTest` (+1): every
  2 weeks, every 4 weeks, 7 on 7 off and 3 on 4 off never repeat a mission on two rings in a row.
  `BackupSanitizerTest` (+2), `LockCoverageTest` (+2), `HardnessPresetsTest` (+1) and `WidgetLogicTest` (+1); the shared
  backup `Sample` gains an every-2-weeks and a 4-on-4-off alarm, so every backup round trip covers both.
- **Database version 7**. `MigrationDefaultsTest` (+1): the migration adds exactly the four columns in `7.json`, their SQL
  defaults match a new Kotlin `Alarm`, and history gains nothing. Instrumented: `DatabaseMigrationTest` (+2),
  `version6To7KeepsEveryAlarmRepeatingEveryWeek` and `anInstallFromVersion1ReachesVersion7`.
- **Recorded alarm sound**. `RecordedSoundRulesTest` (20; 20 of 20 failed against the stub): names and URIs (path
  climbing, other schemes and folders refused), too short, too quiet (silence, hiss, a quiet tone, clicks at both ends),
  levelling (target, capped gain, no clipping on rounding, trimmed length), the meter, the 30 s limit, the microphone
  refusal, and the clean-up's keep set (alarms, duplicates, playlists, defaults, timer, the ring on now) and delete set
  (dropped, grace, future dates, `.tmp`). `RecordedSoundGuardTest` (4): only `SoundMonitor` and `MicTake` open the
  microphone, only the recorder's view model uses `MicTake`, the recorder and clean-up only read the ring, and the ring
  engine has no special case for recordings and keeps the default-tone fallback. `BackupManagerTest` (+1): the restore
  warning counts a recording (seen failing with the sanitizer change undone). Instrumented:
  `RecordedSoundInstrumentedTest` (3), a saved take opens the way the ring opens it, a missing recording fails to open,
  and silence and short takes are refused and leave no file.
- **Sleep debt and Breathe**. `SleepDebtTest` (13): the 14-day window at both ends, the day a night belongs to (including
  across time zones), naps on tracked days, nap-only days, nights without an estimate, the 5-day threshold, surplus paying
  back, the floor at zero, the need setting and the stepper's grid and range. `BreathPacerTest` (13): each rhythm's phases
  and cycle, the words, the countdown, the circle size, time before the start, the total for every rhythm and length,
  ending on the last step of a breath, the time left, and one key change per phase. Instrumented: `BreatheUiTest` (4), the
  page closing when a ring starts during a session and when opened during a ring, `keepScreenOn` only while a session
  runs, and Start reachable at font scale 2.0.
- **Nap alarm**. `NapAlarmTest` (17; 14 of 17 failed against the stub): rounding up, never in the past or the current
  minute (also for 0, negative and extreme lengths), the alarm's fields, crossing midnight and the new year, vacation and
  exception days not moving it, the spring-forward gap and the fall-back hour in New York, every 13th minute of 2026 in
  London, New York, Lord Howe and Kolkata and every 37th second around each 2026 clock change, and the level cap for each
  default level. `NapAlarmFlowTest` (3), through `AlarmActions` with an in-memory repository: armed for the minute the
  sheet showed, Undo 10 s later deleting it and cancelling the trigger for every length and default level, and a Hard
  default not locking a 90-minute nap an hour in. `LockCoverageTest` classifies the three new `AlarmsViewModel` methods.
- `HonestClaimsTest` and `OfflineClaimsTest` pass with the new strings.

## Fixes from a bug hunt

124 new JVM tests, from 1271 to 1395 (counted from the result XML: 1395 tests, 0 failures, 0 errors, 0 skipped). The
hunt read the app in three parts (the alarm engine and scheduling; what happens while an alarm rings; data, widgets and
sleep) and reported 32 suspected bugs. Each fix has a test, and unless said otherwise below the test was watched
failing before the fix. Two fixes have less: the hold button's only test is a device test, which has not run, and the
widget buttons are covered by the release build's constructor check, not by a tap. Where a decision sat inside an activity, a service or a composable it was pulled out into a
plain class so it could be tested here (`RingScreenExit`, `RingMode`, `MissionChain`, `RingSilence`, `RingStarts`,
`ClockJumps`, the `Mic` interface under `MicTake`).

The 12 new device tests pass on the Pixel 6 (23 December 2026). What was tried by hand is under "Verified on a real
device", what is left is under "Fixes from the bug hunt: still to check on a device".

New test classes:

- `CallQuietTimeoutTest` (10): a ring kept quiet by a call does not time out during the call, also with a timeout
  shorter than the call, and is not counted as ignored; when the call ends it has its whole timeout ahead; a timer that
  ends during a call waits for it; what is said about another ring changes nothing, and the next ring does not inherit
  the quiet; the 10-minute budget of a call in an app belongs to the occurrence, so a backup or a snooze coming back
  gets no new one, and a ring with no history row keeps its own. 7 of 10 failed first.
- `SmartWakeRingTest` (20): an early ring slept through is still ringing at the alarm's own time, its timeout and its
  backups count from that time, and a touch after it restarts the timeout from the touch; a ring at its own time is
  judged as before; the clock set back during an early ring does not keep it ringing without end, and a time further
  ahead than smart wake reaches is a changed clock; smart wake asks with an alarm-clock trigger for now that carries the
  alarm's own time, and leaves alone an alarm not armed for the time it looked at; the trigger rings the alarm as its own
  occurrence, and not one that was moved, switched off or rung since; after an early ring the next alarm is tomorrow's
  for the list, the widgets and the re-arm, with no glow or heads-up armed for the ring that already happened, also
  while the early ring is on or snoozed; a ring that was cut off keeps its time armed; an unreadable history never keeps
  an alarm from being armed; a one-time alarm switched on again is armed for its time; smart wake acts during the
  alarm's own sunrise glow (the early ring takes the glow over) and never during a ring or another alarm's glow.
- `ClockJumpTest` (6): a trigger delivered years late was armed under a wrong clock, so nothing rings, a one-time alarm
  is not spent on it and a repeating one is armed again from now; hours or a few days late still rings as before; a
  one-time alarm switched on again after the clock went back rings again at its time, but not while its first ring is
  on or snoozed; a repeating alarm's occurrence still rings only once.
- `RingStartsTest` (7): a start counts from the moment it is asked for until it reaches the service, one that Android
  refused is not waited for, two are told apart, one that never arrives stops counting after 10 s, a token from an
  earlier process or none settles nothing, and the elapsed clock starting again leaves no old start counting. Not seen
  failing first: the class is new, and the race itself (a ring ending in the milliseconds before `onStartCommand`)
  cannot be hit on the JVM. It is on the device list.
- `RingVoiceTest` (6): what counts as silence (`RingSilence`): an Emergency pause that silences, a later pause that
  leaves the sound on, a mute in a mission or a key silence (voice off, vibration on), a call; and the announcement loop
  repeating and saying nothing while the ring is quiet. The loop test failed first; the five silence cases describe
  new code.
- `RingScreenExitTest` (8): a dismissal from the screen shows "You're up", then opens the alarm's app and closes; any
  other ending closes at once and opens nothing; a screen that has shown no ring is not closed from here; a queued ring
  that starts during "You're up", or in the instant it ends, keeps the screen; what was noted for one ring is not used
  for the next, even when the gap between them was never seen; a refused dismissal leaves nothing behind; a dismissal by
  a key opens the app without the message. 3 failed first against an extraction that kept the old behaviour.
- `RingModeTest` (4): the alarm itself is always shown as asked; the chains to dismiss, to snooze and the way out are
  shown only for a ring that has them.
- `MissionChainTest` (2): a chain is finished when all of its missions are and not before, and a chain of no missions
  is never finished.
- `OverLockScreenGuardTest` (2): a source guard. The ring, safe ring and still-awake screens are the ones that show
  over the lock screen, and each also sets the window flags Android 8.0 needs.
- `VolumeRestoreTest` (6, in `AudioPoliciesTest.kt`): on system volume a calmed alarm goes back to the level the phone
  had, never under its floor, never to silence and on headphones no higher than the hearing cap; nothing is undone when
  escalation never touched the volume; a route that joins a ring whose level did not change with it inherits the level
  to put back, and one that brings its own level keeps it.
- `MicTakeTest` (5): a take records from open until stop and then lets the microphone go; one stopped while the
  microphone was still opening never listens; one stopped before it opens does not open the microphone at all; a
  refused microphone is reported; a take ends by itself at its longest length. Uses a pretend microphone behind the
  `Mic` interface. 2 failed first (the stopped take read 30 s of samples).
- `HabitDaoGuardTest` (3): a source guard on `HabitDao`. The check-ins still cascade, and no function and no query
  replaces a habit row.
- `RingObserversGuardTest` (3): a source guard. Sleep tracking and the automation events follow the history, never write
  it or the ring and never reach the ring controller; sleep sounds stop for a ring after the call that started it, and
  stopping cannot throw into it.
- `SleepTrackerSessionRowTest` (2): the real tracker with a failing repository. A night that cannot be stored stops
  itself and says so (it timed out before the fix); a night whose row was created keeps running until it is ended.

Added to existing classes:

- `MissedAlarmRecoveryTest` (+5, now 18): a time years in the past is a wrong clock, so a one-time alarm stays on and
  nothing is reported, while days late is still a phone that was off; the watchdog finds an alarm whose trigger was lost
  and reports it, rings one lost a moment ago, and leaves alone one that rang or is not due yet.
- `AutomationEventsTest` (+10, now 37), for `SnoozeDismissalWatch`: a snoozed alarm dismissed from its notification is
  sent as dismissed, an Emergency stop says so, a snooze that rings again and is dismissed on the screen is left to the
  ring, a dismissal seen by both the history and the ring is sent once, a row that rings again can be dismissed again, a
  test alarm is never held back, the first look replays nothing when the feature was just switched on, a dismissal that
  woke the app is not lost to the first look, a missed row or another ring's row sends nothing, and a later snooze is
  followed too. The broadcaster's wiring of it has no test of its own.
- `SleepPoliciesTest` (+3, now 19): a ring left snoozed ends the night when it is dismissed later with no ring; one that
  is missed, gone from the history or replaced is no longer watched; a timer or a test alarm has no history to watch.
  The tracker's wiring of that policy has no test of its own.
- `SleepDebtTest` (+2, now 15): a tracked session in which no sleep was found is left out, not counted as a night of no
  sleep, and a false start before a real night does not change that day.
- `BackupSanitizerTest` (+5, now 28): the default level survives a restore and one that names no level restores as
  Normal; an id too large for the database is renumbered for alarms, groups and habits; the largest id the app accepts
  is kept, with a fresh id staying in range beside it; a history row with such an id gets a new one.
- `MainViewModelTest` (+5, now 9): a voice timer starts once when the app is opened by that request; reopening from
  Recents starts no second timer and saves no second alarm; an activity restored from saved state does not act on its
  launch intent again; a request that reaches the open app is always acted on.
- `TorchFlasherTest` (+4, now 8): a session that changes many times a second, a camera that comes and goes, and one
  ring handing over to the next never flash the torch twice within a second, and `waitBeforeOn`'s arithmetic. 3 failed
  first: the old loop switched the torch on 400 times in 20 s of virtual time.
- `MuteAndCalmTest` (+3, now 11): a backup ring in a shake mission, and a ring back from a restart, write their session
  about once a second and not on every sensor sample (500 writes in 10 s before); an escalated ring is still calmed by
  the first touch at once.
- `LockCoverageTest` (+2, now 19): clearing a skip inside the lock window, and switching on an alarm that carries one,
  do not open the grace. Its in-memory repository no longer stamps `updatedAt` on a skip, to match Room.
- `RingPolicyTest` (+1, now 6): "missions complete" ends nothing on a ring that has no missions to do; its decision
  table was updated for `DenyReason.NoMissions`.
- `DurableRingTest` (one test renamed, still 80): new trigger kinds are added after the ones before them
  (`RING_SENTINEL`, then `SMART_WAKE`), so nothing already stored changes meaning.
- `LowBatteryTest`, `TonightCheckTest` and `TriggerAndRescueTest` only pass `TriggerHandler` its new
  `MissedAlarmRecovery` argument.

Device tests added (12), taking the device suite from 251 to 263 tests in 31
classes:

- `RingTakeoverUiTest` (6, new): one ring taking over the screen of another in the same composition. A plain alarm
  taking over a mission screen is not dismissed by it, a timer is not stopped by it, an alarm taking over a snooze
  mission screen is not snoozed by it, another alarm with missions starts on its own screen, a hold acts for what the
  button is drawn for now, and a chain of no missions never reports itself done.
- `AudioResilienceInstrumentedTest` (+1, now 20): the user's volume is put back when the ring ends on a route that
  joined mid-ring. The headset is a pretend one (`refreshRoute`), and the ring stays at alarm volume 1.
- `HabitRepositoryInstrumentedTest` (+3, now 5): editing a habit keeps its check-ins, reordering keeps every habit's
  check-ins, and saving a habit that was deleted meanwhile puts it back under its id, through real Room.
- `EngineInstrumentedTest` (+1, now 18): setting or clearing a skip is not a save and leaves the edit lock in place,
  against the real database.
- `SmartWakeInstrumentedTest` (+1, now 4, and rewritten for the new path): the early ring is now asked of the real
  `AlarmManager` and waited for up to 40 s, since a trigger set for "now" is delivered a few seconds later; the alarm's
  own trigger must still be registered while the early one is on its way, a reschedule afterwards must not offer the
  time that already rang, and an early ring asked for a time the alarm is no longer armed for does not ring. The run
  recorded under "Verified on a real device" was of the old path.
- `ResilienceInstrumentedTest` (no new test): two assertions on `RingStarts`, that a refused start is not waited for and
  an accepted one counts until it reaches the service.

Not covered by any test: the two races themselves on a real main thread (a ring ending as another's start is queued; a
second ring landing within one frame of the first ending), the voice being cut off mid-word, the volume coming back down
with real audio, and the widget buttons in a minified build beyond `verifyReflectiveConstructorsRelease`, which failed
on the three callbacks before the keep rule.

## The world clock widget, the bedtime tag and sleep from Health Connect

122 new JVM tests, from 1395 to 1517 (0 failures, 0 errors, 0 skipped). The debug and release builds, the offline
manifest check, the release build's constructor check and lint (no errors) pass.

- **Widget**: `WorldClockLogicTest` (26) covers the difference and the day in words over clock changes and half-hour zones,
  the next moment a redraw is needed, the formats and what fits in which size; `WorldClockChoicesTest` (8) what each widget
  remembers, a clock renamed or deleted in the app, and unreadable settings.
- **Bedtime tag**: `BedtimeTagTest` (21) covers the record on the tag (garbage, other apps' records, a wrong token), every
  combination of the decision table, the 15 minutes after getting up, and every outcome of writing a tag;
  `BedtimeTagTouchTest` (10) the way from the exported activity to the screen, and that nothing logs the token, stops a
  night, locks a tag or puts the token in a backup.
- **Health Connect**: `HealthNightsTest` (28), `SleepNightsTest` (17), `HealthConnectViewModelTest` (5) and
  `HealthConnectGuardTest` (4) run against a fake: one app per night, a night both recorded, naps, odd sessions, other time
  zones, refused and withdrawn permission, slow and failing reads. `SleepScoreTest` compares the score of the phone's own
  nights with the old formula on 20,000 random nights: unchanged.
- **Device tests** (30 new, 293 in all, in 36 classes): `WorldClockWidgetInstrumentedTest` (7), `BedtimeTagInstrumentedTest`
  (9), `BedtimeTagUiTest` (4), `HealthConnectUiTest` (5), `WidgetsDrawInstrumentedTest` (4: all four widgets drawn with and
  without wallpaper colours) and one more in `SurfaceRolloverInstrumentedTest`. All pass on the Pixel 6.

## Verified on a real device

Hardware: **Google Pixel 6, Android 17 (API 37), gesture navigation**, with no screen lock PIN. No other physical device
was used.

### The hard-alarm checks on the phone

| What was done during a ring | What happened |
|---|---|
| The phone restarted | Sound back 21 to 23 s after the boot completed, at full volume and with no snooze |
| Stop in Active apps | Sound back after 17 s (the 30 s sentinel trigger) |
| `adb shell am force-stop` | Nothing until the app was next opened; then the ring came back. Opening a force-stopped app also delivers the boot broadcast, whose path did not know the triggers had been wiped, so it resumed the ring while the app-start path would have given up; the rule now resumes in both (within the alarm's window or an hour) and is pinned by `DurableRingTest` |
| Home, Recents, the card swiped away, with "Display over other apps" allowed | Back in front after 1.18 s from Home and 1.17 s from Recents; after about 5.5 s from a swiped card when that was the fourth leave in a row (the backoff). One alarm card per ring in Recents each time |
| Volume keys | The volume held |
| Device admin on | Uninstall refused (`DELETE_FAILED_DEVICE_POLICY_MANAGER`). App info's Force stop button still looks enabled, but tapping it does nothing: no dialog, and the app keeps running. Turning it off from WakeNudge's Protection screen works; `adb shell dpm remove-active-admin` cannot remove it. With it off, Force stop shows the normal "Force stop?" dialog |
| Ring start, logcat | Android 17 logs `AudioHardening ... would be ignored/muted ... level: full`, yet the volume changes and the sound plays. Recorded as observed and not blocking; a later platform update could enforce more |

Baseline, measured on the same phone with Alarmy: back in front 3 s after Home; after Recents or a swiped card it had not
come back after 13 s. Its volume keys also held the volume.

Power-off blocking (the Power Guard add-on in the plan) was dropped and is not built: power off and restart are not
blocked, and the ring above is what happens instead.

### Sleep tracking, sleep sounds, habits and the wake-up report on the phone

- **The whole instrumented suite**, 26 classes and 237 tests including the new sleep, habit and sleep-sounds ones, passed
  on the Pixel 6 with the merged features. The alarm and media volumes were the same afterwards.
- **One real ring with both features running** (debug build, phone locked, a scheduled alarm two minutes ahead). Before
  it: a Rain and Wind mix playing on the media stream, and tracking with Record snoring on, the service typed
  `health|microphone` (`0x180`) and the microphone in use. When it rang: the sounds stopped at once, the service dropped
  to `health` (`0x100`) and the microphone turned off while tracking went on, and the alarm rang over the lock screen as
  usual. Sliding to dismiss ended the night (`ALARM_DISMISSED`); it was listed in Report, Sleep, marked too short for
  stages. The alarm volume was back to its earlier level afterwards.
- **The minified release build**: tracking started and stopped, sleep sounds played, the Wake up, Sleep and Habits
  sections and the Habits screen opened, and logcat had no crash. It showed the Habits section on a Monday-to-Sunday week
  next to Sunday-to-Saturday weeks in the other two sections, and today, not ticked yet, as "missed". Both are fixed and
  were checked again in a new release build: all three sections and the Habits screen show Sunday 22 to Saturday 28, and
  today reads "today, not done yet".
- **Not on the phone**: a real night's stages, battery over a night, how the sounds and music sound, habit reminders
  arriving; see "still to check" below.

### The sleep score on the phone

Debug build on the Pixel 6, with two made-up nights written into the debug app's own `sleep.db` (no real night was
tracked) and removed afterwards. The Sleep screen showed the gauge with the latest scored night (100, Great) and its dates;
with no scored night it shows an empty ring, a dash and why. Tapping the gauge opened the night with each part's points; a
worse night scored 54, Fair (16 + 11 + 11 + 16, matching the rules by hand), with a partly filled ring. "My sleep report"
opened Report on the Sleep section, which showed the week's average score and a score on each night. At font scale 2.0 the
gauge's text first touched the ring; it is now capped at 1.3 times inside the ring and was checked again.

### Smart wake, the light mission, the picture and app per alarm on the phone

Pixel 6, debug build, 1 December 2026.

- **Database update** on the phone's own alarms: version 5 to 6, both existing alarms kept, the two new fields empty.
  `DatabaseMigrationTest` (8, including 5 to 6) and `RingPictureUiTest` passed on the device.
- **Smart wake, the early ring**: `SmartWakeInstrumentedTest` (3) passed. The next alarm's own trigger, sent early
  through the real receiver and trigger handler, asked for a ring of that alarm's occurrence at its own time (about 20
  minutes early), a repeating alarm's next day was armed, a one-time alarm switched itself off with no trigger left, the
  same occurrence delivered again at its time did not ring, and an alarm with no trigger was left alone. (Device tests
  record the ring request instead of starting the real service.) This was the old path, the alarm's own `PendingIntent`
  sent by the app. The early ring now comes from an `AlarmManager` trigger of its own, and that has not run on the
  phone.
- **Smart wake with real tracking**: tracking started with smart wake at 30 minutes and an alarm 31 minutes ahead; the
  tracking screen showed the smart wake line. The phone lay on a desk in an occupied room, which moved it in almost
  every 30 seconds, so no sleep onset was found and smart wake correctly stayed quiet. A real night with an early ring
  is still to check.
- **A ring with a picture**: an alarm with a picture rang over the lock screen with the picture darkened behind it; the
  time, label, slider and Snooze were readable. **Emergency was not**: dark brown on the darkened picture, because the
  gradient this phone's palette ends in is light. Fixed (`RingScrim.readableOverPicture`) and checked again on the
  phone: Emergency is white. The same alarm without a picture looks as before.
- **Opening an app after dismissing**: with Calculator chosen, sliding to dismiss opened Calculator, both unlocked and
  from the lock screen (no PIN); an alarm without an app opened nothing. The app chooser lists launcher apps and its
  search works. The photo picker could not be driven from the computer on this phone (an app-lock overlay covers it), so
  the picture was placed in the app's folder directly; choosing a photo by hand is still to check.
- **The light mission**: offered in the picker with its note; the preview read the real sensor (4 of 80 lux, "Too
  dark") and, in a steady dim room, did not fall back to the backup mission after 20 seconds. Passing it with a room
  light is still to check.
- **The minified release build**: onboarding, the Sleep screen's score card, Track my sleep with the smart wake choices,
  the automation switch (the app logged that it started sending), and the app chooser worked; an alarm with Calculator
  chosen rang over the lock screen and Calculator opened after the dismissal. No crash in the log.
- The alarm volume was restored to its earlier level after every ring.

### The bug-hunt fixes, the world clock widget, the bedtime tag and Health Connect on the phone

Pixel 6, Android 17, 23 December 2026.

- **The device suite**: 36 classes, 293 tests, all passed. The first run had 3 failures. `BedtimeTagUiTest` stopped the clock and
  then waited for a scroll that needs it, and took `BreatheUiTest` down with it. `HealthConnectUiTest` was right: Health
  Connect's page could be opened by name but not by its action, now both work.
- **Two bugs found by hand, in the widgets**, neither seen by any test before:
  - **The alarm list widget showed "Can't show content"** as soon as there was an alarm and wallpaper colours were on (the
    default, Android 12 and later): Glance's switches do not accept the wallpaper's colours. Not new, it was so since the
    widget exists. `WidgetsDrawInstrumentedTest` now draws all four widgets, with and without those colours.
  - **A world clock widget turned into a next-alarm widget** when an alarm changed, in the release build only: R8 had
    merged the two widget classes, and Glance finds a kind of widget by its class. They are kept apart now, and
    `verifyReflectiveConstructorsRelease` fails if any widget's class is merged, renamed or removed (it failed before the
    rule).
- **The release build, by hand**:
  - **World clock widget**: "Which clock?" opened when it was placed; going back left no widget; New York through "Pick
    another city" showed 5:34 AM and "11 h behind" at 4:34 PM; it went on ticking; made short it became one line. It kept
    its city through an app update and through Skip next and Undo skip.
  - **Next alarm widget**: Skip next moved it to Friday with "Skipping Thu, Dec 24", Undo skip brought Thursday back.
  - **Alarm list widget**: every alarm with its switch, after the fix above. Switching the 7:15 alarm off took it out of
    `dumpsys alarm`, switching it on put it back.
  - **Two alarms in the same minute**: with the phone in use, and again locked. Ending the first brought up the second at
    once, ringing; on the locked phone its own screen was still there after 4 seconds.
  - **Bedtime tag**: the phone looks for tags only while the set-up sheet is open. A forged tag opened Track my sleep with
    "isn't set up on this phone" and started nothing, and did nothing at all over a ringing alarm. No real tag was at hand:
    writing and touching one is still to do.
  - **Health Connect**: Android's question offers Sleep only, and its privacy link opens our page. Refusing, allowing and
    taking the permission back each showed the right row. Two nights written by a throwaway app, one with stages and one
    without, came out with the right times and stages, "From" the app's name and "Not recorded, so not counted" for the
    missing parts. They were deleted from Health Connect afterwards and left the report at once.
  - No crash in the log. The volumes were left as they were.

### Rotating repeats, the recorded sound, sleep debt, Breathe and the nap alarm on the phone

Pixel 6, 9 December 2026.

- **The whole device suite**: 30 classes, 251 tests, all passed, with `RecordedSoundInstrumentedTest` (3), `BreatheUiTest`
  (4) and the version 6 to 7 and 1 to 7 migrations. The first run had 4 failures, all in tests, none in the app:
  - `BreatheUiTest` (3): the circle redraws every frame during a session, so the test framework never saw the screen
    idle. The tests now drive the clock a frame at a time once a session starts.
  - `LevelsEditorUiTest` (1): a repeating alarm now shows its repeat pattern above "How hard?", which can start below the
    editor's first screen, where its lazy list builds nothing; the test scrolls to it.
  - An app-lock app on the phone that locked `com.android.shell` also covered the test screens; it was gone for the run
    that passed.
- **The database update** was also checked on the computer: a real version-6 database from `6.json`, with alarms, run
  through `V6_TO_V7` and compared column by column with `7.json` the way Room validates it; existing alarms come out
  every week, with no cycle and no start date.
- **The minified release build, by hand**:
  - **Nap**: the Nap button sits beside the round Add button; 15 min at 20:20 showed and registered "Rings at 8:36 PM"
    (20:36:00 in `dumpsys alarm`); the alarm list and the Next alarm card showed it, with a "Nap alarm at 8:36 PM" snackbar
    and Undo.
  - **Repeat patterns**: the Pattern row under the days; Every 2 weeks from Wed 9 previewed Wed 9, Thu 10, Fri 11, Mon 14,
    Tue 15 (the 7-day block from the start date); Days on, days off at 4 and 4 hid the day chips and previewed Wed 9 to
    Sat 12, then Thu 17.
  - **Sleep debt**: with no tracked nights, "Track 5 nights to see your sleep debt" and "0 tracked nights in the last 14
    days so far"; the sleep need stepper went from 8 h to 8 h 15 min and back.
  - **Breathe**: a 1-minute Slow session showed the circle and "In", held the screen on (`KEEP_SCREEN_ON`), ended with
    "Done. Good night." and returned to the Sleep screen with the screen hold released.
  - **Recording**: the sound picker's "Record my own…", the microphone note, Record and Stop with a running count, a
    12-second take of the room accepted as "My recording, 12 s" with Play and Use this. A take under 2 seconds could not
    be made from the computer (reading the screen between taps takes about 4 seconds); the rule is in the JVM tests.
  - No crash in the log. The test app and its alarms were removed afterwards and the volumes left as they were.
- **Not on the phone**: a nap or a pattern alarm actually ringing, a recording ringing as the alarm sound, a real night
  for sleep debt, and the steps listed under "still to check".

### Earlier device runs

- Alarm registered with `setAlarmClock`; fired 86 ms after its scheduled time with the screen off and the phone locked;
  full-screen ring UI shown over the lock screen; `USAGE_ALARM` audio playing with `mutedState:none`; vibration;
  40-second intensify; snooze; snooze surviving an app reinstall; dismiss releasing audio, service and notification;
  alarm-stream volume restored to its previous value.
- Test alarm from Alarm health; slide-to-dismiss (short drag does nothing, full drag dismisses).
- Chaos: `kill -9` of the app during a ring → the backup alarm fires with the "Backup alarm" UI and crash recovery is logged.
- Math mission logic (wrong answer rejected, right answer advances); previews of memory, typing, puzzle, shake and
  squat UIs; the photo mission correctly refuses a featureless reference picture.
- Onboarding, all tabs, settings, editor, Alarm health, backup export and restore (including the system file picker).
- **The minified release build** (R8, debug-signed, installed side by side): launch, onboarding, alarm creation with
  exact registration, test alarm ring over the lock screen with unmuted `USAGE_ALARM` audio, slide-to-dismiss, backup
  export (valid JSON with un-obfuscated field names) and restore (alarm returns and is re-armed).
- Widgets and the Quick Settings tile are **registered** with Android (three `AppWidgetProvider`s and the tile service
  resolve). Their layouts are covered by JVM tests of the data they show.
- ✱ **The minified release build after the hard-alarm work** (published 1.0.85, then a local debug-signed build with the
  fix): the **Next alarm widget placed on the Pixel launcher stayed on its loading spinner** (issue #5), because R8 had
  removed the no-argument constructor of `androidx.work.OverwritingInputMerger` that WorkManager 2.7.1 (pulled in by
  Glance) creates by reflection: `E/WM-InputMerger: ... has no zero argument constructor`. With the keep rule the widget
  drew "No alarms" within seconds. `verifyReflectiveConstructorsRelease` now reads the mapping of every minified build
  and fails when such a constructor is gone; it was watched failing with the rule removed. On the fixed build: an Easy
  alarm set through `SET_ALARM` rang, got louder after 40 s and was dismissed from its notification with the volume put
  back; a Normal alarm rang over the lock screen, came back 27 s after Stop in Active apps from its saved ring (JSON
  through R8), and was dismissed by solving its three sums. One `SET_ALARM` with `SKIP_UI` sent just after a reinstall,
  with another app's dialog in front, created no alarm; six further tries (cold start, background, after a reinstall)
  all did, so it is recorded here and not explained.
- ✱ **Things that arrive in the same instant** (`RaceAuditFixesTest`, which holds the storage read between the two open
  so the order that went wrong is the order that runs; five of its tests failed before the fixes): a dismissal against a
  backup's start, an answer to "Still awake?" against its deadline, a deadline delivered twice, an answer after the
  deadline, and a timer extended just before its old expiry. The ring service's own part (one start-up per ring,
  cancelled with it) has no test of its own; the instrumented ring-service tests cover that rings still start and stop.
- ✱ The stale alarm-volume restore decided off the main thread (`aRestoreAskedForFromABackgroundThreadWaitsForTheMainThread`,
  which holds the main thread busy and failed with the old behaviour).
- **After the stability pass: every instrumented class (23), one at a time, on the Pixel 6, 229 tests, all passing**, with
  the alarm volume 6 before and after each class.

- **The final build, after levels, the morning record and the docs: every instrumented class (23), one at a time, on a
  Pixel 6 (Android 17, gesture navigation), 228 tests, all passing**, with the alarm volume 6 before and after each class.
  Fixed on the way, all in tests: two editor tests whose finders matched more than one node (the time wheels also scroll;
  other cards also say "Off"), eleven classes without a Hilt rule, which a stray broadcast crashed with no result line
  (reproduced by sending one to `SystemEventsReceiver` mid-run), and `RingServiceInstrumentedTest` now reads the user's
  volume once, waits for each ring service to end, and asserts that the app itself put the volume back.
- **After the coming-back fixes, on a Pixel 6 (Android 17, gesture navigation): every instrumented class, one at a time,
  209 tests, all passing**, with the alarm volume checked before and after each class (unchanged every time). All 209 also
  passed in a single instrumentation run, one test fix before the final build. Fixed on the way: Recents left the ring screen resumed behind the Overview
  (see the coming-back row below); four tests that encoded behaviour Phase 3 changed or relied on what an earlier class
  left behind (a ring dated 1970, the renamed way-out switch, safe mode's plain screen, update settings, a scroll helper
  that assumed the old scroll-to-node position, `1.0.7` matching the app's own version 1.0.71); a test that took the level
  a killed ring left behind as the user's volume and then kept it (reproduced by force-stopping a ring, then fixed); and
  the timer race above.
- **After the usability changes and the merge into one build: the full instrumented suite, 181 tests, on the device.**
  The first run shared the phone with another project's instrumented tests, which held the UI-automation connection
  and the screen: 161 passed. Of the 20 failures, 19 never reached an assertion ("no compose hierarchies", "UiAutomation
  already registered"), and one was the tone preview losing its sound while the other app had the phone. Re-run once
  the other tests had stopped, those six classes passed (39 of 40, then the remaining class 9 of 9). A second repeat was cut short the same way when the phone's Settings app came to the front,
  so every test has passed on the device, but not all in one uninterrupted run.
- **Before that, on the `play` build: 165 tests on the device** (the engine,
  reliability, abuse, migration, category, settings switch-row, time-picker, audit-fix, ring-screen and mission-flow
  classes, including the 47 added by the reliability
  audit: audio focus loss, dying players, a real `RingService`, failing storage, refused starts, clock changes and crash
  rescue). The GitHub-only update tests (25: popup, switch, links, backup restore) ran on the `github` build. One audio
  test asserted a diagnostics note a few milliseconds before the engine wrote it and failed once in a while; the
  assertions now wait for the note, and the class passed on four repeated runs. Room's migrations from versions 1 and 2
  are tested on a real database.
- The second audit's fixes on the device: the typed-time bug was reproduced with the old wheel (06:45 typed over 07:00
  reported 06:58, then 06:55) and passes with the fix; a simulated force-stop (every trigger cancelled) is repaired by
  the next app start; the group, skip, schedule-change, reboot-recovery and fired-snooze cases pass against the real
  AlarmManager and Room. Another project's instrumented tests were running on the same phone at the time, which
  caused a few "no compose hierarchy" failures; each of those classes passed when run again on its own.
- Strict alarms (before the way out and Emergency changed): the ring screen offered the press-and-hold stop by default and
  hid it when an alarm had it switched off; turning it off asked for confirmation; the snooze switch on its card works
  without opening the card.

## Not verified. Please be sceptical here

These could not be done safely or at all in the development setup. They are the first things to test on your own phone.
In short, nobody has yet seen on a device: ringing before the first unlock on a phone with a PIN, three-button navigation,
split screen, Clear all, a 5-press SOS, the lock-screen Emergency dialer during a ring, the restricted-settings steps after
a browser install, any phone but the one Pixel 6, a TalkBack walkthrough, right-to-left on the new controls, a real
ring longer than about 13 minutes, a real NFC tag, a real night from a watch, most of the fixes from the bug hunt tried by
hand, and the parts of sleep tracking, sleep sounds, habits and the wake-up report listed after
the table. What was checked of rotating repeats, the recorded alarm sound, sleep debt, Breathe and the nap alarm is under
"Verified on a real device"; the rest is listed after the table.

| Scenario | Why it matters / status |
|---|---|
| An **hours-long ring** with the ring timeout set to Never, and a real overnight ring | The state machine and the backup interplay are JVM-tested with a moved clock; an instrumented test on the Pixel 6 shows the renewed ring wake lock outliving its first timeout. The longest real ring observed was about 13 minutes; a multi-hour or overnight ring on battery (playback, vendor battery managers, Android 15+ service limits) was not observed |
| The **database updates to versions 4 and 5** on a real install, and a notification action on a mission alarm | The migration has an instrumented test (`DatabaseMigrationTest`, which passes on the Pixel 6), its defaults are compared to the model on the JVM, and the command rules are JVM-tested; installing over a release with real alarms and tapping the real notification were not done |
| A real **crash of the ring screen** (`RingCrashGuard` rescue) and a low-memory kill (`START_REDELIVER_INTENT`) | Stop in Active apps and `am force-stop` were done on the phone (see above). The rescue is armed and replayed in tests (`DurableRingTest`, `RingServiceInstrumentedTest`), but a real crash loop and a memory kill were not provoked |
| **`systemExempted`** as the ring service's type on a real phone, and **`ExitPostMortem`** reading real exit reasons | The choice of type and the fallback's order are JVM-tested and the type in use has an instrumented test that passes on the Pixel 6. A ring came back with sound after a real restart (above), but which type Android granted for that start was not recorded. The wording Android uses for a memory-limiter kill is from memory |
| The **evening check** posting its notice and its fix button, the **silent re-arm**, and the **ledger** explaining a real force stop, power-off or late delivery | Policies and wake-up counts are JVM-tested (`TonightCheckTest`, `RingLedgerTest`); `TonightCheckInstrumentedTest` (passes on the Pixel 6) fires the real trigger. Which exit reason and description Android records for `am force-stop` and Active apps Stop was not observed, so how the ledger names those is from the documentation; before Android 11 it cannot tell a force stop at all |
| **Android 15+ foreground-service limits** (media services from a boot receiver; `onTimeout`) | The refused-start retry and fallback notification are tested with a simulated refusal; the real restriction and a real timeout were not provoked |
| **Notifications blocked, ring channel muted or full-screen permission revoked** | The sound path does not use any of them (tested with no ring screen); the decision and the direct launch of the screen are tested, but the system was not put in those states |
| Real **headphones or Bluetooth** plugged and pulled mid-ring | The route logic is tested by feeding it a pretend headset; a real `AudioDeviceCallback` event and the per-output alarm volume were not observed |
| A **corrupt database file** | Room deletes and recreates it, so the alarm definitions are lost (only an exported backup restores them); the engine's behaviour with an unreadable database is tested, a corrupt file was not produced |
| Ringing **before first unlock** (Direct Boot), the **restart cap** reached for real, and an alarm **due while the phone was off** | A ring coming back after a real restart was seen (above), on a phone with no PIN, so it was already unlocked in Direct Boot terms. The cap and the window are tested with a simulated restart (`DurableRingTest`: as many as the alarm's limit come back, the next one and anything past the window are reported as missed; `MissedAlarmRecoveryTest` for an alarm due while off) |
| **Forced deep Doze** (`dumpsys deviceidle force-idle`) | Needs changing device power state; `setAlarmClock` is Doze-exempt by design. Not forced, only ordinary screen-off idle |
| **Time-zone change and DST transition** on a device | Maths covered by 20k fuzz cases and DST unit tests; the broadcast path is exercised by calling the handler (`SystemEventHandler`), but the system was never asked to change its clock or zone |
| **Other manufacturers** (Samsung, Xiaomi, OnePlus, Huawei, …) | Their battery managers can still kill background work. Alarm health helps detect settings but cannot override a vendor |
| **Other Android versions** (8.0–16) | Only Android 17 on hardware. minSdk-26 code paths (e.g. no `POST_NOTIFICATIONS`, `SCHEDULE_EXACT_ALARM`) are branch-tested, not run |
| Human **shaking, squats and steps** | Counters are unit-tested with synthetic sensor traces; real motion was not performed |
| **A machine rejected, a person not**: 30 shakes by hand, an even walk, then a phone on a mechanical shaker | `CadenceGuard`'s bars (0.08 for shakes, 0.01 for steps) come from synthetic streams; a person who shakes very evenly may lose a few counts, and how a real shaker and real sensor timing look is unknown |
| The **torch** flashing for an ignored alarm, with a camera mission open, and after the app is killed mid-flash | `TorchFlasherTest` uses a fake torch; whether Android turns off a torch left on by a killed process was not checked |
| **"How hard?"** picked by someone who has never seen the app, timed; each level's alarm overnight; 5 varied existing alarms after the update | The level table is JVM-tested twice over and `LevelsEditorUiTest` passes on the Pixel 6; nobody new to the app has used it |
| **"I can't do timed or physical missions"** with Switch Access and Voice Access | The setting and the services' detection by package are code-reviewed and partly UI-tested; neither service was run |
| The **backup mission** on a real phone: camera permission revoked before a locked ring, NFC off, the lens covered for a minute, a dead sensor | `FallbackChainTest`, `SensorAndCameraWatchTest` and `RingTrapTest` cover the rules; `RingAndMissionUiTest` and `RobustUiTest` (no Continue node, a keypad appears) pass on the Pixel 6. The permission dialog over the lock screen was not observed |
| **Emergency** on a real phone: the phone app or the lock-screen Emergency call button, a real incoming call during a ring, the safe ring screen after two crashes | The pause, its count and the call budget are JVM-tested (`WayOutAndEmergencyTest`, `CallPauseTest`); opening the dialer, the bouncer and `AudioManager` mode changes were not observed, nor `SafeRingActivity` on the lock screen |
| **Coming back to the ring screen** beyond Home, Recents and a swiped card: Clear all, split screen, three-button navigation, the screen switched off, a 5-press SOS, the camera double-press, Circle to Search under `FLAG_SECURE`, and the **lock-screen Emergency dialer** during a ring | `ResurfacePolicyTest` and `RingScreenFrontTest` cover the rules on the JVM. On the Pixel 6 (gesture navigation) `RingServiceInstrumentedTest` passes, measuring front by the system's top resumed activity and input focus: Home 1.2 s, Recents 1.2 s (Android does let the screen leave the Overview once the app notices it), Home again 1.3 s, a card swiped away (two swipes: the first only turns the live card into a screenshot) back 5.2 s later inside the 5 s backoff, in a new task, with one ring task in `dumpsys activity recents` each time; and the screen staying away without the permission. The rest of this row, including whether a re-alert disturbs the lock-screen Emergency dialer, was not observed |
| The **volume lock** and **forced speaker** beyond the keys: the shade slider and Settings turning the alarm down, headphones with the hearing cap | `VolumeFloorTest` covers the floor and the cap. The keys holding the volume was seen on the phone; the rest, and the routed-device check, were not observed with real audio |
| **Focus Tap** half asleep, and **mission rotation** over real mornings | `FocusGameTest`, `MissionRotationTest` (a month, across daylight-saving changes) and `RotationRingTest` cover the rules; `FocusTapUiTest` (touch, screen reader, RTL, font scale 2.0) passes on the Pixel 6. Whether it takes under a minute first thing in the morning, or can be done on reflex, was not tried |
| **Edit protection by hand**: each side door on a real phone, including the Quick Settings tile and the widgets, an alarm 5 minutes away and one 8 hours away | `LockCoverageTest` and `AbuseInstrumentedTest` (passes on the Pixel 6) cover the rules; the toasts and snackbars were not seen |
| **"Still awake?" with proof** on a real phone: the step counter after 30 real steps, the prompt's tone on a phone set to silent, Focus Tap on the prompt screen over the lock screen, a re-ring asking for the next mission | `WakeProofTest` covers the rules with a pretend counter. Whether the counter answers at once when listened to (it may wait for the next step on some phones, which then counts as no proof), and whether shaking the phone by hand makes it count, were not observed |
| **Protection setup from a browser install**: "Display over other apps" blocked by restricted settings, App info's "Allow restricted settings", then the grant | Only the rules and the screen from a faked state are tested. The test phone's installs came over `adb`, so the wording of Android's block and where the three-dot menu is were not observed |
| **Device admin** beyond what was seen: Stop in Active apps and Clear storage while it is on, and turning it off from Android's Settings, Security, Device admin apps | Uninstall refused, Force stop doing nothing and turning it off from the Protection screen were seen on the phone (above). `ReleaseReadinessTest` checks the receiver and its empty policy list |
| A **rehearsal** ringing over the lock screen and counting when finished; **Extreme Battery Saver** pausing the app | `RingTrapTest` and `RehearsalAndPreflightTest` cover the rules; the real ring of a rehearsal was not seen. What Extreme Battery Saver does to an app not on its essential list is from Pixel's own description, not observed |
| **NFC** tag read over the lock screen | The mission logic is tested; no tag was scanned |
| **QR/barcode** decode with a printed code; **photo match** against a detailed real scene | Decoder/matcher tested on generated images only |
| **TalkBack** end to end, and **right-to-left** on the new controls (How hard?, More options, Protection, Focus Tap, the way-out chain) | Content descriptions and large-text/RTL are tested for the older screens and UI tests that pass on the Pixel 6 cover some of the new ones (`FocusTapUiTest` in RTL); a TalkBack walkthrough and an RTL pass over the new controls on the phone were not done |
| **Headphones / Bluetooth** routing | Policies tested on the JVM; no real headset was connected (see also the row above) |
| **Tablets and foldables** | Layout adapts by window size; not seen on such hardware |
| The Quick Settings **tile** and the **clock widget** placed and used, and any widget on another launcher | On the Pixel launcher the next alarm, alarm list and world clock widgets were placed and their buttons used in a release build (see "Verified on a real device"). The tile was registered, not added to a tile layout |
| Android 17 **background-audio hardening** | On the Pixel 6 it logs `AudioHardening ... would be ignored/muted ... level: full` at ring start while the volume changes and the sound plays (above). A later platform update could enforce more |

### The world clock widget, the bedtime tag and sleep from Health Connect: still to check on a device

**World clock widget.** Use a release build too: a widget that works in a debug build can stay on its loading spinner in
a minified one.

1. Place two widgets with different cities. Both show the right time and date and keep ticking with the app stopped.
2. Go back on "Which clock?". No widget is left behind.
3. Long-press a widget and choose another city (Android 12 and later).
4. Resize through tall, short, narrow and "All my clocks", also at font scale 2.0. Nothing is cut off.
5. Switch the app between 12 and 24 hours. AM/PM shows only with 12 hours.
6. Delete a chosen clock in the app. The widget keeps its city; "All my clocks" drops it.
7. Let midnight pass in the city, then here. "Tomorrow" and "Yesterday" change within a few minutes of the phone being
   used.
8. Dark mode, wallpaper colours on and off, TalkBack on the tall widget, and a phone on Android 8 to 11.

**Bedtime tag.** Needs a blank NFC sticker or card.

1. Set up a blank tag. Close the sheet with the phone still on it: nothing starts.
2. Lift the phone and touch the tag: tracking starts. Touch it again: it goes on.
3. Take away the physical activity and microphone permissions, switch on Record snoring, touch the tag: Android asks,
   then tracking starts.
4. Force stop the app, open and close it, then touch the tag (a cold start).
5. Touch the tag while an alarm rings, and while one is snoozed: the ring screen stays in front and nothing starts.
6. Dismiss an alarm with the phone lying on the tag, lock it and unlock it: no new night starts, and the screen says why.
   Start still works. After 15 minutes the tag works again.
7. One tag for the NFC mission and for bedtime: finish the mission with the phone still on it. No night starts.
8. Turn the bedtime tag off and touch it: "isn't set up", and nothing starts.
9. A tag with a web link, a locked tag, a bank card, a tag that needs formatting, and a tag pulled away while writing.
10. NFC off, and on Android 16 and later tags not allowed to open the app. TalkBack and font scale 2.0.

**Sleep from Health Connect.** Needs another app that writes sleep to Health Connect.

1. Switch it on in the Report tab, allow it, and check a night's times, stages and source name. Repeat in a release build.
2. Open the privacy link in Android's question: "Why WakeNudge reads sleep" appears.
3. Refuse twice, tap the switch again, use "Open Health Connect", allow Sleep and come back: the switch turns on.
4. Take the permission back in Health Connect and return: the other nights go, the phone's own stay, the row says why.
5. Track a night with the phone and a watch: one night, with the snore clips still there.
6. The same on Android 9 to 13 with the Health Connect app, and no switch at all without it.
7. The row and the page at font scale 2.0 and with TalkBack.

### Fixes from the bug hunt: still to check on a device

The device tests pass and steps 2 and 4, and the plain half of step 3, were done on the Pixel 6 (see "Verified on a real
device"); everything else below is still to do, the most important first. Useful for
the run: `adb logcat` for crashes (the line to look for in step 2 is "did not then call Service.startForeground"),
Alarm Health's diagnostics log, and `adb logcat -s SleepTracker Automation`.

**First**

1. **A call during an alarm, phone call.** An Easy alarm (ring timeout 10 minutes) with backup alarms off, 2 minutes
   ahead. Start a phone call and stay on it for 12 minutes. Expect silence during the call, sound when you hang up, and
   the ring ending as missed 10 minutes after that, not before.
   **Call in an app.** The same alarm during a WhatsApp or Telegram voice call. Expect sound after 10 minutes of the
   call, lasting 10 minutes.
2. **Two alarms at once.** Two alarms in the same minute; dismiss the first the instant the second fires, a few times.
   Expect the second to ring every time, and no crash in logcat ("did not then call Service.startForeground").
3. **The second alarm's screen.** An alarm with a maths mission and a plain alarm one minute later. While the first
   rings, wait for the second to queue, then finish the mission. The second must appear on its own screen with "Slide to
   dismiss", ringing, and not be dismissed. Repeat with a timer that runs out during the mission. Then the same pair
   with the phone locked: after dismissing the first, "You're up" must give way to the second alarm's screen, which must
   stay for more than 2 seconds.
4. **The widget buttons, in the release build only.** Next alarm widget: tap Skip next, then Undo skip; the alarm list
   in the app must follow each tap. Alarm list widget: flip a switch; the alarm must change.
5. **Smart wake's early ring.** Run `SmartWakeInstrumentedTest`. Then, on Android 12 or later with the app in the
   background and sleep tracking running, set off smart wake (a 30-minute window; move the phone after ten calm
   minutes). Expect the ring to start with its own tone, no fallback notification and no new "service start" warning in
   Alarm Health. The ring should come a few seconds after the request (about 5 s is expected from how `AlarmManager`
   treats a trigger set for "now"; not observed).
   **Slept through.** An Easy alarm 20 minutes ahead with smart wake on; let the early ring go untouched. Expect it
   still ringing at the alarm's own time and ending 10 minutes after that.
6. **Habits keeping their check-ins.** Run `HabitRepositoryInstrumentedTest`. By hand: tick a habit for today, rename
   it, then move it with an arrow; the tick and the streak stay.

**Then**

7. **The device tests that are new or changed**, on the one device: `RingTakeoverUiTest`,
   `AudioResilienceInstrumentedTest` (its new test stays at alarm volume 1), `EngineInstrumentedTest`,
   `ResilienceInstrumentedTest`, and `RingServiceInstrumentedTest` and `AbuseInstrumentedTest`, which the timeout change
   touches (`ignoringTheFirstAlarmForeverStillLetsTheSecondRing` was checked by reading only). Then the whole suite.
8. **The voice.** An alarm with "announce the time" and a mission. Tap Emergency: no speech for the 3 minutes. Use the
   mission's mute: no speech while muted, and speech back within one repeat interval. With a volume key set to silence:
   the same.
9. **The skip and the lock.** A No mercy alarm with a 12-hour lock window. Skip the next ring, wait until that ring has
   passed and the following one is inside the window, then tap "Clear skip". Expect switching off, editing and deleting
   to stay refused.
10. **After an early ring.** Dismiss an early smart wake ring, then look at the widget, the tile and the status-bar
    alarm icon before the alarm's own time. Expect tomorrow's time. (The alarm's card in the list may still show
    today's; that is a known limit.)
11. **Smart wake during the glow.** An alarm with a 30-minute sunrise and a 30-minute smart wake window. Expect the
    early ring to take over the glow.
12. **A wrong clock.** With a daily and a one-time alarm set, change the date to five years ago, restart the phone, then
    switch automatic time back on. Expect no ring, no "missed alarm" notices, and the one-time alarm still on. (This
    changes the phone's clock, and the device rules at the end of this file allow no system-settings change: it needs
    the owner's say-so, or another device.)
13. **A one-time alarm switched on again.** A one-time alarm rings and is dismissed; set the clock back 10 minutes and
    switch it on. Expect it to ring again at its time. (Same caution as step 12.)
14. **The torch.** An alarm with "flash the torch when ignored" and a Shake mission, ringing as a backup (ignore the
    first ring). Do the mission while filming the torch: it must stay at one flash a second.
15. **Volume back down.** An alarm on "use the phone's alarm volume" with the alarm volume near 40 %. Ignore it for 40
    seconds until it gets louder, then touch the screen. The alarm volume slider must return to about 40 % while it
    still rings.
16. **Headphones.** Set the alarm volume to 3 and start an alarm at a fixed level. Connect earbuds mid-ring and dismiss
    with them in. The alarm volume must be 3 afterwards, with the earbuds in and after removing them. If the speaker's
    level is still the ring's, this phone keeps a separate alarm volume per output: that is the known limit, and is
    worth writing down here.
17. **The recorder.** In the alarm editor's recorder, tap Record and close the sheet at once, several times. The
    microphone indicator must go out within a second each time, not after 30 seconds.
18. **A voice timer and Recents.** With the app closed, set a 10-minute timer by voice, or with `adb shell am start -a
    android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 600 --ez android.intent.extra.alarm.SKIP_UI
    true`. Press Back, reopen the app from Recents: still one timer. Repeat with `SET_ALARM`.
19. **A snooze dismissed from the notification, with sleep tracking.** Start sleep tracking, let an alarm with no
    mission ring, snooze it, tap Dismiss on the snoozed notification. Tracking should end within a few seconds.
20. **The same, for automation apps.** With automation events on and a runtime receiver (Tasker's "Intent Received"),
    do the same snooze and notification Dismiss: exactly one `ALARM_DISMISSED`. Repeat after force-stopping the app
    during the snooze. Also snooze, let it ring again and dismiss on the ring screen: still exactly one.
21. **Sleep sounds and a ring.** Play sleep sounds with a personal file and let an alarm ring: the sounds stop, the
    alarm starts with no audible delay, no crash in logcat.
22. **The default level through a restore.** Set the default level to Hard, export, restore; a new alarm starts at
    Hard.
23. **Hold to dismiss.** A hold-to-dismiss alarm still dismisses on a full hold, and releasing early cancels.
24. **Android 8.0 only** (a device or emulator): force safe mode (the ring screen's crash counter) and lock the phone;
    the safe screen must light the display and show over the lock screen.

**Not practical by hand**, so the JVM tests are the only cover: an alarm whose trigger Android lost while the watchdog
survived (`adb shell cmd alarm` cannot cancel one trigger), a night that cannot be saved (it needs a full disk or a
broken `sleep.db`), and a backup file with an id near the largest 64-bit number (possible by editing a file, but it was
not tried).

### Sleep tracking, sleep sounds, habits and the wake-up report: still to check on a device

What was checked is under "Verified on a real device" above. Everything below has not been. Useful for that run:
`adb logcat -s SleepTracker SleepTrackService` while tracking; `dumpsys activity services` on
`engine.sleeptrack.SleepTrackService` for its types; `adb shell cmd appops get <package> RECORD_AUDIO` for the
microphone; `run-as <package> ls -l no_backup/sleep_clips` for the clips (at most 3 a night, about 40 kB each);
`dumpsys alarm` for the clip clean-up alarm (7 days and a minute after the oldest clip).

**Sleep tracking**
- A real night: whether the stage estimate looks plausible at all. The thresholds (0.1 m/s², the 1.6× and 3× factors, the
  snore frame rules) are reasoned from typical accelerometer and microphone behaviour, not tuned on real nights
- Whether the alarm sounds exactly as without tracking (ramp, no stutter) by ear; the types, the microphone and the
  volume were checked
- A night continuing after a snooze, and the refusal dialog when physical activity is denied
- Whether batching keeps every epoch with the screen off, and whether the Pixel 6's accelerometer is a wake-up sensor
- Battery use over a full night with and without the microphone, with and without a wake-up accelerometer
- Listen, Share and Delete on real clips, and the 7-day clean-up alarm firing
- Process death mid-night closing the night at its last stored epoch
- Whether Android 17 changes anything about `health` or `microphone` services or background sensor batching
- TalkBack, font scale 2.0, 360 dp, RTL and AMOLED on Track my sleep, the night detail and the Sleep report

**Sleep sounds and alarm music**
- How the nine sounds and the eight music tracks actually sound: seams at the loop, clipping, the gentle, standard and
  loud levels compared by ear
- Playback with the screen locked, the notification's remaining time and Stop, every timer choice and the 30-second fade,
  "Until my next alarm" with and without an enabled alarm
- Real audio focus (another media app, a call), wired and Bluetooth headphones disconnecting, media volume keys
- A revoked or deleted personal audio file, overnight battery use, background playback on Android 8, 14 and 17
- TalkBack, font scale 2.0, 360 dp, RTL and the three themes on the Sleep sounds screen

**Habits**
- Reminders delivered on a real phone (inexact, within a 10-minute window or later), Done and Open from the notification,
  and no full-screen ring or alarm sound
- Reminders re-armed after a restart, an app update, a manual clock change and a time-zone change
- The warning when notifications are off and its link to the settings
- A backup round trip with habits, and restoring a file from the previous version (no `habits` key)
- TalkBack, font scale 2.0, 360 dp, RTL and the three themes on the Habits screen, the editor and the Habits report

**Wake-up report**
- The chart and the daily report with real mornings, TalkBack order, font scale 2.0, RTL and AMOLED

### Smart wake, the light mission, the picture and app per alarm, automation events and sleep export: still to check on a device

What was checked on the Pixel 6 is under "Verified on a real device" above; everything below has not been. Useful for
that run: `adb logcat -s SleepTracker Automation` (smart wake logs "smart wake: alarm … due in … s and the sleeper is
stirring" when it acts; the automation broadcaster logs under `Automation`), and Alarm Health's diagnostics log for why an
app did not open.

**Smart wake**
- The basic path: set an alarm 25 minutes ahead, choose smart wake 30, start tracking with the phone on a still surface
  for about 11 minutes (the estimate needs ten calm minutes to find sleep onset), then move it. The alarm should ring at
  once (within the next 30-second epoch), with its own sound, level and missions, as at its time
- After dismissing that early ring: no second ring at the alarm's time, the next occurrence of a repeating alarm armed,
  the history showing the alarm's scheduled time, and the night ending as after any dismissal
- Moving the phone before onset, or outside the window, rings nothing early; with smart wake off nothing changes
- A test alarm, a timer or another alarm's sunrise glow already on when the sleeper stirs: no early ring on top (the
  next alarm's own glow no longer stands in the way; see the bug-hunt list above); after an early ring and a snooze, no
  second early ring
- Whether the rule of thumb wakes anyone at a sensible moment on real nights, and how often a partner, a pet or a soft
  mattress sets it off; at most once a night
- TalkBack, font scale 2.0, 360 dp and RTL on the smart wake chips and the "Smart wake on" line of the tracking screen

**Turn on the light**
- Real lux values at each level in a dark bedroom, with a bedside lamp and with a ceiling light
- That registering the listener again makes the sensor report on real hardware, and that a steady dark room does not fall
  back to the backup mission
- The backup mission on a phone or emulator without a light sensor
- TalkBack announcements, font scale 2.0, 360 dp, RTL, light, dark and AMOLED on the mission screen and the editor line

**Opening an app after dismissing, and the ring picture**
- The app opening after a dismissal: unlocked, locked with a PIN (it should be in front after unlocking), with a
  still-awake check following, after the way out, and not after a snooze or from the notification
- Android 14 to 17 background-activity-start rules for this launch from a visible `showWhenLocked` activity
- The photo picker on Android 8 to 10 (the document-picker fallback) and HEIC photos
- The picture's look and contrast on the device in light, dark and AMOLED, wallpaper colours on and off, RTL, TalkBack
  (the picture must not be announced), and the first frame appearing without waiting for the picture
- An alarm ringing before the first unlock after a restart: the ordinary screen, no picture, no delay
- The janitor deleting a deleted alarm's picture 3 minutes later, and Undo within that time keeping it
- `RingPictureUiTest` and `DatabaseMigrationTest.version5To6KeepsEveryAlarmWithNoAppAndNoPicture`; an app update from a
  version-5 database on a real phone keeping every alarm

**Automation events and sleep export**
- That Tasker (or another automation app) receives each broadcast with the extras as described, and Tasker's variable
  names for them
- The CSV opening correctly in Google Sheets, Excel and LibreOffice, and the file picker on Android 8 and on 15 and later
- The two new rows (the Settings switch and Export my nights) at font scale 2.0, 360 dp, RTL, and in light, dark and
  AMOLED, and their TalkBack reading

### Rotating repeats, the recorded alarm sound, sleep debt, Breathe and the nap alarm: still to check on a device

What was checked on the Pixel 6 is under "Verified on a real device"; everything below has not been.

**Rotating repeats**
- Install over 1.0.140 with a few alarms set: every alarm is still there with the same days, and Alarm Health shows
  nothing new
- A new alarm 2 minutes ahead with today's chip: a "Pattern" row under the chips set to "Every week", no "Next rings".
  Choose "Every 2 weeks": "Starting" shows today and "Next rings" lists today, then the same weekday two weeks later.
  Save: the card says "Every 2 weeks: <day>", and it rings
- Set Starting to tomorrow: "Next rings" begins one week from today; the list widget and the next-alarm widget show that
  day too
- Every day with "Days on, days off", 2 on, 1 off, today first: the day chips disappear, "Next rings" shows today,
  tomorrow, then skips a day; the card says "2 days on, 1 off". "Skip next" skips only today's ring
- A locked repeating alarm (edit lock, saved more than 10 minutes ago, inside its window): a Pattern change cannot be
  saved without proving you are awake
- Export a backup, delete the alarms, restore: both patterns come back with their start dates
- A real ring on a pattern day, and none on an off day
- The editor at font scale 2.0, 360 dp, RTL, light, dark and AMOLED, and TalkBack: Pattern read as a button with its
  value, the choices as radio buttons, the steppers as "Decrease/Increase Days on", "Next rings" read again after a step
- The two migration tests, and an update from 1.0.140 with real alarms

**Recorded alarm sound**
- Sound, One sound, More sounds, **Record my own…**: the privacy line shows. Record: Android asks for the microphone.
  About 5 s of speech, the meter moving and the time counting, Stop: "Saving…", then "My recording, 5 s" (give or take a
  second). Play plays it whole on the alarm volume
- Stop after 1 s: "Too short. Record at least 2 seconds."; 5 s of silence face down on a bed: "Too quiet. Hold the phone
  closer and try again."
- Use this, save, and let the alarm ring: the recording loops with the usual ramp and escalation
- With the recorder open and recording, an alarm starting: the take stops, "Stopped because an alarm started ringing.
  Nothing was kept."; while it rings, Record says "You can't record while an alarm is ringing." With sleep tracking on:
  "You can't record while sleep tracking is on."
- Restart the phone and do not unlock it; the recording alarm must ring with the built-in tone and Alarm Health mention a
  backup sound. After unlocking, the next ring uses the recording
- Clean-up: a take closed without Use this is gone from `files/recorded_sounds` (`adb shell run-as
  com.riyadm.wakenudge ls files/recorded_sounds`); a replaced recording is gone about 3 minutes after saving; a recording
  set as the new-alarm default stays after 3 minutes and a restart
- The microphone denied: the "isn't allowed" text and the App settings button
- A restore where the file is missing (deleted, or another phone): the device-sound warning, "Recording missing", and a
  ring with the built-in tone
- Font scale 2.0, 360 dp, RTL, TalkBack, light, dark and AMOLED on the sheet: every button reachable and labelled, the
  meter silent for TalkBack, the time read
- Whether the -40 dBFS quiet line and the +24 dB cap suit real voices and phones, and recording while another app holds
  the microphone
- `RecordedSoundInstrumentedTest`

**Sleep debt and Breathe**
- Fewer than 5 tracked nights in 14 days: "Track 5 nights to see your sleep debt" and the count; with 5 or more, the
  number (or "No sleep debt"), the nights line and the footnote. Optionally compare with the sum of (need − asleep) from
  the Report tab's Sleep section
- Change: the Sleep need dialog stops at 5 h and 11 h, the card changes at once, and the value stays after leaving
- Breathe in light, dark and AMOLED: a dark page with light status bar icons. Box, 1 min: the circle grows, holds,
  shrinks and holds small, a soft tick at each change, the screen not timing out (with a 15 s timeout), "Done. Good
  night." after 64 s and back to the Sleep screen, then the screen timing out normally
- Haptic feedback off: the note says so and nothing vibrates (and how faint the tick is on phones with a weak
  `ContextClick`)
- Home, the power button and Stop each return to the start page
- A test alarm or a 1-minute timer during a 3-minute session: the ring screen comes up, and after dismissing the app is on
  the Sleep screen; Breathe opened during a ring closes at once
- Remove animations, and TalkBack: the circle still, a seconds countdown and "About N min left"; TalkBack reads In / Hold
  / Out once per change
- Largest font and display size, 360 dp, RTL: the debt card, the Sleep need dialog and the Breathe start page fit and
  scroll, and the back arrow points the right way
- `BreatheUiTest`

**Nap alarm**
- Default level Hard: the Nap button sits beside the round + (on the other side in RTL), level with it, and the last card
  stays above both buttons when scrolled to the end
- The sheet: 20 min selected, "Rings at" now plus 20 min rounded up, changing with the chip and as the minute turns
- Start: the snackbar "Nap alarm at HH:MM" with Undo; the card in the list, the Next alarm card, the widget and the Quick
  Settings tile show it. Undo removes it, from Alarm Health and the widget too
- A 15-min nap: level Normal, Mixed missions, snooze 5 min, editable for 10 minutes and then locked until the ring
- Ring, snooze once, dismiss with the missions: the card is gone
- With Pause all (vacation) on, and with today as a vacation or holiday date: the nap still rings
- At 23:50, a 20-min nap: the snackbar says 00:10 (or 00:11) and the card says Tomorrow
- Font scale 2.0, landscape, 360 dp, RTL, TalkBack (the button, chips and the "Rings at" live region), light, dark and
  AMOLED, and the sheet over the navigation bar with gesture navigation

## Device safety rules used for this project

- Exactly one physical device was used, identified by model **and** serial before every command, with `adb -s <serial>`
  on each call. Another attached device was never touched.
- No factory reset, bootloader unlock or system-settings change. Test alarms and backups made during testing were deleted.
