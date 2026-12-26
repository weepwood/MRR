// Run from the trusted release package with JDK 21. No application classpath.
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;

class ExternalAccessCheck {
    private final Path root;
    private final Map<String,Object> report = new LinkedHashMap<>();
    private final Set<String> safeRoutes = new HashSet<>();
    private boolean partial;
    private boolean unsafeLogging;
    private Instant modified = Instant.EPOCH;

    ExternalAccessCheck(Path root) { this.root = root; }

    // Output keys, labels and categories are program constants. Never emit input strings or exceptions.
    public static void main(String[] args) {
        try {
            if (args.length != 1 && !(args.length == 3 && args[1].equals("--psql")))
                throw new IllegalArgumentException();
            Path root = Path.of(args[0]).toRealPath();
            if (!Files.isDirectory(root)) throw new IOException();
            var check = new ExternalAccessCheck(root);
            check.report.put("schemaVersion",1);
            check.report.put("checkedUtc",Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
            check.config();
            check.switches(args.length == 3 ? args[2] : null);
            check.logs();
            check.report.put("partial", check.partial);
            StringJoiner json = new StringJoiner(",\n", "{\n", "\n}");
            check.report.forEach((key, value) -> json.add("  \"" + key + "\": "
                + (value instanceof String ? "\"" + value + "\"" : value.toString())));
            System.out.println(json);
        } catch (Exception e) {
            System.err.println("Check unavailable. Usage: java --source 21 ExternalAccessCheck.java ROOT [--psql ABSOLUTE_PATH]");
            System.exit(2);
        }
    }

    private Path local(String relative) throws IOException {
        Path path = root;
        for (Path part : Path.of(relative)) {
            path = path.resolve(part);
            if (Files.isSymbolicLink(path)) throw new IOException();
        }
        if (!path.toRealPath().startsWith(root)) throw new IOException();
        return path;
    }

    private String read(String relative) throws IOException {
        Path path = local(relative);
        if (!Files.isRegularFile(path) || Files.size(path) > 1024 * 1024) throw new IOException();
        Instant time = Files.getLastModifiedTime(path).toInstant();
        if (time.isAfter(modified)) modified = time;
        return Files.readString(path).replaceFirst("^\uFEFF", "").replace("\r\n", "\n").strip();
    }

    private static final Pattern UNSAFE = Pattern.compile(
        "(?is)\\b(?:log_format|access_log)\\s+[^;]*\\$(?:request\\b|request_uri\\b|uri\\b|args\\b|query_string\\b"
        + "|http_\\w+|cookie_\\w+|arg_\\w+|remote_user\\b)|\\baccess_log\\s+off\\s*;"
        + "|\\berror_log\\s+[^;]+(?<! emerg);");

    private void config() {
        String base = root.toString().replace('\\','/');
        Path templates = Path.of(System.getProperty("jdk.launcher.sourcefile")).resolveSibling("templates");
        boolean drift = false, missing = false;
        // Never execute nginx -T or follow directives from a site configuration.
        for (String name : List.of("nginx.conf","proxy.inc","security-headers.inc","frontend-mode.inc","maintenance.inc","mime.types")) {
            try {
                String text = read(name.equals("mime.types") ? "runtime/nginx/conf/mime.types" : "config/nginx/" + name);
                String active = text.replaceAll("(?m)^\\h*#.*$", "").strip();
                if (name.equals("mime.types")) {
                    if (!active.matches("(?s)types\\s*\\{[^{}]*}")) drift = true;
                } else if (name.equals("maintenance.inc")) {
                    if (!active.isEmpty() && !active.equals("return 503;")) drift = true;
                } else {
                    List<String> names = name.equals("frontend-mode.inc")
                        ? List.of("frontend-mode-embedded.inc","frontend-mode-external.inc") : List.of(name);
                    boolean match = false;
                    for (String source : names) {
                        String expected = Files.readString(templates.resolve(source)).replace("\r\n","\n")
                            .replace("{{MRR_URI_ROOT}}",base).strip();
                        if (source.equals("nginx.conf")) {
                            // Only the trusted release template may define safe literal labels.
                            boolean inMap = false;
                            for (String line : expected.lines().map(String::strip).toList()) {
                                if (line.equals("map $uri $mrr_log_route {")) inMap = true;
                                if (inMap && line.equals("}")) break;
                                if (inMap && line.endsWith("\";") && line.contains(" \"") && line.lastIndexOf('$') < line.indexOf('"'))
                                    safeRoutes.add(line.substring(line.indexOf('"')+1,line.length()-2));
                            }
                            if (!safeRoutes.contains("[route omitted]")) missing = true;
                        }
                        if (expected.equals(text)) match = true;
                    }
                    if (!match) drift = true;
                }
                if (name.equals("nginx.conf")) {
                    String global = "error_log " + base + "/logs/nginx/error.log warn;";
                    int globalIndex = active.indexOf(global);
                    if (globalIndex >= 0 && globalIndex < active.indexOf('{'))
                        active = active.substring(0,globalIndex) + active.substring(globalIndex + global.length());
                    if (!active.contains("error_log " + base + "/logs/nginx/error.log emerg;")) unsafeLogging = true;
                }
                if (UNSAFE.matcher(active).find())
                    unsafeLogging = true;
            } catch (Exception e) { missing = true; }
        }
        report.put("configMissing",missing);
        report.put("configDrift",drift);
        report.put("nginxTemplate", missing ? "UNKNOWN" : drift ? "DRIFT" : "MATCH");
        report.put("unsafeLogging", unsafeLogging);
        partial |= missing || drift;
        String gateway = "UNKNOWN", live = "UNKNOWN";
        Path prefix = root.resolve("runtime/nginx"), conf = root.resolve("config/nginx/nginx.conf");
        try {
            String wrapper = read("ops/services/mrr-gateway.xml").replaceAll("(?s)<!--.*?-->", "");
            String expected = "<arguments>-p \"" + prefix + "\" -c \"" + conf + "\" -g \"daemon off;\"</arguments>";
            gateway = wrapper.contains(expected) && wrapper.indexOf("<arguments>") == wrapper.lastIndexOf("<arguments>")
                ? "MATCH" : "DRIFT";
        } catch (Exception ignored) { /* Missing service evidence. */ }
        try {
            Instant configTime = modified;
            long pid = Long.parseLong(read("state/nginx.pid"));
            var info = ProcessHandle.of(pid).orElseThrow().info();
            Path executable = Path.of(info.command().orElseThrow());
            if (!executable.equals(prefix.resolve("nginx.exe"))) live = "MISMATCH";
            else if (configTime.isAfter(info.startInstant().orElseThrow())) live = "FILES_NEWER";
            else if (info.arguments().isPresent()) {
                live = Arrays.equals(info.arguments().get(), new String[]{"-p",prefix.toString(),"-c",conf.toString(),
                    "-g","daemon off;"}) ? "ARGS_MATCH" : "ARGS_DIFFER";
            } else live = "EXE_ONLY";
        } catch (Exception ignored) { /* No command line, pid or start time available. */ }
        report.put("gatewayArguments",gateway);
        report.put("liveProcess",live);
        partial |= !gateway.equals("MATCH") || !live.equals("ARGS_MATCH");
    }

    private static String flag(String value) {
        if (value == null) return "DEFAULT_OFF";
        return switch(value.strip().toLowerCase(Locale.ROOT)) {
            case "true","1","yes","on" -> "ON";
            case "false","0","off","no" -> "OFF";
            default -> "UNKNOWN";
        };
    }

    private void switches(String client) {
        String startup = "UNKNOWN", legacy = "UNKNOWN";
        try {
            Properties properties = new Properties();
            properties.load(new StringReader(read("config/application-prod.properties")));
            startup = flag(properties.getProperty("mrr.developer-mode.allowed"));
            legacy = flag(properties.getProperty("aes.id-card-query.legacy-encrypt-id-enabled"));
        } catch (Exception ignored) { /* No fallback to secrets or environment. */ }
        String overrides = "UNKNOWN";
        try {
            String wrapper = read("ops/services/mrr-backend.xml").toLowerCase(Locale.ROOT)
                .replaceAll("[-_.]", "");
            overrides = wrapper.contains("mrrdevelopermodeallowed")
                || wrapper.contains("aesidcardquerylegacyencryptidenabled")
                || wrapper.contains("springapplicationjson") ? "REVIEW" : "NOT_DETECTED";
        } catch (Exception ignored) { /* No service wrapper available. */ }
        report.put("wrapperOverrides",overrides);
        partial |= !overrides.equals("NOT_DETECTED");
        report.put("startupAllowed",startup);
        report.put("legacyEncryption",legacy);
        String database = "UNKNOWN", api = "UNKNOWN", sources = "UNKNOWN";
        if (client != null) {
            try {
                String row = settings(Path.of(client));
                if (!row.matches("[01][|][01][|][012]")) throw new IOException();
                database = flag(row.substring(0,1));
                api = flag(row.substring(2,3));
                sources = switch(row.charAt(4)) {
                    case '0' -> "EMPTY";
                    case '1' -> "CONFIGURED";
                    default -> "DEFAULT_LOOPBACK";
                };
            } catch (Exception ignored) { /* Never forward driver diagnostics. */ }
        }
        report.put("databaseRequested", client != null);
        report.put("databaseMode",database);
        report.put("databaseApi",api);
        report.put("allowedSources",sources);
        report.put("compatibilityReview", overrides.equals("REVIEW") || startup.equals("ON") || legacy.equals("ON")
            || database.equals("ON") || api.equals("ON"));
        partial |= startup.equals("UNKNOWN") || legacy.equals("UNKNOWN") || database.equals("UNKNOWN");
    }

    // Use a local least-privilege libpq profile. Only three enumerated flags leave PostgreSQL.
    private static String settings(Path client) throws Exception {
        if (!client.isAbsolute() || !Files.isRegularFile(client)
            || !client.getFileName().toString().matches("(?i)psql(?:\\.exe)?")) throw new IOException();
        String sql = """
            BEGIN READ ONLY;
            SET LOCAL statement_timeout = '3s';
            SET LOCAL lock_timeout = '1s';
            SELECT coalesce(max(enabled) FILTER (WHERE setting_key='developerModeEnabled'),0),
                   coalesce(max(enabled) FILTER (WHERE setting_key='developerModeApiAccessEnabled'),0),
                   coalesce(max(nonempty) FILTER (WHERE setting_key='developerModeAllowedSources'),2)
            FROM (SELECT setting_key,
                  (lower(trim(coalesce(setting_value,''))) IN ('true','1','yes','on','enabled'))::int AS enabled,
                  (coalesce(setting_value,'') ~ '[^[:space:]]')::int AS nonempty
                  FROM app.mr_system_settings
                  WHERE setting_key IN ('developerModeEnabled','developerModeApiAccessEnabled','developerModeAllowedSources')) s;
            ROLLBACK;
            """;
        var builder = new ProcessBuilder(client.toString(), "-X","-w","-qAt","-v","ON_ERROR_STOP=1",
            "-h","127.0.0.1","-c",sql).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        for (String key : List.of("PGUSER","PGDATABASE"))
            if (!env.getOrDefault(key,"").matches("[A-Za-z0-9_-]+")) throw new IOException();
        env.keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("PG") &&
            !Set.of("PGUSER","PGDATABASE","PGPORT","PGPASSFILE").contains(key));
        env.put("PGCONNECT_TIMEOUT","3");
        env.put("PGOPTIONS","-c default_transaction_read_only=on");
        Process process = builder.start();
        try (InputStream out = process.getInputStream()) {
            if (!process.waitFor(10,TimeUnit.SECONDS) || process.exitValue()!=0) throw new IOException();
            return new String(out.readNBytes(64),StandardCharsets.US_ASCII).strip();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }


    private static final List<String> ROUTES = List.of("legacyEncrypted","timestampEncrypted","searchPath",
        "patientPath","patientList","patientExport","idCardPageCandidate","logout");
    private static final Pattern MEMBER = Pattern.compile(
        "\\s*\"([a-zA-Z0-9_]++)\"\\s*:\\s*(?:\"([^\"\\\\\\x00-\\x1f]*+)\"|(-?[0-9]++(?:\\.[0-9]++)?))\\s*+");
    private static final Pattern SENSITIVE = Pattern.compile(
        "(?i)(?:[?&]|%3f|%26)[^\\s\"]{1,80}(?:=|%3d)|\\b(?:authorization|set-cookie|cookie|ticket|token|"
        + "access_token|password|secret|idcard|encryptid|bah|sjh|x-mrr-signature)\"?\\s*[:=]\\s*\"?[^\\s\",}]"
        + "|\\b(?:request|referrer|upstream):\\s*\"|(?<![0-9])[0-9]{17}[0-9x](?![0-9])"
        + "|/(?:idcard|getBAHByID|image|content|oss-image|patient)/(?!\\[redacted\\]|\\*)[^\\s\"/]+"
        + "|\"(?:origin|user_agent|forwarded_for|referer|http_referer)\"\\s*:\\s*\"(?!-?\")[^\"]"
        + "|\"https?://|\\bBearer\\s+\\S");
    private static final Pattern LOGGED_PATH = Pattern.compile(
        "\"uri\"\\s*:\\s*\"([^\"]++)\"|\"[A-Z]{1,16} ([^\"]++)\"");

    private boolean hasRawPath(String line) {
        var matcher = LOGGED_PATH.matcher(line);
        while (matcher.find()) {
            String path = matcher.group(1);
            if (path == null) {
                String request = matcher.group(2);
                int end = request.lastIndexOf(" HTTP/");
                if (end < 0) continue;
                path = request.substring(0,end);
            }
            if (!safeRoutes.contains(path)) return true;
        }
        return false;
    }

    private boolean legacyReview;
    private int invalidRows, auditRows, ambiguous, privacy, files, truncated, errors;
    private Instant first, last;

    private String route(String method,String uri) {
        if (method.equals("POST") && uri.equals("/api/v1/external/archive/logout")) return "logout";
        if (!method.equals("GET")) return null;
        if (uri.startsWith("/api/v1/search/getBAHByID/")) return "searchPath";
        if (uri.startsWith("/api/v1/patients/idcard/")) return "patientPath";
        if (uri.startsWith("/idcard/")) return "idCardPageCandidate";
        return switch(uri) {
            case "/api/v1/search/getBAHByEncryptIDLegacy" -> "legacyEncrypted";
            case "/api/v1/search/getBAHByEncryptID" -> "timestampEncrypted";
            case "/api/v1/patients" -> "patientList";
            case "/api/v1/patients/export/excel" -> "patientExport";
            default -> null;
        };
    }

    // Only accept flat scalar rows in the bundled audit format. Ambiguous or escaped input is not guessed.
    private boolean audit(String line) {
        if (!line.startsWith("{") || !line.endsWith("}")) return false;
        Matcher m = MEMBER.matcher(line);
        int at = 1;
        Map<String,String> fields = new HashMap<>();
        while (at < line.length()-1) {
            if (!m.region(at,line.length()-1).lookingAt() || fields.size() >= 48) return false;
            if (fields.put(m.group(1),m.group(2)==null ? m.group(3) : m.group(2)) != null) return false;
            at = m.end();
            if (at == line.length()-1) break;
            if (line.charAt(at++)!=',' || at == line.length()-1) return false;
        }
        String method = fields.getOrDefault("method","");
        String path = fields.getOrDefault("uri","");
        String status = fields.getOrDefault("status","");
        if (!method.matches("[A-Z]{1,16}") || path.isEmpty() || !status.matches("[1-5][0-9]{2}")) return false;
        Instant time;
        try { time = OffsetDateTime.parse(fields.getOrDefault("time","")).toInstant(); }
        catch (DateTimeException e) { return false; }
        if (first==null || time.isBefore(first)) first=time;
        if (last==null || time.isAfter(last)) last=time;
        auditRows++;
        int query = path.indexOf('?');
        String uri = query < 0 ? path : path.substring(0,query);
        String category = route(method,uri);
        if (category != null) {
            if (!category.equals("logout")) legacyReview = true;
            String key = category + "_" + status.charAt(0) + "xx";
            report.put(key, (int)report.get(key)+1);
        } else if (uri.endsWith("/*") || uri.equals("[route omitted]")) ambiguous++;
        return true;
    }

    private void line(String type, String line) {
        if (line.isBlank()) return;
        if (SENSITIVE.matcher(line).find() || hasRawPath(line)) {
            privacy++;
            String key = type + "PrivacyLines";
            report.put(key,(int)report.get(key)+1);
        }
        if (type.equals("audit") && !audit(line.strip())) invalidRows++;
    }

    // Per stream, read current file first, then newest archives. Bound decompressed bytes and line length.
    private void scan(String type, String name) {
        report.put(type+"PrivacyLines",0);
        List<String> paths = new ArrayList<>();
        paths.add("logs/nginx/"+name);
        try {
            if (Files.exists(root.resolve("logs/nginx/archive"), LinkOption.NOFOLLOW_LINKS)) {
                try (var entries = Files.list(local("logs/nginx/archive"))) {
                    var filenames = entries.map(p -> p.getFileName().toString())
                        .filter(s -> s.startsWith(name+".")).limit(4097).toList();
                    if (filenames.size()>31) truncated++;
                    filenames.stream().sorted(Comparator.reverseOrder()).limit(31).forEach(file -> {
                        if (file.matches(Pattern.quote(name)+"\\.[0-9]{8}-[0-9]{6}\\.gz"))
                            paths.add("logs/nginx/archive/"+file);
                        else errors++;
                    });
                }
            }
        } catch (IOException | UncheckedIOException e) { errors++; }
        int remaining = 32*1024*1024;
        for (String relative : paths) {
            if (remaining==0) { truncated++; break; }
            try {
                Path path = local(relative);
                if (!Files.isRegularFile(path)) throw new IOException();
                try (InputStream raw = Files.newInputStream(path);
                     var in = new BufferedInputStream(relative.endsWith(".gz") ? new GZIPInputStream(raw) : raw)) {
                    var row = new ByteArrayOutputStream();
                    boolean longRow = false;
                    while (true) {
                        int b = in.read();
                        if (b>=0 && remaining==0) { truncated++; break; }
                        if (b>=0) remaining--;
                        if (b<0 || b=='\n') {
                            if (longRow) invalidRows++;
                            else line(type,row.toString(StandardCharsets.UTF_8));
                            if (b<0) break;
                            row.reset();
                            longRow=false;
                        } else if (row.size()<32768) row.write(b);
                        else longRow=true;
                    }
                    files++;
                }
            } catch (IOException e) { errors++; }
        }
    }

    private void logs() {
        for (String route : ROUTES)
            for (int i=1;i<=5;i++) report.put(route+"_"+i+"xx",0);
        scan("audit","access-audit.jsonl");
        scan("access","access.log");
        scan("error","error.log");
        report.put("filesRead",files);
        report.put("fileErrors",errors);
        report.put("truncated",truncated);
        report.put("invalidRows",invalidRows);
        report.put("auditRows",auditRows);
        report.put("ambiguousRoutes",ambiguous);
        report.put("privacyLines",privacy);
        report.put("firstUtcDay", first==null ? "UNKNOWN" : first.atOffset(ZoneOffset.UTC).toLocalDate().toString());
        report.put("lastUtcDay", last==null ? "UNKNOWN" : last.atOffset(ZoneOffset.UTC).toLocalDate().toString());
        boolean incomplete = errors+truncated+invalidRows>0 || auditRows==0 || ambiguous>0
            || !"MATCH".equals(report.get("nginxTemplate")) || !"MATCH".equals(report.get("gatewayArguments"));
        report.put("countsIncomplete", incomplete);
        report.put("privacyReview", unsafeLogging || privacy>0);
        report.put("legacyReview",legacyReview);
        partial |= incomplete;
    }
}
