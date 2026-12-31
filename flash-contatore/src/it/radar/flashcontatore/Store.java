package it.radar.flashcontatore;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Impostazioni e registro delle misure. */
final class Store {
    static final int MIN_INTERVAL = 20;
    static final int MAX_INTERVAL = 10_000;
    private static final int MAX_LOG = 500;
    private static final Object LOCK = new Object();

    private final SharedPreferences prefs;

    Store(Context c) {
        prefs = c.getApplicationContext().getSharedPreferences("flash", Context.MODE_PRIVATE);
    }

    /** Durata in ms sia della fase accesa sia di quella spenta. */
    int interval() {
        return prefs.getInt("interval", 500);
    }

    void setInterval(int ms) {
        prefs.edit().putInt("interval", Math.max(MIN_INTERVAL, Math.min(MAX_INTERVAL, ms))).apply();
    }

    boolean shakeEnabled() {
        return prefs.getBoolean("shake", true);
    }

    void setShakeEnabled(boolean on) {
        prefs.edit().putBoolean("shake", on).apply();
    }

    boolean shakeScreenOff() {
        return prefs.getBoolean("shakeScreenOff", true);
    }

    void setShakeScreenOff(boolean on) {
        prefs.edit().putBoolean("shakeScreenOff", on).apply();
    }

    /** 0 = serve una scossa forte, 100 = basta una leggera. */
    int sensitivity() {
        return prefs.getInt("sensitivity", 50);
    }

    void setSensitivity(int value) {
        prefs.edit().putInt("sensitivity", value).apply();
    }

    float shakeThreshold() {
        return 22f - 14f * sensitivity() / 100f;
    }

    static final class Session {
        long start;
        int flashes;
        int minMs;
        int maxMs;
        long durationMs;

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("t", start).put("n", flashes)
                    .put("a", minMs).put("b", maxMs).put("d", durationMs);
        }

        static Session fromJson(JSONObject o) throws JSONException {
            Session s = new Session();
            s.start = o.getLong("t");
            s.flashes = o.getInt("n");
            s.minMs = o.getInt("a");
            s.maxMs = o.getInt("b");
            s.durationMs = o.getLong("d");
            return s;
        }

        String intervalText() {
            return minMs == maxMs ? String.valueOf(minMs) : minMs + "-" + maxMs;
        }
    }

    /** Salva la misura in corso, per non perderla se il telefono si spegne. */
    void saveRunning(Session s) {
        try {
            prefs.edit().putString("running", s.toJson().toString()).apply();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Chiude una misura rimasta aperta da un'interruzione. */
    void recoverRunning() {
        String raw = prefs.getString("running", null);
        if (raw == null) return;
        try {
            addSession(Session.fromJson(new JSONObject(raw)));
        } catch (JSONException e) {
            prefs.edit().remove("running").apply();
        }
    }

    void addSession(Session s) {
        synchronized (LOCK) {
            JSONArray old = log();
            JSONArray out = new JSONArray();
            try {
                out.put(s.toJson());
                for (int i = 0; i < old.length() && i < MAX_LOG - 1; i++) out.put(old.get(i));
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
            prefs.edit().putString("log", out.toString()).remove("running").apply();
        }
    }

    /** Dalla misura più recente alla più vecchia. */
    Session[] sessions() {
        JSONArray a = log();
        Session[] out = new Session[a.length()];
        try {
            for (int i = 0; i < out.length; i++) out[i] = Session.fromJson(a.getJSONObject(i));
        } catch (JSONException e) {
            return new Session[0];
        }
        return out;
    }

    void clearLog() {
        synchronized (LOCK) {
            prefs.edit().remove("log").apply();
        }
    }

    private JSONArray log() {
        try {
            return new JSONArray(prefs.getString("log", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    String csv() {
        SimpleDateFormat f = new SimpleDateFormat("dd/MM/yyyy;HH:mm:ss", Locale.ITALY);
        StringBuilder b = new StringBuilder("Data;Ora inizio;Flash;Intervallo ms;Durata s\n");
        for (Session s : sessions()) {
            b.append(f.format(new Date(s.start))).append(';').append(s.flashes).append(';')
                    .append(s.intervalText()).append(';')
                    .append(String.format(Locale.ITALY, "%.1f", s.durationMs / 1000.0)).append('\n');
        }
        return b.toString();
    }
}
