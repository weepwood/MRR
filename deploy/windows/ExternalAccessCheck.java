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
            if (args.length == 3 && args[0].equals("--analyze")) {
                Path input = Path.of(args[1]);
                if (!Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
                try (var stream = Files.newInputStream(input)) {
                    byte[] bytes = stream.readNBytes(65537);
                    if (bytes.length > 65536) throw new IOException();
                    save(Path.of(args[2]),new String(bytes,StandardCharsets.UTF_8),false);
                }
                return;
            }
            boolean run = args.length > 0 && args[0].equals("--run");
            int base = run ? 3 : 1;
            if (args.length != base && !(args.length == base+2 && args[base].equals("--psql")))
                throw new IllegalArgumentException();
            Path root = Path.of(args[run ? 1 : 0]).toRealPath();
            if (!Files.isDirectory(root)) throw new IOException();
            String json = collect(root,args.length == base ? null : args[base+1]);
            if (run) {
                Path parent = Path.of(args[2]).toRealPath();
                if (parent.startsWith(root)) throw new IOException();
                save(parent,json,true);
            } else System.out.println(json);
        } catch (Exception e) {
            System.err.println("Check unavailable. Verify arguments, input schema and permissions. See external-access-check.md");
            System.exit(2);
        }
    }

    private static void save(Path parent,String json,boolean collected) throws IOException {
        String review = new Review(json).render();
        Path folder = Files.createTempDirectory(parent,"MRR-check-");
        if (collected) Files.writeString(folder.resolve("check.json"),json,StandardOpenOption.CREATE_NEW);
        Files.writeString(folder.resolve("review.md"),"\uFEFF"+review,StandardOpenOption.CREATE_NEW);
        System.out.println(folder.getFileName());
    }

    private static String collect(Path root,String client) {
        var check = new ExternalAccessCheck(root);
        check.report.put("schemaVersion",1);
        check.report.put("checkedUtc",Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
        check.config();
        check.switches(client);
        check.logs();
        check.report.put("partial", check.partial);
        StringJoiner json = new StringJoiner(",\n", "{\n", "\n}");
        check.report.forEach((key, value) -> json.add("  \"" + key + "\": "
            + (value instanceof String ? "\"" + value + "\"" : value.toString())));
        return json.toString();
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
    // The offline input is a closed, flat v1 schema. Never render unknown fields or raw input.
    private static final class Review {
        private static final Pattern FIELD = Pattern.compile(
            "\\s*\"([a-zA-Z0-9_]{1,48})\"\\s*:\\s*(\"[a-zA-Z0-9_:.+-]{1,40}\"|0|[1-9][0-9]{0,8}|true|false)\\s*([,}])");
        private final Map<String,String> values = new HashMap<>();
        private final Set<String> checked = new HashSet<>();
        private final List<String> high = new ArrayList<>(), medium = new ArrayList<>();
        private final List<String> gaps = new ArrayList<>();
        private boolean incomplete;

        Review(String input) {
            String text = input.replaceFirst("^\uFEFF","").strip();
            require(text.startsWith("{"));
            Matcher m = FIELD.matcher(text);
            int offset = 1;
            do {
                require(m.region(offset,text.length()).lookingAt());
                require(values.put(m.group(1),m.group(2))==null);
                offset = m.end();
            } while (m.group(3).equals(","));
            require(offset==text.length());
            validate();
        }

        private static void require(boolean condition) {
            if (!condition) throw new IllegalArgumentException();
        }
        private String value(String key) {
            checked.add(key);
            return Objects.requireNonNull(values.get(key));
        }
        private int count(String key) { return Integer.parseInt(value(key)); }
        private boolean yes(String key) {
            String raw = value(key);
            require(raw.equals("true") || raw.equals("false"));
            return Boolean.parseBoolean(raw);
        }
        private String label(String key,String allowed) {
            String raw = value(key);
            require(raw.startsWith("\""));
            String s = raw.substring(1,raw.length()-1);
            require(s.matches(allowed));
            return s;
        }
        private String flagValue(String key) { return label(key,"ON|OFF|DEFAULT_OFF|UNKNOWN"); }
        private int hits(String route,int group) { return count(route+"_"+group+"xx"); }
        private long total(String route) {
            long n = 0;
            for (int i=1;i<=5;i++) n += hits(route,i);
            return n;
        }

        private void validate() {
            require(count("schemaVersion")==1);
            Instant.parse(label("checkedUtc","[0-9T:Z.\\-]+"));
            String first = label("firstUtcDay","UNKNOWN|[0-9+-]+");
            String last = label("lastUtcDay","UNKNOWN|[0-9+-]+");
            if (count("auditRows")==0) require(first.equals("UNKNOWN") && last.equals("UNKNOWN"));
            else require(!LocalDate.parse(first).isAfter(LocalDate.parse(last)));
            for (String key : List.of("configMissing","configDrift","unsafeLogging","databaseRequested",
                "compatibilityReview","countsIncomplete","privacyReview","legacyReview","partial")) yes(key);
            for (String key : List.of("filesRead","invalidRows","fileErrors","truncated","ambiguousRoutes")) count(key);
            require(count("privacyLines")==count("auditPrivacyLines")+count("accessPrivacyLines")+count("errorPrivacyLines"));
            long legacy = 0;
            for (String route : ROUTES) if (!route.equals("logout")) legacy += total(route);
            require(legacy+total("logout")+count("ambiguousRoutes")<=count("auditRows"));
            require(yes("legacyReview")==(legacy>0));
            require(yes("privacyReview")==(yes("unsafeLogging") || count("privacyLines")>0));
            String gateway = label("gatewayArguments","UNKNOWN|DRIFT|MATCH");
            String template = label("nginxTemplate","UNKNOWN|DRIFT|MATCH");
            require(template.equals(yes("configMissing") ? "UNKNOWN" : yes("configDrift") ? "DRIFT" : "MATCH"));
            String process = label("liveProcess","ARGS_MATCH|ARGS_DIFFER|FILES_NEWER|EXE_ONLY|UNKNOWN|MISMATCH");
            String wrapper = label("wrapperOverrides","UNKNOWN|REVIEW|NOT_DETECTED");
            String startup = flagValue("startupAllowed"), encryption = flagValue("legacyEncryption");
            String db = label("databaseMode","ON|OFF|UNKNOWN"), api = label("databaseApi","ON|OFF|UNKNOWN");
            String sources = label("allowedSources","EMPTY|CONFIGURED|DEFAULT_LOOPBACK|UNKNOWN");
            require(db.equals("UNKNOWN")==api.equals("UNKNOWN") && db.equals("UNKNOWN")==sources.equals("UNKNOWN"));
            require(yes("databaseRequested") || db.equals("UNKNOWN"));
            require(yes("compatibilityReview")==(wrapper.equals("REVIEW")
                || List.of(startup,encryption,db,api).contains("ON")));
            require(checked.equals(values.keySet()));

            if (!template.equals("MATCH") || !gateway.equals("MATCH") || !process.equals("ARGS_MATCH"))
                gaps.add("核对 WinSW 路径、网关进程、配置片段和最近一次成功重载。");
            if (!wrapper.equals("NOT_DETECTED") || startup.equals("UNKNOWN") || encryption.equals("UNKNOWN"))
                gaps.add("核对后端启动参数、配置覆盖和实际开关。");
            if (db.equals("UNKNOWN")) gaps.add("未核实数据库开关及来源名单。经授权使用只读查询或由管理员复核。");
            if (yes("countsIncomplete") || count("auditRows")==0 || count("filesRead")<3 ||
                count("fileErrors")+count("truncated")+count("invalidRows")+count("ambiguousRoutes")>0)
                gaps.add("补齐审计日志，核实通配路由、轮转归档和未覆盖的节点。");
            incomplete = !gaps.isEmpty() || yes("partial");
            if (!gateway.equals("MATCH") || !template.equals("MATCH") || !process.equals("ARGS_MATCH"))
                medium.add("网关配置或运行状态未确认。比对可信模板、代理和实际入口，未确认前保留旧接口。");
            if (yes("unsafeLogging")) high.add("日志配置命中风险规则。限制日志权限并逐条核对访问格式、HTTP 错误级别及审计开关。");
            if (count("privacyLines")>0) high.add("疑似敏感日志命中 " + count("privacyLines")
                + " 行（审计日志 "+count("auditPrivacyLines")+"、访问日志 "+count("accessPrivacyLines")
                +"、错误日志 "+count("errorPrivacyLines")+"）。先限制访问并保全证据，再核查归档和采集副本。");
            if (hits("logout",5)>0) high.add("注销 5xx 共 "+hits("logout",5)+" 次。按可能仍有效处理，核对撤销审计，在隔离环境验证重试和旧会话拒绝。");
            if (hits("logout",4)+hits("logout",3)>0) medium.add("注销有拒绝或跳转，核对 Cookie、代理与应用审计。");
            if (encryption.equals("ON")) high.add("配置允许无时间戳查询。立即核对例外、调用方和替代授权。");
            if (startup.equals("ON") && db.equals("ON") && api.equals("ON"))
                high.add("档案袋与开发者 API 开关同时开启。优先核实白名单、授权范围和实际放行记录。");
            else if (yes("compatibilityReview")) medium.add("存在兼容许可或配置覆盖，逐项核实启动许可、运行开关及来源范围。");
            if (legacy>0) medium.add("观察到旧入口或候选流量。先区分业务依赖、失败重试和页面访问。");
            if (incomplete) medium.add("证据不足，暂停退役。补齐下方核查项后重新分析。");
        }

        private String state(String key) {
            return switch(value(key)) {
                case "\"ON\"" -> "开";
                case "\"OFF\"" -> "关";
                case "\"DEFAULT_OFF\"" -> "文件未声明，默认关";
                default -> "未知";
            };
        }

        private void row(StringBuilder out,String route,String name,String next) {
            long sum = total(route);
            String decision;
            if (sum==0) decision = incomplete ? "证据不足，保留" : "未观察到，待签认";
            else if (hits(route,2)>0) decision = "已有 2xx，核实业务结果";
            else if (hits(route,4)==sum) decision = "仅见拒绝或其他 4xx，查来源";
            else decision = "有请求，核查失败和跳转";
            out.append("| ").append(name).append(" | ").append(sum);
            for (int i=1;i<=5;i++) out.append(" | ").append(hits(route,i));
            out.append(" | ").append(decision).append(" | ").append(next).append(" |\n");
        }

        String render() {
            String risk = !high.isEmpty() ? "高风险" : !medium.isEmpty() ? "中风险" : "低风险";
            StringBuilder out = new StringBuilder("# MRR 外部调阅现场复核\n\n");
            out.append("**").append(risk).append("**　").append(incomplete ? "证据不足" : "已取得标准检查项")
                .append("。仅供人工复核，未修改配置或停用接口。\n\n")
                .append("采集时间 ").append(Instant.parse(label("checkedUtc","[0-9T:Z.\\-]+")))
                .append("。有效审计记录 ").append(count("auditRows")).append(" 条，模糊路由 ")
                .append(count("ambiguousRoutes")).append(" 条，文件异常 ").append(count("fileErrors"))
                .append("，截断 ").append(count("truncated")).append("，无效行 ").append(count("invalidRows")).append("。\n\n");
            if (count("auditRows")>0) out.append("记录日期（UTC）从 ").append(LocalDate.parse(label("firstUtcDay","[0-9+-]+")))
                .append(" 至 ").append(LocalDate.parse(label("lastUtcDay","[0-9+-]+"))).append("，期间可能有缺口。\n\n");
            if (!high.isEmpty()) out.append("**暂停退役。** 先确认高风险项，整改并复测后再评估切换。\n\n");
            out.append("## 风险及整改建议\n\n");
            for (String item : high) out.append("- **高**　").append(item).append('\n');
            for (String item : medium) out.append("- **中**　").append(item).append('\n');
            for (String item : gaps) out.append("- 待核实　").append(item).append('\n');
            if (risk.equals("低风险")) out.append("- 本次样本未见重点风险，仍需复核实际生效配置和低频任务。\n");
            out.append("\n## 兼容模式关闭顺序\n\n")
                .append("启动许可（").append(state("startupAllowed")).append("），档案袋运行开关（")
                .append(state("databaseMode")).append("），开发者 API（").append(state("databaseApi"))
                .append("），无时间戳查询（").append(state("legacyEncryption")).append("）。\n\n")
                .append("来源名单").append(switch(value("allowedSources")) {
                    case "\"EMPTY\"" -> "为空，核实运行态是否拒绝所有兼容来源。";
                    case "\"CONFIGURED\"" -> "已配置，逐项复核来源范围和代理可信边界。";
                    case "\"DEFAULT_LOOPBACK\"" -> "使用默认回环范围，复核代理传递真实来源。";
                    default -> "尚未核实。";
                }).append("\n\n")
                .append("开关已关的保持关闭，未知项先核实。以下步骤须由院方确认依赖和回退窗口后执行。\n\n")
                .append("1. 开发者 API 先迁移到正式授权，单独关闭并验证无令牌请求被拒绝。\n")
                .append("2. 无时间戳查询独立核对例外，替换调用后关闭 Legacy，验证业务码 410。\n")
                .append("3. 迁移旧档案袋到 Ticket，逐系统验证授权范围、下载限制、注销重试，再收窄来源。\n")
                .append("4. 关闭档案袋运行开关，再撤销启动许可。验证旧入口拒绝、正式调阅正常。异常时暂停下一批，按已审回退方案恢复。\n\n")
                .append("## 旧接口退役清单\n\n")
                .append("| 入口 | 总数 | 1xx | 2xx | 3xx | 4xx | 5xx | 判断 | 处置 |\n")
                .append("|---|---:|---:|---:|---:|---:|---:|---|---|\n");
            row(out,"legacyEncrypted","GET getBAHByEncryptIDLegacy","优先清理无时间戳例外");
            row(out,"searchPath","GET getBAHByID/{idCard}","改用授权 POST，复核返回范围");
            row(out,"patientPath","GET patients/idcard/{idCard}","改用 POST patients/idcard");
            row(out,"patientList","GET patients","核实筛选依赖，改用 POST patients/query");
            row(out,"patientExport","GET patients/export/excel","改用 POST，核对导出权限与结果");
            row(out,"idCardPageCandidate","GET /idcard 页面候选","区分表单与深链，仅迁移明文深链");
            row(out,"timestampEncrypted","GET getBAHByEncryptID","保留至逐系统确认替代授权");
            out.append("\n保留注销及正式 Ticket 入口。注销共 ").append(total("logout"))
                .append(" 次，HTTP 2xx 共 ").append(hits("logout",2)).append(" 次。HTTP 状态不能证明业务成功。\n\n")
                .append("退役前须覆盖完整业务周期和低频任务，核实所有入口、调用方签认、权限拒绝及回退演练。零计数不能单独作为下线依据。\n");
            out.append("\n### 每个入口的验收项\n\n")
                .append("- [ ] 业务负责人已确认调用系统、低频任务和替代入口。\n")
                .append("- [ ] 接口负责人已验证结果范围、权限拒绝和审计记录。\n")
                .append("- [ ] 运维已核对全部入口节点、切换窗口和回退演练。\n")
                .append("- [ ] 切换后无未解释的旧请求或异常拒绝，已取得院方签认。\n");
            return out.toString();
        }
    }
}
