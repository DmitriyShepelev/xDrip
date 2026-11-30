# Quick Start

### Two native Dexcom G6 sensors in one phone APK

This is opt-in and disabled by default. With **G6**, **OB1 collector**, and
**native transmitter algorithm** selected (xDrip algorithm fallback and watch
collection disabled), open the Home menu's **Sensors (two native G6)** screen.
Enable two-transmitter collection and enter the other six-character transmitter
ID. Each transmitter needs its own sensor; this is not two readings from one
transmitter. Both Bluetooth collectors run inside this APK in separate Android
processes, with separate databases, session state and persistent command queues.
No data is obtained from a second app.

Stop collection in any other app connected to either transmitter yourself.
Grant xDrip the usual Bluetooth/location and background-running permissions.
The history-only collector has a separate, silent ongoing notification;
accept/reject messages appear there and on the Sensors screen.

The single **Default** selector controls all glucose outputs: alarms, speech,
uploads, AndroidAPS/local broadcasts, calibration screens and watch sync.
Changing the default, enabling or disabling the feature briefly restarts xDrip
and both collectors. Check the selected source and its current reading after
restart; Android may delay that restart when exact alarms are unavailable.
There is **no automatic fallback**, averaging or substitution if the
default is stale, warming up, stopped or unavailable.

The Sensors screen shows both transmitters' read-only details together above
their current readings and separate 24-hour graphs: last checked raw battery
voltage readings (A/B), saved sensor code, local session start, last known
transmitter state, last connection since the collector started, and pending commands. Missing
details are shown as unavailable; a local session start alone does not prove
that the transmitter accepted it. The regular Settings page remains tied to
the selected default. Graph interaction never changes the default. Gaps and
session boundaries break graph lines. Native session start (including the
printed G6 code or `0000`),
stop and fingerstick calibration controls explicitly name the target transmitter;
commands wait for its next connection and normal G6 warmup still applies.
Transmitter IDs cannot be reassigned to the other configured history. To swap in
a new transmitter (for example after expiry), stop that sensor's session, then
use **Replace this transmitter** on the Sensors screen; its history is kept and
both collectors restart. The Replace dialog optionally takes the new sensor's
code: it is saved for the new transmitter and that sensor session starts
automatically after the transmitter's first connection (shown as "Pending
start" in the sensor's details). Pressing Start before a transmitter has
connected also saves the code this way; Stop, replacing the transmitter again,
or a session the transmitter already reports cancels a pending start. Each sensor's details also show transmitter days
against the 100-day limit (180 for modified transmitters).
If a previously activated pair's configuration is missing, collection stops
rather than assigning either transmitter to the wrong history. Restore the
matching pair configuration before collecting again. An interrupted first
setup can still reopen the original single-sensor collector.

Disabling stops the other collector and retains both histories; single-sensor
native G6 operation continues with the last explicitly selected default. Saved
transmitter IDs remain locked even while dual collection is off: changing
collection method is not supported, and replacing a transmitter requires dual
collection to be on. Existing remote
uploads may retain readings previously delivered from another default. Matching
Wear builds clear displayed glucose and graphs when the source changes or has
no reading, replace watch glucose/calibration history, and reject delayed
packets from the old source; treatments and settings remain.
Matching phone and Wear builds also re-baseline the watch if phone app data is
reset or the watch is paired to a different phone; delayed packets from the old
installation remain rejected. An interrupted watch glucose reset finishes on
the next watch app startup, even if the phone is offline; the saved collector
mode is restored before watch glucose resumes. If reverting to an
older phone build without
source-epoch support, reset watch glucose history before relying on its display.
Older Wear builds require a manual glucose-history reset after changing default.
Inbound watch glucose and collector-takeover requests are ignored in two-G6 mode.
Local histories are never merged.
Pending treatment and fingerstick uploads remain in the old profile when the
default changes; they may not upload until that profile becomes the default again.
This feature does not install or update phone/watch apps.
Legacy database/cloud backups export only the selected profile, not both
histories or the native session-state/pair-configuration files. Keep separate
exports for each profile. Database restores are blocked while two-G6 collection
is enabled; never use a single-profile backup to replace the other profile.

### Updating a customized installation

Rebase the fork's custom commits onto the latest `NightscoutFoundation/xDrip`
`master` on a separate branch, retaining the upstream build-tool versions when
resolving conflicts. The `variant4` flavor uses `jamorham.xdrip.plus.variant4`
on both phone and watch so it can coexist with the standard app.

Build matching local installers with:

```powershell
.\gradlew.bat :app:assembleProdDebug :app:assembleVariant4Debug :wear:assembleProdDebug :wear:assembleVariant4Debug
```

Before updating in place, verify that each APK's signing certificate matches the
installed package. Use `adb install -r` with an explicit device serial to retain
app data; do not uninstall or clear data to resolve an update failure.

### Currently Recommended IDE

Android Studio Giraffe | 2022.3.1 Patch 3


### Lombok Plugin

Until we are using Android Studio Iguana (where the lombok regression is believed to be corrected) you will need to manually install the lombok plugin jar from the etc source tree folder.

To install it you go to Settings -> Plugins -> Cog icon -> Install plugin from disk -> select the lombok-giraffe.jar file

### Android Studio Bugs and Regressions

Be aware that each new version of Android Studio introduces more regressions and bugs. There are still uncorrected bugs which were introduced back in version 3.6! Also each IDE version is tightly coupled with various versions of gradle which are also tightly coupled with various versions of the Android framework tools.

What this means, is that even though the command line compilation always works fine, any single version of Android Studio is unable to compile the entire xDrip source tree history and is likely to break in misleading and confusing ways based on simple dependency changes as there is such poor support in Android Studio for forward or backwards compatibility.

Expect to have to run multiple different versions of Android Studio over time or where in the commit history you may be working from and for each new version to potentially introduce new and unpredictable issues. Expect to have to clear cache and restart to avoid being misled about the source of errors.