package com.eveningoutpost.dexdrip.services;

import android.content.Intent;

import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.models.ActiveBgAlert;
import com.eveningoutpost.dexdrip.models.AlertType;
import com.eveningoutpost.dexdrip.utilitymodels.AlertPlayer;
import com.eveningoutpost.dexdrip.xdrip;

import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;

import static com.google.common.truth.Truth.assertThat;

public class SnoozeOnNotificationDismissServiceTest extends RobolectricTestWithConfig {

    @Before
    public void resetAlerts() {
        ReflectionHelpers.setStaticField(xdrip.class, "context", RuntimeEnvironment.getApplication());
        AlertType.remove_all();
        AlertType.add_alert("test-alert", "Existing alert", false, 70,
                true, 5, "", 0, 0, false, 15, false, true);
        ActiveBgAlert.Create("test-alert", false, System.currentTimeMillis());
    }

    @Test
    public void defaultNotificationSnoozeUsesTwoHoursWithoutChangingTheAlert() {
        snooze(AlertPlayer.DEFAULT_ALERT_SNOOZE_MINUTES, 120);
        assertThat(AlertType.get_alert("test-alert").default_snooze).isEqualTo(15);
    }

    @Test
    public void customNotificationDurationOverridesTwoHours() {
        snooze(45, 45);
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
