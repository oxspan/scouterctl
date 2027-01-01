# Review of schemaVersion ownership

English | [한국어](ko/schema-version-review.md)

This review compares the `v1.2.0` tag with `develop` at `fc041db`. The refactor keeps the released file formats and CLI output unchanged.

## What needs a version field?

| Surface | Released behavior | Implementation |
| --- | --- | --- |
| New XLog manifests and rows | No version field. The manifest requires options and a checkpoint. | Keep one layout. Reject mixed headers and incomplete documents. |
| Released XLog captures | v1 resumes transactions, v2 supports read-only inspection, v3 also resumes profiles. | Keep the identifier at the legacy reader and preserve the layout on resume. |
| Context file | Both readers accept an absent field and default to `scouterctl.contexts/v1`. Both writers emit it. | Remove the value from `ContextConfig`. Accept absence and validate an explicit value in the JSON adapter. |
| Counter export checkpoint | Both readers require `scouterctl.counter-capture/v1` before loading chunks. | Keep the required field on disk. Remove it from `CounterCaptureManifest` and validate it at the file boundary. |
| CLI output | Success, error, XLog stream start and counter stream start have separate identifiers. Some payloads also have identifiers. | Preserve all released output. Let response encoders supply their own values. |

The output of `capture` illustrates why the file and response contracts must stay separate. A new transaction capture returns `data.schemaVersion = scouterctl.capture/v1`. Profile and service-name captures return `scouterctl.capture/v3`. None of those new manifests contain the field. The SQL summary identifier also belongs to an output payload. See [CLI contracts](cli-contract.md) and [capture compatibility](capture-compatibility.md).

## Compatibility checks

For each build, test a valid context with no saved connections and a valid incomplete counter checkpoint with no chunks. Change only the top-level field. Read the context with `context list` and the checkpoint with `CounterCaptureStore.load()` followed by `validate()`. The release and the refactored build produced the same results in all 20 cases. Reads left the document bytes unchanged.

| Field | Context | Counter checkpoint |
| --- | --- | --- |
| Missing | Accepted | INVALID_ARGUMENT |
| Expected v1 string | Accepted | Accepted |
| Unknown string, null or number | INVALID_ARGUMENT | INVALID_ARGUMENT |

The release, unmodified develop and refactored build each read files written by all three builds. With synthetic inputs, `context add` stdout, the saved context file and the saved counter checkpoint were byte-identical across builds. These checks do not cover third-party readers.

## Code boundaries

- `ContextJson.kt` validates explicit identifiers before constructing the model. Names, endpoints and the selected context remain domain checks.
- `CounterCaptureJson.kt` checks the required identifier before decoding the checkpoint. Invalid checkpoints fail before replacement.
- `cli/DocumentResponses.kt` assigns the public identifiers independently of storage. Capture responses use the requested mode.
- `LegacyCaptureJson.kt` handles released XLog headers and mappings. The reader never infers a missing identifier from the first row.
