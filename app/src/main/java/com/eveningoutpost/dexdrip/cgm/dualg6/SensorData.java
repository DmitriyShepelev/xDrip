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
import com.eveningoutpost.dexdrip.services.G5BaseService;
import com.eveningoutpost.dexdrip.services.Ob1G5CollectionService;
import com.eveningoutpost.dexdrip.utilitymodels.Constants;
import com.eveningoutpost.dexdrip.utilitymodels.PersistentStore;

import java.util.ArrayList;
import java.util.List;

public final class SensorData {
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
            if ("start".equals(operation)) {
                String code = request.getString("code", "");
                if (!G6CalibrationParameters.checkCode(code)) throw new IllegalArgumentException("Invalid G6 sensor code");
                if (Sensor.isActive() || Ob1G5CollectionService.isG5SensorStarted()
                        || !Ob1G5StateMachine.getFirstQueueItemName().isEmpty()) {
                    throw new IllegalStateException("A sensor is active or a command is pending; stop it first");
                }
                String transmitter = DualG6.transmitterId();
                if (!DexSyncKeeper.isReady(transmitter) || DexTimeKeeper.getDexTime(transmitter, now) < 0) {
                    throw new IllegalStateException("Connect to this transmitter before starting its sensor");
                }
                G6CalibrationParameters.setCurrentSensorCode(code);
                Sensor.create(now);
                Ob1G5StateMachine.startSensor(now);
            } else if ("stop".equals(operation)) {
                if (!Sensor.isActive() || DexTimeKeeper.getDexTime(DualG6.transmitterId(), now) < 0) {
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
        result.putString("result", "Queued for this transmitter's next connection");
        return result;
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
