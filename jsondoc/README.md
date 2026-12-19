# JSON document components (tJSONDoc)

**tJSONDocOpen, tJSONDocInput, tJSONDocInputStream, tJSONDocOutput, tJSONDocSave, tJSONDocMerge, tJSONDocDiff,
tJSONDocExtractFields, tJSONDocTraverseFields** by Jan Lolling
([jlolling/talendcomp_tJSONDoc](https://github.com/jlolling/talendcomp_tJSONDoc), Apache License 2.0): a JSON document
held in the job, built from rows, read as rows (with JsonPath), compared, merged and saved. In the palette under
Processing > JSON (Processing > Transform with a studio older than 0.54.2).

The package is built from the author's source at a fixed commit (`788bff5`, version 17.1) with his own build (Maven, his
cimt-talendcomp plugin), which compiles his library `jlo-talendcomp-json` and puts it and its libraries (Jackson 2.13,
JsonPath 2.8, json-schema-validator 1.0.81...) in the components; the package carries them all. No change is made to
the components. tJSONDocValidationInput, which the author's build leaves out, is not included.

| Component | Does |
| --- | --- |
| tJSONDocOpen | Starts a document: empty object or array, JSON text, a file, or a column of the input rows; can validate it with a JSON Schema |
| tJSONDocInput | Reads a part of a document (`$.orders`) as rows, one column per attribute |
| tJSONDocInputStream | Reads a large JSON file object by object, as a stream |
| tJSONDocOutput | Writes its input rows into a document, as objects, values or arrays, with parent and child levels |
| tJSONDocSave | Writes the document to a file, a column or the job's output (pretty print, validation) |
| tJSONDocMerge | Merges one document's objects into another's, by keys |
| tJSONDocDiff | One row per difference between two documents (path, both values) |
| tJSONDocExtractFields | Reads a JSON column of the input rows into columns |
| tJSONDocTraverseFields | Every simple value of a document (or a part), with its path |

The components that work on a document (tJSONDocInput, tJSONDocOutput, tJSONDocSave...) name it by the component that
holds it, in their first setting (JSON Document): a tJSONDocOpen, or another tJSONDoc component.

Needs Ophiron Web Studio 0.54.1 or later: before it, adding these components to a job broke the settings panel.
