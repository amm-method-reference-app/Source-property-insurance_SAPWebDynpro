# Deployment

**Nothing in this document was performed.** No SAP NetWeaver system, NWDS or SAP JDK exists on this host. The only
deployment that was actually done is running the back end from the command line (see BUILD_AND_RUN.md).

## Intended topology (Not run)

```
Browser  ->  SAP NetWeaver AS Java 7.0x (Web Dynpro runtime, the 13 components)
                 |  in-process calls
             com.pi back end (jar or DC library) + Apache Derby embedded (folder on the server)
```

The Web Dynpro components call `com.pi.web.AppGateway`, which owns the services. The back end is plain Java 6 code and
needs only the Derby jar. Whether Derby may be embedded in the AS Java engine's class loader, or how a library is
packaged as a development component, was **not verified** against SAP documentation.

## Packaging plan

1. Build `build\classes` with `scripts\build.ps1` (Verified by execution) and package the back end classes as a jar.
   No jar packaging script exists yet; that step is **not done**.
2. In NWDS, create a library development component that contains the back end jar and the Derby jar.
3. Create each Web Dynpro component from its `.component.txt` design note, paste in the Java sources, and add the
   library as a used library.
4. Build the enterprise application archive in NWDS and deploy it with the engine's deployment tool.
5. Provide `config\pi.properties` and a writable database folder on the server, run `init` and `seed` once through the
   command-line tool on the server (or the same code from an admin component), and store the generated credential
   file outside the web root.

Steps 2 to 5 depend on NWDS and the engine and are Not run.

## Hardware and software requirements

Minimum requirements for NetWeaver 7.0x and NWDS were **not retrieved** (the SAP pages were unreachable). A real
request needs them from SAP's Product Availability Matrix and installation guide. The requirement figures in
ENVIRONMENT_REQUEST_DRAFT.md are placeholders.

## Rollback and cleanup

Undeploy the application archive, stop the engine's service for this application, and move the database folder
aside. For the local build, delete `build\` and, if wanted, `data\`, `local\` and `logs\` (all git-ignored).
