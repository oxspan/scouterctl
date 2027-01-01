# Capture recovery

Capture commits one complete page at a time. If the connection fails while reading the next XLog page or its profiles, the manifest retains the last committed cursor. Resume the same directory with the original endpoint, object, date, time range, page size, and profile/text options:

```sh
scouterctl capture --object-hash 123456 --date 20261107 \
  --from 2026-11-07T09:00:00Z --to 2026-11-07T09:10:00Z --timezone UTC \
  --include-profiles --directory captures/incident-001 --resume --no-input
```

Replace the example query with the values used to create your capture and use the same password input method. The CLI reconnects and authenticates for each invocation. It does not automatically retry or wait for the Collector to restart.

## After an interruption

1. Restore access to the same Collector and its data directory. Check the connection with `doctor`.
2. Rerun the capture command with `--resume`. Do not delete or modify the manifest or referenced page files.
3. Check the exit code and completion fields. A profile capture can finish reading XLogs while profiles remain unavailable; another resume retries those profiles.

A closed transport can report `IO_ERROR` (exit 10), whereas a refused connection or timeout reports `CONNECTION_FAILED` (exit 5). Exit 10 can also mean a local file or integrity failure: preserve the capture and inspect the error before retrying. A damaged referenced page must be rejected, not silently repaired. In profile captures, `lastFailure` records a handled capture failure and clears after successful resume.

Pages that were already committed are validated before resume. An incomplete page is fetched again, including profiles already read but not committed. Temporary files not referenced by the manifest are not evidence. Repeating resume on a complete capture preserves its data.

## Local file failures on Windows

Windows can deny an atomic file replacement while another program holds the destination open. The CLI briefly retries access-denied replacements, preserving the committed file and the atomic replacement operation. Persistent denial still returns `IO_ERROR` (exit 10); other filesystem failures are not retried. An access-denied error can also mean insufficient permissions.

The message distinguishes local file I/O from Collector transport I/O and includes a safe exception category, for example `Local file I/O failed (AccessDeniedException)`. The category identifies the failure reported by Java; it does not establish which process denied access or prove an antivirus cause. Raw paths and operating-system error messages are excluded. Other categories are `NoSuchFileException`, `FileAlreadyExistsException`, `AtomicMoveNotSupportedException`, `FileSystemException`, and `IOException`. Error codes and exit codes are unchanged; scripts should use the error code rather than matching message text.

Close programs using the capture and check its path, permissions and available disk space. If the directory contains a valid committed manifest, rerun the original command with `--resume` after correcting the cause. If the first manifest could not be committed, preserve that directory and start a new capture in an unused directory. Do not promote a `.partial` file to a manifest or remove referenced pages to force recovery.

## Recovery limits

Recovery preserves the records available in the fixed query window and the committed capture. It cannot recover telemetry that an agent or Collector lost during an outage, expired retention, deleted databases, or sampled requests. `executionComplete` does not certify complete upstream traffic; `upstreamCoverage` and `sampling` remain `unknown`.

## Supported formats and testing

All new XLog captures use the same options and checkpoint layout. Legacy v1 and v3 captures resume in place. Existing v2 captures remain readable but cannot be resumed; use the creating CLI version or start a new profile capture. See [capture compatibility](capture-compatibility.md).

Contributors can reproduce actual Collector stop/restart with the [restart recovery task](testing.md#collector-restart-recovery).
