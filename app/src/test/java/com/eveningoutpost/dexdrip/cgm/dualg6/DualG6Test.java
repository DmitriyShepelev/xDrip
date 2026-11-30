package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;

import com.activeandroid.ActiveAndroid;
import com.activeandroid.Configuration;
import com.activeandroid.query.Select;
import com.eveningoutpost.dexdrip.GcmActivity;
import com.eveningoutpost.dexdrip.NewDataObserver;
import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.g5model.BaseMessage;
import com.eveningoutpost.dexdrip.g5model.BatteryInfoTxMessage;
import com.eveningoutpost.dexdrip.g5model.CalibrationState;
import com.eveningoutpost.dexdrip.g5model.G6CalibrationParameters;
import com.eveningoutpost.dexdrip.g5model.DexSyncKeeper;
import com.eveningoutpost.dexdrip.g5model.DexTimeKeeper;
import com.eveningoutpost.dexdrip.g5model.Ob1G5StateMachine;
import com.eveningoutpost.dexdrip.g5model.Ob1Work;
import com.eveningoutpost.dexdrip.models.BgReading;
import com.eveningoutpost.dexdrip.models.BloodTest;
import com.eveningoutpost.dexdrip.models.JoH;
import com.eveningoutpost.dexdrip.models.Sensor;
import com.eveningoutpost.dexdrip.models.Treatments;
import com.eveningoutpost.dexdrip.services.G5BaseService;
import com.eveningoutpost.dexdrip.services.Ob1G5CollectionService;
import com.eveningoutpost.dexdrip.services.SyncService;
import com.eveningoutpost.dexdrip.utilitymodels.BgSendQueue;
import com.eveningoutpost.dexdrip.utilitymodels.BroadcastGlucose;
import com.eveningoutpost.dexdrip.utilitymodels.Constants;
import com.eveningoutpost.dexdrip.utilitymodels.Inevitable;
import com.eveningoutpost.dexdrip.utilitymodels.PersistentStore;
import com.eveningoutpost.dexdrip.utilitymodels.Pref;
import com.eveningoutpost.dexdrip.utilitymodels.SensorSendQueue;
import com.eveningoutpost.dexdrip.utilitymodels.SendXdripBroadcast;
import com.eveningoutpost.dexdrip.utilitymodels.UploaderQueue;
import com.eveningoutpost.dexdrip.utilitymodels.UploaderTask;
import com.eveningoutpost.dexdrip.xdrip;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.json.JSONObject;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class DualG6Test extends RobolectricTestWithConfig {
    private Context base;
    private final DualG6.State pair = new DualG6.State(true, "8HAB12", "8HCD34", 0, 1);

    @Before
    public void profiles() throws Exception {
        base = RuntimeEnvironment.getApplication();
        base.deleteDatabase("DualG6.db");
        base.getSharedPreferences("persist_internal_store", Context.MODE_PRIVATE).edit().clear().commit();
        base.getSharedPreferences("persist_g6_native_0", Context.MODE_PRIVATE).edit().clear().commit();
        base.getSharedPreferences("persist_g6_native_1", Context.MODE_PRIVATE).edit().clear().commit();
        new File(base.getFilesDir(), "dual-g6.json").delete();
        new File(base.getFilesDir(), "dual-g6-pending-start.json").delete();
        DualG6.write(base, pair);
        activate(false);
        nativePreferences();
        BgReading.deleteALL();
        Sensor.deleteAll();
    }

    @After
    public void cleanup() throws Exception {
        Inevitable.kill("NotifySyncBgr-0");
        Inevitable.kill("check wear stream");
        clearQueue();
        ActiveAndroid.dispose();
        new File(base.getFilesDir(), "dual-g6.json").delete();
        new File(base.getFilesDir(), "dual-g6-pending-start.json").delete();
        base.getSharedPreferences("dual_g6_phone_epoch", Context.MODE_PRIVATE).edit().clear().commit();
        DualG6.initialize(base, false);
        xdrip.setContextAlways(base);
        field(Pref.class, "prefs").set(null, null);
        field(PersistentStore.class, "prefs").set(null,
                base.getSharedPreferences("persist_internal_store", Context.MODE_PRIVATE));
        ActiveAndroid.initialize(base);
        Pref.getInstance().edit().clear().commit();
    }

    private Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void clearQueue() throws Exception {
        ((Collection<?>) field(Ob1G5StateMachine.class, "commandQueue").get(null)).clear();
        field(Ob1G5StateMachine.class, "backup_loaded").set(null, false);
        field(Ob1G5StateMachine.class, "queueRecoveryFailed").set(null, false);
        field(Ob1G5CollectionService.class, "transmitterID").set(null, null);
        Ob1G5CollectionService.lastSensorState = null;
        Ob1G5CollectionService.static_last_connected = 0;
    }

    // Simulate a fresh JVM by replacing all process-singleton stores. Production
    // never changes these in a live process; Android starts a separate named JVM.
    private CollectorContext activate(boolean secondary) throws Exception {
        ActiveAndroid.dispose();
        clearQueue();
        DualG6.initialize(base, secondary);
        CollectorContext context = new CollectorContext(base);
        if (secondary) context.prepareSecondaryPreferences();
        else DualG6.prepareMainPreferences(base);
        xdrip.setContextAlways(context);
        field(Pref.class, "prefs").set(null, null);
        field(PersistentStore.class, "prefs").set(null,
                context.getSharedPreferences("persist_internal_store", Context.MODE_PRIVATE));
        field(BroadcastGlucose.class, "lastTimestamp").setLong(null, 0);
        ActiveAndroid.initialize(new Configuration.Builder(context).setDatabaseName(DualG6.databaseName()).create());
        return context;
    }

    private void nativePreferences() {
        Pref.getInstance().edit().clear().putString("dex_collection_method", "DexcomG5")
                .putString("dex_txid", "8HAB12").putBoolean("using_g6", true)
                .putBoolean("use_ob1_g5_collector_service", true)
                .putBoolean("ob1_g5_use_transmitter_alg", true)
                .putBoolean("ob1_g5_fallback_to_xdrip", false).commit();
    }

    private BgReading reading(double value, long time) {
        Sensor sensor = Sensor.currentSensor();
        if (sensor == null) sensor = Sensor.create(time - Constants.HOUR_IN_MS);
        BgReading reading = new BgReading();
        reading.sensor = sensor;
        reading.sensor_uuid = sensor.uuid;
        reading.uuid = java.util.UUID.randomUUID().toString();
        reading.timestamp = time;
        reading.calculated_value = value;
        reading.raw_data = BgReading.SPECIAL_G5_PLACEHOLDER;
        reading.save();
        return reading;
    }

    private List<Intent> aapsBroadcasts() {
        return Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().stream()
                .filter(intent -> com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_NEW_BG_ESTIMATE
                        .equals(intent.getAction()))
                .collect(Collectors.toList());
    }

    @Test
    public void simultaneousNativeReadingsRemainInTheirOwnDatabaseAcrossRoleChanges() throws Exception {
        long now = JoH.tsl();
        Sensor.create(now - Constants.HOUR_IN_MS);
        assertNotNull(BgReading.bgReadingInsertFromOb1(111, now, null));
        Inevitable.kill("NotifySyncBgr-0");
        String primarySession = Sensor.currentSensor().uuid;
        activate(true);
        assertNull(Sensor.currentSensor());
        Sensor.create(now - Constants.HOUR_IN_MS);
        assertNotNull(BgReading.bgReadingInsertFromOb1(222, now, null));
        Inevitable.kill("NotifySyncBgr-0");
        String secondarySession = Sensor.currentSensor().uuid;
        assertNotEquals(primarySession, secondarySession);
        assertEquals(222, BgReading.last().calculated_value, 0);
        DualG6.write(base, pair.select(1));
        activate(false);
        assertEquals(222, BgReading.last().calculated_value, 0);
        assertEquals(secondarySession, Sensor.currentSensor().uuid);
        assertEquals("8HCD34", Ob1G5CollectionService.getTransmitterID());
        activate(true);
        assertEquals(111, BgReading.last().calculated_value, 0);
        assertEquals(primarySession, Sensor.currentSensor().uuid);
        assertEquals("8HAB12", Ob1G5CollectionService.getTransmitterID());
    }

    @Test
    public void simulatedTwoCollectorsRenderBothHistoriesAndOnlyDefaultFeedsAaps() throws Exception {
        Pref.getInstance().edit().putBoolean("broadcast_data_through_intents", true)
                .putBoolean("broadcast_data_use_best_glucose", false).commit();
        long now = JoH.tsl();
        Sensor.create(now - Constants.HOUR_IN_MS);
        BgReading first = BgReading.bgReadingInsertFromOb1(111, now - Constants.MINUTE_IN_MS * 5, null);
        assertNotNull(first);
        Inevitable.kill("NotifySyncBgr-0");
        Bundle primary = SensorData.snapshot();
        int before = aapsBroadcasts().size();
        BgSendQueue.handleNewBgReading(first, "create", xdrip.getAppContext(), false, true);
        assertEquals(before + 1, aapsBroadcasts().size());
        assertEquals(111, aapsBroadcasts().get(before).getDoubleExtra(
                com.eveningoutpost.dexdrip.utilitymodels.Intents.EXTRA_BG_ESTIMATE, -1), 0);

        activate(true);
        assertNull(Sensor.currentSensor());
        Sensor.create(now - Constants.HOUR_IN_MS);
        BgReading second = BgReading.bgReadingInsertFromOb1(222, now - Constants.MINUTE_IN_MS * 5, null);
        assertNotNull(second);
        Inevitable.kill("NotifySyncBgr-0");
        Bundle secondary = SensorData.snapshot();
        BgSendQueue.handleNewBgReading(second, "create", xdrip.getAppContext(), false, true);
        assertEquals(before + 1, aapsBroadcasts().size());

        activate(false);
        SensorsActivity dashboard = org.robolectric.Robolectric
                .buildActivity(SensorsActivity.class).create().get();
        java.lang.reflect.Method render = SensorsActivity.class.getDeclaredMethod(
                "render", int.class, Bundle.class, String.class);
        render.setAccessible(true);
        render.invoke(dashboard, 0, primary, null);
        render.invoke(dashboard, 1, secondary, null);
        android.widget.TextView[] labels = (android.widget.TextView[]) field(
                SensorsActivity.class, "readings").get(dashboard);
        lecho.lib.hellocharts.view.LineChartView[] charts =
                (lecho.lib.hellocharts.view.LineChartView[]) field(SensorsActivity.class, "charts").get(dashboard);
        assertTrue(labels[0].getText().toString().contains("111"));
        assertTrue(labels[1].getText().toString().contains("222"));
        assertEquals(111, charts[0].getLineChartData().getLines().get(0).getValues().get(0).getY(), 0);
        assertEquals(222, charts[1].getLineChartData().getLines().get(0).getValues().get(0).getY(), 0);
        assertEquals(0, DualG6.current().defaultProfile);
        dashboard.finish();

        DualG6.write(base, pair.select(1));
        activate(false);
        BgReading nextDefault = BgReading.bgReadingInsertFromOb1(223, now, null);
        assertNotNull(nextDefault);
        Inevitable.kill("NotifySyncBgr-0");
        BgSendQueue.handleNewBgReading(nextDefault, "create", xdrip.getAppContext(), false, true);
        assertEquals(before + 2, aapsBroadcasts().size());
        assertEquals(223, aapsBroadcasts().get(before + 1).getDoubleExtra(
                com.eveningoutpost.dexdrip.utilitymodels.Intents.EXTRA_BG_ESTIMATE, -1), 0);
        assertEquals(223, SensorData.snapshot().getDouble("latestGlucose"), 0);
        activate(true);
        BgReading other = BgReading.bgReadingInsertFromOb1(113, now, null);
        assertNotNull(other);
        Inevitable.kill("NotifySyncBgr-0");
        BgSendQueue.handleNewBgReading(other, "create", xdrip.getAppContext(), false, true);
        assertEquals(before + 2, aapsBroadcasts().size());
        assertEquals(113, SensorData.snapshot().getDouble("latestGlucose"), 0);
    }

    @Test
    public void sensorCodeAndPendingNativeCommandsFollowProfileNotDefaultRole() throws Exception {
        G6CalibrationParameters.setCurrentSensorCode("5915");
        Ob1G5StateMachine.stopSensor();
        PersistentStore.commit();
        String primaryQueue = Ob1G5StateMachine.extractQueueJson();
        assertTrue(primaryQueue.contains("Stop Sensor"));
        activate(true);
        assertNull(G6CalibrationParameters.getCurrentSensorCode());
        Ob1G5StateMachine.restoreQueue();
        assertEquals("", Ob1G5StateMachine.getFirstQueueItemName());
        G6CalibrationParameters.setCurrentSensorCode("9759");
        Ob1G5StateMachine.startSensor(JoH.tsl());
        PersistentStore.commit();
        String secondaryQueue = Ob1G5StateMachine.extractQueueJson();
        assertTrue(secondaryQueue.contains("Start G6 Sensor"));
        DualG6.write(base, pair.select(1));
        activate(false);
        assertEquals("9759", G6CalibrationParameters.getCurrentSensorCode());
        Ob1G5StateMachine.restoreQueue();
        assertEquals(secondaryQueue, Ob1G5StateMachine.extractQueueJson());
        activate(true);
        assertEquals("5915", G6CalibrationParameters.getCurrentSensorCode());
        Ob1G5StateMachine.restoreQueue();
        assertEquals(primaryQueue, Ob1G5StateMachine.extractQueueJson());
    }

    @Test
    public void appCredentialsRemainSharedWhileNativeSessionStateIsMigratedOnceAndIsolated() throws Exception {
        base.getSharedPreferences("persist_internal_store", Context.MODE_PRIVATE).edit()
                .putString("G6-Current-Sensor-Code", "5915")
                .putLong("PREF_SENSOR_EXPIRE_ALERTED", 7200000)
                .putString("oauth-session", "account-token").commit();
        base.getSharedPreferences("persist_g6_native_0", Context.MODE_PRIVATE).edit().clear().commit();
        activate(false);
        assertEquals("5915", G6CalibrationParameters.getCurrentSensorCode());
        assertEquals(7200000, PersistentStore.getLong("PREF_SENSOR_EXPIRE_ALERTED"));
        assertEquals("account-token", PersistentStore.getString("oauth-session"));
        G6CalibrationParameters.setCurrentSensorCode("9759");
        PersistentStore.commit();
        activate(true);
        assertEquals("", PersistentStore.getString("oauth-session"));
        assertEquals(0, PersistentStore.getLong("PREF_SENSOR_EXPIRE_ALERTED"));
        G6CalibrationParameters.setCurrentSensorCode("0000");
        PersistentStore.setLong("PREF_SENSOR_EXPIRE_ALERTED", 3600000);
        PersistentStore.commit();
        DualG6.write(base, pair.select(1));
        activate(false);
        assertEquals("account-token", PersistentStore.getString("oauth-session"));
        assertEquals("0000", G6CalibrationParameters.getCurrentSensorCode());
        assertEquals(3600000, PersistentStore.getLong("PREF_SENSOR_EXPIRE_ALERTED"));
        activate(true);
        assertEquals("9759", G6CalibrationParameters.getCurrentSensorCode());
        assertEquals(7200000, PersistentStore.getLong("PREF_SENSOR_EXPIRE_ALERTED"));
    }

    @Test
    public void secondaryReadingCannotScheduleUploadsAlarmsWatchOrLocalBroadcasts() throws Exception {
        CollectorContext context = activate(true);
        // Even accidentally enabled outputs must fail closed, not just depend on sanitized prefs.
        Pref.getInstance().edit().putBoolean("cloud_storage_api_enable", true)
                .putBoolean("wear_sync", true).putBoolean("broadcast_data_through_intents", true)
                .putBoolean("plus_follow_master", true).putBoolean("bg_to_speech", true).commit();
        BgReading reading = reading(123, JoH.tsl());
        int broadcasts = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size();
        BgReading.notifyAndSync(reading);
        BgSendQueue.handleNewBgReading(reading, "create", context);
        BroadcastGlucose.sendLocalBroadcast(reading);
        NewDataObserver.newBgReading(reading, false);
        assertNull(UploaderQueue.newEntry("create", reading));
        assertNull(UploaderQueue.newEntryForWatch("create", reading));
        assertNull(new UploaderTask().doInBackground());
        SensorSendQueue.addToQueue(Sensor.currentSensor());
        SyncService.startSyncService(3000);
        assertEquals(0, new Select().from(UploaderQueue.class).count());
        assertEquals(0, new Select().from(SensorSendQueue.class).count());
        assertEquals(broadcasts, Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size());
        assertNull(context.startService(new Intent(context, SyncService.class)));
        assertNull(Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
    }

    @Test
    public void secondaryRecoveryCannotStopTheDefaultCollector() throws Exception {
        activate(true);
        Context delegate = org.mockito.Mockito.mock(Context.class);
        CollectorContext guarded = new CollectorContext(delegate);
        Intent defaultCollector = new Intent().setClassName(base, Ob1G5CollectionService.class.getName());
        assertFalse(guarded.stopService(defaultCollector));
        org.mockito.Mockito.verify(delegate, org.mockito.Mockito.never())
                .stopService(org.mockito.Mockito.any(Intent.class));

        Intent secondaryCollector = new Intent().setClassName(base, SecondaryG6Service.class.getName());
        org.mockito.Mockito.when(delegate.stopService(secondaryCollector)).thenReturn(true);
        assertTrue(guarded.stopService(secondaryCollector));
        org.mockito.Mockito.verify(delegate).stopService(secondaryCollector);
    }

    @Test
    public void selectedDefaultStillQueuesUploadsAndBroadcastsItsOwnNativeReading() {
        Pref.getInstance().edit().putBoolean("cloud_storage_api_enable", true)
                .putBoolean("broadcast_data_through_intents", true)
                .putBoolean("broadcast_data_use_best_glucose", false).commit();
        BgReading reading = reading(146, JoH.tsl());
        BgSendQueue.handleNewBgReading(reading, "create", xdrip.getAppContext(), false, true);
        assertEquals(1, new Select().from(UploaderQueue.class).count());
        Intent broadcast = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().stream()
                .filter(intent -> com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_NEW_BG_ESTIMATE.equals(intent.getAction()))
                .findFirst().orElse(null);
        assertNotNull(broadcast);
        assertEquals(146, broadcast.getDoubleExtra(
                com.eveningoutpost.dexdrip.utilitymodels.Intents.EXTRA_BG_ESTIMATE, -1), 0);
    }

    @Test
    public void passiveGlucoseCannotEnterEitherProfileOrReachAapsWhenNativeSettingsChange() {
        long now = JoH.tsl();
        Sensor.create(now - Constants.HOUR_IN_MS);
        Pref.getInstance().edit().putBoolean("broadcast_data_through_intents", true)
                .putString("dex_collection_method", "NSEmulator").commit();
        assertFalse(DualG6.outputsAllowed());
        String incoming = "{\"timestamp\":" + now + ",\"calculated_value\":178}";
        assertNull(BgReading.bgReadingInsertFromJson(incoming, true, true));
        BgReading.bgReadingInsertFromInt(178, now, 0, true);
        assertEquals(0, new Select().from(BgReading.class).count());
        assertFalse(Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents()
                .stream().anyMatch(intent -> com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_NEW_BG_ESTIMATE
                        .equals(intent.getAction())));
        Pref.setString("dex_collection_method", "DexcomG5");
        assertTrue(DualG6.outputsAllowed());
        assertNull(BgReading.bgReadingInsertFromJson(incoming, true, true));
        assertEquals(0, new Select().from(BgReading.class).count());
    }

    @Test
    public void nonNativeInsertionFactoriesCannotContaminateEitherRetainedG6History() throws Exception {
        long now = JoH.tsl();
        Sensor.create(now - Constants.HOUR_IN_MS);
        assertNull(BgReading.bgReadingInsertFromG5(151, now));
        assertNull(BgReading.bgReadingInsertFromGluPro(152, now, "GluPro"));
        assertNull(BgReading.bgReadingInsertMedtrum(153, now, null, 100000));
        assertNull(BgReading.bgReadingInsertLibre2(154, now, 100));
        assertNull(BgReading.create(100000, 100000, xdrip.getAppContext(), now));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertNotNull(BgReading.bgReadingInsertFromOb1(155, now, null));
        assertEquals(1, new Select().from(BgReading.class).count());

        activate(true);
        Sensor.create(now - Constants.HOUR_IN_MS);
        assertNull(BgReading.bgReadingInsertFromG5(251, now));
        assertNull(BgReading.bgReadingInsertLibre2(252, now, 100));
        assertEquals(0, new Select().from(BgReading.class).count());
        assertNotNull(BgReading.bgReadingInsertFromOb1(253, now, null));
        assertEquals(1, new Select().from(BgReading.class).count());
    }

    @Test
    public void disabledNativeSettingsRejectEvenTrustedOb1Glucose() {
        Sensor.create(JoH.tsl() - Constants.HOUR_IN_MS);
        Pref.setString("dex_collection_method", "Medtrum");
        assertNull(BgReading.bgReadingInsertFromOb1(143, JoH.tsl(), null));
        assertEquals(0, new Select().from(BgReading.class).count());
    }

    @Test
    public void unrelatedNotificationsSurviveAnInvalidGlucoseSource() {
        Pref.setString("dex_collection_method", "NSEmulator");
        assertFalse(DualG6.outputsAllowed());
        android.app.NotificationManager manager = base.getSystemService(android.app.NotificationManager.class);
        JoH.showNotification("Backup failed", "Check backup settings",
                null, 9108765, false, false, false);
        assertNotNull(Shadows.shadowOf(manager).getNotification(9108765));
        JoH.showNotification("Sensor stopped", "Old default sensor",
                null, Constants.G5_SENSOR_FAILED, false, false, false);
        assertNull(Shadows.shadowOf(manager).getNotification(Constants.G5_SENSOR_FAILED));
    }

    @Test
    public void unrelatedMainBroadcastsSurviveInvalidGlucoseSettingsButSecondaryCannotBroadcast() throws Exception {
        Context delegate = org.mockito.Mockito.mock(Context.class);
        CollectorContext guarded = new CollectorContext(delegate);
        Pref.setString("dex_collection_method", "NSEmulator");
        assertFalse(DualG6.outputsAllowed());
        Intent status = new Intent("com.eveningoutpost.dexdrip.UNRELATED_STATUS");
        guarded.sendBroadcast(status);
        guarded.sendBroadcast(status, "com.eveningoutpost.dexdrip.permission.STATUS");
        org.mockito.Mockito.verify(delegate).sendBroadcast(status);
        org.mockito.Mockito.verify(delegate).sendBroadcast(status,
                "com.eveningoutpost.dexdrip.permission.STATUS");

        activate(true);
        new CollectorContext(delegate).sendBroadcast(status);
        new CollectorContext(delegate).sendBroadcast(status,
                "com.eveningoutpost.dexdrip.permission.STATUS");
        org.mockito.Mockito.verifyNoMoreInteractions(delegate);
    }

    @Test
    public void vehicleModeBroadcastSurvivesInvalidGlucoseWithoutLeakingSecondaryData() throws Exception {
        Pref.getInstance().edit().putBoolean("broadcast_data_through_intents", true)
                .putString("dex_collection_method", "NSEmulator").commit();
        int before = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size();
        com.eveningoutpost.dexdrip.utilitymodels.VehicleMode.sendBroadcast();
        assertEquals(before + 1, Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size());
        assertEquals(com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_VEHICLE_MODE,
                Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents()
                        .get(before).getAction());
        activate(true);
        com.eveningoutpost.dexdrip.utilitymodels.VehicleMode.sendBroadcast();
        assertEquals(before + 1, Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size());
    }

    @Test
    public void changedDefaultBroadcastsOnlyItsOwnSensorWhileOtherStillCollects() throws Exception {
        long time = JoH.tsl();
        reading(111, time);
        activate(true);
        reading(222, time);
        DualG6.write(base, pair.select(1));
        activate(false);
        Pref.getInstance().edit().putString("dex_txid", pair.second)
                .putBoolean("broadcast_data_through_intents", true)
                .putBoolean("broadcast_data_use_best_glucose", false).commit();
        assertEquals(222, SensorData.snapshot().getDouble("latestGlucose"), 0);
        BgSendQueue.handleNewBgReading(BgReading.last(), "create", xdrip.getAppContext(), false, true);
        Intent sent = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().stream()
                .filter(intent -> com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_NEW_BG_ESTIMATE
                        .equals(intent.getAction()))
                .reduce((first, last) -> last).orElse(null);
        assertNotNull(sent);
        assertEquals(222, sent.getDoubleExtra(
                com.eveningoutpost.dexdrip.utilitymodels.Intents.EXTRA_BG_ESTIMATE, -1), 0);
        activate(true);
        assertEquals(111, SensorData.snapshot().getDouble("latestGlucose"), 0);
        assertFalse(DualG6.outputsAllowed());
        int before = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size();
        BgSendQueue.handleNewBgReading(BgReading.last(), "create", xdrip.getAppContext(), false, true);
        assertEquals(before, Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size());
    }

    @Test
    public void defaultSwitchCannotCommitWhileOldGlucoseBroadcastIsDispatching() throws Exception {
        Context original = xdrip.getAppContext();
        int before = aapsBroadcasts().size();
        CountDownLatch dispatching = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch switched = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        xdrip.setContextAlways(new ContextWrapper(original) {
            @Override
            public void sendBroadcast(Intent intent, String permission) {
                dispatching.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Glucose broadcast was never released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                super.sendBroadcast(intent, permission);
            }
        });
        Thread sender = new Thread(() -> {
            try {
                SendXdripBroadcast.send(new Intent(
                        com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_NEW_BG_ESTIMATE), new Bundle());
            } catch (Throwable e) {
                error.set(e);
            }
        });
        Thread switcher = new Thread(() -> {
            try {
                DualG6.write(base, pair.select(1));
            } catch (Throwable e) {
                error.set(e);
            } finally {
                switched.countDown();
            }
        });
        try {
            sender.start();
            assertTrue(dispatching.await(5, TimeUnit.SECONDS));
            switcher.start();
            assertFalse("Default switched before the prior glucose dispatch finished",
                    switched.await(200, TimeUnit.MILLISECONDS));
        } finally {
            release.countDown();
            sender.join(5000);
            if (switcher.getState() != Thread.State.NEW) switcher.join(5000);
            xdrip.setContextAlways(original);
        }
        assertFalse(sender.isAlive());
        assertFalse(switcher.isAlive());
        assertNull(error.get());
        assertEquals(before + 1, aapsBroadcasts().size());
        SendXdripBroadcast.send(new Intent(
                com.eveningoutpost.dexdrip.utilitymodels.Intents.ACTION_NEW_BG_ESTIMATE), new Bundle());
        assertEquals(before + 1, aapsBroadcasts().size());
    }

    @Test
    public void incomingWatchReadingsAndCollectorPreferencesCannotChangeNativeProfile() throws Exception {
        com.eveningoutpost.dexdrip.wearintegration.WatchUpdaterService service =
                org.robolectric.Robolectric.buildService(
                        com.eveningoutpost.dexdrip.wearintegration.WatchUpdaterService.class).get();
        field(service.getClass(), "mPrefs").set(service, Pref.getInstance());
        com.google.android.gms.wearable.DataMap data = new com.google.android.gms.wearable.DataMap();
        data.putBoolean("enable_wearG5", true);
        data.putBoolean("force_wearG5", true);
        data.putString("node_wearG5", "other-watch");
        data.putString("dex_txid", pair.second);
        data.putBoolean("bg_notifications_watch", true);
        data.putBoolean("persistent_high_alert_enabled_watch", true);
        data.putBoolean("show_wear_treatments", true);
        java.lang.reflect.Method preferences = service.getClass().getDeclaredMethod("syncPrefData",
                com.google.android.gms.wearable.DataMap.class);
        preferences.setAccessible(true);
        preferences.invoke(service, data);
        assertFalse(Pref.getBooleanDefaultFalse("enable_wearG5"));
        assertFalse(Pref.getBooleanDefaultFalse("force_wearG5"));
        assertEquals("", Pref.getString("node_wearG5", ""));
        assertEquals(pair.first, Pref.getString("dex_txid", ""));
        assertTrue(Pref.getBooleanDefaultFalse("bg_notifications_watch"));
        assertTrue(Pref.getBooleanDefaultFalse("show_wear_treatments"));
        assertTrue(PersistentStore.getBoolean("persistent_high_alert_enabled_watch"));
        java.lang.reflect.Method readings = service.getClass().getDeclaredMethod("syncBgReadingsData",
                com.google.android.gms.wearable.DataMap.class);
        readings.setAccessible(true);
        // A native state packet normally mutates session state before looking for readings.
        readings.invoke(service, data);
        assertNull(Ob1G5CollectionService.lastSensorState);
        assertEquals(0, new Select().from(BgReading.class).count());
        assertEquals(0, DualG6.current().defaultProfile);
    }

    @Test
    public void legacyNativeQueueKeepsCommandIdentityAndStartTimeAfterRecovery() throws Exception {
        G6CalibrationParameters.setCurrentSensorCode("5915");
        long now = JoH.tsl();
        Ob1G5StateMachine.startSensor(now);
        Ob1G5StateMachine.addCalibration(120, now);
        com.google.gson.JsonArray old = com.google.gson.JsonParser.parseString(
                Ob1G5StateMachine.extractQueueJson()).getAsJsonArray();
        old.get(0).getAsJsonObject().getAsJsonObject("msg").remove("startTime");
        old.get(0).getAsJsonObject().getAsJsonObject("msg").remove("dexTime");
        clearQueue();
        Ob1G5StateMachine.injectQueueJson(old.toString());
        assertTrue(Ob1G5StateMachine.pendingStart());
        assertTrue(Ob1G5StateMachine.pendingCalibration());
        com.google.gson.JsonArray recovered = com.google.gson.JsonParser.parseString(
                Ob1G5StateMachine.extractQueueJson()).getAsJsonArray();
        assertEquals(2, recovered.size());
        assertEquals(now / 1000 * 1000, recovered.get(0).getAsJsonObject()
                .getAsJsonObject("msg").get("startTime").getAsLong());
    }

    @Test
    public void defaultSwitchInvalidatesOldCallbacksAndRequestsBeforeRestart() {
        Bundle old = DualG6.request(base, pair, 0);
        assertTrue(DualG6.outputsAllowed());
        DualG6.validateRequest(old);
        DualG6.write(base, pair.select(1));
        assertFalse(DualG6.outputsAllowed());
        assertFalse(DualG6.collectorAllowed());
        try {
            DualG6.validateRequest(old);
            fail("Stale command could be sent to a different sensor");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("selection changed"));
        }
        assertEquals("DexDrip.db", DualG6.databaseName());
    }

    @Test
    public void defaultSwitchWaitsForNativeCommandMutationsAndStaleCommandsCannotAlterState() throws Exception {
        Bundle request = DualG6.request(base, pair, 0);
        CountDownLatch attemptingSwitch = new CountDownLatch(1);
        CountDownLatch switchFinished = new CountDownLatch(1);
        AtomicReference<Throwable> switchError = new AtomicReference<>();
        Thread switcher = new Thread(() -> {
            attemptingSwitch.countDown();
            try {
                DualG6.write(base, pair.select(1));
            } catch (Throwable error) {
                switchError.set(error);
            } finally {
                switchFinished.countDown();
            }
        });
        DualG6.withValidatedRequest(request, () -> {
            switcher.start();
            try {
                assertTrue(attemptingSwitch.await(5, TimeUnit.SECONDS));
                assertFalse(switchFinished.await(200, TimeUnit.MILLISECONDS));
                try (FileOutputStream otherProcess = new FileOutputStream(
                        new File(base.getFilesDir(), "dual-g6.lock"), true)) {
                    try {
                        otherProcess.getChannel().tryLock();
                        fail("The configuration lock was released during the command");
                    } catch (OverlappingFileLockException expected) { }
                }
            } catch (Exception error) {
                throw new AssertionError(error);
            }
            G6CalibrationParameters.setCurrentSensorCode("5915");
        });
        switcher.join(5000);
        assertFalse(switcher.isAlive());
        assertNull(switchError.get());
        assertEquals("5915", G6CalibrationParameters.getCurrentSensorCode());
        request.putString("code", "9759");
        try {
            SensorData.command("start", request);
            fail("Old profile command mutated sensor state after the switch");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("selection changed"));
        }
        assertNull(Sensor.currentSensor());
        assertEquals("5915", G6CalibrationParameters.getCurrentSensorCode());
    }

    @Test
    public void defaultSwitchDoesNotDropQueuedWatchTreatmentsOrBloodTests() throws Exception {
        Class<?> sender = Class.forName(
                "com.eveningoutpost.dexdrip.wearintegration.SendToDataLayerThread");
        java.lang.reflect.Method allowed = sender.getDeclaredMethod("sendAllowed", String.class, long.class);
        allowed.setAccessible(true);
        assertTrue((Boolean) allowed.invoke(null, "/nightscout_watch_data", pair.generation));
        DualG6.write(base, pair.select(1));
        assertFalse((Boolean) allowed.invoke(null, "/nightscout_watch_data", pair.generation));
        assertFalse((Boolean) allowed.invoke(null, "/xdrip_plus_watch_bg_data", pair.generation));
        assertFalse((Boolean) allowed.invoke(null, "/xdrip_plus_watch_cal_data", pair.generation));
        assertTrue((Boolean) allowed.invoke(null, "/xdrip_plus_watch_treatments_data", pair.generation));
        assertTrue((Boolean) allowed.invoke(null, "/xdrip_plus_watch_bloodtest_data", pair.generation));
        assertTrue((Boolean) allowed.invoke(null, "/xdrip_plus_watch_alerttype_data", pair.generation));
        activate(true);
        assertFalse((Boolean) allowed.invoke(null, "/xdrip_plus_watch_treatments_data", pair.generation));
    }

    @Test
    public void defaultSwitchKeepsIndependentSyncActionsButBlocksOldSensorMessages() throws Exception {
        java.lang.reflect.Method allowed = GcmActivity.class.getDeclaredMethod(
                "outputAllowedForAction", String.class);
        allowed.setAccessible(true);
        assertTrue((Boolean) allowed.invoke(null, "bgs"));
        DualG6.write(base, pair.select(1));
        for (String action : Arrays.asList("bgs", "bgmm", "sensorupdate", "cal2", "sbu", "bfr")) {
            assertFalse("Stale sensor action escaped: " + action, (Boolean) allowed.invoke(null, action));
        }
        for (String action : Arrays.asList("nt", "dt", "btmm", "psu", "amu", "esup")) {
            assertTrue("Independent sync action was dropped: " + action, (Boolean) allowed.invoke(null, action));
        }
        activate(true);
        assertFalse((Boolean) allowed.invoke(null, "nt"));
    }

    @Test
    public void defaultSwitchKeepsIndependentUploadQueuesButRejectsOldGlucose() throws Exception {
        Pref.getInstance().edit().putBoolean("cloud_storage_api_enable", true)
                .putBoolean("wear_sync", true).commit();
        BgReading oldGlucose = reading(115, JoH.tsl());
        Treatments treatment = new Treatments();
        treatment.uuid = java.util.UUID.randomUUID().toString();
        treatment.save();
        BloodTest bloodTest = new BloodTest();
        bloodTest.uuid = java.util.UUID.randomUUID().toString();
        bloodTest.timestamp = JoH.tsl();
        bloodTest.mgdl = 120;
        bloodTest.save();
        DualG6.write(base, pair.select(1));
        assertNull(UploaderQueue.newEntry("create", oldGlucose));
        assertNull(UploaderQueue.newEntryForWatch("create", oldGlucose));
        assertNotNull(UploaderQueue.newEntry("insert", treatment));
        assertNotNull(UploaderQueue.newEntryForWatch("insert", bloodTest));
        assertEquals(2, new Select().from(UploaderQueue.class).count());
        activate(true);
        Treatments other = new Treatments();
        other.uuid = java.util.UUID.randomUUID().toString();
        other.save();
        int existing = new Select().from(UploaderQueue.class).count();
        assertNull(UploaderQueue.newEntry("insert", other));
        assertEquals(existing, new Select().from(UploaderQueue.class).count());
    }

    @Test
    public void viewingDataNeverChangesDefaultAndMissingDefaultDoesNotUseOtherHistory() throws Exception {
        reading(100, JoH.tsl() - Constants.MINUTE_IN_MS * 20);
        Bundle data = SensorData.snapshot();
        assertTrue(SensorData.stale(data.getLong("latestTime"), JoH.tsl()));
        activate(true);
        reading(200, JoH.tsl());
        assertFalse(SensorData.stale(SensorData.snapshot().getLong("latestTime"), JoH.tsl()));
        assertEquals(0, DualG6.current().defaultProfile);
        activate(false);
        assertEquals(100, SensorData.snapshot().getDouble("latestGlucose"), 0);
        Sensor.stopSensor();
        assertEquals(0, SensorData.snapshot().getLong("latestTime"));
        assertEquals(0, DualG6.current().defaultProfile);
    }

    @Test
    public void sensorsScreenRendersBothCurrentValuesAndIndependentGraphs() throws Exception {
        long now = JoH.tsl();
        reading(111, now);
        Bundle first = SensorData.snapshot();
        activate(true);
        reading(222, now);
        Bundle second = SensorData.snapshot();
        activate(false);

        SensorsActivity activity = org.robolectric.Robolectric.buildActivity(SensorsActivity.class).create().get();
        java.lang.reflect.Method render = SensorsActivity.class.getDeclaredMethod(
                "render", int.class, Bundle.class, String.class);
        render.setAccessible(true);
        render.invoke(activity, 0, first, null);
        render.invoke(activity, 1, second, null);

        android.widget.TextView[] readings = (android.widget.TextView[]) field(
                SensorsActivity.class, "readings").get(activity);
        lecho.lib.hellocharts.view.LineChartView[] charts =
                (lecho.lib.hellocharts.view.LineChartView[]) field(SensorsActivity.class, "charts").get(activity);
        assertTrue(readings[0].getText().toString().contains("111"));
        assertTrue(readings[1].getText().toString().contains("222"));
        assertEquals(111, charts[0].getLineChartData().getLines().get(0).getValues().get(0).getY(), 0);
        assertEquals(222, charts[1].getLineChartData().getLines().get(0).getValues().get(0).getY(), 0);
        assertEquals(0, DualG6.current().defaultProfile);
        activity.finish();
    }

    @Test
    public void sensorDetailsUseEachProfilesOwnSessionBatteryAndConnection() throws Exception {
        long now = JoH.tsl();
        G6CalibrationParameters.setCurrentSensorCode("5915");
        Sensor firstSensor = Sensor.create(now - Constants.HOUR_IN_MS * 3);
        Ob1G5CollectionService.static_last_connected = now - Constants.MINUTE_IN_MS * 4;
        PersistentStore.setLong(G5BaseService.G5_BATTERY_FROM_MARKER + pair.first, now - Constants.DAY_IN_MS);
        PersistentStore.setBytes(G5BaseService.G5_BATTERY_MARKER + pair.first,
                new byte[]{0x23, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        assertEquals(0, SensorData.snapshot().getLong("batteryTime"));
        PersistentStore.setLong(G5BaseService.G5_BATTERY_FROM_MARKER + pair.first, 0);
        PersistentStore.setBytes(G5BaseService.G5_BATTERY_MARKER + pair.first,
                new byte[]{0x23, 0, 0x2c, 0x01, 0x27, 0x01, 0, 0, 0, 0});
        assertEquals(0, SensorData.snapshot().getLong("batteryTime"));
        PersistentStore.setLong(G5BaseService.G5_BATTERY_FROM_MARKER + pair.first, now - Constants.DAY_IN_MS);
        Bundle first = SensorData.snapshot();
        assertEquals(pair.first, first.getString("transmitterId"));
        assertEquals("5915", first.getString("sensorCode"));
        assertEquals(firstSensor.started_at, first.getLong("sessionStarted"));
        assertEquals(300, first.getInt("batteryA"));
        assertEquals(295, first.getInt("batteryB"));

        activate(true);
        Bundle missing = SensorData.snapshot();
        assertEquals(pair.second, missing.getString("transmitterId"));
        assertNull(missing.getString("sensorCode"));
        assertEquals(0, missing.getLong("sessionStarted"));
        assertEquals(0, missing.getLong("batteryTime"));
        assertEquals(0, missing.getLong("lastConnected"));
        G6CalibrationParameters.setCurrentSensorCode("0000");
        Sensor secondSensor = Sensor.create(now - Constants.MINUTE_IN_MS * 10);
        Ob1G5CollectionService.lastSensorState = CalibrationState.WarmingUp;
        Ob1G5CollectionService.static_last_connected = now - Constants.MINUTE_IN_MS;
        Bundle second = SensorData.snapshot();
        assertEquals("0000", second.getString("sensorCode"));
        assertEquals(secondSensor.started_at, second.getLong("sessionStarted"));
        assertEquals("Warming Up", second.getString("state"));
        assertEquals(now - Constants.MINUTE_IN_MS, second.getLong("lastConnected"));
        assertEquals(0, second.getLong("batteryTime"));

        activate(false);
        assertEquals("5915", SensorData.snapshot().getString("sensorCode"));
        assertEquals(firstSensor.started_at, SensorData.snapshot().getLong("sessionStarted"));
        SensorsActivity activity = org.robolectric.Robolectric.buildActivity(SensorsActivity.class).create().get();
        java.lang.reflect.Method render = SensorsActivity.class.getDeclaredMethod(
                "render", int.class, Bundle.class, String.class);
        render.setAccessible(true);
        android.widget.TextView[] details = (android.widget.TextView[]) field(
                SensorsActivity.class, "details").get(activity);
        render.invoke(activity, 0, first, null);
        render.invoke(activity, 1, missing, null);
        assertTrue(details[0].getText().toString().contains("300/295 (checked"));
        assertTrue(details[0].getText().toString().contains("5915"));
        assertTrue(details[1].getText().toString().contains("No active local session"));
        assertTrue(details[1].getText().toString().contains("None since collector started"));
        assertTrue(details[1].getText().toString().contains("Battery: Not available"));
        render.invoke(activity, 1, second, null);
        assertTrue(details[1].getText().toString().contains("Warming Up"));
        assertTrue(details[1].getText().toString().contains("0000"));
        assertFalse(details[1].getText().toString().contains("300/295"));
        render.invoke(activity, 1, first, null);
        assertTrue(details[1].getText().toString().contains("different transmitter"));
        assertFalse(details[1].getText().toString().contains("300/295"));
        activity.finish();
    }

    @Test
    public void secondarySummaryRestoresSavedTransmitterStateBeforeReconnect() throws Exception {
        activate(true);
        PersistentStore.setByte("ob1-state-store-", CalibrationState.WarmingUp.getValue());
        PersistentStore.setLong("ob1-state-store-time", JoH.tsl());
        assertTrue(PersistentStore.commit());
        activate(false);
        activate(true);
        assertNull(Ob1G5CollectionService.lastSensorState);
        JoH.clearRatelimit("ob1-load-sensor-state");
        assertEquals(CalibrationState.WarmingUp.getText(), SensorData.snapshot().getString("state"));
    }

    @Test
    public void snapshotListsAllPendingNativeCommandsOnlyForItsCollector() throws Exception {
        DexTimeKeeper.updateAge(pair.first, 86400);
        DexSyncKeeper.store(pair.first);
        Bundle request = DualG6.request(base, pair, 0);
        request.putString("code", "5915");
        SensorData.command("start", request);
        Ob1G5StateMachine.addCalibration(120, JoH.tsl());
        String[] pending = SensorData.snapshot().getStringArray("pendingCommands");
        assertEquals(2, pending.length);
        assertEquals("Start G6 Sensor", pending[0]);
        assertTrue(pending[1].startsWith("Calibrate "));
        assertEquals(2, Ob1G5StateMachine.queueSize());
        clearQueue();
        assertEquals(0, Ob1G5StateMachine.queueSize());
        assertArrayEquals(pending, SensorData.snapshot().getStringArray("pendingCommands"));
        assertEquals(0, Ob1G5StateMachine.queueSize());
        SensorsActivity activity = org.robolectric.Robolectric.buildActivity(SensorsActivity.class).create().get();
        java.lang.reflect.Method render = SensorsActivity.class.getDeclaredMethod(
                "render", int.class, Bundle.class, String.class);
        render.setAccessible(true);
        render.invoke(activity, 0, SensorData.snapshot(), null);
        android.widget.TextView[] details = (android.widget.TextView[]) field(
                SensorsActivity.class, "details").get(activity);
        assertTrue(details[0].getText().toString().contains("Start G6 Sensor, Calibrate"));
        assertEquals(0, Ob1G5StateMachine.queueSize());
        activity.finish();
        activate(true);
        Bundle secondary = SensorData.snapshot();
        assertArrayEquals(new String[0], secondary.getStringArray("pendingCommands"));
        activate(false);
        Ob1G5StateMachine.restoreQueue();
        assertArrayEquals(pending, SensorData.snapshot().getStringArray("pendingCommands"));
    }

    @Test
    public void unreadableSavedCommandsDoNotAppearAsNoPendingCommands() throws Exception {
        PersistentStore.setString("Ob1-saved-queue", "{not valid json}");
        try {
            SensorData.snapshot();
            fail("Corrupted saved commands were presented as an empty queue");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Cannot read saved native command queue"));
        }
        Ob1G5StateMachine.restoreQueue();
        assertEquals(0, Ob1G5StateMachine.queueSize());
        try {
            SensorData.snapshot();
            fail("Failed queue recovery was presented as no pending commands");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Saved native command recovery failed"));
        }
    }

    @Test
    public void failedQueueRecoverySurvivesHousekeepingAndBlocksNativeCommands() throws Exception {
        String corrupt = "{not valid json}";
        PersistentStore.setString("Ob1-saved-queue", corrupt);
        Ob1G5StateMachine.restoreQueue();
        java.lang.reflect.Method enqueue = Ob1G5StateMachine.class.getDeclaredMethod(
                "enqueueCommand", BaseMessage.class, String.class);
        enqueue.setAccessible(true);
        Ob1Work housekeeping = (Ob1Work) enqueue.invoke(null, new BatteryInfoTxMessage(), "Query battery");
        try {
            SensorData.snapshot();
            fail("Housekeeping hid a failed queue recovery");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Saved native command recovery failed"));
        }
        housekeeping.retry = 5;
        java.lang.reflect.Method process = Ob1G5StateMachine.class.getDeclaredMethod("processQueueCommand",
                Ob1G5CollectionService.class, com.polidea.rxandroidble2.RxBleConnection.class);
        process.setAccessible(true);
        process.invoke(null, null, null);
        assertEquals(corrupt, PersistentStore.getString("Ob1-saved-queue"));
        assertEquals(0, Ob1G5StateMachine.queueSize());
        try {
            SensorData.snapshot();
            fail("Draining housekeeping hid a failed queue recovery");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Saved native command recovery failed"));
        }
        Bundle request = DualG6.request(base, pair, 0);
        request.putString("code", "5915");
        try {
            SensorData.command("start", request);
            fail("A command was accepted after failed queue recovery");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Saved native command recovery failed"));
        }
        assertFalse(Sensor.isActive());
        assertEquals(corrupt, PersistentStore.getString("Ob1-saved-queue"));
    }

    @Test
    public void invalidSavedQueueEntriesFailBeforeAndAfterRestoration() throws Exception {
        Ob1G5StateMachine.stopSensor();
        com.google.gson.JsonArray saved = com.google.gson.JsonParser.parseString(
                Ob1G5StateMachine.extractQueueJson()).getAsJsonArray();
        saved.get(0).getAsJsonObject().remove("text");
        for (String invalid : new String[]{"[{\"text\":\"Start G6 Sensor\"}]",
                "[{\"msg\":null,\"text\":\"Start G6 Sensor\"}]", saved.toString(), "[null]", "null"}) {
            clearQueue();
            PersistentStore.setString("Ob1-saved-queue", invalid);
            try {
                SensorData.snapshot();
                fail("Invalid saved command appeared as pending: " + invalid);
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("Cannot read saved native command queue"));
            }
            Ob1G5StateMachine.restoreQueue();
            assertEquals(0, Ob1G5StateMachine.queueSize());
            try {
                SensorData.snapshot();
                fail("Invalid command was accepted by queue restoration: " + invalid);
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("Saved native command recovery failed"));
            }
        }
    }

    @Test
    public void wrongProfileTransmitterOrGenerationCannotIssueNativeSessionCommands() throws Exception {
        activate(true);
        Bundle request = DualG6.request(base, pair, 1);
        request.putString("code", "5915");
        request.putString("transmitter", pair.first);
        try {
            SensorData.command("start", request);
            fail("Wrong transmitter was accepted");
        } catch (IllegalStateException expected) { }
        assertNull(Sensor.currentSensor());
        assertEquals("", Ob1G5StateMachine.getFirstQueueItemName());
        request.putString("transmitter", pair.second);
        request.putString("code", "1234");
        try {
            SensorData.command("start", request);
            fail("Invalid sensor code was accepted");
        } catch (IllegalArgumentException expected) { }
        assertNull(Sensor.currentSensor());
        request.putString("code", "5915");
        Bundle pending = SensorData.command("start", request);
        assertEquals("pending", pending.getString("status"));
        assertNull(Sensor.currentSensor());
        assertEquals("", Ob1G5StateMachine.getFirstQueueItemName());
        assertEquals("5915", SensorData.snapshot().getString("pendingCode"));
        DexTimeKeeper.updateAge(pair.second, 86400);
        DexSyncKeeper.store(pair.second);
        SensorData.command("start", request);
        assertNull(SensorData.snapshot().getString("pendingCode"));
        assertNotNull(Sensor.currentSensor());
        assertEquals("5915", G6CalibrationParameters.getCurrentSensorCode());
        assertTrue(Ob1G5StateMachine.getFirstQueueItemName().contains("Start G6 Sensor"));
        try {
            SensorData.command("start", request);
            fail("A second start should not replace the active session");
        } catch (IllegalStateException expected) { }
    }

    @Test
    public void stopWithoutAnActiveSessionNeverSendsACommandToTheTransmitter() throws Exception {
        activate(true);
        DexTimeKeeper.updateAge(pair.second, 86400);
        Bundle request = DualG6.request(base, pair, 1);
        try {
            SensorData.command("stop", request);
            fail("A stop was queued without an active session");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("No active sensor"));
        }
        assertFalse(Ob1G5StateMachine.pendingStop());
        assertNull(Sensor.currentSensor());
    }

    @Test
    public void calibrationValidationHasNoSideEffectsForInactiveFutureOrOutOfRangeValues() throws Exception {
        activate(true);
        Bundle request = DualG6.request(base, pair, 1);
        request.putInt("glucose", 120);
        request.putLong("timestamp", JoH.tsl());
        try {
            SensorData.command("calibrate", request);
            fail("Inactive sensor accepted calibration");
        } catch (IllegalStateException expected) { }
        Sensor.create(JoH.tsl() - Constants.HOUR_IN_MS);
        request.putLong("timestamp", JoH.tsl() + 60000);
        try {
            SensorData.command("calibrate", request);
            fail("Future calibration accepted");
        } catch (IllegalArgumentException expected) { }
        request.putLong("timestamp", JoH.tsl());
        request.putInt("glucose", 401);
        try {
            SensorData.command("calibrate", request);
            fail("Out-of-range calibration accepted");
        } catch (IllegalArgumentException expected) { }
        assertEquals("", Ob1G5StateMachine.getFirstQueueItemName());
    }

    @Test
    public void calibrationRangeUsesTheRoundedValueSentToTheTransmitter() {
        assertEquals(40, SensorsActivity.calibrationMgdl("2.2", true));
        assertEquals(40, SensorsActivity.calibrationMgdl("2,2", true));
        assertEquals(400, SensorsActivity.calibrationMgdl("22.2", true));
        assertEquals(400, SensorsActivity.calibrationMgdl("22,2", true));
        assertEquals(40, SensorsActivity.calibrationMgdl("39.5", false));
        assertEquals(400, SensorsActivity.calibrationMgdl("400.49", false));
        for (String value : Arrays.asList("2.19", "22.24", "2,1,9", "-1", "NaN", "Infinity", "")) {
            try {
                SensorsActivity.calibrationMgdl(value, true);
                fail("Invalid fingerstick was accepted: " + value);
            } catch (NumberFormatException expected) { }
        }
        try {
            SensorsActivity.calibrationMgdl("400.5", false);
            fail("A rounded value over 400 mg/dL was accepted");
        } catch (NumberFormatException expected) { }
    }

    @Test
    public void pendingStartWaitsForTheTransmitterThenStartsOnce() throws Exception {
        activate(true);
        PendingStarts.set(base, "8HEF56", "9759");
        Bundle request = DualG6.request(base, pair, 1);
        request.putString("code", "5915");
        assertEquals("pending", SensorData.command("start", request).getString("status"));
        SensorData.applyPendingStart(CalibrationState.Stopped);
        assertNull("Started before transmitter time was known", Sensor.currentSensor());
        DexTimeKeeper.updateAge(pair.second, 86400);
        DexSyncKeeper.store(pair.second);
        SensorData.applyPendingStart(CalibrationState.Unknown);
        assertEquals("5915", PendingStarts.code(base, pair.second));
        java.lang.reflect.Method enqueue = Ob1G5StateMachine.class.getDeclaredMethod(
                "enqueueCommand", BaseMessage.class, String.class);
        enqueue.setAccessible(true);
        enqueue.invoke(null, new BatteryInfoTxMessage(), "Query battery");
        SensorData.applyPendingStart(CalibrationState.Stopped);
        assertNotNull("A routine query blocked the pending start", Sensor.currentSensor());
        assertEquals("5915", G6CalibrationParameters.getCurrentSensorCode());
        assertTrue(Ob1G5StateMachine.pendingStart());
        assertNull(PendingStarts.code(base, pair.second));
        assertNull("Unconfigured transmitter's pending start was kept", PendingStarts.code(base, "8HEF56"));
        SensorData.applyPendingStart(CalibrationState.Stopped);
        assertEquals(2, Ob1G5StateMachine.getQueueItemNames().length);
    }

    @Test
    public void sessionStartedElsewhereDiscardsThePendingStart() throws Exception {
        activate(true);
        Bundle request = DualG6.request(base, pair, 1);
        request.putString("code", "5915");
        SensorData.command("start", request);
        DexTimeKeeper.updateAge(pair.second, 86400);
        DexSyncKeeper.store(pair.second);
        SensorData.applyPendingStart(CalibrationState.WarmingUp);
        assertNull(PendingStarts.code(base, pair.second));
        SensorData.applyPendingStart(CalibrationState.Stopped);
        assertNull("A stale code started a later session", Sensor.currentSensor());
        assertFalse(Ob1G5StateMachine.pendingStart());
    }

    @Test
    public void stopCancelsAPendingStartWithoutSendingACommand() throws Exception {
        activate(true);
        Bundle request = DualG6.request(base, pair, 1);
        request.putString("code", "5915");
        SensorData.command("start", request);
        assertEquals("cancelled", SensorData.command("stop", DualG6.request(base, pair, 1)).getString("status"));
        assertNull(PendingStarts.code(base, pair.second));
        assertFalse(Ob1G5StateMachine.pendingStop());
        DexTimeKeeper.updateAge(pair.second, 86400);
        DexSyncKeeper.store(pair.second);
        SensorData.applyPendingStart(CalibrationState.Stopped);
        assertNull(Sensor.currentSensor());
    }

    @Test
    public void replacementCodeIsOptionalAndReplacingAgainClearsIt() {
        assertNull(PendingStarts.validCode("  "));
        assertEquals("5915", PendingStarts.validCode(" 5915 "));
        try {
            PendingStarts.validCode("1234");
            fail("Invalid sensor code accepted");
        } catch (IllegalArgumentException expected) { }
        PendingStarts.set(base, pair.second, "9759");
        SensorsActivity.replacePendingStart(base, pair.second, "8HEF56", "5915");
        assertNull(PendingStarts.code(base, pair.second));
        assertEquals("5915", PendingStarts.code(base, "8hef56"));
        SensorsActivity.replacePendingStart(base, "8HEF56", "8HGH78", null);
        assertNull(PendingStarts.code(base, "8HEF56"));
        assertNull(PendingStarts.code(base, "8HGH78"));
        Bundle data = new Bundle();
        assertEquals("", SensorsActivity.pendingStart(base, data));
        data.putString("pendingCode", "5915");
        assertTrue(SensorsActivity.pendingStart(base, data).contains("5915"));
    }

    @Test
    public void replacingATransmitterKeepsItsProfileAndRejectsConflicts() {
        DualG6.State replaced = pair.replace(1, " 8hef56 ");
        assertEquals(pair.first, replaced.first);
        assertEquals("8HEF56", replaced.second);
        assertEquals(pair.defaultProfile, replaced.defaultProfile);
        assertEquals(pair.generation + 1, replaced.generation);
        assertEquals("8HEF56", pair.replace(0, "8HEF56").first);
        for (String invalid : Arrays.asList("", "123", pair.first, pair.second)) {
            try {
                pair.replace(1, invalid);
                fail("Invalid replacement accepted: " + invalid);
            } catch (IllegalArgumentException expected) { }
        }
        try {
            new DualG6.State(false, pair.first, pair.second, 0, 2).replace(1, "8HEF56");
            fail("Replacement accepted while dual collection is off");
        } catch (IllegalStateException expected) { }
    }

    @Test
    public void replacementRequiresAnIdleLoadedSensor() {
        assertFalse(SensorsActivity.replaceable(null));
        Bundle idle = new Bundle();
        idle.putStringArray("pendingCommands", new String[0]);
        assertTrue(SensorsActivity.replaceable(idle));
        Bundle active = new Bundle(idle);
        active.putBoolean("active", true);
        assertFalse(SensorsActivity.replaceable(active));
        Bundle started = new Bundle(idle);
        started.putBoolean("sensorStarted", true);
        assertFalse(SensorsActivity.replaceable(started));
        Bundle pending = new Bundle(idle);
        pending.putStringArray("pendingCommands", new String[]{"Calibrate"});
        assertFalse(SensorsActivity.replaceable(pending));
    }

    @Test
    public void transmitterDaysShowLimitAndExpiry() {
        Bundle data = new Bundle();
        assertEquals(xdrip.getAppContext().getString(com.eveningoutpost.dexdrip.R.string.dual_g6_not_available),
                SensorsActivity.transmitterDays(xdrip.getAppContext(), data));
        data.putInt("transmitterDays", 42);
        data.putInt("transmitterDayLimit", 100);
        assertEquals("42 of 100", SensorsActivity.transmitterDays(xdrip.getAppContext(), data));
        data.putInt("transmitterDays", 110);
        assertTrue(SensorsActivity.transmitterDays(xdrip.getAppContext(), data).contains("expired"));
    }

    @Test
    public void invalidDefaultAndTransmitterChangesAreRejected() {
        for (String invalid : Arrays.asList("", "8HAB12", "123", "8H!234", "8HIO12")) {
            try {
                new DualG6.State(true, pair.first, invalid, 0, 2);
                fail("Invalid transmitter accepted: " + invalid);
            } catch (IllegalArgumentException expected) { }
        }
        try {
            pair.select(0);
            fail("Selecting current default accepted");
        } catch (IllegalArgumentException expected) { }
        try {
            DualG6.enable("8HEF56");
            fail("Configured history reassigned to a new transmitter");
        } catch (IllegalArgumentException expected) { }
        Pref.setBoolean("ob1_g5_fallback_to_xdrip", true);
        try {
            DualG6.enable(pair.second);
            fail("Fallback mode accepted");
        } catch (IllegalStateException expected) { }
        Pref.setBoolean("using_g6", false);
        Pref.setBoolean("ob1_g5_use_transmitter_alg", false);
        assertTrue(Ob1G5CollectionService.usingNativeMode());
        assertTrue(Ob1G5CollectionService.usingG6());
        assertFalse(Ob1G5CollectionService.fallbackToXdripAlgorithm());
    }

    @Test
    public void disablingRetainsExplicitDefaultAndSingleSensorDatabaseAcrossRestart() throws Exception {
        DualG6.write(base, pair.select(1));
        activate(false);
        reading(177, JoH.tsl());
        DualG6.write(base, new DualG6.State(false, pair.first, pair.second, 1, 3));
        assertFalse(DualG6.outputsAllowed());
        activate(false);
        assertTrue(DualG6.outputsAllowed());
        assertFalse(DualG6.enabledAtStartup());
        assertEquals(177, BgReading.last().calculated_value, 0);
        activate(true);
        assertFalse(DualG6.collectorAllowed());
        assertFalse(DualG6.outputsAllowed());
    }

    @Test
    public void disabledPairStillLocksItsHistoryToTheSelectedTransmitter() throws Exception {
        DualG6.write(base, new DualG6.State(false, pair.first, pair.second, 1, 2));
        activate(false);
        assertFalse(DualG6.enabledAtStartup());
        assertEquals("DualG6.db", DualG6.databaseName());
        assertEquals(pair.second, Pref.getString("dex_txid", ""));
        assertEquals(pair.second, Ob1G5CollectionService.getTransmitterID());
        assertFalse(DualG6.acceptsTransmitterId(pair.first));
        assertFalse(Pref.setString("dex_txid", pair.first));
        Pref.getInstance().edit().putString("dex_txid", pair.first).commit();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(pair.second, Pref.getString("dex_txid", ""));
        assertTrue(DualG6.outputsAllowed());
        Ob1G5CollectionService.clearDataWhenTransmitterIdEntered(pair.first);
        assertEquals(pair.second, Ob1G5CollectionService.getTransmitterID());
        Pref.setString("dex_collection_method", "NSEmulator");
        assertFalse(DualG6.outputsAllowed());
        java.lang.reflect.Method shouldRun = Ob1G5CollectionService.class.getDeclaredMethod("shouldServiceRun");
        shouldRun.setAccessible(true);
        assertFalse((Boolean) shouldRun.invoke(null));
        assertNull(BgReading.bgReadingInsertFromJson(
                "{\"timestamp\":" + JoH.tsl() + ",\"calculated_value\":178}", true, true));
        assertEquals(0, new Select().from(BgReading.class).count());
        Pref.setString("dex_collection_method", "DexcomG5");
        Pref.setBoolean("using_g6", false);
        assertFalse(DualG6.outputsAllowed());
        assertFalse((Boolean) shouldRun.invoke(null));
        assertTrue(com.eveningoutpost.dexdrip.services.G5BaseService.usingG6());
        assertTrue(Ob1G5CollectionService.usingNativeMode());
    }

    @Test
    public void firstRunIsDisabledAndPreservesLegacyStores() {
        base.getSharedPreferences("dual_g6_phone_epoch", Context.MODE_PRIVATE).edit().clear().commit();
        new File(base.getFilesDir(), "dual-g6.json").delete();
        DualG6.initialize(base, false);
        assertFalse(DualG6.current().enabled);
        assertEquals("DexDrip.db", DualG6.databaseName());
        assertEquals("persist_internal_store", DualG6.persistentStoreName());
        assertTrue(DualG6.outputsAllowed());
        assertEquals(0, DualG6.current().generation);
        String epoch = DualG6.phoneEpoch();
        DualG6.initialize(base, false);
        assertEquals(epoch, DualG6.phoneEpoch());
        base.getSharedPreferences("dual_g6_phone_epoch", Context.MODE_PRIVATE).edit().clear().commit();
        DualG6.initialize(base, false);
        assertNotEquals(epoch, DualG6.phoneEpoch());
    }

    @Test
    public void missingPairConfigurationStopsBothCollectorsRatherThanMixingHistories() throws Exception {
        DualG6.State selected = pair.select(1);
        DualG6.write(base, selected);
        activate(false);
        assertEquals("DualG6.db", DualG6.databaseName());
        assertEquals(pair.second, Pref.getString("dex_txid", ""));
        new File(base.getFilesDir(), "dual-g6.json").delete();
        for (boolean secondaryProcess : new boolean[]{false, true}) {
            try {
                DualG6.initialize(base, secondaryProcess);
                fail("A missing pair was treated as an unconfigured collector");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("pair is missing"));
            }
        }
        try {
            DualG6.current();
            fail("Missing pair allowed collection to continue");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("pair is missing"));
        }
        DualG6.write(base, selected);
        activate(false);
        assertEquals("DualG6.db", DualG6.databaseName());
        assertEquals(pair.second, Pref.getString("dex_txid", ""));
    }

    @Test
    public void interruptedFirstPairPublishCanReopenOriginalCollector() {
        base.getSharedPreferences("dual_g6_phone_epoch", Context.MODE_PRIVATE).edit().clear().commit();
        DualG6.write(base, pair);
        new File(base.getFilesDir(), "dual-g6.json").delete();
        DualG6.initialize(base, false);
        assertEquals(0, DualG6.current().generation);
        assertFalse(DualG6.current().enabled);
        assertEquals("DexDrip.db", DualG6.databaseName());
        assertEquals(pair.first, Pref.getString("dex_txid", ""));
    }

    @Test
    public void unidentifiedProcessCannotBecomeTheOutputProducingDefault() {
        assertFalse(DualG6.secondaryProcessName("com.eveningoutpost.dexdrip",
                "com.eveningoutpost.dexdrip"));
        assertTrue(DualG6.secondaryProcessName("com.eveningoutpost.dexdrip:dual_g6",
                "com.eveningoutpost.dexdrip"));
        for (String name : Arrays.asList(null, "", "other.app:dual_g6")) {
            try {
                DualG6.secondaryProcessName(name, "com.eveningoutpost.dexdrip");
                fail("Unknown process was allowed to produce glucose outputs");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("Cannot identify"));
            }
        }
    }

    @Test
    public void processNameFallbackReadsMainAndSecondaryCmdlines() throws Exception {
        for (String name : Arrays.asList("com.eveningoutpost.dexdrip",
                "com.eveningoutpost.dexdrip:dual_g6")) {
            String cmdline = name + "\0remaining process arguments";
            String parsed = DualG6.processNameFrom(new ByteArrayInputStream(
                    cmdline.getBytes(StandardCharsets.UTF_8)));
            assertEquals(name, parsed);
            assertEquals(name.endsWith(DualG6.PROCESS_SUFFIX),
                    DualG6.secondaryProcessName(parsed, "com.eveningoutpost.dexdrip"));
        }
        assertNull(DualG6.processNameFrom(new ByteArrayInputStream(new byte[0])));
    }

    @Test
    public void mainOutputChecksUseCachedStateWithoutLockingTheConfigFile() throws Exception {
        File lock = new File(base.getFilesDir(), "dual-g6.lock");
        try (FileOutputStream stream = new FileOutputStream(lock, true);
             java.nio.channels.FileLock ignored = stream.getChannel().lock()) {
            assertTrue(DualG6.outputsAllowed());
            assertEquals(pair.generation, DualG6.current().generation);
        }
        DualG6.write(base, pair.select(1));
        assertFalse(DualG6.outputsAllowed());
        assertEquals(2, DualG6.current().generation);
    }

    @Test
    public void glucoseAlertDefinitionsFollowDefaultWithoutMovingGlucoseHistory() throws Exception {
        com.eveningoutpost.dexdrip.models.AlertType alert = new com.eveningoutpost.dexdrip.models.AlertType();
        alert.uuid = "dual-g6-low";
        alert.name = "Configured low alert";
        alert.threshold = 85;
        alert.active = true;
        alert.all_day = true;
        alert.vibrate = true;
        alert.save();
        reading(110, JoH.tsl());
        com.eveningoutpost.dexdrip.models.AlertType.toSettings(xdrip.getAppContext());
        DualG6.write(base, pair.select(1));
        activate(false);
        com.eveningoutpost.dexdrip.models.AlertType.fromSettings(xdrip.getAppContext());
        com.eveningoutpost.dexdrip.models.AlertType restored =
                com.eveningoutpost.dexdrip.models.AlertType.get_alert("dual-g6-low");
        assertNotNull(restored);
        assertTrue(restored.active);
        assertTrue(restored.vibrate);
        assertEquals(85, restored.threshold, 0);
        assertNull(BgReading.last());
    }

    @Test
    public void failedAlertSnapshotDoesNotSwitchDefaultOrStopItsCollector() {
        Context failing = new ContextWrapper(base) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                SharedPreferences preferences = org.mockito.Mockito.mock(SharedPreferences.class);
                SharedPreferences.Editor editor = org.mockito.Mockito.mock(SharedPreferences.Editor.class);
                org.mockito.Mockito.when(preferences.edit()).thenReturn(editor);
                org.mockito.Mockito.when(editor.putString(
                        org.mockito.Mockito.anyString(), org.mockito.Mockito.anyString())).thenReturn(editor);
                org.mockito.Mockito.when(editor.commit()).thenReturn(false);
                return preferences;
            }
        };
        try {
            DualG6.restart(failing, pair.select(1));
            fail("Default switched without persisting glucose alert definitions");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("preserve glucose alerts"));
        }
        assertEquals(pair.generation, DualG6.current().generation);
        assertTrue(DualG6.collectorAllowed());
    }

    @Test
    public void failedNativeStateFlushDoesNotSwitchDefaultOrStopItsCollector() throws Exception {
        Field store = field(PersistentStore.class, "prefs");
        SharedPreferences original = (SharedPreferences) store.get(null);
        SharedPreferences failed = org.mockito.Mockito.mock(SharedPreferences.class);
        SharedPreferences.Editor editor = org.mockito.Mockito.mock(SharedPreferences.Editor.class);
        org.mockito.Mockito.when(failed.edit()).thenReturn(editor);
        org.mockito.Mockito.when(editor.commit()).thenReturn(false);
        AlarmManager alarms = org.mockito.Mockito.mock(AlarmManager.class);
        Context context = new ContextWrapper(base) {
            @Override
            public Object getSystemService(String name) {
                return Context.ALARM_SERVICE.equals(name) ? alarms : super.getSystemService(name);
            }
        };
        store.set(null, failed);
        try {
            try {
                DualG6.restart(context, pair.select(1));
                fail("Default switched without saving native sensor state");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("preserve G6 sensor session state"));
            }
        } finally {
            store.set(null, original);
        }
        assertEquals(pair.generation, DualG6.current().generation);
        assertTrue(DualG6.collectorAllowed());
        org.mockito.Mockito.verify(alarms, org.mockito.Mockito.never()).setExact(
                org.mockito.Mockito.anyInt(), org.mockito.Mockito.anyLong(),
                org.mockito.Mockito.any(PendingIntent.class));
    }

    @Test
    public void deniedExactAlarmStillSchedulesInexactRestartAfterSwitch() {
        AlarmManager alarms = org.mockito.Mockito.mock(AlarmManager.class);
        org.mockito.Mockito.doThrow(new SecurityException("Exact alarms not allowed"))
                .when(alarms).setExact(org.mockito.Mockito.eq(AlarmManager.RTC_WAKEUP),
                        org.mockito.Mockito.anyLong(), org.mockito.Mockito.any(PendingIntent.class));
        Context context = new ContextWrapper(base) {
            @Override
            public Object getSystemService(String name) {
                return Context.ALARM_SERVICE.equals(name) ? alarms : super.getSystemService(name);
            }
        };

        DualG6.restart(context, pair.select(1));

        org.mockito.Mockito.verify(alarms).set(org.mockito.Mockito.eq(AlarmManager.RTC_WAKEUP),
                org.mockito.Mockito.anyLong(), org.mockito.Mockito.any(PendingIntent.class));
        assertEquals(1, DualG6.current().defaultProfile);
        assertFalse(DualG6.collectorAllowed());
    }

    @Test
    public void failedNativeStorePreflightCannotChangeSensorOrQueueACommand() throws Exception {
        Field store = field(PersistentStore.class, "prefs");
        SharedPreferences original = (SharedPreferences) store.get(null);
        SharedPreferences failed = org.mockito.Mockito.mock(SharedPreferences.class);
        SharedPreferences.Editor editor = org.mockito.Mockito.mock(SharedPreferences.Editor.class);
        org.mockito.Mockito.when(failed.edit()).thenReturn(editor);
        org.mockito.Mockito.when(editor.commit()).thenReturn(false);
        Bundle request = DualG6.request(base, pair, 0);
        request.putString("code", "5915");
        request.putInt("glucose", 120);
        request.putLong("timestamp", JoH.tsl());
        store.set(null, failed);
        try {
            for (String operation : Arrays.asList("start", "stop", "calibrate")) {
                try {
                    SensorData.command(operation, request);
                    fail("Command changed sensor state despite an unavailable native store: " + operation);
                } catch (IllegalStateException expected) {
                    assertTrue(expected.getMessage().contains("Cannot save G6 sensor command state"));
                }
            }
        } finally {
            store.set(null, original);
        }
        assertNull(Sensor.currentSensor());
        assertNull(G6CalibrationParameters.getCurrentSensorCode());
        assertEquals("", Ob1G5StateMachine.getFirstQueueItemName());
    }

    @Test
    public void newGenerationIsCommittedBeforeTheOldAlertCanFinishStarting() throws Exception {
        Object player = com.eveningoutpost.dexdrip.utilitymodels.AlertPlayer.getPlayer();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread switcher = new Thread(() -> {
            try {
                DualG6.restart(base, pair.select(1));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        boolean committed = false;
        synchronized (player) {
            switcher.start();
            File file = new File(base.getFilesDir(), "dual-g6.json");
            for (int i = 0; i < 150; i++) {
                if (file.exists()) {
                    try {
                        String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                        if (new JSONObject(json).getInt("default") == 1) {
                            committed = true;
                            break;
                        }
                    } catch (java.io.IOException | org.json.JSONException ignored) {
                        // AtomicFile may be replacing the base file during this read.
                    }
                }
                Thread.sleep(20);
            }
            assertTrue("Default switch waited for the old alert before committing", committed);
            assertTrue("Switch should still be waiting to stop the alert", switcher.isAlive());
        }
        switcher.join(5000);
        assertFalse(switcher.isAlive());
        assertNull(failure.get());
        assertEquals(1, DualG6.current().defaultProfile);
    }

    @Test
    public void databaseResetCannotReopenOtherProfilesHistory() throws Exception {
        DualG6.write(base, pair.select(1));
        activate(false);
        reading(199, JoH.tsl());
        JoH.fullDatabaseReset();
        assertEquals(199, BgReading.last().calculated_value, 0);
        assertTrue(ActiveAndroid.getDatabase().getPath().endsWith("DualG6.db"));
    }

    @Test
    public void restoringASingleProfileCannotOverwriteAnActiveDualCollectorDatabase() throws Exception {
        reading(133, JoH.tsl());
        assertTrue(com.eveningoutpost.dexdrip.utils.DatabaseUtil.loadSql(base, "missing.sqlite")
                .contains("Disable"));
        com.eveningoutpost.dexdrip.cloud.backup.BackupMetaData metadata =
                new com.eveningoutpost.dexdrip.cloud.backup.BackupMetaData();
        assertFalse(com.eveningoutpost.dexdrip.cloud.backup.Backup.restoreBackFromInputStream(
                new java.io.ByteArrayInputStream(new byte[0]), metadata));
        assertNotNull(metadata.exception);
        assertEquals(133, BgReading.last().calculated_value, 0);
        assertTrue(DualG6.current().enabled);
    }

    @Test
    public void collectorsAndProvidersAreDeclaredPrivateInDifferentAndroidProcesses() throws Exception {
        android.content.pm.PackageManager manager = base.getPackageManager();
        android.content.pm.ServiceInfo service = manager.getServiceInfo(
                new android.content.ComponentName(base, SecondaryG6Service.class), 0);
        android.content.pm.ProviderInfo provider = manager.getProviderInfo(
                new android.content.ComponentName(base, SecondaryProvider.class), 0);
        android.content.pm.ProviderInfo main = manager.getProviderInfo(
                new android.content.ComponentName(base, ProfileProvider.class), 0);
        assertFalse(service.exported);
        assertFalse(provider.exported);
        assertFalse(main.exported);
        assertTrue(service.processName.endsWith(DualG6.PROCESS_SUFFIX));
        assertEquals(service.processName, provider.processName);
        assertNotEquals(main.processName, provider.processName);
        assertNotEquals(main.authority, provider.authority);
        assertEquals(base.getPackageName(), main.authority);
        assertEquals(base.getPackageName() + ".dualg6", provider.authority);
    }

    @Test
    public void secondaryForegroundNotificationIsSilentAndTargetsOnlySensorsDashboard() throws Exception {
        activate(true);
        org.robolectric.android.controller.ServiceController<SecondaryG6Service> controller =
                org.robolectric.Robolectric.buildService(SecondaryG6Service.class).create();
        try {
            android.app.Notification notification = Shadows.shadowOf(controller.get()).getLastForegroundNotification();
            assertNotEquals(com.eveningoutpost.dexdrip.utilitymodels.Notifications.ongoingNotificationId,
                    Shadows.shadowOf(controller.get()).getLastForegroundNotificationId());
            assertNotNull(notification);
            assertEquals(SensorsActivity.class.getName(),
                    Shadows.shadowOf(notification.contentIntent).getSavedIntent().getComponent().getClassName());
            android.app.NotificationChannel channel = base.getSystemService(android.app.NotificationManager.class)
                    .getNotificationChannel(notification.getChannelId());
            assertNotNull(channel);
            assertNull(channel.getSound());
            assertFalse(channel.shouldVibrate());
        } finally {
            controller.destroy();
        }
    }

    @Test
    public void graphLinesBreakAtMissingReadingsSessionBoundariesAndOutOfOrderTimes() {
        long minute = Constants.MINUTE_IN_MS;
        long[] times = {minute, 6 * minute, 26 * minute, 31 * minute, 36 * minute, 35 * minute};
        String[] sessions = {"a", "a", "a", "b", "b", "b"};
        assertEquals(Arrays.asList(Arrays.asList(0, 1), Arrays.asList(2),
                Arrays.asList(3, 4), Arrays.asList(5)), SensorData.segments(times, sessions));
        assertTrue(SensorData.stale(0, minute));
        assertTrue(SensorData.stale(2 * minute, minute));
        assertFalse(SensorData.stale(minute, 11 * minute));
        assertTrue(SensorData.stale(minute, 13 * minute));
    }
}
