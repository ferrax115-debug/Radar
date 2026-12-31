package it.radar.flashcontatore;

/**
 * Riconosce uno scuotimento: più inversioni di direzione, forti e ravvicinate.
 * Dopo uno scuotimento non ne segnala altri finché il telefono non torna fermo,
 * così una scossa lunga non accende e spegne di seguito.
 */
final class ShakeDetector {
    private static final int SWINGS_NEEDED = 4;
    private static final long MAX_GAP_MS = 400;
    private static final long CALM_MS = 400;
    private static final float GRAVITY_SMOOTHING = 0.9f;

    private volatile float threshold;
    private final float[] gravity = new float[3];
    private boolean hasGravity;
    private float lastX, lastY, lastZ;
    private int swings;
    private long lastStrongMs;
    private boolean waitingForCalm;

    ShakeDetector(float threshold) {
        this.threshold = threshold;
    }

    void setThreshold(float threshold) {
        this.threshold = threshold;
    }

    void reset() {
        hasGravity = false;
        swings = 0;
        waitingForCalm = false;
    }

    /** @return true una sola volta per ogni scuotimento. */
    boolean onSample(float ax, float ay, float az, long timeMs) {
        if (!hasGravity) {
            gravity[0] = ax;
            gravity[1] = ay;
            gravity[2] = az;
            hasGravity = true;
            return false;
        }
        gravity[0] = GRAVITY_SMOOTHING * gravity[0] + (1 - GRAVITY_SMOOTHING) * ax;
        gravity[1] = GRAVITY_SMOOTHING * gravity[1] + (1 - GRAVITY_SMOOTHING) * ay;
        gravity[2] = GRAVITY_SMOOTHING * gravity[2] + (1 - GRAVITY_SMOOTHING) * az;
        float x = ax - gravity[0], y = ay - gravity[1], z = az - gravity[2];
        float force = (float) Math.sqrt(x * x + y * y + z * z);

        if (waitingForCalm) {
            if (force > threshold * 0.5f) {
                lastStrongMs = timeMs;
            } else if (timeMs - lastStrongMs >= CALM_MS) {
                waitingForCalm = false;
                swings = 0;
            }
            return false;
        }
        if (force < threshold) return false;

        if (swings == 0 || timeMs - lastStrongMs > MAX_GAP_MS) {
            swings = 1;
        } else if (x * lastX + y * lastY + z * lastZ < 0) {
            swings++;
        } else {
            // Stessa direzione: è ancora la stessa oscillazione.
            return false;
        }
        lastX = x;
        lastY = y;
        lastZ = z;
        lastStrongMs = timeMs;
        if (swings < SWINGS_NEEDED) return false;
        waitingForCalm = true;
        return true;
    }
}
