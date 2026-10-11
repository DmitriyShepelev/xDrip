package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import com.eveningoutpost.dexdrip.R;
import com.eveningoutpost.dexdrip.models.UserError;
import com.eveningoutpost.dexdrip.services.Ob1G5CollectionService;
import com.eveningoutpost.dexdrip.utilitymodels.NotificationChannels;
import com.eveningoutpost.dexdrip.utilitymodels.PersistentStore;
import com.eveningoutpost.dexdrip.xdrip;

public final class SecondaryG6Service extends Ob1G5CollectionService {
    private static final String CHANNEL = NotificationChannels.SECONDARY_G6_CHANNEL;
    private static volatile SecondaryG6Service running;

    public static void restart() {
        if (!DualG6.isSecondary() || !DualG6.collectorAllowed()) return;
        SecondaryG6Service service = running;
        if (service == null) {
            UserError.Log.e("DualG6", "Second collector is not running; cannot retry its scan");
            return;
        }
        resetSomeInternalState();
        service.background_automata(1000);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
    }

    @Override
    public void onDestroy() {
        running = null;
        super.onDestroy();
    }

    public static Notification notification(Context context, String message) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    context.getString(R.string.dual_g6_title), NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }
        Intent intent = new Intent(context, SensorsActivity.class);
        PendingIntent pending = PendingIntent.getActivity(context, 8812, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_action_communication_invert_colors_on)
                .setContentTitle(context.getString(R.string.dual_g6_secondary_notification, DualG6.transmitterId()))
                .setContentText(message).setContentIntent(pending).setOngoing(true).setSilent(true).build();
    }

    public static void notice(String message) {
        if (!DualG6.collectorAllowed()) return;
        PersistentStore.setString("dual-g6-notice", message);
        Context context = xdrip.getAppContext();
        ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE))
                .notify(DualG6.SECONDARY_NOTIFICATION, notification(context, message));
    }

    @Override
    protected void startInForeground() {
        startForeground(DualG6.SECONDARY_NOTIFICATION, notification(this, getString(R.string.dual_g6_collecting)));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!DualG6.isSecondary() || !DualG6.enabledAtStartup() || !DualG6.collectorAllowed()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return super.onStartCommand(intent, flags, startId);
    }
}
