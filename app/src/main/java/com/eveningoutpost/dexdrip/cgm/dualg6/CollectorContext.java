package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

public final class CollectorContext extends ContextWrapper {
    private SharedPreferences statePreferences;
    public CollectorContext(Context base) {
        super(base);
    }

    @Override
    public SharedPreferences getSharedPreferences(String name, int mode) {
        if ("persist_internal_store".equals(name)) {
            if (statePreferences == null) {
                SharedPreferences nativeState = super.getSharedPreferences(DualG6.persistentStoreName(), mode);
                if (DualG6.isSecondary() || !DualG6.configuredAtStartup()) {
                    statePreferences = nativeState;
                } else {
                    SharedPreferences appState = super.getSharedPreferences(name, mode);
                    SensorPreferences.migrate(appState, super.getSharedPreferences("persist_g6_native_0", mode));
                    statePreferences = new SensorPreferences(appState, nativeState);
                }
            }
            return statePreferences;
        }
        if (DualG6.isSecondary() && name.equals(getPackageName() + "_preferences")) {
            return super.getSharedPreferences("dual_g6_collector_" + DualG6.profile(), mode);
        }
        return super.getSharedPreferences(name, mode);
    }

    private boolean allowed(Intent intent) {
        return !DualG6.isSecondary() || intent.getComponent() != null
                && intent.getComponent().getClassName().equals(SecondaryG6Service.class.getName());
    }

    @Override
    public ComponentName startService(Intent intent) {
        return allowed(intent) ? super.startService(intent) : null;
    }

    @Override
    public ComponentName startForegroundService(Intent intent) {
        return allowed(intent) ? super.startForegroundService(intent) : null;
    }

    @Override
    public boolean stopService(Intent intent) {
        if (!allowed(intent)) {
            Log.e("DualG6", "Second collector cannot stop another app service");
            return false;
        }
        return super.stopService(intent);
    }

    @Override
    public void sendBroadcast(Intent intent) {
        if (DualG6.outputsAllowed()) super.sendBroadcast(intent);
    }

    @Override
    public void sendBroadcast(Intent intent, String permission) {
        if (DualG6.outputsAllowed()) super.sendBroadcast(intent, permission);
    }

    @Override
    public void startActivity(Intent intent) {
        if (!DualG6.isSecondary()) super.startActivity(intent);
    }

    public void prepareSecondaryPreferences() {
        SharedPreferences.Editor edit = getSharedPreferences(getPackageName() + "_preferences", MODE_PRIVATE).edit().clear();
        edit.putString("dex_txid", DualG6.transmitterId());
        edit.putString("dex_collection_method", "DexcomG5");
        edit.putBoolean("using_g6", true);
        edit.putBoolean("use_ob1_g5_collector_service", true);
        edit.putBoolean("ob1_g5_use_transmitter_alg", true);
        edit.putBoolean("ob1_g5_fallback_to_xdrip", false);
        edit.putBoolean("run_service_in_foreground", true);
        edit.putBoolean("automatically_turn_bluetooth_on", true);
        edit.putBoolean("ob1_g5_preemptive_restart", false);
        edit.putBoolean("ob1_g5_restart_sensor", false);
        edit.putBoolean("ob1_g5_use_insufficiently_calibrated", false);
        edit.putBoolean("g5_bluetooth_watchdog", false);
        edit.putBoolean("bluetooth_watchdog", false);
        edit.putString("g5-battery-warning-level", "290");
        if (!edit.commit()) throw new IllegalStateException("Cannot initialize second collector");
    }
}
