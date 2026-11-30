package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.eveningoutpost.dexdrip.BaseAppCompatActivity;
import com.eveningoutpost.dexdrip.R;
import com.eveningoutpost.dexdrip.models.JoH;
import com.eveningoutpost.dexdrip.utilitymodels.Constants;
import com.eveningoutpost.dexdrip.utilitymodels.Pref;
import com.eveningoutpost.dexdrip.utilitymodels.Unitized;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import lecho.lib.hellocharts.model.Axis;
import lecho.lib.hellocharts.model.Line;
import lecho.lib.hellocharts.model.LineChartData;
import lecho.lib.hellocharts.model.PointValue;
import lecho.lib.hellocharts.view.LineChartView;

public final class SensorsActivity extends BaseAppCompatActivity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final TextView[] readings = new TextView[2];
    private final TextView[] details = new TextView[2];
    private final LineChartView[] charts = new LineChartView[2];
    private final Bundle[] snapshots = new Bundle[2];
    private DualG6.State state;
    private boolean visible;
    private boolean loading;
    private boolean updatingSwitch;
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (!visible) return;
            load();
            handler.postDelayed(this, 10000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        state = DualG6.current();
        setTitle(R.string.dual_g6_title);
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        scroll.addView(layout);
        setContentView(scroll);
        TextView explanation = new TextView(this);
        explanation.setText(R.string.dual_g6_explanation);
        layout.addView(explanation);
        Switch enabled = new Switch(this);
        enabled.setText(R.string.dual_g6_enable);
        enabled.setChecked(state.enabled);
        layout.addView(enabled);
        enabled.setOnCheckedChangeListener((button, checked) -> {
            if (updatingSwitch) return;
            updatingSwitch = true;
            enabled.setChecked(state.enabled);
            updatingSwitch = false;
            if (checked) configure();
            else confirmRestart(new DualG6.State(false, state.first, state.second,
                    state.defaultProfile, state.generation + 1));
        });
        if (!state.enabled) {
            TextView disabled = new TextView(this);
            disabled.setText(R.string.dual_g6_disabled);
            layout.addView(disabled);
            if (!state.first.isEmpty() && !DualG6.nativeCollectionSettings(Pref.getInstance())) {
                TextView warning = new TextView(this);
                warning.setText(R.string.dual_g6_disabled_pair_warning);
                warning.setTextColor(0xffef5350);
                layout.addView(warning);
            }
            return;
        }
        if (!DualG6.nativeSettings(Pref.getInstance())) {
            TextView warning = new TextView(this);
            warning.setText(R.string.dual_g6_settings_invalid);
            warning.setTextColor(0xffef5350);
            layout.addView(warning);
        }
        RadioGroup defaults = new RadioGroup(this);
        for (int profile = 0; profile < 2; profile++) {
            RadioButton button = new RadioButton(this);
            button.setId(88120 + profile);
            button.setText(getString(R.string.dual_g6_default_option, state.transmitter(profile)));
            defaults.addView(button);
        }
        defaults.check(88120 + state.defaultProfile);
        layout.addView(defaults);
        defaults.setOnCheckedChangeListener((group, id) -> {
            if (id == 88120 + state.defaultProfile) return;
            int profile = id - 88120;
            group.check(88120 + state.defaultProfile);
            confirmRestart(state.select(profile));
        });
        LinearLayout summaries = new LinearLayout(this);
        for (int profile = 0; profile < 2; profile++) {
            details[profile] = new TextView(this);
            details[profile].setText(R.string.dual_g6_loading);
            details[profile].setPadding(0, padding / 2, profile == 0 ? padding / 2 : 0, padding / 2);
            summaries.addView(details[profile], new LinearLayout.LayoutParams(0, -2, 1));
        }
        layout.addView(summaries);
        for (int profile = 0; profile < 2; profile++) {
            final int selected = profile;
            TextView title = new TextView(this);
            title.setText(getString(R.string.dual_g6_sensor_title, state.transmitter(profile),
                    getString(profile == state.defaultProfile ? R.string.dual_g6_default : R.string.dual_g6_history_only)));
            title.setTextSize(20);
            layout.addView(title);
            readings[profile] = new TextView(this);
            readings[profile].setText(R.string.dual_g6_loading);
            layout.addView(readings[profile]);
            charts[profile] = new LineChartView(this);
            layout.addView(charts[profile], new LinearLayout.LayoutParams(-1, padding * 16));
            Button start = new Button(this);
            start.setText(R.string.dual_g6_start);
            start.setOnClickListener(view -> input(selected, "start"));
            layout.addView(start);
            Button stop = new Button(this);
            stop.setText(R.string.dual_g6_stop);
            stop.setOnClickListener(view -> new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.dual_g6_stop_sensor, state.transmitter(selected)))
                    .setMessage(R.string.dual_g6_stop_warning)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> send(selected, "stop", null)).show());
            layout.addView(stop);
            Button calibrate = new Button(this);
            calibrate.setText(R.string.dual_g6_calibrate);
            calibrate.setOnClickListener(view -> input(selected, "calibrate"));
            layout.addView(calibrate);
            Button replace = new Button(this);
            replace.setText(R.string.dual_g6_replace);
            replace.setOnClickListener(view -> replace(selected));
            layout.addView(replace);
        }
    }

    private void replace(int profile) {
        if (!replaceable(snapshots[profile])) {
            new AlertDialog.Builder(this).setTitle(getString(R.string.dual_g6_replace_title, state.transmitter(profile)))
                    .setMessage(R.string.dual_g6_replace_blocked)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        EditText id = new EditText(this);
        id.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        id.setSingleLine();
        id.setHint(R.string.dual_g6_replace_id_hint);
        EditText code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setSingleLine();
        code.setHint(R.string.dual_g6_replace_code_hint);
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.addView(id);
        fields.addView(code);
        new AlertDialog.Builder(this).setTitle(getString(R.string.dual_g6_replace_title, state.transmitter(profile)))
                .setView(fields).setMessage(R.string.dual_g6_replace_help)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        DualG6.State next = state.replace(profile, id.getText().toString());
                        String pending = PendingStarts.validCode(code.getText().toString());
                        confirmRestart(next, profile, () -> replacePendingStart(this,
                                state.transmitter(profile), next.transmitter(profile), pending));
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        error(e);
                    }
                }).show();
    }

    /** A replaced transmitter's pending start is stale; the new one gets the entered code, if any. */
    static void replacePendingStart(android.content.Context context, String old, String next, String code) {
        PendingStarts.set(context, old, null);
        PendingStarts.set(context, next, code);
    }

    static boolean replaceable(Bundle data) {
        if (data == null) return false;
        String[] commands = data.getStringArray("pendingCommands");
        return !data.getBoolean("active") && !data.getBoolean("sensorStarted")
                && (commands == null || commands.length == 0);
    }

    private void configure() {
        EditText id = new EditText(this);
        id.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        id.setSingleLine();
        if (!state.second.isEmpty()) id.setText(state.transmitter(1 - state.defaultProfile));
        new AlertDialog.Builder(this).setTitle(R.string.dual_g6_second_id).setView(id)
                .setMessage(R.string.dual_g6_pairing_warning)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> recreate())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        confirmRestart(DualG6.enable(id.getText().toString()));
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        error(e);
                    }
                }).show();
    }

    private void confirmRestart(DualG6.State next) {
        confirmRestart(next, -1, null);
    }

    private void confirmRestart(DualG6.State next, int replacedProfile, Runnable beforeCommit) {
        new AlertDialog.Builder(this).setTitle(R.string.dual_g6_confirm_default)
                .setMessage(R.string.dual_g6_restart_warning)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> recreate())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        // The displayed snapshot may predate a command queued since; recheck live state.
                        if (replacedProfile >= 0 && !replaceable(liveSnapshot(replacedProfile))) {
                            throw new IllegalStateException(getString(R.string.dual_g6_replace_blocked));
                        }
                        DualG6.restart(this, next, beforeCommit);
                    } catch (IllegalStateException | IllegalArgumentException | SecurityException e) {
                        error(e);
                    }
                }).show();
    }

    private Bundle liveSnapshot(int profile) {
        Bundle data = profile == state.defaultProfile ? SensorData.snapshot()
                : getContentResolver().call(DualG6.secondaryUri(this), "snapshot", null,
                DualG6.request(this, state, profile));
        return data != null && state.transmitter(profile).equals(data.getString("transmitterId")) ? data : null;
    }

    private void input(int profile, String operation) {
        EditText value = new EditText(this);
        value.setSingleLine();
        value.setInputType(InputType.TYPE_CLASS_NUMBER | ("calibrate".equals(operation)
                ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        int title = "start".equals(operation) ? R.string.dual_g6_code : R.string.dual_g6_fingerstick;
        new AlertDialog.Builder(this).setTitle(getString(title, state.transmitter(profile)))
                .setView(value).setMessage("start".equals(operation) ? R.string.dual_g6_code_help : R.string.dual_g6_calibration_help)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> send(profile, operation, value.getText().toString())).show();
    }

    private void send(int profile, String operation, String value) {
        Bundle request = DualG6.request(this, state, profile);
        if ("start".equals(operation)) request.putString("code", value);
        if ("calibrate".equals(operation)) {
            try {
                request.putInt("glucose", calibrationMgdl(value, "mmol".equals(Pref.getString("units", "mgdl"))));
                request.putLong("timestamp", JoH.tsl());
            } catch (NumberFormatException e) {
                error(new IllegalArgumentException(getString(R.string.dual_g6_calibration_help)));
                return;
            }
        }
        worker.execute(() -> {
            try {
                Bundle result = profile == state.defaultProfile ? SensorData.command(operation, request)
                        : getContentResolver().call(DualG6.secondaryUri(this), "command", operation, request);
                if (result == null) throw new IllegalStateException(getString(R.string.dual_g6_unavailable));
                String status = result.getString("status", "queued");
                handler.post(() -> {
                    if (!visible) return;
                    new AlertDialog.Builder(this).setMessage("pending".equals(status) ? R.string.dual_g6_start_pending
                                    : "cancelled".equals(status) ? R.string.dual_g6_pending_cancelled : R.string.dual_g6_queued)
                            .setPositiveButton(android.R.string.ok, null).show();
                    load();
                });
            } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
                handler.post(() -> error(e));
            }
        });
    }

    static int calibrationMgdl(String value, boolean mmol) {
        double entered = JoH.tolerantParseDouble(value);
        double mgdl = entered * (mmol ? Constants.MMOLL_TO_MGDL : 1);
        if (!Double.isFinite(mgdl)) throw new NumberFormatException();
        long rounded = Math.round(mgdl);
        if (rounded < 40 || rounded > 400) throw new NumberFormatException();
        return (int) rounded;
    }

    private void load() {
        if (!state.enabled || loading) return;
        loading = true;
        worker.execute(() -> {
            Bundle[] data = new Bundle[2];
            String[] failures = new String[2];
            for (int profile = 0; profile < 2; profile++) {
                try {
                    data[profile] = profile == state.defaultProfile ? SensorData.snapshot()
                            : getContentResolver().call(DualG6.secondaryUri(this), "snapshot", null,
                            DualG6.request(this, state, profile));
                } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
                    failures[profile] = e.getMessage();
                }
            }
            handler.post(() -> {
                loading = false;
                if (!visible || state.generation != DualG6.current().generation) return;
                for (int i = 0; i < 2; i++) render(i, data[i], failures[i]);
            });
        });
    }

    private void render(int profile, Bundle data, String failure) {
        LineChartData chart = new LineChartData();
        boolean wrongTransmitter = data != null && !state.transmitter(profile).equals(data.getString("transmitterId"));
        snapshots[profile] = wrongTransmitter ? null : data;
        String unavailable = getString(R.string.dual_g6_unavailable)
                + (wrongTransmitter ? "\n" + getString(R.string.dual_g6_wrong_transmitter)
                : failure == null ? "" : "\n" + failure);
        if (data == null || wrongTransmitter) {
            details[profile].setText(unavailable);
            readings[profile].setText(unavailable);
        } else {
            details[profile].setText(detailsText(profile, data));
            long time = data.getLong("latestTime");
            String value = time == 0 ? getString(R.string.dual_g6_no_reading)
                    : Unitized.unitized_string_static(data.getDouble("latestGlucose"))
                    + "  " + DateFormat.getDateTimeInstance().format(new Date(time));
            String notice = data.getString("notice", "");
            readings[profile].setText(value
                    + (SensorData.stale(time, JoH.tsl()) ? "\n" + getString(R.string.dual_g6_stale) : "")
                    + (notice.isEmpty() ? "" : "\n" + getString(R.string.dual_g6_last_notice, notice)));
            long[] times = data.getLongArray("timestamps");
            double[] values = data.getDoubleArray("glucose");
            String[] sessions = data.getStringArray("sessions");
            List<Line> lines = new ArrayList<>();
            long now = JoH.tsl();
            double factor = "mmol".equals(Pref.getString("units", "mgdl")) ? Constants.MGDL_TO_MMOLL : 1;
            for (List<Integer> segment : SensorData.segments(times, sessions)) {
                List<PointValue> points = new ArrayList<>();
                for (int i : segment) points.add(new PointValue((times[i] - now) / 3600000f, (float) (values[i] * factor)));
                lines.add(new Line(points).setHasPoints(true).setPointRadius(2).setColor(0xff26a69a));
            }
            chart.setLines(lines);
            chart.setAxisXBottom(new Axis().setName(getString(R.string.dual_g6_hours)));
            chart.setAxisYLeft(new Axis().setHasLines(true).setName(Pref.getString("units", "mgdl")));
        }
        charts[profile].setLineChartData(chart);
    }

    private String detailsText(int profile, Bundle data) {
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        long batteryTime = data.getLong("batteryTime");
        String battery = batteryTime == 0 ? getString(R.string.dual_g6_not_available)
                : getString(R.string.dual_g6_battery_voltages, data.getInt("batteryA"), data.getInt("batteryB"),
                        format.format(new Date(batteryTime)));
        String code = data.getString("sensorCode");
        long started = data.getLong("sessionStarted");
        long connected = data.getLong("lastConnected");
        String[] commands = data.getStringArray("pendingCommands");
        return getString(R.string.dual_g6_sensor_title, state.transmitter(profile),
                getString(profile == state.defaultProfile ? R.string.dual_g6_default : R.string.dual_g6_history_only))
                + "\n" + getString(R.string.dual_g6_battery, battery)
                + "\n" + getString(R.string.dual_g6_transmitter_days, transmitterDays(this, data))
                + "\n" + getString(R.string.dual_g6_saved_code,
                        code == null || code.isEmpty() ? getString(R.string.dual_g6_not_available) : code)
                + pendingStart(this, data)
                + "\n" + getString(R.string.dual_g6_local_session,
                        started == 0 ? getString(R.string.dual_g6_no_local_session) : format.format(new Date(started)))
                + "\n" + getString(R.string.dual_g6_transmitter_state, data.getString("state"))
                + "\n" + getString(R.string.dual_g6_last_connection,
                        connected == 0 ? getString(R.string.dual_g6_no_connection) : format.format(new Date(connected)))
                + "\n" + getString(R.string.dual_g6_pending_commands,
                        commands == null || commands.length == 0 ? getString(R.string.dual_g6_none) : TextUtils.join(", ", commands));
    }

    static String pendingStart(android.content.Context context, Bundle data) {
        String code = data.getString("pendingCode");
        return code == null ? "" : "\n" + context.getString(R.string.dual_g6_pending_start, code);
    }

    static String transmitterDays(android.content.Context context, Bundle data) {
        int days = data.getInt("transmitterDays", -1);
        int limit = data.getInt("transmitterDayLimit", 0);
        if (days < 0 || limit <= 0) return context.getString(R.string.dual_g6_not_available);
        return context.getString(days >= limit ? R.string.dual_g6_transmitter_expired
                : R.string.dual_g6_transmitter_days_value, days, limit);
    }

    private void error(Exception error) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setTitle(R.string.dual_g6_error).setMessage(error.getMessage())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> recreate()).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        if (state.enabled) {
            try {
                DualG6.startSecondary(this);
            } catch (IllegalStateException | SecurityException e) {
                error(e);
            }
        }
        refresh.run();
    }

    @Override
    protected void onPause() {
        visible = false;
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
