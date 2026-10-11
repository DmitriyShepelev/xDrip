package com.eveningoutpost.dexdrip.services;

import android.content.Intent;

import androidx.core.app.NotificationCompat;

import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.models.ActiveBgAlert;
import com.eveningoutpost.dexdrip.models.AlertType;
import com.eveningoutpost.dexdrip.utilitymodels.AlertPlayer;
import com.eveningoutpost.dexdrip.utilitymodels.Pref;
import com.eveningoutpost.dexdrip.xdrip;

import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

public class SnoozeOnNotificationDismissServiceTest extends RobolectricTestWithConfig {

    @Before
    public void resetAlerts() {
        ReflectionHelpers.setStaticField(xdrip.class, "context", RuntimeEnvironment.getApplication());
        Pref.setBoolean(AlertPlayer.CUSTOM_NOTIFICATION_SNOOZE_ENABLED, false);
        AlertType.remove_all();
        AlertType.add_alert("test-alert", "Existing alert", false, 70,
                true, 5, "", 0, 0, false, 15, false, true);
        ActiveBgAlert.Create("test-alert", false, System.currentTimeMillis());
    }

    @Test
    public void defaultNotificationSnoozeKeepsConfiguredDuration() {
        snooze(AlertPlayer.DEFAULT_ALERT_SNOOZE_MINUTES, 15);
        assertThat(AlertType.get_alert("test-alert").default_snooze).isEqualTo(15);
    }

    @Test
    public void customNotificationDurationOverridesTwoHours() {
        snooze(45, 45);
    }

    @Test
    public void unsetAlertDefaultKeepsExistingLowAndHighFallbacks() {
        AlertType alert = AlertType.get_alert("test-alert");
        alert.default_snooze = 0;
        alert.save();
        snooze(AlertPlayer.DEFAULT_ALERT_SNOOZE_MINUTES, 30);

        alert.above = true;
        alert.save();
        snooze(AlertPlayer.DEFAULT_ALERT_SNOOZE_MINUTES, 120);
    }

    @Test
    public void notificationsOfferDefaultAndTwoHoursWithoutCustomSetting() {
        NotificationCompat.Builder builder = notificationActions();
        assertThat(builder.mActions).hasSize(2);
        assertThat(shadowOf(builder.mActions.get(0).actionIntent).getSavedIntent()
                .getIntExtra(AlertPlayer.EXTRA_SNOOZE_MINUTES, 0)).isEqualTo(-1);
        assertThat(shadowOf(builder.mActions.get(1).actionIntent).getSavedIntent()
                .getIntExtra(AlertPlayer.EXTRA_SNOOZE_MINUTES, 0)).isEqualTo(120);
    }

    @Test
    public void configuredCustomActionRemainsAlongsideDefaultAndTwoHours() {
        Pref.setBoolean(AlertPlayer.CUSTOM_NOTIFICATION_SNOOZE_ENABLED, true);
        Pref.setString(AlertPlayer.CUSTOM_NOTIFICATION_SNOOZE_MINUTES, "45");
        NotificationCompat.Builder builder = notificationActions();
        assertThat(builder.mActions).hasSize(3);
        assertThat(shadowOf(builder.mActions.get(2).actionIntent).getSavedIntent()
                .getIntExtra(AlertPlayer.EXTRA_SNOOZE_MINUTES, 0)).isEqualTo(45);
    }

    private static NotificationCompat.Builder notificationActions() {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(RuntimeEnvironment.getApplication(), "test");
        ReflectionHelpers.callInstanceMethod(AlertPlayer.getPlayer(), "addCustomSnoozeAction",
                ReflectionHelpers.ClassParameter.from(android.content.Context.class, RuntimeEnvironment.getApplication()),
                ReflectionHelpers.ClassParameter.from(NotificationCompat.Builder.class, builder));
        return builder;
    }

    private static void snooze(int requested, int expected) {
        SnoozeOnNotificationDismissService service =
                Robolectric.buildService(SnoozeOnNotificationDismissService.class).create().get();
        long before = System.currentTimeMillis();

        service.onHandleIntent(new Intent()
                .putExtra(AlertPlayer.EXTRA_ALERT_TYPE, AlertPlayer.BG_ALERTS)
                .putExtra(AlertPlayer.EXTRA_SNOOZE_MINUTES, requested));

        ActiveBgAlert alert = ActiveBgAlert.getOnly();
        assertThat(alert.alert_uuid).isEqualTo("test-alert");
        assertThat(alert.is_snoozed).isTrue();
        assertThat(alert.next_alert_at).isAtLeast(before + expected * 60000L);
        assertThat(alert.next_alert_at).isAtMost(System.currentTimeMillis() + expected * 60000L);
    }
}
