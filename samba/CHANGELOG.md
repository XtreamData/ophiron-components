# Samba components: changes

## 3.0.2 (2026-12-19)

- Renamed to **ophiron-samba** (was talaxia-samba): Ophiron is Talaxia's new name. The components themselves are
  unchanged.
- To update a server that has talaxia-samba: in the Ops Center, **Components**, remove talaxia-samba, then add
  ophiron-samba (both carry the same components, so only one may be installed). Jobs already built keep running
  meanwhile, and saved jobs need no change.

## 3.0.1 (2026-12-05)

- tSambaPut: **Overwrite the remote file if it exists**, a new setting, on by default (as before). Off, a remote file
  that is there already stops the component instead of being replaced.
- tSambaFileProperties: the MD5 keeps its leading zeros (one starting with 0 had 31 characters and did not match
  other tools' MD5, 1 time in 16).
- tSambaConnection, tSambaDelete and tSambaFileProperties say what they do (they were described as "Gets files using
  File Transfert Protocol").

## 3.0.0 (2026-12-04)

- First package: tSambaConnection, tSambaPut, tSambaGet, tSambaList, tSambaDelete, tSambaFileProperties by
  bgunics-Talend (commit 88a227c, their version 3), with jcifs-ng 2.1.6.
- Fix: the components using tSambaConnection (*Use an existing connection*) connect to the connection's server instead
  of their own hidden Host ("Server_IP").
- The package carries jakarta-oro 2.0.8 (tSambaList's file masks), which no public repository has under the name the
  component gives it.
