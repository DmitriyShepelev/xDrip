package com.eveningoutpost.dexdrip.cgm.dualg6;

import android.content.Context;
import android.util.AtomicFile;

import com.eveningoutpost.dexdrip.g5model.G6CalibrationParameters;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/**
 * Sensor codes entered before a transmitter's first connection, keyed by transmitter ID.
 * Kept outside the per-profile PersistentStore so either collector process can read them.
 */
final class PendingStarts {
    private static final String FILE = "dual-g6-pending-start.json";
    private static final String LOCK = "dual-g6-pending-start.lock";

    private PendingStarts() { }

    private interface Change {
        boolean apply(JSONObject pending) throws JSONException;
    }

    /** Returns null for a blank code; rejects codes the transmitter would not accept. */
    static String validCode(String code) {
        String trimmed = code == null ? "" : code.trim();
        if (trimmed.isEmpty()) return null;
        if (!G6CalibrationParameters.checkCode(trimmed)) throw new IllegalArgumentException("Invalid G6 sensor code");
        return trimmed;
    }

    static synchronized String code(Context context, String transmitter) {
        AtomicFile file = file(context);
        try (FileOutputStream lockFile = new FileOutputStream(new File(context.getFilesDir(), LOCK), true);
             FileLock ignored = lockFile.getChannel().lock()) {
            String code = read(file).optString(DualG6.normalizeId(transmitter), "");
            return code.isEmpty() ? null : code;
        } catch (IOException | JSONException e) {
            throw new IllegalStateException("Cannot read pending sensor start", e);
        }
    }

    /** Saves or (with a null code) clears a transmitter's pending start; returns whether anything changed. */
    static boolean set(Context context, String transmitter, String code) {
        String id = DualG6.normalizeId(transmitter);
        if (!DualG6.validId(id)) throw new IllegalArgumentException("Invalid transmitter ID");
        String valid = validCode(code);
        return update(context, pending -> {
            if (valid == null) return pending.remove(id) != null;
            if (valid.equals(pending.optString(id, null))) return false;
            pending.put(id, valid);
            return true;
        });
    }

    /** Drops pending starts for transmitters that are no longer part of the configured pair. */
    static boolean retain(Context context, DualG6.State state) {
        return update(context, pending -> {
            boolean changed = false;
            Iterator<String> keys = pending.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                if (!state.enabled || !id.equals(state.first) && !id.equals(state.second)) {
                    keys.remove();
                    changed = true;
                }
            }
            return changed;
        });
    }

    private static synchronized boolean update(Context context, Change change) {
        AtomicFile file = file(context);
        FileOutputStream stream = null;
        try (FileOutputStream lockFile = new FileOutputStream(new File(context.getFilesDir(), LOCK), true);
             FileLock ignored = lockFile.getChannel().lock()) {
            JSONObject pending = read(file);
            if (!change.apply(pending)) return false;
            stream = file.startWrite();
            stream.write(pending.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
            return true;
        } catch (IOException | JSONException e) {
            if (stream != null) file.failWrite(stream);
            throw new IllegalStateException("Cannot save pending sensor start", e);
        }
    }

    private static AtomicFile file(Context context) {
        if (context == null) throw new IllegalStateException("Application context is unavailable");
        return new AtomicFile(new File(context.getFilesDir(), FILE));
    }

    private static JSONObject read(AtomicFile file) throws IOException, JSONException {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath() + ".bak").exists()) {
            return new JSONObject();
        }
        return new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
    }
}
