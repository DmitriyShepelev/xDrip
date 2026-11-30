package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.util.AtomicFile;

import com.eveningoutpost.dexdrip.Home;
import com.eveningoutpost.dexdrip.cgm.dex.TxIdHelper;
import com.eveningoutpost.dexdrip.models.JoH;
import com.eveningoutpost.dexdrip.services.Ob1G5CollectionService;
import com.eveningoutpost.dexdrip.utilitymodels.Pref;
import com.eveningoutpost.dexdrip.xdrip;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The two collectors must never share a JVM: OB1, ActiveAndroid and its command queue
 * are process singletons. A profile's database and transmitter state stay with that
 * profile; only the main process may produce glucose outputs.
 */
public final class DualG6 {
    public static final String PROCESS_SUFFIX = ":dual_g6";
    public static final int SECONDARY_NOTIFICATION = 8812;
    private static Context storage;
    private static State startup;
    private static volatile State latestMainState;
    private static boolean secondary;
    private static SharedPreferences.OnSharedPreferenceChangeListener transmitterGuard;
    private static SharedPreferences guardedPreferences;
    private static String phoneEpoch;
    private static final ThreadLocal<State> lockedState = new ThreadLocal<>();

    private DualG6() { }

    public static final class State {
        public final boolean enabled;
        public final String first;
        public final String second;
        public final int defaultProfile;
        public final long generation;

        public State(boolean enabled, String first, String second, int defaultProfile, long generation) {
            if (defaultProfile < 0 || defaultProfile > 1 || generation < 0) {
                throw new IllegalArgumentException("Invalid sensor configuration");
            }
            if (enabled && (!validId(first) || !validId(second) || first.equals(second))) {
                throw new IllegalArgumentException("Two different six-character G6 transmitter IDs are required");
            }
            if (first == null || second == null || (!first.isEmpty() || !second.isEmpty())
                    && (!validId(first) || !validId(second) || first.equals(second))) {
                throw new IllegalArgumentException("Invalid saved transmitter pair");
            }
            this.enabled = enabled;
            this.first = first;
            this.second = second;
            this.defaultProfile = defaultProfile;
            this.generation = generation;
        }

        public String transmitter(int profile) {
            if (profile != 0 && profile != 1) throw new IllegalArgumentException("Invalid sensor");
            return profile == 0 ? first : second;
        }

        public State select(int profile) {
            if (!enabled || !validId(transmitter(profile))) {
                throw new IllegalStateException("Configure and enable both sensors first");
            }
            if (profile == defaultProfile) throw new IllegalArgumentException("Sensor is already the default");
            return new State(true, first, second, profile, generation + 1);
        }

        /** Binds a profile's retained history to a new physical transmitter, e.g. after expiry. */
        public State replace(int profile, String id) {
            String next = normalizeId(id);
            String old = transmitter(profile);
            if (!enabled) throw new IllegalStateException("Configure and enable both sensors first");
            if (!validId(next)) throw new IllegalArgumentException("Enter a valid six-character G6 transmitter ID");
            if (next.equals(old)) throw new IllegalArgumentException("This sensor already uses " + next);
            if (next.equals(transmitter(1 - profile))) {
                throw new IllegalArgumentException(next + " is already the other sensor's transmitter");
            }
            return profile == 0 ? new State(true, next, second, defaultProfile, generation + 1)
                    : new State(true, first, next, defaultProfile, generation + 1);
        }
    }

    public static String normalizeId(String id) {
        return id == null ? "" : id.trim().toUpperCase(Locale.US);
    }

    public static boolean validId(String id) {
        return TxIdHelper.isValidSerialNumber(id);
    }

    public static void initialize(Context context, boolean isSecondary) {
        storage = context;
        secondary = isSecondary;
        startup = read(context);
        latestMainState = isSecondary ? null : startup;
        if (isSecondary) {
            phoneEpoch = null;
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences("dual_g6_phone_epoch", Context.MODE_PRIVATE);
        String epoch = prefs.getString("id", "");
        boolean configured = !startup.first.isEmpty();
        if (epoch.isEmpty()) {
            epoch = java.util.UUID.randomUUID().toString();
            if (!prefs.edit().putString("id", epoch)
                    .putBoolean("configured_seen", configured).commit()) {
                throw new IllegalStateException("Cannot save phone glucose source identity");
            }
        } else if (configured && !prefs.getBoolean("configured_seen", false)
                && !prefs.edit().putBoolean("configured_seen", true).commit()) {
            throw new IllegalStateException("Cannot record configured glucose source identity");
        }
        if (!validEpoch(epoch)) {
            throw new IllegalStateException("Invalid phone glucose source identity");
        }
        phoneEpoch = epoch;
    }

    public static boolean validEpoch(String epoch) {
        try {
            return epoch != null && java.util.UUID.fromString(epoch).toString().equals(epoch);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static String phoneEpoch() {
        if (phoneEpoch == null) throw new IllegalStateException("Phone glucose source identity is unavailable");
        return phoneEpoch;
    }

    public static boolean isSecondaryProcess(Context context) {
        String name = Build.VERSION.SDK_INT >= 28 ? Application.getProcessName() : null;
        if (name == null) {
            ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager != null) {
                try {
                    java.util.List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
                    if (processes != null) {
                        for (ActivityManager.RunningAppProcessInfo process : processes) {
                            if (process.pid == Process.myPid()) name = process.processName;
                        }
                    }
                } catch (SecurityException e) {
                    android.util.Log.e("DualG6", "Cannot list app processes", e);
                }
            }
        }
        if (name == null) {
            try (FileInputStream cmdline = new FileInputStream("/proc/self/cmdline")) {
                name = processNameFrom(cmdline);
            } catch (IOException e) {
                android.util.Log.e("DualG6", "Cannot read process name from /proc/self/cmdline", e);
            }
        }
        return secondaryProcessName(name, context.getPackageName());
    }

    static String processNameFrom(InputStream cmdline) throws IOException {
        byte[] bytes = new byte[256];
        int length = 0;
        int next;
        while (length < bytes.length && (next = cmdline.read()) > 0) {
            bytes[length++] = (byte) next;
        }
        return length == 0 ? null : new String(bytes, 0, length, StandardCharsets.UTF_8).trim();
    }

    static boolean secondaryProcessName(String name, String packageName) {
        if ((packageName + PROCESS_SUFFIX).equals(name)) return true;
        if (packageName.equals(name)) return false;
        throw new IllegalStateException("Cannot identify the xDrip process; collection is stopped");
    }

    public static boolean isSecondary() {
        return secondary;
    }

    static Context storage() {
        return storage == null ? xdrip.getAppContext() : storage;
    }

    public static State current() {
        State state = lockedState.get();
        if (state != null) return state;
        // Only the main JVM writes configuration; the secondary must recheck it until shutdown.
        if (!secondary && latestMainState != null) return latestMainState;
        return read(storage == null ? xdrip.getAppContext() : storage);
    }

    public static int profile() {
        return startup == null ? 0 : secondary ? 1 - startup.defaultProfile : startup.defaultProfile;
    }

    public static String databaseName() {
        return profile() == 0 ? "DexDrip.db" : "DualG6.db";
    }

    public static String persistentStoreName() {
        return configuredAtStartup() ? "persist_g6_native_" + profile() : "persist_internal_store";
    }

    public static boolean configuredAtStartup() {
        return startup != null && !startup.first.isEmpty();
    }

    public static boolean enabledAtStartup() {
        return startup != null && startup.enabled;
    }

    public static String transmitterId() {
        return startup == null ? "" : startup.transmitter(profile());
    }

    public static boolean collectorAllowed() {
        if (startup == null) return !secondary;
        State state = current();
        return state.generation == startup.generation
                && state.defaultProfile == startup.defaultProfile
                && state.enabled == startup.enabled
                && (!secondary || state.enabled);
    }

    public static boolean outputsAllowed() {
        if (secondary || !collectorAllowed()) return false;
        if (!configuredAtStartup()) return true;
        SharedPreferences prefs = Pref.getInstance();
        return prefs != null
                && transmitterId().equals(normalizeId(prefs.getString("dex_txid", "")))
                && nativeCollectionSettings(prefs)
                && (!enabledAtStartup() || nativeSettings(prefs));
    }

    public static synchronized void withDefaultOutput(Runnable output) {
        if (outputsAllowed()) output.run();
    }

    public static boolean acceptsTransmitterId(String id) {
        return !configuredAtStartup() || transmitterId().equals(normalizeId(id));
    }

    public static boolean nativeIngressAllowed() {
        return !configuredAtStartup() || collectorAllowed()
                && nativeCollectionSettings(Pref.getInstance())
                && acceptsTransmitterId(Ob1G5CollectionService.getTransmitterID());
    }

    public static boolean nativeSettings(SharedPreferences prefs) {
        return nativeCollectionSettings(prefs) && !prefs.getBoolean("enable_wearG5", false);
    }

    public static boolean nativeCollectionSettings(SharedPreferences prefs) {
        return "DexcomG5".equals(prefs.getString("dex_collection_method", ""))
                && prefs.getBoolean("using_g6", false)
                && prefs.getBoolean("use_ob1_g5_collector_service", false)
                && prefs.getBoolean("ob1_g5_use_transmitter_alg", false)
                && !prefs.getBoolean("ob1_g5_fallback_to_xdrip", false)
                && !prefs.getBoolean("display_glucose_from_plugin", false);
    }

    public static State enable(String secondId) {
        State state = current();
        String first = normalizeId(Pref.getString("dex_txid", ""));
        String other = normalizeId(secondId);
        if (!nativeSettings(Pref.getInstance())) {
            throw new IllegalStateException("Select G6 native mode, disable fallback and watch collection first");
        }
        if (com.eveningoutpost.dexdrip.watch.thinjam.BlueJayEntry.isPhoneCollectorDisabled()) {
            throw new IllegalStateException("Enable phone collection in BlueJay settings first");
        }
        if (!state.first.isEmpty()) {
            if (!other.equals(state.transmitter(1 - state.defaultProfile))
                    || !first.equals(state.transmitter(state.defaultProfile))) {
                throw new IllegalArgumentException("Configured transmitter IDs cannot be reassigned to another history");
            }
            return new State(true, state.first, state.second, state.defaultProfile, state.generation + 1);
        }
        return new State(true, first, other, 0, state.generation + 1);
    }

    private static AtomicFile file(Context context) {
        if (context == null) throw new IllegalStateException("Application context is unavailable");
        return new AtomicFile(new File(context.getFilesDir(), "dual-g6.json"));
    }

    public static synchronized State read(Context context) {
        AtomicFile file = file(context);
        try (FileOutputStream lockFile = new FileOutputStream(new File(context.getFilesDir(), "dual-g6.lock"), true);
             FileLock ignored = lockFile.getChannel().lock()) {
            return readLocked(file, context);
        } catch (IOException | JSONException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot read sensor configuration; collection is stopped", e);
        }
    }

    private static State readLocked(AtomicFile file, Context context) throws IOException, JSONException {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath() + ".bak").exists()) {
            if (context.getSharedPreferences("dual_g6_phone_epoch", Context.MODE_PRIVATE)
                    .getBoolean("configured_seen", false)) {
                throw new IllegalStateException("Saved G6 sensor pair is missing; restore its configuration before collecting");
            }
            return new State(false, "", "", 0, 0);
        }
        JSONObject json = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
        return new State(json.getBoolean("enabled"), json.getString("first"), json.getString("second"),
                json.getInt("default"), json.getLong("generation"));
    }

    public static synchronized void withValidatedRequest(Bundle request, Runnable command) {
        Context context = storage == null ? xdrip.getAppContext() : storage;
        AtomicFile file = file(context);
        try (FileOutputStream lockFile = new FileOutputStream(new File(context.getFilesDir(), "dual-g6.lock"), true);
             FileLock ignored = lockFile.getChannel().lock()) {
            State state;
            try {
                state = readLocked(file, context);
            } catch (JSONException | IllegalArgumentException e) {
                throw new IllegalStateException("Cannot read sensor configuration; collection is stopped", e);
            }
            lockedState.set(state);
            try {
                validateRequest(request);
                command.run();
            } finally {
                lockedState.remove();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot lock sensor configuration; command not sent", e);
        }
    }

    public static synchronized void write(Context context, State state) {
        write(context, state, null);
    }

    // beforeCommit runs under the cross-process configuration lock, so collectors cannot
    // observe its side effects against the old configuration.
    private static synchronized void write(Context context, State state, Runnable beforeCommit) {
        AtomicFile file = file(context);
        FileOutputStream stream = null;
        try (FileOutputStream lockFile = new FileOutputStream(new File(context.getFilesDir(), "dual-g6.lock"), true);
             FileLock ignored = lockFile.getChannel().lock()) {
            if (beforeCommit != null) beforeCommit.run();
            JSONObject json = new JSONObject();
            json.put("enabled", state.enabled);
            json.put("first", state.first);
            json.put("second", state.second);
            json.put("default", state.defaultProfile);
            json.put("generation", state.generation);
            stream = file.startWrite();
            stream.write(json.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
            if (!secondary) latestMainState = state;
        } catch (IOException | JSONException e) {
            if (stream != null) file.failWrite(stream);
            throw new IllegalStateException("Cannot save sensor configuration", e);
        }
    }

    public static Uri secondaryUri(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".dualg6");
    }

    public static Bundle request(Context context, State state, int profile) {
        Bundle bundle = new Bundle();
        bundle.putLong("generation", state.generation);
        bundle.putInt("profile", profile);
        bundle.putString("transmitter", state.transmitter(profile));
        return bundle;
    }

    public static void validateRequest(Bundle request) {
        State state = current();
        if (request == null || !state.enabled || !collectorAllowed()
                || request.getLong("generation", -1) != state.generation
                || request.getInt("profile", -1) != profile()
                || !state.transmitter(profile()).equals(request.getString("transmitter"))) {
            throw new IllegalStateException("Sensor selection changed; reopen Sensors and retry");
        }
    }

    public static void startSecondary(Context context) {
        if (isSecondary() || !current().enabled || !collectorAllowed()) return;
        if (JoH.isServiceRunningInForeground(SecondaryG6Service.class)) return;
        Intent intent = new Intent(context, SecondaryG6Service.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
    }

    public static synchronized void restart(Context context, State next) {
        restart(context, next, null);
    }

    /** {@code beforeCommit} runs after validation and before the new configuration is published. */
    public static synchronized void restart(Context context, State next, Runnable beforeCommit) {
        if (isSecondary()) throw new IllegalStateException("Only the main app can change the default");
        State old = current();
        if (!collectorAllowed() || next.generation != old.generation + 1) {
            throw new IllegalStateException("Sensor configuration changed; reopen Sensors and retry");
        }
        if (next.enabled && !nativeSettings(Pref.getInstance())) {
            throw new IllegalStateException("Restore native G6 phone collection settings before changing the default");
        }
        if (!com.eveningoutpost.dexdrip.models.AlertType.toSettings(context)) {
            throw new IllegalStateException("Cannot preserve glucose alerts");
        }
        if (!com.eveningoutpost.dexdrip.utilitymodels.PersistentStore.commit()) {
            throw new IllegalStateException("Cannot preserve G6 sensor session state");
        }
        // Commit before terminating either JVM: old callbacks fail closed on generation.
        write(context, next, beforeCommit);
        if (old.defaultProfile != next.defaultProfile) {
            com.eveningoutpost.dexdrip.utilitymodels.AlertPlayer.getPlayer().stopAlert(context, true, false);
        }
        try {
            Bundle pid = context.getContentResolver().call(secondaryUri(context), "pid", null, null);
            if (pid != null) {
                int otherPid = pid.getInt("pid", -1);
                if (otherPid > 0 && otherPid != Process.myPid()) Process.killProcess(otherPid);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            android.util.Log.e("DualG6", "Second collector unavailable during restart", e);
        }
        Intent intent = new Intent(context, Home.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        PendingIntent pending = PendingIntent.getActivity(context, 8813, intent,
                PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        long restartAt = System.currentTimeMillis() + 1500;
        try {
            alarms.setExact(AlarmManager.RTC_WAKEUP, restartAt, pending);
        } catch (SecurityException e) {
            android.util.Log.e("DualG6", "Exact restart alarm denied; scheduling an inexact restart", e);
            alarms.set(AlarmManager.RTC_WAKEUP, restartAt, pending);
        }
        Process.killProcess(Process.myPid());
    }

    public static void prepareMainPreferences(Context context) {
        State state = startup;
        if (state == null || state.first.isEmpty()) return;
        SharedPreferences prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(context);
        if (!prefs.edit().putString("dex_txid", state.transmitter(profile())).commit()) {
            throw new IllegalStateException("Cannot select default transmitter");
        }
        if (transmitterGuard == null) {
            transmitterGuard = (changed, key) -> {
                if ("dex_txid".equals(key) && !acceptsTransmitterId(changed.getString(key, ""))) {
                    android.util.Log.e("DualG6", "Rejecting transmitter ID change for a retained sensor history");
                    if (!changed.edit().putString(key, transmitterId()).commit()) {
                        throw new IllegalStateException("Cannot restore configured transmitter ID");
                    }
                }
            };
        }
        if (guardedPreferences != prefs) {
            if (guardedPreferences != null) {
                guardedPreferences.unregisterOnSharedPreferenceChangeListener(transmitterGuard);
            }
            prefs.registerOnSharedPreferenceChangeListener(transmitterGuard);
            guardedPreferences = prefs;
        }
    }
}
