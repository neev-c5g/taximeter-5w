package taximeter;

public final class TaxiMeterTest {
    private static void check(boolean v, String m) { if (!v) throw new AssertionError(m); }
    private static TaxiMeter.Tariff tariff() { return new TaxiMeter.Tariff(4800, 1600, 100, 131, 15, 30000, 2000); }
    public static void main(String[] args) {
        TaxiMeter m = new TaxiMeter(tariff());
        m.start(0); m.sample(0, 36);
        for (int i = 1; i <= 180; i++) m.sample(i * 1000L, 36);
        TaxiMeter.Snapshot s = m.snapshot(180000);
        check(Math.abs(s.distanceMetres - 1800) < .001, "distance integral");
        check(s.fareWon == 5000 && s.slowMs == 0 && s.complete, "distance fare");
        m.stop(180000); check(!m.snapshot(200000).running && m.snapshot(200000).elapsedMs == 180000, "stopped result");
        m.start(200000); m.sample(200000, 0);
        for (int i = 1; i <= 30; i++) m.sample(200000 + i * 1000L, 0);
        s = m.snapshot(230000); check(s.fareWon == 4800 && s.slowMs == 30000 && s.complete, "low speed fare");
        m.sample(234000, 30); check(!m.snapshot(234000).complete && m.snapshot(234000).distanceMetres == 0, "gap not integrated");
        m.sample(235000, Double.NaN); m.sample(236000, 36);
        check(!m.snapshot(236000).complete && m.snapshot(236000).distanceMetres == 0, "missing reading not integrated");
        m.stop(237000); check(!m.snapshot(237000).complete, "unobserved end marked incomplete");
        TaxiMeter.Snapshot restored = TaxiMeter.Snapshot.restored(false, 30000, 1000, 4900, 120.5);
        check(!restored.running && !restored.complete && restored.distanceMetres == 120.5, "restore interrupted totals");
        boolean invalidRestore = false;
        try { TaxiMeter.Snapshot.restored(false, 1, 2, 4800, 0); } catch (IllegalArgumentException e) { invalidRestore = true; }
        check(invalidRestore, "invalid saved totals rejected");
        boolean rejected = false;
        try { new TaxiMeter.Tariff(1, Double.NaN, 1, 1, 1, 1, 1); } catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "invalid tariff rejected");
        TaxiMeter crossing = new TaxiMeter(tariff());
        crossing.start(0); crossing.sample(0, 0); crossing.sample(1000, 30); crossing.sample(2000, 0);
        check(crossing.snapshot(2000).slowMs == 1000, "interpolate threshold crossings");
        TaxiMeter boundary = new TaxiMeter(tariff());
        boundary.start(0); boundary.sample(0, 15); boundary.sample(1000, 15);
        check(boundary.snapshot(1000).slowMs == 0, "threshold itself is not low speed");
        TaxiMeter.Tariff jeonbuk = new TaxiMeter.Tariff(4300,2000,100,134,15.0001,32000,4000);
        TaxiMeter road = new TaxiMeter(jeonbuk);
        road.start(0); road.sample(0,72);
        for(int i=1;i<=50;i++) road.sample(i*1000L,72);
        check(road.remainingTicks()==65 && road.snapshot(50000).fareWon==4300,"half the base distance");
        for(int i=51;i<=100;i++) road.sample(i*1000L,72);
        check(road.snapshot(100000).fareWon==4400,"first 2 km at motorway speed");
        road.sample(103350,72);
        check(road.remainingTicks()==65,"next cycle halfway at 67 metres");
        road.sample(106700,72);
        check(road.snapshot(106700).fareWon==4500,"134 metres with no slow time");

        TaxiMeter mixed = new TaxiMeter(jeonbuk);
        mixed.start(0); mixed.sample(0,0);
        for(int i=1;i<=32;i++) mixed.sample(i*1000L,0);
        check(mixed.snapshot(32000).fareWon==4300 && mixed.remainingTicks()==127,
                "32 stopped seconds spend 100 of the base 4300 won");
        for(int i=33;i<=1376;i++) mixed.sample(i*1000L,0);
        check(mixed.snapshot(1376000).fareWon==4400,"43 low-speed intervals use the entire base");
        for(int i=1377;i<=1408;i++) mixed.sample(i*1000L,0);
        check(mixed.snapshot(1408000).fareWon==4500,"32 seconds per increment after base");
        mixed.sample(1409000,15);
        mixed.sample(1410000,15);
        check(mixed.snapshot(1410000).slowMs==1410000 && mixed.remainingTicks()==116,"distance plus time at inclusive threshold");
        mixed.sample(1411000,Double.NaN);
        check(mixed.remainingTicks()==116,"missing speed must not advance countdown");
        TaxiMeter combined = new TaxiMeter(jeonbuk);
        combined.start(0); combined.sample(0,9);
        for(int i=1;i<=32;i++) combined.sample(i*1000L,9);
        check(combined.remainingTicks()==122,"80 metres plus 100 won of base allowance");
        AdjustedFare night=new AdjustedFare();night.begin(4300,40);
        check(night.update(4400,40)==6140,"night increment is 140 won");
        System.out.println("TaxiMeterTest passed");
    }
}
