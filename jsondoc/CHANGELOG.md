# JSON document components: changes

## 17.1.2 (2026-12-19)

- Renamed to **ophiron-jsondoc** (was talaxia-jsondoc): Ophiron is Talaxia's new name. The components themselves are
  unchanged. Their palette folder is named the new way (Ophiron/Processing/JSON): Ophiron Web Studio 0.65.0 and later
  read only that name, so with 17.1.1 they did not show the components in Processing > JSON.
- To update a server that has talaxia-jsondoc: in the Ops Center, **Components**, remove talaxia-jsondoc, then add
  ophiron-jsondoc (both carry the same components, so only one may be installed). Jobs already built keep running
  meanwhile, and saved jobs need no change.

## 17.1.1 (2026-12-05)

- In the palette under Processing > JSON, a folder of their own (with Talaxia Web Studio 0.54.2 or later; under
  Processing > Transform before it).

## 17.1.0 (2026-12-05)

- First package: tJSONDocOpen, tJSONDocInput, tJSONDocInputStream, tJSONDocOutput, tJSONDocSave, tJSONDocMerge,
  tJSONDocDiff, tJSONDocExtractFields, tJSONDocTraverseFields by Jan Lolling, built from his source (commit 788bff5,
  version 17.1), with jlo-talendcomp-json 17.1 and its libraries. In the palette under Processing > Transform.
