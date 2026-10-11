package com.eveningoutpost.dexdrip.utilitymodels;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;

import androidx.core.app.NotificationCompat;

import com.eveningoutpost.dexdrip.R;
import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.models.AlertType;
import com.eveningoutpost.dexdrip.models.ActiveBgAlert;
import com.eveningoutpost.dexdrip.services.SnoozeOnNotificationDismissService;
import com.eveningoutpost.dexdrip.xdrip;

import org.junit.Before;
import org.junit.After;
import org.junit.Test;
import org.robolectric.RuntimeEnvironment;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

public class AlertPlayerWearSnoozeTest extends RobolectricTestWithConfig {

    @Before
    public void resetContext() {
        xdrip.setContextAlways(RuntimeEnvironment.getApplication());
        Pref.setString("bg_alert_profile", "Silent");
        Pref.setBoolean("show_buttons_in_alerts", true);
        Pref.setBoolean("force_wearG5", false);
        AlertType.remove_all();
    }

    @After
    public void clearAlerts() {
        AlertType.remove_all();
    }

    @Test
    public void mirroredLowAndHighAlertsHaveDirectTwoHourActionAndExistingDefault() {
        for (boolean above : new boolean[]{false, true}) {
            AlertType alert = new AlertType();
            alert.uuid = above ? "high-alert" : "low-alert";
            alert.above = above;
            alert.name = "Existing alert";
            ActiveBgAlert.Create(alert.uuid, false, System.currentTimeMillis());
            long startedAt = ActiveBgAlert.getOnly().alert_started_at;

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
            assertThat(twoHourIntent.getLongExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_STARTED_AT, -1))
                    .isEqualTo(startedAt);
            assertThat(twoHourIntent.getData().getLastPathSegment()).isEqualTo(Long.toString(startedAt));
            assertThat(notification.actions).hasLength(1);
            assertThat(shadowOf(notification.actions[0].actionIntent).getSavedIntent().getAction()).isNull();
        }
    }

    @Test
    public void newOccurrenceGetsDistinctPendingIntentWithoutUpdatingOldAction() {
        AlertType alert = new AlertType();
        alert.uuid = "same-rule";
        alert.name = "Existing alert";
        ActiveBgAlert.Create(alert.uuid, false, System.currentTimeMillis());
        long startedAt = ActiveBgAlert.getOnly().alert_started_at;
        AlertPlayer.getPlayer().VibrateNotifyMakeNoise(xdrip.getAppContext(), alert, "100", 5);
        NotificationManager manager = (NotificationManager) xdrip.getAppContext().getSystemService(Context.NOTIFICATION_SERVICE);
        Notification first = shadowOf(manager).getNotification(Notifications.exportAlertNotificationId);
        NotificationCompat.Action firstAction = new NotificationCompat.WearableExtender(first).getActions().get(1);

        ActiveBgAlert.Create(alert.uuid, false, System.currentTimeMillis());
        ActiveBgAlert replacement = ActiveBgAlert.getOnly();
        replacement.alert_started_at = startedAt + Constants.MINUTE_IN_MS;
        replacement.save();
        AlertPlayer.getPlayer().VibrateNotifyMakeNoise(xdrip.getAppContext(), alert, "100", 0);
        Notification second = shadowOf(manager).getNotification(Notifications.exportAlertNotificationId);
        NotificationCompat.Action secondAction = new NotificationCompat.WearableExtender(second).getActions().get(1);

        assertThat(secondAction.actionIntent).isNotEqualTo(firstAction.actionIntent);
        assertThat(shadowOf(firstAction.actionIntent).getSavedIntent()
                .getLongExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_STARTED_AT, -1)).isEqualTo(startedAt);
        assertThat(shadowOf(secondAction.actionIntent).getSavedIntent()
                .getLongExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_STARTED_AT, -1))
                .isEqualTo(replacement.alert_started_at);
    }

    @Test
    public void replacementBeforeAcquiringPlayerLockIsNotSnoozed() throws Exception {
        ActiveBgAlert.Create("same-rule", false, System.currentTimeMillis());
        long startedAt = ActiveBgAlert.getOnly().alert_started_at;
        AlertPlayer player = AlertPlayer.getPlayer();
        CountDownLatch attempting = new CountDownLatch(1);
        FutureTask<Boolean> request = new FutureTask<>(() -> {
            attempting.countDown();
            return player.snoozeIfMatchingAlert(xdrip.getAppContext(), "same-rule", startedAt, 120);
        });
        Thread requester = new Thread(request);
        try {
            synchronized (player) {
                requester.start();
                assertThat(attempting.await(5, TimeUnit.SECONDS)).isTrue();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (requester.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.sleep(1);
                }
                assertThat(requester.getState()).isEqualTo(Thread.State.BLOCKED);
                ActiveBgAlert.Create("same-rule", false, System.currentTimeMillis());
                ActiveBgAlert replacement = ActiveBgAlert.getOnly();
                replacement.alert_started_at = startedAt + Constants.MINUTE_IN_MS;
                replacement.save();
            }

            assertThat(request.get(5, TimeUnit.SECONDS)).isFalse();
            assertThat(ActiveBgAlert.getOnly().is_snoozed).isFalse();
        } finally {
            requester.join(5000);
        }
    }
}
