package com.eveningoutpost.dexdrip.services;

import android.app.IntentService;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import com.eveningoutpost.dexdrip.models.UserError.Log;

import com.eveningoutpost.dexdrip.SnoozeActivity;
import com.eveningoutpost.dexdrip.models.ActiveBgAlert;
import com.eveningoutpost.dexdrip.models.AlertType;
import com.eveningoutpost.dexdrip.utilitymodels.AlertPlayer;

/**
 * An {@link IntentService} subclass for handling asynchronous task requests in
 * a service on a separate handler thread.
 * <p/>
 * TODO: Customize class - update intent actions, extra parameters and static
 * helper methods.
 */
public class SnoozeOnNotificationDismissService extends IntentService {
    private final static String TAG = AlertPlayer.class.getSimpleName();

    public SnoozeOnNotificationDismissService() {
        super("SnoozeOnNotificationDismissService");
    }

    @Override
    protected void onHandleIntent(Intent intent) {
        final String alertType = (intent != null) ? intent.getStringExtra(AlertPlayer.EXTRA_ALERT_TYPE) : "null intent"; // Replace by constant
        Log.e(TAG, "SnoozeOnNotificationDismissService called source = " + alertType);
        if(AlertPlayer.BG_ALERTS.equals(alertType)  ) {
            snoozeBgAlert(intent);
            return;
        }
        if("bg_unclear_readings_alert".equals(alertType) ||
           "bg_missed_alerts".equals(alertType)) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
            boolean enableAlertsReraise = prefs.getBoolean(alertType + "_enable_alerts_reraise", false);
            if(enableAlertsReraise) {
                // Only snooze these alert if it the reraise function is enabled. 
                snoozeOtherAlert(alertType);
            }
            return;
        }
        
        if("bg_predict_alert".equals(alertType) ||
                "persistent_high_alert".equals(alertType)) {
            Log.wtf(TAG, "SnoozeOnNotificationDismissService called for unsupported type!!! source = " + alertType);
            
        }
        
        Log.e(TAG, "SnoozeOnNotificationDismissService called for unknown source = " + alertType);
    }
    
    private void snoozeBgAlert(Intent intent) {
        AlertType activeBgAlert = ActiveBgAlert.alertTypegetOnly();

        int snooze = getDefaultSnooze(activeBgAlert);
        if (intent != null && intent.hasExtra(AlertPlayer.EXTRA_SNOOZE_MINUTES)) {
            snooze = intent.getIntExtra(AlertPlayer.EXTRA_SNOOZE_MINUTES, AlertPlayer.DEFAULT_CUSTOM_NOTIFICATION_SNOOZE_MINUTES);
        }
        if (snooze == AlertPlayer.DEFAULT_ALERT_SNOOZE_MINUTES) {
            snooze = getDefaultSnooze(activeBgAlert);
        }
        snooze = Math.max(AlertPlayer.MIN_CUSTOM_NOTIFICATION_SNOOZE_MINUTES, snooze);

        AlertPlayer.getPlayer().Snooze(getApplicationContext(), snooze);
    }

    private int getDefaultSnooze(AlertType activeBgAlert) {
        if(activeBgAlert != null) {
            if(activeBgAlert.default_snooze != 0) {
                return activeBgAlert.default_snooze;
            } else {
                return SnoozeActivity.getDefaultSnooze(activeBgAlert.above);
            }
        }
        return AlertPlayer.DEFAULT_CUSTOM_NOTIFICATION_SNOOZE_MINUTES;
    }
    
    private void snoozeOtherAlert(String alertType) {//KS TODO not implemented
        /*SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
        long snoozeMinutes = MissedReadingService.getOtherAlertSnoozeMinutes(prefs, alertType);
        Log.i(TAG, "snoozeOtherAlert calling snooze alert alert = " + alertType + " snoozeMinutes = " + snoozeMinutes);
        UserNotification.snoozeAlert(alertType, snoozeMinutes);*/
    }
}
