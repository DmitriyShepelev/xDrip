package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.os.Bundle;

import com.eveningoutpost.dexdrip.g5model.BatteryInfoRxMessage;
import com.eveningoutpost.dexdrip.g5model.CalibrationState;
import com.eveningoutpost.dexdrip.g5model.DexSyncKeeper;
import com.eveningoutpost.dexdrip.g5model.DexTimeKeeper;
import com.eveningoutpost.dexdrip.g5model.FirmwareCapability;
import com.eveningoutpost.dexdrip.g5model.G6CalibrationParameters;
import com.eveningoutpost.dexdrip.g5model.Ob1G5StateMachine;
import com.eveningoutpost.dexdrip.models.BgReading;
import com.eveningoutpost.dexdrip.models.JoH;
import com.eveningoutpost.dexdrip.models.Sensor;
import com.eveningoutpost.dexdrip.models.UserError;
import com.eveningoutpost.dexdrip.services.G5BaseService;
import com.eveningoutpost.dexdrip.services.Ob1G5CollectionService;
import com.eveningoutpost.dexdrip.utilitymodels.Constants;
import com.eveningoutpost.dexdrip.utilitymodels.PersistentStore;

import java.util.ArrayList;
import java.util.List;

public final class SensorData {
    private static final String TAG = "DualG6";

    private SensorData() { }

    public static Bundle snapshot() {
        Bundle result = new Bundle();
        long now = JoH.tsl();
        List<BgReading> readings = BgReading.latestForGraphAscNewest(600, now - Constants.DAY_IN_MS, now);
        long[] timestamps = new long[readings.size()];
        double[] glucose = new double[readings.size()];
        String[] sessions = new String[readings.size()];
        for (int i = 0; i < readings.size(); i++) {
            BgReading reading = readings.get(i);
            timestamps[i] = reading.timestamp;
            glucose[i] = reading.calculated_value;
            sessions[i] = reading.sensor_uuid;
        }
        result.putLongArray("timestamps", timestamps);
        result.putDoubleArray("glucose", glucose);
        result.putStringArray("sessions", sessions);
        Sensor sensor = Sensor.currentSensor();
        result.putBoolean("active", sensor != null);
        result.putLong("sessionStarted", sensor == null ? 0 : sensor.started_at);
        String transmitter = DualG6.transmitterId();
        result.putString("transmitterId", transmitter);
        result.putString("sensorCode", G6CalibrationParameters.getCurrentSensorCode());
        String pending = PendingStarts.code(DualG6.storage(), transmitter);
        if (pending != null) result.putString("pendingCode", pending);
        result.putLong("lastConnected", Ob1G5CollectionService.static_last_connected);
        result.putBoolean("sensorStarted", Ob1G5CollectionService.isG5SensorStarted());
        result.putInt("transmitterDays", DexTimeKeeper.getTransmitterAgeInDays(transmitter));
        result.putInt("transmitterDayLimit", FirmwareCapability.isTransmitterModified(transmitter)
                ? 180 : DexTimeKeeper.MAX_AGE_DAYS);
        long batteryTime = PersistentStore.getLong(G5BaseService.G5_BATTERY_FROM_MARKER + transmitter);
        BatteryInfoRxMessage battery = Ob1G5StateMachine.getBatteryDetails(transmitter);
        if (batteryTime > 0 && battery != null && battery.voltagea > 0 && battery.voltageb > 0) {
            result.putInt("batteryA", battery.voltagea);
            result.putInt("batteryB", battery.voltageb);
            result.putLong("batteryTime", batteryTime);
        }
        BgReading latest = BgReading.last();
        result.putLong("latestTime", latest == null ? 0 : latest.timestamp);
        result.putDouble("latestGlucose", latest == null ? 0 : latest.calculated_value);
        CalibrationState lastState = Ob1G5CollectionService.lastKnownSensorState();
        result.putString("state", lastState == null ? "Waiting for transmitter" : lastState.getText());
        result.putString("notice", PersistentStore.getString("dual-g6-notice"));
        result.putString("queue", Ob1G5StateMachine.getFirstQueueItemName());
        result.putStringArray("pendingCommands", Ob1G5StateMachine.getQueueItemNames());
        return result;
    }

    public static synchronized Bundle command(String operation, Bundle request) {
        String[] status = {"queued"};
        DualG6.withValidatedRequest(request, () -> {
            if (!DualG6.nativeSettings(com.eveningoutpost.dexdrip.utilitymodels.Pref.getInstance())) {
                throw new IllegalStateException("Restore native G6 phone collection settings before sending a command");
            }
            if (!PersistentStore.commit()) {
                throw new IllegalStateException("Cannot save G6 sensor command state");
            }
            Ob1G5StateMachine.restoreQueue();
            Ob1G5StateMachine.getQueueItemNames();
            long now = JoH.tsl();
            String transmitter = DualG6.transmitterId();
            if ("start".equals(operation)) {
                String code = request.getString("code", "");
                if (!G6CalibrationParameters.checkCode(code)) throw new IllegalArgumentException("Invalid G6 sensor code");
                if (Sensor.isActive() || Ob1G5CollectionService.isG5SensorStarted()
                        || !Ob1G5StateMachine.getFirstQueueItemName().isEmpty()) {
                    throw new IllegalStateException("A sensor is active or a command is pending; stop it first");
                }
                if (!transmitterReady(transmitter, now)) {
                    PendingStarts.set(DualG6.storage(), transmitter, code);
                    status[0] = "pending";
                    return;
                }
                PendingStarts.set(DualG6.storage(), transmitter, null);
                G6CalibrationParameters.setCurrentSensorCode(code);
                Sensor.create(now);
                Ob1G5StateMachine.startSensor(now);
            } else if ("stop".equals(operation)) {
                boolean cancelled = PendingStarts.set(DualG6.storage(), transmitter, null);
                if (cancelled && !Sensor.isActive()) {
                    status[0] = "cancelled";
                    return;
                }
                if (!Sensor.isActive() || DexTimeKeeper.getDexTime(transmitter, now) < 0) {
                    throw new IllegalStateException("No active sensor with a connected transmitter to stop");
                }
                if (Ob1G5StateMachine.pendingStop()) {
                    throw new IllegalStateException("A stop command is already pending");
                }
                Ob1G5StateMachine.stopSensor();
                Sensor.stopSensor();
            } else if ("calibrate".equals(operation)) {
                int glucose = request.getInt("glucose", -1);
                long timestamp = request.getLong("timestamp", 0);
                if (glucose < 40 || glucose > 400 || timestamp > now || now - timestamp > Constants.HOUR_IN_MS) {
                    throw new IllegalArgumentException("Use a current fingerstick between 40 and 400 mg/dL");
                }
                if (!Sensor.isActive() || !Ob1G5CollectionService.isG5SensorStarted()) {
                    throw new IllegalStateException("Wait for an active sensor before calibrating");
                }
                if (DexTimeKeeper.getDexTime(DualG6.transmitterId(), timestamp) < 0) {
                    throw new IllegalStateException("Connect to this transmitter before calibrating");
                }
                Ob1G5StateMachine.addCalibration(glucose, timestamp);
                PersistentStore.setLong("last-calibration-pipe-timestamp", now);
            } else {
                throw new IllegalArgumentException("Unknown sensor command");
            }
        });
        Bundle result = new Bundle();
        result.putString("status", status[0]);
        result.putString("result", "pending".equals(status[0])
                ? "Saved; starts automatically after this transmitter's first connection"
                : "cancelled".equals(status[0]) ? "Pending start cancelled"
                : "Queued for this transmitter's next connection");
        return result;
    }

    static boolean transmitterReady(String transmitter, long now) {
        return DexSyncKeeper.isReady(transmitter) && DexTimeKeeper.getDexTime(transmitter, now) >= 0;
    }

    /**
     * Called by this process's collector after a glucose packet established sync and transmitter
     * time. Starts a session saved before the transmitter's first connection, exactly like a
     * manual start. A session the transmitter already reports (e.g. started elsewhere) discards it.
     */
    public static synchronized void applyPendingStart(CalibrationState transmitterState) {
        if (!DualG6.enabledAtStartup() || transmitterState == null || transmitterState == CalibrationState.Unknown) return;
        if (!DualG6.collectorAllowed() || !DualG6.nativeIngressAllowed()) return;
        android.content.Context context = DualG6.storage();
        String transmitter = DualG6.transmitterId();
        try {
            if (PendingStarts.code(context, transmitter) == null) return;
            DualG6.withValidatedRequest(DualG6.request(context, DualG6.current(), DualG6.profile()), () -> {
                PendingStarts.retain(context, DualG6.current());
                String code = PendingStarts.code(context, transmitter);
                if (code == null || !DualG6.nativeSettings(com.eveningoutpost.dexdrip.utilitymodels.Pref.getInstance())
                        || !DualG6.acceptsTransmitterId(Ob1G5CollectionService.getTransmitterID())) {
                    return;
                }
                if (transmitterState.sensorStarted() || Sensor.isActive()) {
                    UserError.Log.uel(TAG, "Dropping pending start for " + transmitter + ": a session already exists");
                    PendingStarts.set(context, transmitter, null);
                    return;
                }
                long now = JoH.tsl();
                if (!transmitterReady(transmitter, now) || !PersistentStore.commit()) return;
                Ob1G5StateMachine.restoreQueue();
                Ob1G5StateMachine.getQueueItemNames();
                if (Ob1G5CollectionService.isG5SensorStarted()) return;
                // Routine queries (time, raw, battery) are queued on every connection; only session commands block.
                if (Ob1G5StateMachine.pendingStart() || Ob1G5StateMachine.pendingStop()
                        || Ob1G5StateMachine.pendingCalibration()) return;
                PendingStarts.set(context, transmitter, null);
                UserError.Log.uel(TAG, "Starting pending sensor session for " + transmitter);
                G6CalibrationParameters.setCurrentSensorCode(code);
                Sensor.create(now);
                Ob1G5StateMachine.startSensor(now);
            });
        } catch (IllegalArgumentException | IllegalStateException e) {
            UserError.Log.e(TAG, "Pending sensor start not applied: " + e.getMessage());
        }
    }

    public static boolean stale(long timestamp, long now) {
        return timestamp <= 0 || timestamp > now || now - timestamp > Constants.MINUTE_IN_MS * 11;
    }

    public static List<List<Integer>> segments(long[] timestamps, String[] sessions) {
        List<List<Integer>> result = new ArrayList<>();
        List<Integer> segment = null;
        for (int i = 0; i < timestamps.length; i++) {
            if (i == 0 || timestamps[i] <= timestamps[i - 1]
                    || timestamps[i] - timestamps[i - 1] > Constants.MINUTE_IN_MS * 11
                    || !java.util.Objects.equals(sessions[i], sessions[i - 1])) {
                segment = new ArrayList<>();
                result.add(segment);
            }
            segment.add(i);
        }
        return result;
    }
}
