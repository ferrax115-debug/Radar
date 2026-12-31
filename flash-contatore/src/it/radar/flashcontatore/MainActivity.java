package it.radar.flashcontatore;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class MainActivity extends Activity
        implements View.OnClickListener, CompoundButton.OnCheckedChangeListener {
    private static final int REFRESH_MS = 100;
    private static final int LOG_ROWS = 30;
    private static final int SLIDER_MAX = 1000;
    private static final int[] BUTTON_IDS = {R.id.start, R.id.torch, R.id.minus, R.id.plus,
            R.id.interval_value, R.id.battery, R.id.share, R.id.clear};
    private static final int[] PRESET_IDS = {R.id.p50, R.id.p100, R.id.p250, R.id.p500, R.id.p1000, R.id.p2000};
    private static final int[] PRESETS = {50, 100, 250, 500, 1000, 2000};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Store store;
    private TextView count, status, intervalValue, intervalHint, log, total;
    private Button start, torch;
    private SeekBar intervalBar;
    private Switch shakeScreenOff;
    private boolean wasStrobing;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.main);
        store = new Store(this);
        count = findViewById(R.id.count);
        status = findViewById(R.id.status);
        intervalValue = findViewById(R.id.interval_value);
        intervalHint = findViewById(R.id.interval_hint);
        log = findViewById(R.id.log);
        total = findViewById(R.id.total);
        start = findViewById(R.id.start);
        torch = findViewById(R.id.torch);
        intervalBar = findViewById(R.id.interval_bar);

        for (int id : BUTTON_IDS) findViewById(id).setOnClickListener(this);
        for (int id : PRESET_IDS) findViewById(id).setOnClickListener(this);

        intervalBar.setMax(SLIDER_MAX);
        intervalBar.setOnSeekBarChangeListener(new BarListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) showInterval(sliderToMs(progress));
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                setInterval(sliderToMs(bar.getProgress()));
            }
        });
        setUpShake();

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private void setUpShake() {
        Switch enabled = findViewById(R.id.shake);
        shakeScreenOff = findViewById(R.id.shake_screen_off);
        SeekBar sensitivity = findViewById(R.id.sensitivity);
        enabled.setChecked(store.shakeEnabled());
        shakeScreenOff.setChecked(store.shakeScreenOff());
        shakeScreenOff.setEnabled(store.shakeEnabled());
        sensitivity.setProgress(store.sensitivity());
        enabled.setOnCheckedChangeListener(this);
        shakeScreenOff.setOnCheckedChangeListener(this);
        sensitivity.setOnSeekBarChangeListener(new BarListener() {
            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                store.setSensitivity(bar.getProgress());
                TorchService.send(MainActivity.this, TorchService.ACTION_REFRESH);
            }
        });
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.start) {
            TorchService.send(this,
                    TorchService.strobing ? TorchService.ACTION_STOP : TorchService.ACTION_STROBE);
        } else if (id == R.id.torch) {
            TorchService.send(this, TorchService.ACTION_TORCH);
        } else if (id == R.id.minus) {
            setInterval(store.interval() - step());
        } else if (id == R.id.plus) {
            setInterval(store.interval() + step());
        } else if (id == R.id.interval_value) {
            askInterval();
        } else if (id == R.id.battery) {
            askBatteryExemption();
        } else if (id == R.id.share) {
            share();
        } else if (id == R.id.clear) {
            askClear();
        } else {
            for (int i = 0; i < PRESET_IDS.length; i++) {
                if (id == PRESET_IDS[i]) setInterval(PRESETS[i]);
            }
        }
    }

    @Override
    public void onCheckedChanged(CompoundButton v, boolean on) {
        if (v.getId() == R.id.shake) {
            store.setShakeEnabled(on);
            shakeScreenOff.setEnabled(on);
        } else {
            store.setShakeScreenOff(on);
        }
        TorchService.send(this, TorchService.ACTION_REFRESH);
    }

    private void askClear() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.clear_question)
                .setPositiveButton(R.string.clear, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        store.clearLog();
                        showLog();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (store.shakeEnabled()) TorchService.send(this, TorchService.ACTION_REFRESH);
        boolean exempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        findViewById(R.id.battery).setVisibility(exempt ? View.GONE : View.VISIBLE);
        showInterval(store.interval());
        intervalBar.setProgress(msToSlider(store.interval()));
        showLog();
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            showState();
            handler.postDelayed(this, REFRESH_MS);
        }
    };

    private void showState() {
        boolean strobing = TorchService.strobing;
        count.setText(String.valueOf(TorchService.flashes));
        start.setText(strobing ? R.string.stop : R.string.start);
        start.setBackgroundResource(strobing ? R.drawable.btn_stop : R.drawable.btn_start);
        torch.setText(TorchService.torchOn ? R.string.torch_off : R.string.torch_on);

        String error = TorchService.error;
        if (error != null) {
            status.setText(error);
        } else if (strobing) {
            long s = (SystemClock.elapsedRealtime() - TorchService.strobeStartMs) / 1000;
            float real = TorchService.measuredMs;
            String text = String.format(Locale.ITALY, "%02d:%02d", s / 60, s % 60);
            if (real > 0) text += String.format(Locale.ITALY, "  ·  reale %.0f ms", real);
            status.setText(text);
        } else {
            status.setText(TorchService.torchOn ? R.string.torch_is_on : R.string.ready);
        }
        if (strobing != wasStrobing) {
            wasStrobing = strobing;
            if (strobing) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            showLog();
        }
    }

    @SuppressLint("SetTextI18n")
    private void showInterval(int ms) {
        intervalValue.setText(ms + " ms");
        intervalHint.setText(String.format(Locale.ITALY,
                "acceso %1$d ms · spento %1$d ms · %2$.2f flash/s", ms, 500f / ms));
    }

    private void setInterval(int ms) {
        store.setInterval(ms);
        showInterval(store.interval());
        intervalBar.setProgress(msToSlider(store.interval()));
        if (TorchService.strobing) TorchService.send(this, TorchService.ACTION_REFRESH);
    }

    private int step() {
        int ms = store.interval();
        return ms < 100 ? 5 : ms < 1000 ? 10 : 100;
    }

    /** Scala logaritmica: precisa sui tempi brevi, ampia su quelli lunghi. */
    static int sliderToMs(int progress) {
        double ms = Store.MIN_INTERVAL * Math.pow(
                (double) Store.MAX_INTERVAL / Store.MIN_INTERVAL, (double) progress / SLIDER_MAX);
        int round = ms < 100 ? 5 : ms < 1000 ? 10 : 100;
        return (int) Math.round(ms / round) * round;
    }

    static int msToSlider(int ms) {
        return (int) Math.round(SLIDER_MAX * Math.log((double) ms / Store.MIN_INTERVAL)
                / Math.log((double) Store.MAX_INTERVAL / Store.MIN_INTERVAL));
    }

    private void askInterval() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(store.interval()));
        input.selectAll();
        new AlertDialog.Builder(this)
                .setTitle(R.string.interval_dialog)
                .setView(input)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            setInterval(Integer.parseInt(input.getText().toString().trim()));
                        } catch (NumberFormatException e) {
                            Toast.makeText(MainActivity.this, R.string.bad_number,
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @SuppressLint("BatteryLife")
    private void askBatteryExemption() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void showLog() {
        Store.Session[] sessions = store.sessions();
        long sum = 0;
        for (Store.Session s : sessions) sum += s.flashes;
        total.setText(getString(R.string.total, sum, sessions.length));
        if (sessions.length == 0) {
            log.setText(R.string.log_empty);
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("dd/MM HH:mm", Locale.ITALY);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < sessions.length && i < LOG_ROWS; i++) {
            Store.Session s = sessions[i];
            if (i > 0) b.append('\n');
            b.append(String.format(Locale.ITALY, "%s  %d flash  %s ms  %.1f s",
                    f.format(new Date(s.start)), s.flashes, s.intervalText(), s.durationMs / 1000.0));
        }
        log.setText(b);
    }

    private void share() {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, store.csv()), getString(R.string.share)));
    }

    private abstract static class BarListener implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
        }

        @Override
        public void onStartTrackingTouch(SeekBar bar) {
        }
    }
}
