# Versioning and compatibility

Decide which contract changes before choosing a version. A single command can use several contracts. For example, a successful profile capture returns a `scouterctl.result/v1` envelope whose data describes a `scouterctl.capture/v5` bundle. Updating the writer does not automatically change the envelope or the product major version.

| Contract | Keep the current version when | Change or review when |
| --- | --- | --- |
| [CLI release](releasing.md) | Internal refactoring, tests and documentation alone need no release | Follow the release workflow. Fixes request a patch, compatible features a minor, and breaking public changes a major. Leave `version.txt` to release automation. |
| [JSON results, errors and streams](cli-contract.md) | Adding optional fields that existing consumers can ignore without changing interpretation | Version the affected contract for removal, renaming, type, unit, meaning or event changes. Review new enum values explicitly. Preserve exit codes and document migration for breaking changes. |
| Versioned result payloads | Changes preserve the payload contract and any other use of the same DTO | Evaluate nested schemas separately, including profile SQL summaries, contexts and capture manifests. |
| [XLog bundles](capture-compatibility.md) and counter captures | Existing readers can decode and interpret the manifest and every page or chunk, including after resume | Change the affected format if an older reader would reject or misinterpret new bytes. Current strict readers can reject even an optional new field. Counter captures have their own identifiers. |
| Saved contexts | Existing clients can read, modify and save the configuration without losing information | Review field additions, changed defaults and semantic changes against strict readers. Plan an explicit upgrade path for incompatible changes. |
| [Collector support](supported-versions.md) | A change leaves the tested protocol and accepted releases intact | Verify new Collector releases and update the support list and checks together. A Collector release does not select a capture format. |

## Reviewing a change

1. Identify each consumer, including readers of stored data shared with CLI output. An optional field added only to a search result can keep the result schema. Emitting that field through a shared page DTO also requires checking old capture readers.
2. Check both directions. Test old data with the new reader and assess new data with the old reader. If older readers cannot consume it, use a distinct identifier they reject before reading pages. Document which clients can open new files.
3. Decide new writes, read operations and resume independently. A higher number does not imply more features. Keep the original format throughout resume. Reading or refusing a bundle must leave its files untouched. Never infer a format from page fields.
4. Update the affected contract, independent fixtures and compatibility matrix together. Cover missing and unknown capture identifiers, unsupported operations, and exact emitted fields. Document migration and removal plans in release notes before dropping supported behavior.
