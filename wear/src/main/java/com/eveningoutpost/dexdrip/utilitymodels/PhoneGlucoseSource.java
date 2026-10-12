package com.eveningoutpost.dexdrip.utilitymodels;

import android.content.Intent;
import android.content.SharedPreferences;

import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.activeandroid.query.Delete;
import com.activeandroid.query.Select;
import com.eveningoutpost.dexdrip.models.BgReading;
import com.eveningoutpost.dexdrip.models.Calibration;
import com.eveningoutpost.dexdrip.models.CalibrationRequest;
import com.eveningoutpost.dexdrip.models.Sensor;
import com.eveningoutpost.dexdrip.models.TransmitterData;
import com.eveningoutpost.dexdrip.services.BgTileService;
import com.eveningoutpost.dexdrip.services.CustomComplicationProviderService;
import com.eveningoutpost.dexdrip.xdrip;
import com.google.android.gms.wearable.DataMap;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * A default-source change must not let an older watch reading override the new
 * phone source. Preserve treatments and settings; replace only glucose state.
 */
public final class PhoneGlucoseSource {
    public static final String EXTRA_SOURCE_RESET = "dual_g6_source_reset";
    private static final String EPOCH = "dual-g6-phone-epoch";
    private static final String NODE = "dual-g6-phone-node";
    private static final String OLD_EPOCHS = "dual-g6-retired-epochs";
    private static final String OLD_NODES = "dual-g6-retired-nodes";
    private static final String GENERATION = "dual-g6-phone-generation";
    private static final String TRANSMITTER = "dual-g6-phone-transmitter";
    private static final String SOURCE_MODE = "dual-g6-phone-source-mode";
    private static final String RESET_PENDING = "dual-g6-source-reset-pending";

    private PhoneGlucoseSource() { }

    public static synchronized void recoverPendingReset() {
        String mode = PersistentStore.getString(SOURCE_MODE);
        if (!mode.isEmpty()) {
            if (!"enabled".equals(mode) && !"disabled".equals(mode)) {
                throw new IllegalStateException("Invalid watch glucose collector mode");
            }
            boolean enabled = "enabled".equals(mode);
            SharedPreferences.Editor prefs = Pref.getInstance().edit()
                    .putBoolean("dual-g6-phone-source", enabled);
            if (enabled) {
                prefs.putBoolean("enable_wearG5", false).putBoolean("force_wearG5", false);
            }
            if (!prefs.commit()) throw new IllegalStateException("Cannot save watch glucose collector mode");
        }
        completePendingReset();
    }

    public static synchronized boolean accept(DataMap data, boolean glucoseState) {
        return accept(data, glucoseState, null);
    }

    public static synchronized boolean accept(DataMap data, boolean glucoseState, String originNode) {
        if (!glucoseState) return true;
        recoverPendingReset();
        boolean hasRecordedSource = Pref.getBooleanDefaultFalse("dual-g6-phone-source")
                || !PersistentStore.getString(TRANSMITTER).isEmpty();
        if (data == null) return !hasRecordedSource && PersistentStore.getString(EPOCH).isEmpty();
        if (hasRecordedSource
                && !data.getBoolean("dual_g6_source", false)) {
            String incomingEpoch = data.getString("dual_g6_phone_epoch", "");
            if (incomingEpoch.isEmpty() || incomingEpoch.equals(PersistentStore.getString(EPOCH))) {
                return false;
            }
        }
        return acceptSource(data, originNode);
    }

    public static synchronized boolean accept(DataMap data) {
        recoverPendingReset();
        return acceptSource(data, null);
    }

    private static boolean acceptSource(DataMap data, String originNode) {
        if (data == null) return true;
        boolean tagged = data.getBoolean("dual_g6_source", false);
        String previousEpoch = PersistentStore.getString(EPOCH);
        String previousNode = PersistentStore.getString(NODE);
        boolean hasEpoch = data.containsKey("dual_g6_phone_epoch");
        String epoch = data.getString("dual_g6_phone_epoch", "");
        if (hasEpoch && (!validEpoch(epoch) || originNode == null || originNode.isEmpty())) return false;
        boolean newEpoch = hasEpoch && !epoch.equals(previousEpoch);
        boolean newNode = hasEpoch && !originNode.equals(previousNode);
        Set<String> oldEpochs = new HashSet<>(PersistentStore.getStringSet(OLD_EPOCHS));
        Set<String> oldNodes = new HashSet<>(PersistentStore.getStringSet(OLD_NODES));
        if (hasEpoch && (oldEpochs.contains(epoch) || oldNodes.contains(originNode))) return false;
        if (!hasEpoch && !previousEpoch.isEmpty()) return false;
        long generation = data.getLong("dual_g6_generation", -1);
        String transmitter = data.getString("dual_g6_transmitter", "");
        if (tagged && (generation < 0 || !transmitter.matches("[0-9A-HJ-NP-Z]{6}"))) return false;
        boolean rebaseline = newEpoch || newNode;
        if (!tagged && !rebaseline) return true;
        long previous = rebaseline ? 0 : PersistentStore.getLong(GENERATION);
        String source = rebaseline ? "" : PersistentStore.getString(TRANSMITTER);
        if (tagged && (generation < previous
                || generation == previous && !source.isEmpty() && !source.equals(transmitter))) return false;
        boolean reset = rebaseline || tagged && (!source.equals(transmitter)
                || data.getBoolean("dual_g6_unavailable", false));
        SharedPreferences.Editor state = PersistentStore.edit();
        if (rebaseline) {
            if (newEpoch && !previousEpoch.isEmpty()) oldEpochs.add(previousEpoch);
            if (newNode && !previousNode.isEmpty()) oldNodes.add(previousNode);
            state.putString(EPOCH, epoch).putString(NODE, originNode)
                    .putStringSet(OLD_EPOCHS, oldEpochs).putStringSet(OLD_NODES, oldNodes);
        }
        if (tagged) state.putLong(GENERATION, generation).putString(TRANSMITTER, transmitter);
        else if (rebaseline) state.putLong(GENERATION, 0).putString(TRANSMITTER, "");
        state.putString(SOURCE_MODE, tagged && data.getBoolean("dual_g6_enabled", false)
                ? "enabled" : "disabled");
        if (reset) state.putLong("last_send_previous", 0).putBoolean(RESET_PENDING, true);
        if (!state.commit()) throw new IllegalStateException("Cannot save watch glucose source");
        recoverPendingReset();
        return true;
    }

    private static void completePendingReset() {
        if (!PersistentStore.getBoolean(RESET_PENDING)) return;
        AlertPlayer.getPlayer().stopAlert(xdrip.getAppContext(), true, false);
        BgReading.deleteALL();
        if (new Select().from(BgSendQueue.class).count() != 0
                || new Select().from(BgReading.class).count() != 0) {
            throw new IllegalStateException("Cannot clear previous watch glucose history");
        }
        new Delete().from(CalibrationSendQueue.class).execute();
        new Delete().from(Calibration.class).execute();
        new Delete().from(CalibrationRequest.class).execute();
        new Delete().from(TransmitterData.class).execute();
        new Delete().from(SensorSendQueue.class).execute();
        new Delete().from(Sensor.class).execute();
        LocalBroadcastManager.getInstance(xdrip.getAppContext()).sendBroadcast(
                new Intent(Intent.ACTION_SEND).putExtra(EXTRA_SOURCE_RESET, true));
        BgTileService.refresh();
        CustomComplicationProviderService.refresh();
        if (!PersistentStore.edit().putBoolean(RESET_PENDING, false).commit()) {
            throw new IllegalStateException("Cannot complete watch glucose source reset");
        }
    }

    private static boolean validEpoch(String epoch) {
        try {
            return epoch != null && UUID.fromString(epoch).toString().equals(epoch);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
