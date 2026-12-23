# Network

Labels: **Verified by execution**, **Statically checked**, **Not run**.

## What this build opens

Nothing. The back end uses embedded Apache Derby through the `jdbc:derby:<folder>` URL, which starts no network
listener, and the command-line tool starts no server. A search of the application source found no `ServerSocket`,
`HttpServer` or `Socket` use (Statically checked). No port was opened during any run on this host (the runs were short
Java processes; no listening-port scan was taken, so this is a code finding, not a measurement).

| Item | Value |
|---|---|
| Listening ports in this build | None |
| Database access | In-process file access to `data\pidb` |
| Outbound connections at run time | None required. Tests and the CLI work offline |
| Outbound connections at setup | Downloads of the JDK, Derby, JUnit and Hamcrest from public sites, done once into `_tools-sapwebdynpro` |
| Credentials in configuration | None. Embedded Derby has no network login |

## Intended deployment (Not run)

On SAP NetWeaver AS Java the Web Dynpro application is served by the engine's HTTP service. The default HTTP port
number depends on the instance number and on the installation; **it was not verified from SAP documentation** (the
help pages could not be read, see TECHNOLOGY_RESEARCH.md), so none is stated here. For a training system:

- Bind the engine to the loopback address or an isolated lab network only.
- Put HTTPS in front if the lab network is shared. This was not configured or tested.
- The Derby database must stay inside the back-end process or a private folder. Never expose the folder through a
  share, because application permission checks do not protect the files.
- Do not connect the instance to real insurance, finance or identity systems; all data is synthetic.

## Firewall note

No firewall change was made or is needed for anything that was run here.
