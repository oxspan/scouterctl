package dev.scouterctl.cli

internal data class CommandGuide(
    val name: String,
    val description: String,
    val required: Set<String>,
    val optional: Set<String>,
    val example: String,
    val notes: List<String> = emptyList(),
) {
    val allowed: Set<String> get() = required + optional
}

private val connectionOptions =
    setOf("--host", "--port", "--user", "--context", "--timeout-ms", "--interactive", "--no-input")
private val windowOptions = setOf("--from", "--to", "--timezone", "--object-hash")
private val xlogOptions = windowOptions + "--date"
private val pagingOptions = setOf("--page-size", "--max-pages")
private val offlineOptions = setOf("--include-text", "--no-input")
private val connectionNotes = listOf(
    "Connection options override a saved context; otherwise host/port default to 127.0.0.1:6100.",
    "Provide an account with --user or a saved context. Use " +
        "SCOUTERCTL_PASSWORD, or --interactive for hidden terminal input.",
)
private const val WINDOW_EXAMPLE =
    "--date 20261101 --from 2026-11-01T00:00:00Z --to 2026-11-01T00:01:00Z --timezone UTC --object-hash 42"

internal val commandGuides = listOf(
    CommandGuide(
        "doctor",
        "Check Collector connectivity and authentication.",
        emptySet(),
        connectionOptions,
        "doctor --host localhost --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "auth login",
        "Check credentials without saving a password.",
        emptySet(),
        connectionOptions,
        "auth login --host localhost --user reader --interactive",
        connectionNotes,
    ),
    CommandGuide(
        "context add",
        "Save a named connection without its password.",
        setOf("--name", "--user"),
        setOf("--host", "--port", "--no-input"),
        "context add --name local --host localhost --user reader",
    ),
    CommandGuide(
        "context list",
        "List saved connections and the selected context.",
        emptySet(),
        setOf("--no-input"),
        "context list",
    ),
    CommandGuide(
        "context use",
        "Select a saved connection.",
        setOf("--name"),
        setOf("--no-input"),
        "context use --name local",
    ),
    CommandGuide(
        "collector status",
        "Read Collector status.",
        emptySet(),
        connectionOptions,
        "collector status --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "collector config",
        "Read safe Collector settings; optionally select an exact key.",
        emptySet(),
        connectionOptions + "--key",
        "collector config --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "agent status",
        "Read Agent JVM and runtime status.",
        setOf("--object-hash"),
        connectionOptions,
        "agent status --object-hash 42 --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "agent config",
        "Read safe Agent settings; optionally select an exact key.",
        setOf("--object-hash"),
        connectionOptions + "--key",
        "agent config --object-hash 42 --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "agent active-requests",
        "Snapshot currently active requests on one Agent.",
        setOf("--object-hash"),
        connectionOptions + "--include-text",
        "agent active-requests --object-hash 42 --user reader --no-input",
        connectionNotes +
            "--include-text reveals service and thread names; SQL, client IP and login values are excluded.",
    ),
    CommandGuide(
        "agent thread-dump",
        "Read a live Agent thread dump as a JSON array of lines.",
        setOf("--object-hash"),
        connectionOptions,
        "agent thread-dump --object-hash 42 --user reader --no-input",
        connectionNotes +
            "The dump contains raw diagnostic text, including thread names and stack traces; review before sharing.",
    ),
    CommandGuide(
        "object list",
        "List live objects, or recorded objects for --date.",
        emptySet(),
        connectionOptions + "--date",
        "object list --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "counter list",
        "List available real-time counters for an object.",
        setOf("--object-hash"),
        connectionOptions,
        "counter list --object-hash 42 --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "counter get",
        "Read one exact real-time counter.",
        setOf("--object-hash", "--counter"),
        connectionOptions,
        "counter get --object-hash 42 --counter Cpu --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "counter history",
        "Stream stored counter values for a dated window.",
        xlogOptions + "--counter",
        connectionOptions,
        "counter history $WINDOW_EXAMPLE --counter Cpu --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "counter export",
        "Export stored counters in resumable chunks.",
        windowOptions + setOf("--counter", "--directory"),
        connectionOptions + setOf("--resume", "--chunk-minutes", "--max-chunks"),
        "counter export --from 2026-11-01T00:00:00Z --to " +
            "2026-11-01T00:01:00Z --timezone UTC --object-hash 42 --counter Cpu " +
            "--directory counters --user reader --no-input",
        connectionNotes +
            "Use the same query and directory with --resume; chunk boundaries split at Collector midnight.",
    ),
    CommandGuide(
        "xlog search",
        "Stream XLogs for a local time window from one storage partition.",
        xlogOptions,
        connectionOptions + pagingOptions + setOf("--include-text", "--storage-date"),
        "xlog search $WINDOW_EXAMPLE --user reader --no-input",
        connectionNotes,
    ),
    CommandGuide(
        "profile get",
        "Read one stored transaction profile.",
        setOf("--date", "--txid"),
        connectionOptions + setOf("--include-text", "--group-sql"),
        "profile get --date 20261101 --txid 123 --user reader --no-input",
        connectionNotes + "Use --group-sql for SQL hash aggregates; --include-text is still required for statements.",
    ),
    CommandGuide(
        "capture",
        "Save a resumable XLog capture, optionally including profiles.",
        xlogOptions + "--directory",
        connectionOptions + pagingOptions +
            setOf("--resume", "--include-service-names", "--include-profiles", "--include-text", "--max-total-pages"),
        "capture $WINDOW_EXAMPLE --directory capture --user reader --no-input",
        connectionNotes + listOf(
            "--include-text requires --include-profiles. Text can contain sensitive values.",
            "--include-service-names stores potentially sensitive service names without profiles, SQL or error text.",
            "Use the same query and directory with --resume. Profile capture defaults to page size 25, maximum 100.",
            "--max-total-pages requires --include-profiles and extends this " +
                "invocation's budget up to 10000 pages without repeated resume scans.",
        ),
    ),
    CommandGuide(
        "inspect",
        "Read a captured profile offline.",
        setOf("--directory", "--txid"),
        offlineOptions + "--group-sql",
        "inspect --directory capture --txid 123",
        listOf("Use --group-sql for SQL hash aggregates; --include-text requires stored text."),
    ),
    CommandGuide(
        "inspect search",
        "Search captured requests offline.",
        setOf("--directory"),
        offlineOptions +
            setOf("--limit", "--min-elapsed-ms", "--errors-only", "--service-hash", "--service-name"),
        "inspect search --directory capture --errors-only",
        listOf("--service-name requires --include-text and stored dictionary text."),
    ),
    CommandGuide(
        "inspect summary",
        "Summarize captured services offline.",
        setOf("--directory"),
        offlineOptions + setOf("--limit", "--sort"),
        "inspect summary --directory capture --sort elapsed",
    ),
    CommandGuide(
        "inspect compare",
        "Compare baseline and candidate captures offline.",
        setOf("--before", "--after"),
        offlineOptions + "--limit",
        "inspect compare --before baseline --after candidate",
    ),
).associateBy { it.name }
