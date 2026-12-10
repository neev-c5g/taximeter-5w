package hmgapi.vehicle;
public final class TaxiUidPolicyTest {
    static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
    public static void main(String[] args) {
        check(TaxiUidPolicy.matches("dev.neevc5g.taximeter 10123 0 /data/data/x",10123),"new package");
        check(TaxiUidPolicy.matches("dev.ev6.taximeter.prototype 10124 0 /data/data/y",10124),"legacy fallback");
        check(!TaxiUidPolicy.matches("dev.neevc5g.taximeter.fake 10123",10123),"prefix rejected");
        check(!TaxiUidPolicy.matches("dev.neevc5g.taximeter 10124",10123),"different uid rejected");
        check(!TaxiUidPolicy.matches("dev.neevc5g.taximeter invalid",10123),"invalid uid rejected");
        check(!TaxiUidPolicy.matches(null,10123),"missing record rejected");
        System.out.println("TaxiUidPolicyTest passed");
    }
}
