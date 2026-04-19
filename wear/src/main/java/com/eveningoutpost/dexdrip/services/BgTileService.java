package com.eveningoutpost.dexdrip.services;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.wear.tiles.ColorBuilders;
import androidx.wear.tiles.DimensionBuilders;
import androidx.wear.tiles.LayoutElementBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.ResourceBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;
import androidx.wear.tiles.TimelineBuilders;

import com.activeandroid.ActiveAndroid;
import com.eveningoutpost.dexdrip.Home;
import com.eveningoutpost.dexdrip.models.BgReading;
import com.eveningoutpost.dexdrip.models.JoH;
import com.eveningoutpost.dexdrip.utilitymodels.Constants;
import com.eveningoutpost.dexdrip.utilitymodels.Inevitable;
import com.eveningoutpost.dexdrip.utilitymodels.Pref;
import com.eveningoutpost.dexdrip.xdrip;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import static com.eveningoutpost.dexdrip.utilitymodels.BgGraphBuilder.unitizedDeltaString;

/**
 * WearOS Tile showing current blood glucose reading with trend arrow, delta, and time ago.
 * Data access pattern mirrors CustomComplicationProviderService for reliability.
 */
public class BgTileService extends TileService {

    private static final String TAG = "BgTileService";
    private static final String TILE_RESOURCES_VERSION = "1";
    private static final long STALE_MS = Constants.MINUTE_IN_MS * 15;
    private static final long FRESH_MS = Constants.MINUTE_IN_MS * 5;

    private static final int COLOR_HIGH = 0xFFFFBB33;
    private static final int COLOR_LOW = 0xFFC30909;
    private static final int COLOR_NORMAL = 0xFFFFFFFF;
    private static final int COLOR_STALE = 0xFF999999;
    private static final int COLOR_LABEL = 0xFFAAAAAA;

    @NonNull
    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(
            @NonNull RequestBuilders.TileRequest requestParams) {

        // Read BG using same pattern as CustomComplicationProviderService
        BgReading bgReading = BgReading.last(true);
        if ((bgReading == null) || (JoH.msSince(bgReading.timestamp) >= FRESH_MS)) {
            try {
                ActiveAndroid.clearCache();
            } catch (Exception e) {
                Log.d(TAG, "Couldn't clear cache: " + e);
            }
            bgReading = BgReading.last(true);
        }

        LayoutElementBuilders.LayoutElement layout;
        if (bgReading == null) {
            layout = buildNoDataLayout();
        } else {
            boolean isStale = JoH.msSince(bgReading.timestamp) >= STALE_MS;
            layout = buildBgLayout(bgReading, isStale);
        }

        TimelineBuilders.TimelineEntry entry = new TimelineBuilders.TimelineEntry.Builder()
                .setLayout(new LayoutElementBuilders.Layout.Builder()
                        .setRoot(layout)
                        .build())
                .build();

        TileBuilders.Tile tile = new TileBuilders.Tile.Builder()
                .setResourcesVersion(TILE_RESOURCES_VERSION)
                .setFreshnessIntervalMillis(60000)
                .setTimeline(new TimelineBuilders.Timeline.Builder()
                        .addTimelineEntry(entry)
                        .build())
                .build();

        return Futures.immediateFuture(tile);
    }

    @NonNull
    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onResourcesRequest(
            @NonNull RequestBuilders.ResourcesRequest requestParams) {
        return Futures.immediateFuture(
                new ResourceBuilders.Resources.Builder()
                        .setVersion(TILE_RESOURCES_VERSION)
                        .build());
    }

    private LayoutElementBuilders.LayoutElement buildBgLayout(BgReading bgReading, boolean isStale) {
        String bgText;
        String deltaText;
        String agoText;

        if (!isStale) {
            bgText = bgReading.displayValue(this) + " " + bgReading.displaySlopeArrow();
            deltaText = getDeltaText(bgReading);
        } else {
            bgText = bgReading.displayValue(this);
            deltaText = "old";
        }
        agoText = niceTimeSinceBgReading(bgReading);

        int bgColor;
        if (isStale) {
            bgColor = COLOR_STALE;
        } else {
            final boolean doMgdl = Pref.getString("units", "mgdl").equals("mgdl");
            double highMark = doMgdl ? 170 : 9.4;
            double lowMark = doMgdl ? 70 : 3.9;
            double value = doMgdl ? bgReading.calculated_value : bgReading.calculated_value * Constants.MGDL_TO_MMOLL;
            if (value >= highMark) {
                bgColor = COLOR_HIGH;
            } else if (value <= lowMark) {
                bgColor = COLOR_LOW;
            } else {
                bgColor = COLOR_NORMAL;
            }
        }

        LayoutElementBuilders.Text bgElement = new LayoutElementBuilders.Text.Builder()
                .setText(bgText)
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(36))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                        .setColor(ColorBuilders.argb(bgColor))
                        .build())
                .build();

        LayoutElementBuilders.Text deltaElement = new LayoutElementBuilders.Text.Builder()
                .setText(deltaText != null && !deltaText.isEmpty() ? deltaText : "--")
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(18))
                        .setColor(ColorBuilders.argb(COLOR_NORMAL))
                        .build())
                .build();

        LayoutElementBuilders.Text agoElement = new LayoutElementBuilders.Text.Builder()
                .setText(agoText != null && !agoText.isEmpty() ? agoText : "")
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(14))
                        .setColor(ColorBuilders.argb(isStale ? COLOR_LOW : COLOR_LABEL))
                        .build())
                .build();

        LayoutElementBuilders.Spacer spacer = new LayoutElementBuilders.Spacer.Builder()
                .setHeight(DimensionBuilders.dp(6))
                .build();

        LayoutElementBuilders.Column column = new LayoutElementBuilders.Column.Builder()
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(bgElement)
                .addContent(spacer)
                .addContent(deltaElement)
                .addContent(spacer)
                .addContent(agoElement)
                .build();

        return new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHeight(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(column)
                .build();
    }

    private LayoutElementBuilders.LayoutElement buildNoDataLayout() {
        LayoutElementBuilders.Text noData = new LayoutElementBuilders.Text.Builder()
                .setText("No BG data")
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(20))
                        .setColor(ColorBuilders.argb(COLOR_STALE))
                        .build())
                .build();

        return new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHeight(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(noData)
                .build();
    }

    private static String niceTimeSinceBgReading(BgReading bgReading) {
        return bgReading != null
                ? JoH.niceTimeSince(bgReading.timestamp).replaceAll(" ", "").replaceAll("(^[0-9]+[a-zA-Z])[a-zA-Z]*$", "$1")
                : "";
    }

    private static String getDeltaText(BgReading bgReading) {
        try {
            final boolean doMgdl = Pref.getString("units", "mgdl").equals("mgdl");
            return bgReading != null ? unitizedDeltaString(false, false, Home.get_follower(), doMgdl) : "";
        } catch (Exception e) {
            Log.d(TAG, "Error getting delta: " + e);
            return "";
        }
    }

    public static void refresh() {
        Inevitable.task("refresh-bg-tile", 500, new Runnable() {
            @Override
            public void run() {
                if (JoH.ratelimit("bg-tile-refresh", 5)) {
                    Log.d(TAG, "BG Tile refresh() executing");
                    try {
                        TileService.getUpdater(xdrip.getAppContext())
                                .requestUpdate(BgTileService.class);
                    } catch (Exception e) {
                        Log.d(TAG, "Could not request tile update: " + e);
                    }
                }
            }
        });
    }
}
