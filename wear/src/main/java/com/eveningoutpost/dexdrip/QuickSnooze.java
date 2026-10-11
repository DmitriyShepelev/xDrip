package com.eveningoutpost.dexdrip;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

// jamorham

// Open the existing alert's snooze picker from the launcher or a bound button.

public class QuickSnooze extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startActivity(new Intent(this, SnoozeActivity.class));
        finish();
    }

}
