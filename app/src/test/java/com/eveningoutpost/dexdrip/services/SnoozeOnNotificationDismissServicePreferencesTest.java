package com.eveningoutpost.dexdrip.services;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;

import androidx.preference.PreferenceManager;

import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;
import com.eveningoutpost.dexdrip.R;
import com.eveningoutpost.dexdrip.models.JoH;
import com.eveningoutpost.dexdrip.models.ActiveBgAlert;
import com.eveningoutpost.dexdrip.models.AlertType;
import com.eveningoutpost.dexdrip.models.UserNotification;
import com.eveningoutpost.dexdrip.utilitymodels.Constants;
import com.eveningoutpost.dexdrip.xdrip;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowToast;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

/**
 * Behavioural tests for the re-raise preference {@link SnoozeOnNotificationDismissService} reads
 * when the user swipes away a missed-reading alert.
 * <p>
 * With re-raise switched on, swiping the alert away snoozes it; with it off, the alert is left alone
 * so it can fire again. The snooze is visible as the alert's stored time moving into the future.
 *
 * @author Asbjørn Aarrestad - 2026.09
 */
public class SnoozeOnNotificationDismissServicePreferencesTest extends RobolectricTestWithConfig {

    private static final String MISSED = "bg_missed_alerts";
    private static final String RERAISE_KEY = MISSED + "_enable_alerts_reraise";

    // ===== Setup =====================================================================================================

    @Before
    @Override
    public void setUp() {
        super.setUp();
        xdrip.setContextAlways(RuntimeEnvironment.application); // force re-bind to current Robolectric app
        prefs().edit().clear().commit();                        // the preference file leaks between test methods
        deleteAllMissedAlerts();                                // the ActiveAndroid DB leaks between tests
        AlertType.remove_all();
    }

    @After
    public void tearDown() {
        deleteAllMissedAlerts();
        AlertType.remove_all();
    }

    // ===== Re-raise on snoozes =======================================================================================

    /** With re-raise on, swiping away a missed-reading alert snoozes it into the future. */
    @Test
    public void reraiseOn_snoozesTheAlert() {
        // :: Setup
        prefs().edit().putBoolean(RERAISE_KEY, true).commit();
        final long raised = seedAlert();

        // :: Act
        dismiss(raised);

        // :: Verify
        assertThat(UserNotification.GetNotificationByType(MISSED).timestamp).isGreaterThan((double) JoH.tsl());
    }

    // ===== Re-raise off leaves it alone ==============================================================================

    /** With re-raise off, the alert keeps its original time so it can fire again. */
    @Test
    public void reraiseOff_leavesTheAlert() {
        // :: Setup
        prefs().edit().putBoolean(RERAISE_KEY, false).commit();
        final long raised = seedAlert();

        // :: Act
        dismiss(raised);

        // :: Verify
        assertThat(UserNotification.GetNotificationByType(MISSED).timestamp).isEqualTo((double) raised);
    }

    /**
     * A swipe within two seconds of the alert is ignored even with re-raise on. A regression pin,
     * not swap evidence: this gate does not read the preference. The raise time is a minute in the
     * future so a slow first class load can never push it past the two-second limit.
     */
    @Test
    public void reraiseOn_tooSoon_leavesTheAlert() {
        // :: Setup
        prefs().edit().putBoolean(RERAISE_KEY, true).commit();
        final long raised = JoH.tsl() + Constants.MINUTE_IN_MS;
        UserNotification.create("missed", MISSED, raised);

        // :: Act
        dismiss(raised);

        // :: Verify
        assertThat(UserNotification.GetNotificationByType(MISSED).timestamp).isEqualTo((double) raised);
    }

    @Test
    public void directWatchActionImmediatelySnoozesExistingLowAndHighAlertForTwoHours() {
        for (boolean above : new boolean[]{false, true}) {
            seedGlucoseAlert(above);
            long before = System.currentTimeMillis();

            handle(new Intent().setAction(SnoozeOnNotificationDismissService.ACTION_SNOOZE_TWO_HOURS)
                    .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_UUID, "glucose-alert")
                    .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_STARTED_AT, ActiveBgAlert.getOnly().alert_started_at.longValue())
                    .putExtra("raisedTimeStamp", System.currentTimeMillis() + Constants.MINUTE_IN_MS));

            ActiveBgAlert alert = ActiveBgAlert.getOnly();
            assertThat(alert.alert_uuid).isEqualTo("glucose-alert");
            assertThat(alert.is_snoozed).isTrue();
            assertThat(alert.next_alert_at).isAtLeast(before + 120 * 60000L);
            assertThat(alert.next_alert_at).isAtMost(System.currentTimeMillis() + 120 * 60000L);
            assertThat(AlertType.get_alert("glucose-alert").default_snooze).isEqualTo(15);
        }
    }

    @Test
    public void oldNotificationCannotSnoozeDifferentActiveAlert() {
        seedGlucoseAlert(false);

        handle(new Intent().setAction(SnoozeOnNotificationDismissService.ACTION_SNOOZE_TWO_HOURS)
                .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_UUID, "old-alert")
                .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_STARTED_AT, ActiveBgAlert.getOnly().alert_started_at.longValue()));

        assertThat(ActiveBgAlert.getOnly().is_snoozed).isFalse();
        shadowOf(Looper.getMainLooper()).idle();
        assertThat(ShadowToast.getTextOfLatestToast())
                .isEqualTo(xdrip.gs(R.string.snooze_notification_no_longer_matches));
    }

    @Test
    public void previousOccurrenceOfSameRuleCannotSnoozeNewOccurrence() {
        seedGlucoseAlert(false);
        long previousStartedAt = ActiveBgAlert.getOnly().alert_started_at;
        ActiveBgAlert.Create("glucose-alert", false, System.currentTimeMillis());
        ActiveBgAlert replacement = ActiveBgAlert.getOnly();
        replacement.alert_started_at = previousStartedAt + Constants.MINUTE_IN_MS;
        replacement.save();

        handle(new Intent().setAction(SnoozeOnNotificationDismissService.ACTION_SNOOZE_TWO_HOURS)
                .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_UUID, "glucose-alert")
                .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_STARTED_AT, previousStartedAt));

        assertThat(ActiveBgAlert.getOnly().is_snoozed).isFalse();
        assertThat(ActiveBgAlert.getOnly().alert_started_at).isEqualTo(replacement.alert_started_at);
    }

    @Test
    public void missingOccurrenceIdentityCannotSnoozeActiveAlert() {
        seedGlucoseAlert(false);

        handle(new Intent().setAction(SnoozeOnNotificationDismissService.ACTION_SNOOZE_TWO_HOURS)
                .putExtra(SnoozeOnNotificationDismissService.EXTRA_ALERT_UUID, "glucose-alert"));

        assertThat(ActiveBgAlert.getOnly().is_snoozed).isFalse();
    }

    @Test
    public void originalGlucoseSnoozeKeepsConfiguredDuration() {
        seedGlucoseAlert(false);
        long before = System.currentTimeMillis();

        handle(new Intent().putExtra("alertType", "bg_alerts")
                .putExtra("raisedTimeStamp", JoH.tsl() - Constants.MINUTE_IN_MS));

        ActiveBgAlert alert = ActiveBgAlert.getOnly();
        assertThat(alert.next_alert_at).isAtLeast(before + 15 * 60000L);
        assertThat(alert.next_alert_at).isAtMost(System.currentTimeMillis() + 15 * 60000L);
    }

    private static void seedGlucoseAlert(boolean above) {
        AlertType.remove_all();
        AlertType.add_alert("glucose-alert", "Existing alert", above, above ? 180 : 70,
                true, 5, "", 0, 0, false, false, 15, false, true);
        ActiveBgAlert.Create("glucose-alert", false, System.currentTimeMillis());
    }

    private static void handle(Intent intent) {
        SnoozeOnNotificationDismissService service =
                Robolectric.buildService(SnoozeOnNotificationDismissService.class).create().get();
        service.onHandleIntent(intent);
    }

    // ===== Helpers ===================================================================================================

    private static SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(xdrip.getAppContext());
    }

    /** {@code DeleteNotificationByType} removes only the newest row, so loop until none is left. */
    private static void deleteAllMissedAlerts() {
        while (UserNotification.GetNotificationByType(MISSED) != null) {
            UserNotification.DeleteNotificationByType(MISSED);
        }
    }

    /** Stores a missed-reading alert raised ten minutes ago and returns its time. */
    private static long seedAlert() {
        final long raised = JoH.tsl() - 10 * Constants.MINUTE_IN_MS;
        UserNotification.create("missed", MISSED, raised);
        return raised;
    }

    private static void dismiss(long raised) {
        final SnoozeOnNotificationDismissService service =
                Robolectric.buildService(SnoozeOnNotificationDismissService.class).create().get();
        service.onHandleIntent(new Intent()
                .putExtra("alertType", MISSED)
                .putExtra("raisedTimeStamp", raised));
    }
}
