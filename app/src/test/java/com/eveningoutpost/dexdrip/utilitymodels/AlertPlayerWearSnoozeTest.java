package com.eveningoutpost.dexdrip.utilitymodels;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;

import androidx.core.app.NotificationCompat;

import com.eveningoutpost.dexdrip.R;
import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.models.AlertType;
import com.eveningoutpost.dexdrip.services.SnoozeOnNotificationDismissService;
import com.eveningoutpost.dexdrip.xdrip;

import org.junit.Before;
import org.junit.Test;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

public class AlertPlayerWearSnoozeTest extends RobolectricTestWithConfig {

    @Before
    public void resetContext() {
        xdrip.setContextAlways(RuntimeEnvironment.getApplication());
        Pref.setString("bg_alert_profile", "Silent");
        Pref.setBoolean("show_buttons_in_alerts", true);
        Pref.setBoolean("force_wearG5", false);
    }

    @Test
    public void mirroredLowAndHighAlertsHaveDirectTwoHourActionAndExistingDefault() {
        for (boolean above : new boolean[]{false, true}) {
            AlertType alert = new AlertType();
            alert.uuid = above ? "high-alert" : "low-alert";
            alert.above = above;
            alert.name = "Existing alert";

            AlertPlayer.getPlayer().VibrateNotifyMakeNoise(xdrip.getAppContext(), alert, "100", 5);

            NotificationManager manager = (NotificationManager) xdrip.getAppContext().getSystemService(Context.NOTIFICATION_SERVICE);
            Notification notification = shadowOf(manager).getNotification(Notifications.exportAlertNotificationId);
            assertThat(notification).isNotNull();
            List<NotificationCompat.Action> actions = new NotificationCompat.WearableExtender(notification).getActions();
            assertThat(actions).hasSize(2);
            Intent defaultIntent = shadowOf(actions.get(0).actionIntent).getSavedIntent();
            assertThat(defaultIntent.getStringExtra("alertType")).isEqualTo("bg_alerts");
            assertThat(defaultIntent.getIntExtra("minsSinceStartPlaying", -1)).isEqualTo(5);
            assertThat(defaultIntent.getAction()).isNull();

            assertThat(actions.get(1).title.toString()).isEqualTo(xdrip.gs(R.string.snooze_two_hours));
            Intent twoHourIntent = shadowOf(actions.get(1).actionIntent).getSavedIntent();
            assertThat(twoHourIntent.getComponent().getClassName())
                    .isEqualTo(SnoozeOnNotificationDismissService.class.getName());
            assertThat(twoHourIntent.getAction()).isEqualTo(SnoozeOnNotificationDismissService.ACTION_SNOOZE_TWO_HOURS);
            assertThat(twoHourIntent.getStringExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_UUID))
                    .isEqualTo(alert.uuid);
            assertThat(notification.actions).hasLength(1);
            assertThat(shadowOf(notification.actions[0].actionIntent).getSavedIntent().getAction()).isNull();
        }
    }
}
