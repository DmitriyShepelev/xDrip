package com.eveningoutpost.dexdrip;

import android.content.Intent;

import com.eveningoutpost.dexdrip.utilitymodels.PhoneGlucoseSource;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WatchSourceResetTest extends RobolectricTestWithConfig {
    @Test
    public void everyWatchFaceDropsOldGlucoseAndGraphOnSourceChange() {
        Intent reset = new Intent(Intent.ACTION_SEND)
                .putExtra(PhoneGlucoseSource.EXTRA_SOURCE_RESET, true);
        BgWatchData oldReading = new BgWatchData(111, 180, 70, System.currentTimeMillis());

        Home standard = new Home();
        standard.bgDataList.add(oldReading);
        standard.calDataList.add(oldReading);
        standard.treatsDataList.add(oldReading);
        standard.datetime = oldReading.timestamp;
        standard.new MessageReceiver().onReceive(null, reset);
        assertTrue(standard.bgDataList.isEmpty());
        assertTrue(standard.calDataList.isEmpty());
        assertEquals(1, standard.treatsDataList.size());
        assertEquals(0, standard.datetime, 0);

        BIGChart bigChart = new BIGChart();
        bigChart.bgDataList.add(oldReading);
        bigChart.calDataList.add(oldReading);
        bigChart.treatsDataList.add(oldReading);
        bigChart.datetime = oldReading.timestamp;
        bigChart.new MessageReceiver().onReceive(null, reset);
        assertTrue(bigChart.bgDataList.isEmpty());
        assertTrue(bigChart.calDataList.isEmpty());
        assertEquals(1, bigChart.treatsDataList.size());
        assertEquals(0, bigChart.datetime, 0);

        CircleWatchface circle = new CircleWatchface();
        circle.bgDataList.add(oldReading);
        circle.setSgvString("111");
        circle.new MessageReceiver().onReceive(null, reset);
        assertTrue(circle.bgDataList.isEmpty());
        assertEquals("--", circle.getSgvString());
    }
}
