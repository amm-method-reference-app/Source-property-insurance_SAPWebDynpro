# Native bring-up on a real SAP NetWeaver / NWDS environment

Everything below is a plan for someone who has the SAP software. **None of it has been done** (Not run).

## Before you start

- Read `src\webdynpro\README-WEBDYNPRO.txt`. It lists the 36 places marked `UNVERIFIED WD4J API`.
- Expect import errors the first time. Names to confirm against your NWDS release: the context node and element types
  (`IWDContextNode` / `IWDContextElement` versus `IWDNode` / `IWDNodeElement`), the generated `IPrivate<View>` interfaces
  and `wdGet<Component>Controller()`, the message manager (`reportSuccess`, `reportWarning`, `reportError`), the action
  event type `IWDCustomEvent`, file upload and download elements, and used-component wiring.
- Keep the Java level at what the NetWeaver release supports. The source uses Java 6 syntax only. If your server runs
  Java 5, the source may need small changes (for example `@Override` on interface methods).

## Steps

1. Install the NWDS release that matches your AS Java release and open a new workspace.
2. Create a library development component with the back end jar and the Derby jar (`build\classes` packaged).
3. For each of the 13 areas, create a Web Dynpro component with the context, window, plugs and actions described in
   `<Area>.component.txt`, and lay out the view as in `<Area>View.layout.txt`.
4. Copy the five classes in `src\webdynpro\java\com\pi\web` into a Java library or into the components.
5. Copy each `<Area>Component.java` and `<Area>View.java` into the matching generated controller. Fix the generated
   API names. Compile.
6. Deploy to a lab engine, on a loopback or isolated network.
7. On the server, run the command-line tool once: `init`, then `seed`. Use `local\demo-credentials.txt` for the
   first sign-in, change the password when asked, and keep the file out of any web-visible folder.
8. Walk through the screens for each role, run the jobs from the Operations screen, and capture screenshots.

## What to record when you do this

Exact NetWeaver and NWDS versions and patch levels, JDK, OS, every changed API name, and the result of each screen. Add
the results to STATUS.md with labels, and change the README statement only after a real run.

## Known limitations of the written UI

- The "disabled while running" button state may not appear in the same round trip. The busy guard and the cleared inputs
  are the real protection against duplicate submissions.
- Menu entries are hidden by permission for convenience only. The back end refuses every call without the permission.
- CSV export is shown in a text area; file download wiring is marked unverified.
