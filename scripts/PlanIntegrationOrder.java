import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.xml.stream.XMLInputFactory;

/**
 * Offline advisory tool. Run on a complete, validated Failsafe report directory.
 * The score models class dispatch, not JVM startup, thread contention or wall time.
 * Never edits the POM or feeds past results into execution.
 */
class PlanIntegrationOrder {
    static Map<String, Long> durations(Path reports) throws Exception {
        var costs = new TreeMap<String, Long>();
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (var files = Files.newDirectoryStream(reports, "TEST-*.xml")) {
            for (var file : files) {
                try (var input = Files.newInputStream(file)) {
                    var xml = factory.createXMLStreamReader(input);
                    try {
                        xml.nextTag();
                        var name = xml.getAttributeValue(null, "name");
                        double ms = Double.parseDouble(xml.getAttributeValue(null, "time")) * 1000;
                        if (!"testsuite".equals(xml.getLocalName()) || name == null || !name.endsWith("IT")
                                || !Double.isFinite(ms) || ms < 0 || costs.put(name, Math.round(ms)) != null) {
                            throw new IllegalArgumentException("Invalid or duplicate suite in " + file.getFileName());
                        }
                    } finally {
                        xml.close();
                    }
                }
            }
        }
        if (costs.size() < 4) throw new IllegalArgumentException("Need a complete four-fork test run");
        return costs;
    }

    static long score(List<String> order, Map<String, Long> costs) {
        long total = 0;
        for (int forks = 2; forks <= 4; forks++) {
            long[] loads = new long[forks];
            for (var name : order) {
                Arrays.sort(loads);
                loads[0] += costs.get(name);
            }
            total += Arrays.stream(loads).max().orElseThrow();
        }
        return total;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected a Failsafe report directory");
        var costs = durations(Path.of(args[0]));
        var sorted = new ArrayList<>(costs.keySet());
        var heavy = new ArrayList<>(sorted);
        heavy.sort(Comparator.comparingLong(costs::get).reversed());
        long best = score(sorted, costs);
        System.out.printf("%d suites, alphabetical score %d ms%n", sorted.size(), best);
        int candidate = -1;
        for (int seed = 0; seed < 200_000; seed++) {
            var order = new ArrayList<>(sorted);
            Collections.shuffle(order, new Random(seed));
            if (!order.subList(0, 4).containsAll(heavy.subList(0, 2))
                    || !order.subList(0, Math.min(18, order.size())).containsAll(heavy.subList(2, 4))) continue;
            long score = score(order, costs);
            if (score < best) {
                best = score;
                candidate = seed;
            }
        }
        if (candidate < 0) System.out.println("No candidate improved on alphabetical order");
        else System.out.printf("Candidate seed %d, score %d ms. Validate with a full rerun.%n", candidate, best);
    }
}
