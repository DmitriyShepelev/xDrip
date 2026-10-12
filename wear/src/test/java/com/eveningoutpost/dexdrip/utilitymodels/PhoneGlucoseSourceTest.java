package com.eveningoutpost.dexdrip.utilitymodels;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Looper;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.activeandroid.ActiveAndroid;
import com.activeandroid.query.Delete;
import com.activeandroid.query.Select;
import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.models.BgReading;
import com.eveningoutpost.dexdrip.models.Calibration;
import com.eveningoutpost.dexdrip.models.CalibrationRequest;
import com.eveningoutpost.dexdrip.models.Sensor;
import com.eveningoutpost.dexdrip.models.TransmitterData;
import com.eveningoutpost.dexdrip.models.Treatments;
import com.google.android.gms.wearable.DataMap;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class PhoneGlucoseSourceTest extends RobolectricTestWithConfig {
    @Before
    @After
    public void clean() {
        PersistentStore.setLong("dual-g6-phone-generation", 0);
        PersistentStore.setString("dual-g6-phone-transmitter", "");
        PersistentStore.setString("dual-g6-phone-epoch", "");
        PersistentStore.setString("dual-g6-phone-node", "");
        PersistentStore.setString("dual-g6-phone-source-mode", "");
        PersistentStore.edit().putStringSet("dual-g6-retired-epochs", Collections.emptySet())
                .putStringSet("dual-g6-retired-nodes", Collections.emptySet())
                .putBoolean("dual-g6-source-reset-pending", false).commit();
        Pref.setBoolean("dual-g6-phone-source", false);
        BgReading.deleteALL();
        new Delete().from(CalibrationSendQueue.class).execute();
        new Delete().from(Calibration.class).execute();
        new Delete().from(CalibrationRequest.class).execute();
        new Delete().from(TransmitterData.class).execute();
        new Delete().from(SensorSendQueue.class).execute();
        new Delete().from(Sensor.class).execute();
        new Delete().from(Treatments.class).execute();
    }

    private DataMap source(long generation, String transmitter) {
        DataMap data = new DataMap();
        data.putBoolean("dual_g6_source", true);
        data.putBoolean("dual_g6_enabled", true);
        data.putLong("dual_g6_generation", generation);
        data.putString("dual_g6_transmitter", transmitter);
        return data;
    }

    private DataMap sourceWithEpoch(long generation, String transmitter, String epoch) {
        DataMap data = source(generation, transmitter);
        data.putString("dual_g6_phone_epoch", epoch);
        return data;
    }

    private void reading(double glucose) {
        BgReading reading = new BgReading();
        reading.timestamp = System.currentTimeMillis();
        reading.calculated_value = glucose;
        reading.raw_data = -0.1597;
        reading.uuid = java.util.UUID.randomUUID().toString();
        reading.save();
    }

    private SharedPreferences failingCommit(SharedPreferences stored, int firstFailure) {
        AtomicInteger commits = new AtomicInteger();
        ClassLoader loader = getClass().getClassLoader();
        return (SharedPreferences) Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    if ("edit".equals(method.getName())) {
                        SharedPreferences.Editor realEditor = stored.edit();
                        return Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.Editor.class},
                                (editor, editMethod, editArgs) -> {
                                    if ("commit".equals(editMethod.getName())
                                            && commits.incrementAndGet() >= firstFailure) return false;
                                    Object result = editMethod.invoke(realEditor, editArgs);
                                    return result == realEditor ? editor : result;
                                });
                    }
                    return method.invoke(stored, args);
                });
    }

    @Test
    public void defaultChangeClearsGlucoseOnlyAndRejectsDelayedOldSource() {
        assertTrue(PhoneGlucoseSource.accept(source(1, "8HAB12")));
        reading(111);
        Sensor sensor = Sensor.create(System.currentTimeMillis() - 3600000);
        assertNotNull(sensor);
        Calibration calibration = new Calibration();
        calibration.uuid = "calibration";
        calibration.save();
        CalibrationSendQueue.addToQueue(calibration, RuntimeEnvironment.getApplication());
        CalibrationRequest.createRange(80, 160);
        Treatments treatment = new Treatments();
        treatment.uuid = "meal";
        treatment.carbs = 20;
        treatment.save();
        assertTrue(PhoneGlucoseSource.accept(source(2, "8HCD34")));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertEquals(0, new Select().from(Calibration.class).count());
        assertEquals(0, new Select().from(CalibrationSendQueue.class).count());
        assertEquals(0, new Select().from(CalibrationRequest.class).count());
        assertNull(Sensor.currentSensor());
        assertEquals(1, new Select().from(Treatments.class).count());
        reading(222);
        assertFalse(PhoneGlucoseSource.accept(source(1, "8HAB12")));
        assertFalse(PhoneGlucoseSource.accept(source(2, "8HAB12")));
        assertEquals(1, new Select().from(BgReading.class).count());
        assertEquals("8HCD34", PersistentStore.getString("dual-g6-phone-transmitter"));
    }

    @Test
    public void sameSourceRefreshPreservesHistoryAndNeverEnablesWatchCollection() {
        Pref.setBoolean("enable_wearG5", true);
        Pref.setBoolean("force_wearG5", true);
        assertTrue(PhoneGlucoseSource.accept(source(1, "8HAB12")));
        reading(123);
        assertTrue(PhoneGlucoseSource.accept(source(1, "8HAB12")));
        assertTrue(PhoneGlucoseSource.accept(source(3, "8HAB12")));
        assertEquals(1, new Select().from(BgReading.class).count());
        assertFalse(Pref.getBooleanDefaultFalse("enable_wearG5"));
        assertFalse(Pref.getBooleanDefaultFalse("force_wearG5"));
        assertTrue(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
    }

    @Test
    public void disabledLegacyModeIsUnchangedAndMalformedSourceIsRejected() {
        reading(145);
        assertTrue(PhoneGlucoseSource.accept(new DataMap()));
        assertEquals(1, new Select().from(BgReading.class).count());
        assertFalse(PhoneGlucoseSource.accept(source(-1, "8HAB12")));
        assertFalse(PhoneGlucoseSource.accept(source(1, "")));
        assertEquals(1, new Select().from(BgReading.class).count());
        DataMap disabled = source(2, "8HAB12");
        disabled.putBoolean("dual_g6_enabled", false);
        assertTrue(PhoneGlucoseSource.accept(disabled));
        assertFalse(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
    }

    @Test
    public void oldUntaggedSensorAndCalibrationPacketsCannotRestorePreviousGlucoseState() {
        assertTrue(PhoneGlucoseSource.accept(source(1, "8HAB12"), true));
        assertFalse(PhoneGlucoseSource.accept(new DataMap(), true));
        assertFalse(PhoneGlucoseSource.accept(null, true));
        assertFalse(PhoneGlucoseSource.accept(source(0, "8HCD34"), true));
        assertEquals("8HAB12", PersistentStore.getString("dual-g6-phone-transmitter"));
        assertTrue(PhoneGlucoseSource.accept(new DataMap(), false));
        assertTrue(PhoneGlucoseSource.accept(source(0, "8HCD34"), false));
        assertEquals("8HAB12", PersistentStore.getString("dual-g6-phone-transmitter"));
    }

    @Test
    public void newOrUnavailableSourceClearsWatchDisplaysImmediately() {
        AtomicInteger resets = new AtomicInteger();
        LocalBroadcastManager messages = LocalBroadcastManager.getInstance(RuntimeEnvironment.getApplication());
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent.getBooleanExtra(PhoneGlucoseSource.EXTRA_SOURCE_RESET, false)) {
                    resets.incrementAndGet();
                }
            }
        };
        messages.registerReceiver(receiver, new IntentFilter(Intent.ACTION_SEND));
        try {
            assertTrue(PhoneGlucoseSource.accept(source(1, "8HAB12")));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, resets.get());
            reading(111);
            DataMap unavailable = source(2, "8HAB12");
            unavailable.putBoolean("dual_g6_unavailable", true);
            assertTrue(PhoneGlucoseSource.accept(unavailable));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2, resets.get());
            assertEquals(0, new Select().from(BgReading.class).count());
            assertFalse(PhoneGlucoseSource.accept(source(1, "8HCD34")));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2, resets.get());
        } finally {
            messages.unregisterReceiver(receiver);
        }
    }

    @Test
    public void newPhoneEpochRecoversLowerGenerationAndRejectsDelayedOldPhone() {
        String first = "00000000-0000-4000-8000-000000000001";
        String second = "00000000-0000-4000-8000-000000000002";
        String third = "00000000-0000-4000-8000-000000000003";
        DataMap old = sourceWithEpoch(8, "8HAB12", first);
        assertFalse(PhoneGlucoseSource.accept(old, true));
        assertTrue(PhoneGlucoseSource.accept(old, true, "old-phone"));
        reading(111);

        assertTrue(PhoneGlucoseSource.accept(sourceWithEpoch(1, "8HCD34", second), true, "new-phone"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertEquals("8HCD34", PersistentStore.getString("dual-g6-phone-transmitter"));
        reading(222);
        assertFalse(PhoneGlucoseSource.accept(old, true, "old-phone"));
        assertFalse(PhoneGlucoseSource.accept(sourceWithEpoch(9, "8HAB12", third), true, "old-phone"));
        assertEquals(1, new Select().from(BgReading.class).count());
        assertEquals(second, PersistentStore.getString("dual-g6-phone-epoch"));
    }

    @Test
    public void samePhoneDataResetRetiresOldEpochWithoutDependingOnItsClock() {
        String first = "00000000-0000-4000-8000-000000000001";
        String second = "00000000-0000-4000-8000-000000000002";
        DataMap old = sourceWithEpoch(8, "8HAB12", first);
        assertTrue(PhoneGlucoseSource.accept(old, true, "phone"));
        reading(111);
        assertTrue(PhoneGlucoseSource.accept(sourceWithEpoch(1, "8HCD34", second), true, "phone"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertFalse(PhoneGlucoseSource.accept(old, true, "phone"));
    }

    @Test
    public void newUnconfiguredPhoneEpochUnblocksLegacyGlucoseWithoutOldHistory() {
        String first = "00000000-0000-4000-8000-000000000001";
        String second = "00000000-0000-4000-8000-000000000002";
        DataMap old = sourceWithEpoch(8, "8HAB12", first);
        assertTrue(PhoneGlucoseSource.accept(old, true, "old-phone"));
        reading(111);

        DataMap unconfigured = new DataMap();
        unconfigured.putString("dual_g6_phone_epoch", second);
        assertTrue(PhoneGlucoseSource.accept(unconfigured, true, "new-phone"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertFalse(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
        assertEquals("", PersistentStore.getString("dual-g6-phone-transmitter"));
        assertFalse(PhoneGlucoseSource.accept(new DataMap(), true));
        assertFalse(PhoneGlucoseSource.accept(null, true));
        assertFalse(PhoneGlucoseSource.accept(old, true, "old-phone"));
    }

    @Test
    public void failedIdentityCommitLeavesGlucoseHistoryIntact() throws Exception {
        String first = "00000000-0000-4000-8000-000000000001";
        String second = "00000000-0000-4000-8000-000000000002";
        DataMap old = sourceWithEpoch(8, "8HAB12", first);
        DataMap replacement = sourceWithEpoch(1, "8HCD34", second);
        assertTrue(PhoneGlucoseSource.accept(old, true, "old-phone"));
        reading(111);
        Field field = PersistentStore.class.getDeclaredField("prefs");
        field.setAccessible(true);
        SharedPreferences stored = (SharedPreferences) field.get(null);
        field.set(null, failingCommit(stored, 1));
        try {
            try {
                PhoneGlucoseSource.accept(replacement, true, "new-phone");
                fail("Source changed without persisting its identity");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("save watch glucose source"));
            }
        } finally {
            field.set(null, stored);
        }
        assertEquals(1, new Select().from(BgReading.class).count());
        assertEquals(first, PersistentStore.getString("dual-g6-phone-epoch"));
        assertFalse(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
        assertTrue(PhoneGlucoseSource.accept(replacement, true, "new-phone"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertFalse(PhoneGlucoseSource.accept(old, true, "old-phone"));
    }

    @Test
    public void failedResetCompletionBlocksPacketsUntilGlucoseCleanupCanFinish() throws Exception {
        String first = "00000000-0000-4000-8000-000000000001";
        String second = "00000000-0000-4000-8000-000000000002";
        DataMap old = sourceWithEpoch(8, "8HAB12", first);
        DataMap replacement = sourceWithEpoch(1, "8HCD34", second);
        assertTrue(PhoneGlucoseSource.accept(old, true, "old-phone"));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        reading(111);
        AtomicInteger resets = new AtomicInteger();
        LocalBroadcastManager messages = LocalBroadcastManager.getInstance(RuntimeEnvironment.getApplication());
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent.getBooleanExtra(PhoneGlucoseSource.EXTRA_SOURCE_RESET, false)) {
                    resets.incrementAndGet();
                }
            }
        };
        messages.registerReceiver(receiver, new IntentFilter(Intent.ACTION_SEND));
        Field field = PersistentStore.class.getDeclaredField("prefs");
        field.setAccessible(true);
        SharedPreferences stored = (SharedPreferences) field.get(null);
        field.set(null, failingCommit(stored, 2));
        try {
            try {
                PhoneGlucoseSource.accept(replacement, true, "new-phone");
                fail("Accepted a source with an incomplete glucose reset");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("complete watch glucose source reset"));
            }
            assertTrue(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
            assertEquals(second, PersistentStore.getString("dual-g6-phone-epoch"));
            assertEquals(0, new Select().from(BgReading.class).count());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, resets.get());
            try {
                PhoneGlucoseSource.accept(old, true, "old-phone");
                fail("Accepted retired glucose while the reset was pending");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("complete watch glucose source reset"));
            }
        } finally {
            field.set(null, stored);
            messages.unregisterReceiver(receiver);
        }
        assertFalse(PhoneGlucoseSource.accept(old, true, "old-phone"));
        assertFalse(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
        assertTrue(PhoneGlucoseSource.accept(replacement, true, "new-phone"));
    }

    @Test
    public void startupRecoversPendingResetWithoutAnotherPhonePacket() {
        String oldEpoch = "00000000-0000-4000-8000-000000000001";
        String replacementEpoch = "00000000-0000-4000-8000-000000000002";
        DataMap old = sourceWithEpoch(8, "8HAB12", oldEpoch);
        assertTrue(PhoneGlucoseSource.accept(old, true, "old-phone"));
        Sensor.create(System.currentTimeMillis() - 3600000);
        reading(111);
        Treatments treatment = new Treatments();
        treatment.uuid = "offline-meal";
        treatment.carbs = 20;
        treatment.save();

        assertTrue(PersistentStore.edit()
                .putString("dual-g6-phone-epoch", replacementEpoch)
                .putString("dual-g6-phone-node", "new-phone")
                .putStringSet("dual-g6-retired-epochs", Collections.singleton(oldEpoch))
                .putStringSet("dual-g6-retired-nodes", Collections.singleton("old-phone"))
                .putLong("dual-g6-phone-generation", 1)
                .putString("dual-g6-phone-transmitter", "8HCD34")
                .putString("dual-g6-phone-source-mode", "enabled")
                .putBoolean("dual-g6-source-reset-pending", true).commit());
        Pref.setBoolean("dual-g6-phone-source", false);
        Pref.setBoolean("enable_wearG5", true);
        Pref.setBoolean("force_wearG5", true);
        PhoneGlucoseSource.recoverPendingReset();

        assertFalse(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertNull(Sensor.currentSensor());
        assertEquals(1, new Select().from(Treatments.class).count());
        assertTrue(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
        assertFalse(Pref.getBooleanDefaultFalse("enable_wearG5"));
        assertFalse(Pref.getBooleanDefaultFalse("force_wearG5"));
        assertFalse(PhoneGlucoseSource.accept(old, true, "old-phone"));
    }

    @Test
    public void startupRestoresDisabledPhoneModeWithoutAnotherPacket() {
        Pref.setBoolean("dual-g6-phone-source", true);
        assertTrue(PersistentStore.edit()
                .putString("dual-g6-phone-source-mode", "disabled").commit());
        PhoneGlucoseSource.recoverPendingReset();
        assertFalse(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
    }

    @Test
    public void failedWatchModeCommitKeepsResetPendingUntilStartupRecovery() throws Exception {
        String epoch = "00000000-0000-4000-8000-000000000001";
        assertTrue(PhoneGlucoseSource.accept(sourceWithEpoch(8, "8HAB12", epoch), true, "old-phone"));
        reading(111);
        assertTrue(PersistentStore.edit()
                .putString("dual-g6-phone-epoch", "00000000-0000-4000-8000-000000000002")
                .putString("dual-g6-phone-node", "new-phone")
                .putStringSet("dual-g6-retired-epochs", Collections.singleton(epoch))
                .putStringSet("dual-g6-retired-nodes", Collections.singleton("old-phone"))
                .putString("dual-g6-phone-source-mode", "enabled")
                .putBoolean("dual-g6-source-reset-pending", true).commit());
        Field field = Pref.class.getDeclaredField("prefs");
        field.setAccessible(true);
        SharedPreferences stored = (SharedPreferences) field.get(null);
        field.set(null, failingCommit(stored, 1));
        try {
            try {
                PhoneGlucoseSource.recoverPendingReset();
                fail("Cleared a source reset without saving its collector mode");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("Cannot save watch glucose collector mode"));
            }
            assertTrue(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
            assertEquals(1, new Select().from(BgReading.class).count());
        } finally {
            field.set(null, stored);
        }
        PhoneGlucoseSource.recoverPendingReset();
        assertFalse(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertTrue(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
        assertFalse(PhoneGlucoseSource.accept(sourceWithEpoch(8, "8HAB12", epoch), true, "old-phone"));
    }

    @Test
    public void failedGlucoseDeletionKeepsResetPendingUntilOldRowsAreGone() {
        String first = "00000000-0000-4000-8000-000000000001";
        String second = "00000000-0000-4000-8000-000000000002";
        DataMap old = sourceWithEpoch(8, "8HAB12", first);
        DataMap replacement = sourceWithEpoch(1, "8HCD34", second);
        assertTrue(PhoneGlucoseSource.accept(old, true, "old-phone"));
        reading(111);
        ActiveAndroid.getDatabase().execSQL("CREATE TRIGGER reject_old_glucose_delete "
                + "BEFORE DELETE ON BgReadings BEGIN SELECT RAISE(ABORT, 'simulated delete failure'); END");
        try {
            try {
                PhoneGlucoseSource.accept(replacement, true, "new-phone");
                fail("New source accepted while old glucose deletion failed");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("Cannot clear previous watch glucose history"));
            }
            assertTrue(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
            assertEquals(1, new Select().from(BgReading.class).count());
            assertEquals(second, PersistentStore.getString("dual-g6-phone-epoch"));
        } finally {
            ActiveAndroid.getDatabase().execSQL("DROP TRIGGER reject_old_glucose_delete");
        }
        assertFalse(PhoneGlucoseSource.accept(old, true, "old-phone"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertFalse(PersistentStore.getBoolean("dual-g6-source-reset-pending"));
    }

    @Test
    public void disabledPairStillRejectsOldUntaggedGlucoseUntilANewPhoneRebaselines() {
        String original = "00000000-0000-4000-8000-000000000001";
        String newEpoch = "00000000-0000-4000-8000-000000000002";
        DataMap disabled = sourceWithEpoch(5, "8HAB12", original);
        disabled.putBoolean("dual_g6_enabled", false);
        assertTrue(PhoneGlucoseSource.accept(disabled, true, "phone"));
        assertFalse(Pref.getBooleanDefaultFalse("dual-g6-phone-source"));
        reading(111);

        DataMap oldUntagged = new DataMap();
        oldUntagged.putString("dual_g6_phone_epoch", original);
        assertFalse(PhoneGlucoseSource.accept(oldUntagged, true, "phone"));
        assertFalse(PhoneGlucoseSource.accept(new DataMap(), true, "phone"));
        assertFalse(PhoneGlucoseSource.accept(null, true, "phone"));
        assertTrue(PhoneGlucoseSource.accept(oldUntagged, false, "phone"));
        assertEquals(1, new Select().from(BgReading.class).count());

        DataMap unconfigured = new DataMap();
        unconfigured.putString("dual_g6_phone_epoch", newEpoch);
        assertTrue(PhoneGlucoseSource.accept(unconfigured, true, "phone"));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertFalse(PhoneGlucoseSource.accept(oldUntagged, true, "phone"));
        assertTrue(PhoneGlucoseSource.accept(unconfigured, true, "phone"));
    }
}
