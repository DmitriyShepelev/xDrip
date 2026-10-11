package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Native session state is private to its collector. App credentials and output
 * settings must remain in the main-process store when the default changes.
 */
final class SensorPreferences implements SharedPreferences {
    private final SharedPreferences app;
    private final SharedPreferences sensor;

    SensorPreferences(SharedPreferences app, SharedPreferences sensor) {
        this.app = app;
        this.sensor = sensor;
    }

    static boolean sensorKey(String key) {
        String lower = key.toLowerCase(java.util.Locale.US);
        return lower.startsWith("g5") || lower.startsWith("g6")
                || lower.startsWith("ob1") || lower.startsWith("dex_")
                || lower.startsWith("keks") || lower.startsWith("last-ob1-")
                || lower.startsWith("gcm-bgs-")
                || lower.startsWith("pref_sensor_expire")
                || lower.startsWith("dual-g6-") || lower.startsWith("secondary-g5-")
                || lower.equals("last-calibration-pipe-timestamp") || lower.equals("last_send_previous")
                || lower.equals("buggy-samsung-enabled") || lower.equals("offer-hard-reset-dex")
                || lower.equals("log ob1 unknown firmware") || lower.equals("update_alternate_dex_session_start_time");
    }

    private SharedPreferences store(String key) {
        return sensorKey(key) ? sensor : app;
    }

    static void migrate(SharedPreferences old, SharedPreferences target) {
        if (target.getBoolean("migration-complete", false)) return;
        SharedPreferences.Editor edit = target.edit();
        for (Map.Entry<String, ?> entry : old.getAll().entrySet()) {
            if (!sensorKey(entry.getKey())) continue;
            Object value = entry.getValue();
            String key = entry.getKey();
            if (value instanceof String) edit.putString(key, (String) value);
            else if (value instanceof Long) edit.putLong(key, (Long) value);
            else if (value instanceof Integer) edit.putInt(key, (Integer) value);
            else if (value instanceof Boolean) edit.putBoolean(key, (Boolean) value);
            else if (value instanceof Float) edit.putFloat(key, (Float) value);
        }
        if (!edit.putBoolean("migration-complete", true).commit()) {
            throw new IllegalStateException("Cannot preserve existing G6 session state");
        }
    }

    @Override
    public Map<String, ?> getAll() {
        Map<String, Object> values = new HashMap<>();
        for (Map.Entry<String, ?> entry : app.getAll().entrySet()) {
            if (!sensorKey(entry.getKey())) values.put(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, ?> entry : sensor.getAll().entrySet()) {
            if (sensorKey(entry.getKey())) values.put(entry.getKey(), entry.getValue());
        }
        return values;
    }

    @Override
    public String getString(String key, String value) { return store(key).getString(key, value); }
    @Override
    public Set<String> getStringSet(String key, Set<String> value) { return store(key).getStringSet(key, value); }
    @Override
    public int getInt(String key, int value) { return store(key).getInt(key, value); }
    @Override
    public long getLong(String key, long value) { return store(key).getLong(key, value); }
    @Override
    public float getFloat(String key, float value) { return store(key).getFloat(key, value); }
    @Override
    public boolean getBoolean(String key, boolean value) { return store(key).getBoolean(key, value); }
    @Override
    public boolean contains(String key) { return store(key).contains(key); }
    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        app.registerOnSharedPreferenceChangeListener(listener);
        sensor.registerOnSharedPreferenceChangeListener(listener);
    }
    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        app.unregisterOnSharedPreferenceChangeListener(listener);
        sensor.unregisterOnSharedPreferenceChangeListener(listener);
    }

    @Override
    public Editor edit() {
        return new Editor() {
            private final Editor common = app.edit();
            private final Editor nativeState = sensor.edit();
            private Editor target(String key) { return sensorKey(key) ? nativeState : common; }
            @Override
            public Editor putString(String key, String value) { target(key).putString(key, value); return this; }
            @Override
            public Editor putStringSet(String key, Set<String> value) { target(key).putStringSet(key, value); return this; }
            @Override
            public Editor putInt(String key, int value) { target(key).putInt(key, value); return this; }
            @Override
            public Editor putLong(String key, long value) { target(key).putLong(key, value); return this; }
            @Override
            public Editor putFloat(String key, float value) { target(key).putFloat(key, value); return this; }
            @Override
            public Editor putBoolean(String key, boolean value) { target(key).putBoolean(key, value); return this; }
            @Override
            public Editor remove(String key) { target(key).remove(key); return this; }
            @Override
            public Editor clear() { common.clear(); nativeState.clear(); return this; }
            @Override
            public boolean commit() { return common.commit() & nativeState.commit(); }
            @Override
            public void apply() { common.apply(); nativeState.apply(); }
        };
    }
}
