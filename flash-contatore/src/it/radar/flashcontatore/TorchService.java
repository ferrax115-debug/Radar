package it.radar.flashcontatore;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

/**
 * Gestisce torcia, lampeggio e scuotimento, anche ad app chiusa.
 * Tutto lo stato è modificato solo sul thread "torch"; gli altri lo leggono.
 */
public final class TorchService extends Service implements SensorEventListener {
    static final String ACTION_REFRESH = "refresh";
    static final String ACTION_TORCH = "torch";
    static final String ACTION_STROBE = "strobe";
    static final String ACTION_STOP = "stop";

    private static final String TAG = "FlashContatore";
    private static final String CHANNEL = "stato";
    private static final int NOTIFICATION_ID = 1;
    private static final int SENSOR_PERIOD_US = 40_000;
    private static final int SENSOR_BATCH_US = 200_000;
    private static final long CHECKPOINT_MS = 2_000;

    /** Stato mostrato dalla schermata. */
    static volatile boolean torchOn;
    static volatile boolean strobing;
    static volatile int flashes;
    static volatile long strobeStartMs;
    /** Durata media misurata di ogni fase, 0 se non ancora nota. */
    static volatile float measuredMs;
    static volatile String error;

    private Store store;
    private CameraManager camera;
    private SensorManager sensors;
    private PowerManager.WakeLock wakeLock;
    private HandlerThread thread;
    private Handler handler;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ShakeDetector shake;
    private String cameraId;
    private volatile int lastStartId;

    private boolean listening;
    private boolean screenOn = true;
    private boolean lit;
    private long nextMs;
    private int interval;
    private Store.Session session;
    private long measureFrom;
    private int measureCount;

    static void send(Context c, String action) {
        c.startForegroundService(new Intent(c, TorchService.class).setAction(action));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        store = new Store(this);
        store.recoverRunning();
        shake = new ShakeDetector(store.shakeThreshold());
        camera = getSystemService(CameraManager.class);
        sensors = getSystemService(SensorManager.class);
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FlashContatore:torch");
        wakeLock.setReferenceCounted(false);
        screenOn = power.isInteractive();
        NotificationChannel channel = new NotificationChannel(
                CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);

        thread = new HandlerThread("torch", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        handler = new Handler(thread.getLooper());
        camera.registerTorchCallback(torchCallback, handler);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenReceiver, filter, null, handler);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification());
        }
        final String action = intent == null ? ACTION_REFRESH : intent.getAction();
        handler.post(new Runnable() {
            @Override
            public void run() {
                handle(action);
            }
        });
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screenReceiver);
        camera.unregisterTorchCallback(torchCallback);
        handler.removeCallbacks(tick);
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (strobing) stopStrobe();
                else if (torchOn) setLight(false);
                torchOn = false;
                sensors.unregisterListener(TorchService.this);
                wakeLock.release();
                thread.quit();
            }
        });
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // --- da qui in poi: thread "torch" ---

    private void handle(String action) {
        if (ACTION_TORCH.equals(action)) toggleTorch();
        else if (ACTION_STROBE.equals(action)) startStrobe();
        else if (ACTION_STOP.equals(action)) allOff();
        shake.setThreshold(store.shakeThreshold());
        changeInterval(store.interval());
        update();
    }

    private void toggleTorch() {
        if (strobing) stopStrobe();
        boolean on = !torchOn;
        if (setLight(on)) torchOn = on;
    }

    private void allOff() {
        if (strobing) stopStrobe();
        else if (torchOn && setLight(false)) torchOn = false;
    }

    private void startStrobe() {
        if (strobing) return;
        if (torchOn) {
            setLight(false);
            torchOn = false;
        }
        interval = store.interval();
        session = new Store.Session();
        session.start = System.currentTimeMillis();
        session.minMs = session.maxMs = interval;
        flashes = 0;
        error = null;
        lit = false;
        restartMeasure();
        strobeStartMs = SystemClock.elapsedRealtime();
        strobing = true;
        // Prima di partire: a schermo spento la CPU non deve addormentarsi.
        wakeLock.acquire();
        nextMs = SystemClock.uptimeMillis() + interval;
        handler.postAtTime(tick, nextMs);
        handler.postDelayed(checkpoint, CHECKPOINT_MS);
    }

    private void stopStrobe() {
        strobing = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(checkpoint);
        setLight(false);
        if (flashes > 0) {
            snapshot();
            store.addSession(session);
        }
        session = null;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!strobing) return;
            if (!setLight(!lit)) {
                stopStrobe();
                update();
                return;
            }
            lit = !lit;
            if (lit) {
                flashes++;
                long now = SystemClock.elapsedRealtimeNanos();
                if (measureCount++ == 0) measureFrom = now;
                else measuredMs = (now - measureFrom) / 1e6f / (measureCount - 1) / 2;
            }
            nextMs += interval;
            // LED più lento dell'intervallo: si riparte da ora, così acceso e spento restano uguali.
            long now = SystemClock.uptimeMillis();
            if (nextMs <= now) nextMs = now + interval;
            handler.postAtTime(this, nextMs);
        }
    };

    private final Runnable checkpoint = new Runnable() {
        @Override
        public void run() {
            if (!strobing) return;
            if (flashes > 0) {
                snapshot();
                store.saveRunning(session);
            }
            notifyState();
            handler.postDelayed(this, CHECKPOINT_MS);
        }
    };

    private void snapshot() {
        session.flashes = flashes;
        session.durationMs = SystemClock.elapsedRealtime() - strobeStartMs;
    }

    private void restartMeasure() {
        measureCount = 0;
        measuredMs = 0;
    }

    private void changeInterval(int ms) {
        if (!strobing || ms == interval) return;
        handler.removeCallbacks(tick);
        interval = ms;
        session.minMs = Math.min(session.minMs, ms);
        session.maxMs = Math.max(session.maxMs, ms);
        restartMeasure();
        nextMs = SystemClock.uptimeMillis() + ms;
        handler.postAtTime(tick, nextMs);
    }

    private boolean setLight(boolean on) {
        try {
            if (cameraId == null) cameraId = findFlash();
            if (cameraId == null) {
                error = getString(R.string.err_no_flash);
                return false;
            }
            camera.setTorchMode(cameraId, on);
            error = null;
            return true;
        } catch (CameraAccessException | RuntimeException e) {
            Log.w(TAG, "setTorchMode", e);
            error = getString(R.string.err_busy);
            return false;
        }
    }

    private String findFlash() throws CameraAccessException {
        String fallback = null;
        for (String id : camera.getCameraIdList()) {
            CameraCharacteristics c = camera.getCameraCharacteristics(id);
            if (!Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) continue;
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
            if (fallback == null) fallback = id;
        }
        return fallback;
    }

    /** Tiene allineato lo stato se la torcia viene cambiata dalla tendina o dalla fotocamera. */
    private final CameraManager.TorchCallback torchCallback = new CameraManager.TorchCallback() {
        @Override
        public void onTorchModeChanged(String id, boolean enabled) {
            sync(id, enabled);
        }

        @Override
        public void onTorchModeUnavailable(String id) {
            sync(id, false);
        }

        private void sync(String id, boolean enabled) {
            if (cameraId == null) {
                try {
                    cameraId = findFlash();
                } catch (CameraAccessException | RuntimeException e) {
                    return;
                }
            }
            if (strobing || !id.equals(cameraId) || torchOn == enabled) return;
            torchOn = enabled;
            update();
        }
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            screenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
            update();
        }
    };

    /** Accende sensore e wake lock solo quando servono davvero. */
    private void update() {
        boolean shakeOn = store.shakeEnabled();
        boolean active = strobing || torchOn;
        boolean whenScreenOff = store.shakeScreenOff() || active;

        boolean listen = shakeOn && (screenOn || whenScreenOff);
        if (listen && !listening) {
            Sensor accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (accelerometer != null) {
                shake.reset();
                listening = sensors.registerListener(
                        this, accelerometer, SENSOR_PERIOD_US, SENSOR_BATCH_US, handler);
            }
        } else if (!listen && listening) {
            sensors.unregisterListener(this);
            listening = false;
        }

        if (strobing || (listening && whenScreenOff)) wakeLock.acquire();
        else wakeLock.release();

        if (shakeOn || active) notifyState();
        else main.post(stopIfIdle);
    }

    private final Runnable stopIfIdle = new Runnable() {
        @Override
        public void run() {
            stopSelf(lastStartId);
        }
    };

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (!shake.onSample(e.values[0], e.values[1], e.values[2], e.timestamp / 1_000_000)) return;
        if (strobing || torchOn) allOff();
        else toggleTorch();
        getSystemService(Vibrator.class).vibrate(
                VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE));
        update();
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    // --- notifica ---

    private void notifyState() {
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification());
    }

    private Notification notification() {
        String text = strobing ? getString(R.string.n_strobe, flashes)
                : torchOn ? getString(R.string.n_torch)
                : getString(R.string.n_idle);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_flash)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(true);
        if (strobing || torchOn) {
            b.addAction(action(R.string.off, ACTION_STOP));
        } else {
            b.addAction(action(R.string.torch, ACTION_TORCH));
            b.addAction(action(R.string.flash, ACTION_STROBE));
        }
        return b.build();
    }

    private Notification.Action action(int label, String name) {
        PendingIntent p = PendingIntent.getForegroundService(this, 0,
                new Intent(this, TorchService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(null, getString(label), p).build();
    }
}
