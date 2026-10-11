package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.activeandroid.Configuration;

public class ProfileProvider extends com.activeandroid.content.ContentProvider {
    @Override
    protected Configuration getConfiguration() {
        return new Configuration.Builder(getContext()).setDatabaseName(DualG6.databaseName()).create();
    }

    @Override
    protected String getAuthority() {
        return getContext().getPackageName();
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != Process.myUid()) throw new SecurityException("Private sensor provider");
        return super.call(method, arg, extras);
    }
}
