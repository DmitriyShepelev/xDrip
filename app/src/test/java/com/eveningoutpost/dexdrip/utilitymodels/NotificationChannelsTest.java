package com.eveningoutpost.dexdrip.utilitymodels;

import static com.google.common.truth.Truth.assertWithMessage;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

import androidx.core.app.NotificationCompat;

import com.eveningoutpost.dexdrip.RobolectricTestWithConfig;

import org.junit.Test;
import org.robolectric.RuntimeEnvironment;

import lombok.val;

public class NotificationChannelsTest extends RobolectricTestWithConfig {
    private static final long[] pattern = {123, 456, 789};

    @Test
    public void getNotificationFromInsideBuilderTest() {
        val builder = new NotificationCompat.Builder(RuntimeEnvironment.getApplication().getApplicationContext(), (String)null);
        builder.setVibrate(pattern);
        val mNotification = NotificationChannels.getNotificationFromInsideBuilder(builder);
        assertWithMessage("got builder by reflection 1").that(mNotification).isNotNull();
        assertWithMessage("got builder by reflection 2").that(mNotification.getClass()).isEqualTo(Notification.class);
        assertWithMessage("got builder by reflection 3").that(mNotification.vibrate).isEqualTo(pattern);
    }

    // ===== channel name map =============================================================================================

    /**
     * Each of the channels this branch still defines resolves to a display name rather than falling
     * back to its raw channel id. The list is short because this branch collapses the channel set to
     * four; on master the same test covers eleven.
     */
    @Test
    public void mappedChannelsResolveToDisplayNames() {
        // :: Setup
        val mappedChannels = new String[]{
                NotificationChannels.BG_ALERT_CHANNEL,
                NotificationChannels.OTHER_ALERTS_CHANNEL,
                NotificationChannels.GENERAL_CHANNEL,
                NotificationChannels.ONGOING_CHANNEL,
        };

        // :: Act & Verify
        for (val channel : mappedChannels) {
            val name = NotificationChannels.getString(channel);
            assertWithMessage("channel " + channel + " has a display name").that(name).isNotEmpty();
            assertWithMessage("channel " + channel + " is not displayed as its raw id")
                    .that(name).isNotEqualTo(channel);
        }
    }

    /**
     * The Parakeet status channel is gone, and its display name is one of the strings this change
     * removes. An id that is not in the map falls back to the raw id, so nothing looks up a string
     * resource that no longer exists.
     */
    @Test
    public void theParakeetStatusChannelIsNoLongerMapped() {
        // :: Setup
        val removedChannel = "parakeetStatusChannel";

        // :: Act
        val name = NotificationChannels.getString(removedChannel);

        // :: Verify
        assertWithMessage("removed channel falls back to its raw id")
                .that(name).isEqualTo(removedChannel);
    }

    @Test
    public void startupCleanupKeepsChannelsUsedByForegroundCollectors() {
        NotificationManager manager = (NotificationManager) RuntimeEnvironment.getApplication()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(
                NotificationChannels.WATCH_UPDATER_CHANNEL, "Watch Sync", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(
                NotificationChannels.SECONDARY_G6_CHANNEL, "Second G6", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(
                "obsolete-channel", "Obsolete", NotificationManager.IMPORTANCE_LOW));

        NotificationChannels.setupAllChannels();

        assertWithMessage("active watch foreground channel retained").that(
                manager.getNotificationChannel(NotificationChannels.WATCH_UPDATER_CHANNEL)).isNotNull();
        assertWithMessage("active second collector foreground channel retained").that(
                manager.getNotificationChannel(NotificationChannels.SECONDARY_G6_CHANNEL)).isNotNull();
        assertWithMessage("unused legacy channel removed").that(
                manager.getNotificationChannel("obsolete-channel")).isNull();
    }
}
