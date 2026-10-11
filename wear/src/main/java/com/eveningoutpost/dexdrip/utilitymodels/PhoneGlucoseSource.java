package com.eveningoutpost.dexdrip.utilitymodels;

import android.content.Intent;
import android.content.SharedPreferences;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.activeandroid.query.Delete;
import com.eveningoutpost.dexdrip.models.BgReading;
import com.eveningoutpost.dexdrip.models.Calibration;
import com.eveningoutpost.dexdrip.models.Sensor;
import com.eveningoutpost.dexdrip.models.TransmitterData;
import com.eveningoutpost.dexdrip.services.BgTileService;
import com.eveningoutpost.dexdrip.services.CustomComplicationProviderService;
import com.eveningoutpost.dexdrip.xdrip;
import com.google.android.gms.wearable.DataMap;

import java.util.UUID;

/**
 * A default-source change must not let an older watch reading override the new
 * phone source. Preserve treatments and settings; replace only glucose state.
 */
public final class PhoneGlucoseSource {
    public static final String EXTRA_SOURCE_RESET = "dual_g6_source_reset";
    private static final String EPOCH = "dual-g6-phone-epoch";
    private static final String EPOCH_CREATED = "dual-g6-phone-epoch-created";
    private static final String GENERATION = "dual-g6-phone-generation";
    private static final String TRANSMITTER = "dual-g6-phone-transmitter";

    private PhoneGlucoseSource() { }

    public static synchronized boolean accept(DataMap data, boolean glucoseState) {
        if (!glucoseState) return true;
        if (data == null) return !Pref.getBooleanDefaultFalse("dual-g6-phone-source");
        if (Pref.getBooleanDefaultFalse("dual-g6-phone-source")
                && !data.getBoolean("dual_g6_source", false)) {
            String incomingEpoch = data.getString("dual_g6_phone_epoch", "");
            if (incomingEpoch.isEmpty() || incomingEpoch.equals(PersistentStore.getString(EPOCH))) {
                return false;
            }
        }
        return accept(data);
    }

    public static synchronized boolean accept(DataMap data) {
        if (data == null) return true;
        boolean tagged = data.getBoolean("dual_g6_source", false);
        String previousEpoch = PersistentStore.getString(EPOCH);
        boolean hasEpoch = data.containsKey("dual_g6_phone_epoch");
        String epoch = data.getString("dual_g6_phone_epoch", "");
        long created = data.getLong("dual_g6_phone_epoch_created", -1);
        if (hasEpoch && (!validEpoch(epoch) || created <= 0)) return false;
        boolean newEpoch = hasEpoch && !epoch.equals(previousEpoch);
        if (newEpoch && created <= PersistentStore.getLong(EPOCH_CREATED)) return false;
        if (!hasEpoch && !previousEpoch.isEmpty()) return false;
        long generation = data.getLong("dual_g6_generation", -1);
        String transmitter = data.getString("dual_g6_transmitter", "");
        if (tagged && (generation < 0 || !transmitter.matches("[0-9A-HJ-NP-Z]{6}"))) return false;
        if (!tagged && !newEpoch) return true;
        long previous = newEpoch ? 0 : PersistentStore.getLong(GENERATION);
        String source = newEpoch ? "" : PersistentStore.getString(TRANSMITTER);
        if (tagged && (generation < previous
                || generation == previous && !source.isEmpty() && !source.equals(transmitter))) return false;
        boolean reset = newEpoch || tagged && (!source.equals(transmitter)
                || data.getBoolean("dual_g6_unavailable", false));
        if (reset) {
            AlertPlayer.getPlayer().stopAlert(xdrip.getAppContext(), true, false);
            BgReading.deleteALL();
            new Delete().from(CalibrationSendQueue.class).execute();
            new Delete().from(Calibration.class).execute();
            new Delete().from(TransmitterData.class).execute();
            new Delete().from(SensorSendQueue.class).execute();
            new Delete().from(Sensor.class).execute();
        }
        SharedPreferences.Editor state = PersistentStore.edit();
        if (newEpoch) state.putString(EPOCH, epoch).putLong(EPOCH_CREATED, created);
        if (tagged) state.putLong(GENERATION, generation).putString(TRANSMITTER, transmitter);
        else if (newEpoch) state.putLong(GENERATION, 0).putString(TRANSMITTER, "");
        if (reset) state.putLong("last_send_previous", 0);
        if (!state.commit()) throw new IllegalStateException("Cannot save watch glucose source");
        Pref.setBoolean("dual-g6-phone-source", tagged && data.getBoolean("dual_g6_enabled", false));
        if (tagged && data.getBoolean("dual_g6_enabled", false)) {
            Pref.setBoolean("enable_wearG5", false);
            Pref.setBoolean("force_wearG5", false);
        }
        if (reset) {
            LocalBroadcastManager.getInstance(xdrip.getAppContext()).sendBroadcast(
                    new Intent(Intent.ACTION_SEND).putExtra(EXTRA_SOURCE_RESET, true));
            BgTileService.refresh();
            CustomComplicationProviderService.refresh();
        }
        return true;
    }

    private static boolean validEpoch(String epoch) {
        try {
            return epoch != null && UUID.fromString(epoch).toString().equals(epoch);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
