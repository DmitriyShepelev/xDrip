package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

public final class SecondaryProvider extends ProfileProvider {
    @Override
    protected String getAuthority() {
        return getContext().getPackageName() + ".dualg6";
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != Process.myUid()) throw new SecurityException("Private sensor provider");
        if ("pid".equals(method)) {
            Bundle result = new Bundle();
            result.putInt("pid", Process.myPid());
            return result;
        }
        DualG6.validateRequest(extras);
        if ("snapshot".equals(method)) return SensorData.snapshot();
        if ("command".equals(method)) return SensorData.command(arg, extras);
        throw new IllegalArgumentException("Unknown sensor operation");
    }
}
