package taximeter;

/** Experimental meter. Times are monotonic milliseconds; speeds are km/h.
 * The caller owns persistence, sampling and presentation. This is not a certified fare meter. */
public final class TaxiMeter {
    public static final class Tariff {
        public final int baseWon, incrementWon;
        public final double baseMetres, incrementMetres, slowBelowKmh;
        public final long slowIncrementMs, maxSampleGapMs;
        public Tariff(int baseWon, double baseMetres, int incrementWon, double incrementMetres,
                      double slowBelowKmh, long slowIncrementMs, long maxSampleGapMs) {
            if (baseWon < 0 || incrementWon <= 0 || !positive(baseMetres)
                    || !positive(incrementMetres) || !positive(slowBelowKmh)
                    || slowIncrementMs <= 0 || maxSampleGapMs <= 0)
                throw new IllegalArgumentException("invalid tariff");
            this.baseWon = baseWon; this.baseMetres = baseMetres;
            this.incrementWon = incrementWon; this.incrementMetres = incrementMetres;
            this.slowBelowKmh = slowBelowKmh; this.slowIncrementMs = slowIncrementMs;
            this.maxSampleGapMs = maxSampleGapMs;
        }
        private static boolean positive(double n) { return n > 0 && !Double.isInfinite(n) && !Double.isNaN(n); }
    }
    public static final class Snapshot {
        public final boolean running, complete;
        public final long elapsedMs, slowMs, fareWon;
        public final double distanceMetres;
        Snapshot(boolean running, boolean complete, long elapsedMs, long slowMs, long fareWon, double distanceMetres) {
            this.running = running; this.complete = complete; this.elapsedMs = elapsedMs;
            this.slowMs = slowMs; this.fareWon = fareWon; this.distanceMetres = distanceMetres;
        }
        /** Presentation-layer adjustments retain measurement completeness and totals. */
        public Snapshot withFare(long amount) {
            if (amount < 0) throw new IllegalArgumentException("invalid fare");
            return new Snapshot(running,complete,elapsedMs,slowMs,amount,distanceMetres);
        }
        /** Restored totals cannot be resumed: the unobserved interval is unknown. */
        public static Snapshot restored(boolean complete, long elapsedMs, long slowMs, long fareWon, double distanceMetres) {
            if (elapsedMs < 0 || slowMs < 0 || slowMs > elapsedMs || fareWon < 0
                    || Double.isNaN(distanceMetres) || Double.isInfinite(distanceMetres) || distanceMetres < 0)
                throw new IllegalArgumentException("invalid saved meter");
            return new Snapshot(false, complete, elapsedMs, slowMs, fareWon, distanceMetres);
        }
    }
    private final Tariff tariff;
    private boolean started, running, complete, haveSample;
    private long startMs, endMs, previousMs, lastObservationMs;
    private double previousKmh, metres, slowMillis, cycles;
    public TaxiMeter(Tariff tariff) { if (tariff == null) throw new IllegalArgumentException("tariff"); this.tariff = tariff; }
    public void start(long nowMs) {
        if (nowMs < 0 || running) throw new IllegalStateException("invalid start");
        started = true; running = true; complete = true; haveSample = false;
        startMs = endMs = nowMs; previousMs = 0; lastObservationMs = -1; slowMillis = 0; metres = 0; cycles = 0;
    }
    /** Call with NaN for an unavailable reading. A gap makes the total explicitly incomplete. */
    public void sample(long nowMs, double speedKmh) {
        if (!running || nowMs < startMs || nowMs <= lastObservationMs)
            throw new IllegalStateException("invalid sample time");
        lastObservationMs = nowMs;
        if (Double.isNaN(speedKmh) || Double.isInfinite(speedKmh) || speedKmh < 0 || speedKmh > 300) {
            complete = false; haveSample = false; return;
        }
        if (!haveSample) {
            if (nowMs != startMs) complete = false;
        } else {
            long dt = nowMs - previousMs;
            if (dt > tariff.maxSampleGapMs) complete = false;
            else {
                // Split at the low-speed boundary so time is charged only on the eligible side.
                double threshold = tariff.slowBelowKmh;
                boolean wasSlow = previousKmh < threshold, isSlow = speedKmh < threshold;
                if (wasSlow == isSlow) accumulate(dt, previousKmh, speedKmh, wasSlow);
                else {
                    double untilCrossing = dt * (threshold - previousKmh) / (speedKmh - previousKmh);
                    accumulate(untilCrossing, previousKmh, threshold, wasSlow);
                    accumulate(dt - untilCrossing, threshold, speedKmh, isSlow);
                }
            }
        }
        previousMs = nowMs; previousKmh = speedKmh; haveSample = true;
    }
    public void stop(long nowMs) {
        if (!running || nowMs < startMs || nowMs < lastObservationMs) throw new IllegalStateException("invalid stop");
        if (!haveSample || nowMs != previousMs) complete = false;
        running = false; endMs = nowMs;
    }
    private void accumulate(double ms, double from, double to, boolean slow) {
        if (ms <= 0) return;
        double distance = (from + to) * ms / 7200.0;
        double timeSteps = slow ? ms / tariff.slowIncrementMs : 0;
        metres += distance;
        if (slow) slowMillis += ms;
        if (cycles < 1) {
            double baseTimeFraction = timeSteps * tariff.incrementWon / Math.max(tariff.baseWon, tariff.incrementWon);
            double baseProgress = distance / tariff.baseMetres + baseTimeFraction;
            double remaining = 1 - cycles;
            if (baseProgress < remaining - 1e-12) {
                cycles += baseProgress;
                return;
            }
            // Find the instant the base allowance expires during this linear speed sample.
            double lo = 0, hi = 1;
            for (int i = 0; i < 40; i++) {
                double f = (lo + hi) / 2;
                double partial = (from + (to-from)*f/2) * ms*f / 3600.0;
                if (partial/tariff.baseMetres + baseTimeFraction*f < remaining) lo=f;
                else hi=f;
            }
            double used = (from + (to-from)*hi/2) * ms*hi / 3600.0;
            distance = Math.max(0, distance-used);
            timeSteps *= 1-hi;
            cycles = 1;
        }
        cycles += distance / tariff.incrementMetres + timeSteps;
    }
    private double chargeUnits() {
        double nearest = Math.rint(cycles);
        return Math.abs(cycles-nearest) < 1e-11 ? nearest : cycles;
    }
    /** The fare and display share one cycle boundary, including the longer first cycle. */
    public int remainingTicks() {
        double units = chargeUnits();
        double remaining = 1 - (units - Math.floor(units));
        return Math.max(1,(int)Math.ceil(130*remaining-1e-9));
    }
    public Snapshot snapshot(long nowMs) {
        if (!started) return new Snapshot(false, false, 0, 0, 0, 0);
        if (nowMs < startMs || (running && nowMs < lastObservationMs)) throw new IllegalStateException("invalid time");
        long elapsed = (running ? nowMs : endMs) - startMs;
        double units=chargeUnits();
        long steps=(long)Math.floor(units);
        long slowMs=(long)slowMillis;
        long fare = steps > (Long.MAX_VALUE - tariff.baseWon) / tariff.incrementWon
                ? Long.MAX_VALUE : tariff.baseWon + steps * tariff.incrementWon;
        boolean current = complete && (!running || (haveSample && nowMs == previousMs));
        return new Snapshot(running, current, elapsed, slowMs, fare, metres);
    }
}
