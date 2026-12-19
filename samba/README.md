# Samba components

**tSambaConnection, tSambaPut, tSambaGet, tSambaList, tSambaDelete, tSambaFileProperties**: files on Windows and Samba
shares (SMB 2 and 3), by bgunics-Talend ([bgunics-talend/tSamba](https://github.com/bgunics-talend/tSamba), Apache
License 2.0), with the jcifs-ng library. In the palette under Internet > Samba.

They are packaged as their author published them (commit `88a227c`, version 3), with Ophiron's fixes (`patches/`):

- `connection-host.patch`: with *Use an existing connection*, the components took the server from their own hidden
  Host setting (`"Server_IP"`), so they could not use tSambaConnection; they now take the connection's.
- `descriptions-overwrite.patch`: tSambaPut's *Overwrite the remote file if it exists* (it always replaced the file);
  the descriptions of tSambaConnection, tSambaDelete and tSambaFileProperties.
- `md5-leading-zero.patch`: tSambaFileProperties' MD5 lost its leading zeros.

| Component | Does |
| --- | --- |
| tSambaConnection | Opens a connection (host, domain, user, password) the others can use (*Use an existing connection*) |
| tSambaPut | Copies a local file (or a stream) to the share; can make the remote folder; replaces a file that is there, unless *Overwrite the remote file if it exists* is off |
| tSambaGet | Copies a file of the share to a local file (or to a stream, `INPUT_STREAM`) |
| tSambaList | Iterates on the files and/or folders of a share's folder, with masks, sorting and subfolders, as tFileList (`CURRENT_FILE`, `CURRENT_FILEPATH`, `NB_FILE`...) |
| tSambaDelete | Deletes a file (or an empty folder) of the share |
| tSambaFileProperties | One row with a file's path, size, modification time and, if asked, MD5 |

Settings to know:

- **Share** (*Shared directory*) is the share's name; **Remote file** is the path in it (`in/report.txt`). tSambaList's
  **Remote directory** is both: `"share/in"`.
- **Domain**: the Windows domain, or the server's workgroup for a local account.
- Advanced settings: **Jcifs config** takes jcifs-ng settings as key and value (for example
  `"jcifs.smb.client.minVersion"` `"SMB1"` for an old server that speaks SMB 1 only); **Enable debug mode** logs
  jcifs-ng's exchanges. The SOCKS proxy settings apply to the whole job (they are Java system properties).

Not included (not finished by the author): tSambaFileCopy, tSambaWaitForFile.
