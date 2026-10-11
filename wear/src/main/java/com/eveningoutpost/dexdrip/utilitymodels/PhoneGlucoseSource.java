package com.eveningoutpost.dexdrip.utilitymodels;

import android.content.Intent;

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

/**
 * A default-source change must not let an older watch reading override the new
 * phone source. Preserve treatments and settings; replace only glucose state.
 */
public final class PhoneGlucoseSource {
    public static final String EXTRA_SOURCE_RESET = "dual_g6_source_reset";

    private PhoneGlucoseSource() { }

    public static synchronized boolean accept(DataMap data, boolean glucoseState) {
        if (!glucoseState) return true;
        if (Pref.getBooleanDefaultFalse("dual-g6-phone-source")
                && (data == null || !data.getBoolean("dual_g6_source", false))) {
            return false;
        }
        return accept(data);
    }

    public static synchronized boolean accept(DataMap data) {
        if (data == null || !data.getBoolean("dual_g6_source", false)) return true;
        long generation = data.getLong("dual_g6_generation", -1);
        String transmitter = data.getString("dual_g6_transmitter", "");
        if (generation < 0 || !transmitter.matches("[0-9A-HJ-NP-Z]{6}")) return false;
        long previous = PersistentStore.getLong("dual-g6-phone-generation");
        String source = PersistentStore.getString("dual-g6-phone-transmitter");
        if (generation < previous || generation == previous && !source.isEmpty() && !source.equals(transmitter)) return false;
        boolean reset = !source.equals(transmitter) || data.getBoolean("dual_g6_unavailable", false);
        if (reset) {
            AlertPlayer.getPlayer().stopAlert(xdrip.getAppContext(), true, false);
            BgReading.deleteALL();
            new Delete().from(CalibrationSendQueue.class).execute();
            new Delete().from(Calibration.class).execute();
            new Delete().from(TransmitterData.class).execute();
            new Delete().from(SensorSendQueue.class).execute();
            new Delete().from(Sensor.class).execute();
            PersistentStore.setLong("last_send_previous", 0);
        }
        PersistentStore.setLong("dual-g6-phone-generation", generation);
        PersistentStore.setString("dual-g6-phone-transmitter", transmitter);
        Pref.setBoolean("dual-g6-phone-source", data.getBoolean("dual_g6_enabled", false));
        if (data.getBoolean("dual_g6_enabled", false)) {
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
}
