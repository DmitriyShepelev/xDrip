package com.eveningoutpost.dexdrip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import android.app.Application;
import android.content.Context;
import android.content.Intent;

import androidx.test.InstrumentationRegistry;
import androidx.test.runner.AndroidJUnit4;

import com.eveningoutpost.dexdrip.utils.bt.ConnectReceiver;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class CollectorStartupTest {
    @Test
    public void applicationBaseIsTheAndroidContextUsedToStartReceivers() {
        Application app = (Application) InstrumentationRegistry.getTargetContext().getApplicationContext();
        assertEquals("android.app.ContextImpl", app.getBaseContext().getClass().getName());
        assertSame(xdrip.getAppContext().getSharedPreferences(
                        "persist_internal_store", Context.MODE_PRIVATE),
                app.getSharedPreferences("persist_internal_store", Context.MODE_PRIVATE));
        app.sendBroadcast(new Intent("com.eveningoutpost.dexdrip.TEST_COLLECTOR_STARTUP")
                .setClass(app, ConnectReceiver.class));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }
}
