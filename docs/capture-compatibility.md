# Capture compatibility

New XLog captures share one layout. Neither the manifest nor its JSONL rows carry a version field. Use the same CLI or a compatible newer reader to open them. **CLI 1.2.0 and earlier cannot read new bundles.** Preserve original directories when moving between releases. Counter exports and [command responses](cli-contract.md) have separate contracts.

## New captures

`manifest.json` contains the source, endpoint, query, options, checkpoint, page list, upstream coverage, sampling and timezone verification. A transaction checkpoint starts with these sections:

```json
{
  "options": {"includeProfiles": false, "includeServiceNames": false, "includeText": false},
  "checkpoint": {"cursor": {"bucketTime": 0, "txid": "0"}, "executionComplete": false, "lastFailure": null},
  "pages": []
}
```

All three options are required, including false values. The options describe what was requested even for an empty capture. Do not infer the mode from a sample row.

| Capture flags | Profile status | Offline commands |
| --- | --- | --- |
| None | not-requested | Resume validation only |
| `--include-profiles`, optionally `--include-text` | available or unavailable | inspect, search, summary and comparison |
| `--include-service-names` alone | not-requested | inspect search |

Pages contain one JSON object per line with `xlog`, `profileStatus`, `profile` and an optional `serviceName`. Metrics belong to the XLog. Missing values do not indicate measured zeros. A service-name capture stores a resolved name on the first row for each hash per page. Missing or conflicting mappings remain unresolved in search. Displaying stored text requires explicit permission through `--include-text`.

All new modes use a single writer lock, checksummed pages and atomic checkpoint replacement. Limits are 8 MiB per manifest, 16 MiB per page and 10,000 pages per bundle. The maximum page size is 100 for profiles and 5,000 otherwise. Resume with the original source, endpoint, query and options. The reader checks referenced pages before continuing. SHA-256 detects byte changes but does not authenticate the creator.

## Released files

Only legacy XLog captures use `schemaVersion`. The reader accepts the following released XLog identifiers.

| Identifier | Operations |
| --- | --- |
| `scouterctl.capture/v1` | Resume transactions with the original files list and plain XLog rows |
| `scouterctl.capture/v2` | Read-only profile inspection, search, summary and comparison |
| `scouterctl.capture/v3` | Same offline commands as v2 plus profile resume |

Reading never upgrades an existing bundle. Resuming v1 or v3 retains the original layout without adding metrics. Missing profile completeness reads as `unknown`. Compare current and legacy profile captures together. For an incomplete v2 capture, use its creating CLI or start a fresh directory with the intended query and `--include-profiles`. New results depend on Collector retention.

Unknown identifiers, mixed legacy and new headers, missing required sections and unsupported option combinations are rejected. Development-only identifiers were never released and have no migration path here. Keep those originals with the build that wrote them. Removing an identifier or editing a checkpoint by hand is unsafe.

## Evolution

Keep existing field meanings, types and units stable. Readers currently reject unknown stored fields. Review new options and fields against both reading and resume, including page rewrites. Document incompatible changes and a migration path before dropping released behavior. See [capture recovery](capture-recovery.md) and [profile completeness](profile-completeness.md).
