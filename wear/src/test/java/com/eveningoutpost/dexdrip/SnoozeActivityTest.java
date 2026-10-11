package com.eveningoutpost.dexdrip;

import android.content.Intent;
import android.view.View;

import com.eveningoutpost.dexdrip.models.ActiveBgAlert;
import com.eveningoutpost.dexdrip.models.AlertType;

import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

public class SnoozeActivityTest extends RobolectricTestWithConfig {

    @Before
    public void resetAlerts() {
        ReflectionHelpers.setStaticField(xdrip.class, "context", RuntimeEnvironment.getApplication());
        AlertType.remove_all();
    }

    @Test
    public void launcherOpensPickerWithoutSnoozingTheAlert() {
        seedAlert(false);

        try (ActivityController<QuickSnooze> controller = Robolectric.buildActivity(QuickSnooze.class).create()) {
            Intent opened = shadowOf(controller.get()).getNextStartedActivity();

            assertThat(opened.getComponent().getClassName()).isEqualTo(SnoozeActivity.class.getName());
            assertThat(ActiveBgAlert.getOnly().is_snoozed).isFalse();
        }
    }

    @Test
    public void bothLowAndHighAlertsStartWithTwoHours() {
        for (boolean above : new boolean[]{false, true}) {
            seedAlert(above);
            try (ActivityController<SnoozeActivity> controller = Robolectric.buildActivity(SnoozeActivity.class).create()) {
                SnoozeActivity activity = controller.get();

                assertThat(SnoozeActivity.getTimeFromSnoozeValue(activity.snoozeValue.getValue())).isEqualTo(120);
                assertThat(activity.buttonSnooze.getVisibility()).isEqualTo(View.VISIBLE);
            }
        }
    }

    @Test
    public void selectedDurationSnoozesExistingAlertAndIsSentToPhone() {
        seedAlert(false);

        try (ActivityController<SnoozeActivity> controller = Robolectric.buildActivity(SnoozeActivity.class).create()) {
            SnoozeActivity activity = controller.get();
            activity.snoozeValue.setValue(SnoozeActivity.getSnoozeLocatoin(90));
            activity.onWindowFocusChanged(true);
            long before = System.currentTimeMillis();

            activity.buttonSnooze.performClick();

            ActiveBgAlert alert = ActiveBgAlert.getOnly();
            assertThat(alert.alert_uuid).isEqualTo("test-alert");
            assertThat(alert.is_snoozed).isTrue();
            assertThat(alert.next_alert_at).isAtLeast(before + 90 * 60000L);
            assertThat(alert.next_alert_at).isAtMost(System.currentTimeMillis() + 90 * 60000L);
            assertThat(AlertType.get_alert("test-alert").default_snooze).isEqualTo(15);
            assertSnoozePayload(90);
        }
    }

    @Test
    public void defaultButtonKeepsConfiguredSnoozeForLowAndHighAlerts() {
        for (boolean above : new boolean[]{false, true}) {
            seedAlert(above);
            try (ActivityController<SnoozeActivity> controller = Robolectric.buildActivity(SnoozeActivity.class).create()) {
                long before = System.currentTimeMillis();

                controller.get().findViewById(R.id.button_snooze_default).performClick();

                assertThat(ActiveBgAlert.getOnly().next_alert_at).isAtLeast(before + 15 * 60000L);
                assertThat(ActiveBgAlert.getOnly().next_alert_at).isAtMost(System.currentTimeMillis() + 15 * 60000L);
                assertSnoozePayload(15);
            }
        }
    }

    @Test
    public void twoHourButtonIsIndependentOfPickerAndExistingDefault() {
        seedAlert(false);
        try (ActivityController<SnoozeActivity> controller = Robolectric.buildActivity(SnoozeActivity.class).create()) {
            controller.get().snoozeValue.setValue(SnoozeActivity.getSnoozeLocatoin(90));
            long before = System.currentTimeMillis();

            controller.get().findViewById(R.id.button_snooze_two_hours).performClick();

            assertThat(ActiveBgAlert.getOnly().next_alert_at).isAtLeast(before + 120 * 60000L);
            assertThat(ActiveBgAlert.getOnly().next_alert_at).isAtMost(System.currentTimeMillis() + 120 * 60000L);
            assertThat(AlertType.get_alert("test-alert").default_snooze).isEqualTo(15);
            assertSnoozePayload(120);
        }
    }

    @Test
    public void phoneOnlyDefaultButtonRequestsPhoneDefault() {
        try (ActivityController<SnoozeActivity> controller = Robolectric.buildActivity(SnoozeActivity.class).create()) {
            controller.get().findViewById(R.id.button_snooze_default).performClick();

            assertThat(ActiveBgAlert.getOnly()).isNull();
            assertSnoozePayload(-1);
        }
    }

    @Test
    public void phoneOnlyAlertUsesPickerWithoutCreatingAWatchAlert() {
        try (ActivityController<SnoozeActivity> controller = Robolectric.buildActivity(SnoozeActivity.class).create()) {
            SnoozeActivity activity = controller.get();
            assertThat(activity.sendRemoteSnooze.getVisibility()).isEqualTo(View.VISIBLE);
            assertThat(activity.snoozeValue.getVisibility()).isEqualTo(View.VISIBLE);
            assertThat(SnoozeActivity.getTimeFromSnoozeValue(activity.snoozeValue.getValue())).isEqualTo(120);
            activity.snoozeValue.setValue(SnoozeActivity.getSnoozeLocatoin(180));

            activity.sendRemoteSnooze.performClick();

            assertThat(ActiveBgAlert.getOnly()).isNull();
            assertSnoozePayload(180);
        }
    }

    private static void seedAlert(boolean above) {
        AlertType.remove_all();
        AlertType.add_alert("test-alert", "Existing alert", above, above ? 180 : 70,
                true, 5, "", 0, 0, false, 15, false, true);
        ActiveBgAlert.Create("test-alert", false, System.currentTimeMillis());
    }

    private static void assertSnoozePayload(int minutes) {
        Intent sent = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertThat(sent).isNotNull();
        assertThat(sent.getComponent().getClassName()).isEqualTo(ListenerService.class.getName());
        assertThat(sent.getStringExtra(ListenerService.WEARABLE_FIELD_SENDPATH))
                .isEqualTo(ListenerService.WEARABLE_SNOOZE_ALERT);
        assertThat(new String(sent.getByteArrayExtra(ListenerService.WEARABLE_FIELD_PAYLOAD),
                StandardCharsets.UTF_8)).isEqualTo(Integer.toString(minutes));
    }
}
