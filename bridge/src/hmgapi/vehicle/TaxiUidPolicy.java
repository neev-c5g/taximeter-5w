package hmgapi.vehicle;

/** Both signed package identities can be present during a verified data migration. */
final class TaxiUidPolicy {
    static boolean matches(String line, int uid) {
        if (line == null || uid < 0) return false;
        String[] fields = line.trim().split("\\s+");
        if (fields.length < 2 || !("dev.neevc5g.taximeter".equals(fields[0])
                || "dev.ev6.taximeter.prototype".equals(fields[0]))) return false;
        try { return Integer.parseInt(fields[1]) == uid; }
        catch (NumberFormatException ignored) { return false; }
    }
    private TaxiUidPolicy() {}
}
