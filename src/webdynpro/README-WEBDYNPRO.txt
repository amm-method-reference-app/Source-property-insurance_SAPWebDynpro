PROPERTY INSURANCE - SAP WEB DYNPRO FOR JAVA UI LAYER
=====================================================

STATUS: SOURCE-COMPLETE, NOT COMPILED, NOT RUN.
This layer was written on a host without SAP NetWeaver, NetWeaver Developer Studio (NWDS) or a SAP JDK. Nothing in
src/webdynpro has been compiled, deployed or executed. Expect compile errors and API name differences on first import
into NWDS. Every place where an API name was not certain is marked "UNVERIFIED WD4J API: confirm in NWDS".

The back end under src/main/java/com/pi is unchanged. It is the only place where business rules and permission checks
live. The Web Dynpro layer makes no authorization decision: every action calls the back-end service with the session
token, and the service checks the permission itself. Menu entries are hidden for convenience only.

Java level: Java 6 syntax only (no lambdas, no diamond, no try-with-resources, no String switch, no streams).


1. COMPONENT MAP
----------------
Java support classes (package com.pi.web, in src/webdynpro/java/com/pi/web). No WD imports except in the two adapters.
  AppGateway     Owns one Ctx and all services. Login, logout, token, every service call. Converts PiException to
                 UiException with the user message; unexpected errors are logged and replaced by a generic message.
                 Static factory AppGateway.open(File projectRoot). Shared singleton via AppGateway.shared().
  WdAdapter      The only class that touches IWDContextNode and IWDContextElement. Fills tables, reads and writes
                 attributes, formats money columns.
  ViewSupport    Thin helper for views: busy guard, Ui.SubmitEnabled flag, messages, context shortcuts.
  SessionAware   Interface of components that hold a session (setSession, getSession).
  SessionListener  Implemented by the Shell; Login calls it when the session changes.

Components (src/webdynpro/components/<Area>/). Each has <Area>.component.txt (design note), <Area>Component.java (lifecycle and
session holder), <Area>View.java (view controller with onAction handlers) and <Area>View.layout.txt (layout note).
  Login          Login form, forced and voluntary password change, logout.
  Shell          Root. Navigation by permissions, status bar (connection, user), message area, session distribution.
  Customers      Search, create, update, properties, history.
  Policies       Search, quote, bind, endorse, cancel, reinstate, renew.
  Underwriting   Referrals, decisions, moratoria, risk evaluation, worksheet.
  Claims         Search, file, assign, activities, reserve, payments, fraud flag, recovery, settle, close.
  Billing        Receipts, refunds, payment plans, balance, open invoices, transactions.
  Reinsurance    Treaties list, create, activate and deactivate, cessions, utilisation.
  Documents      Upload (2,000,000 byte limit, content type choice), list, download, correspondence generate and list.
  Workflow       Tasks list, create, complete; notifications, mark read.
  Reports        Filter form, report list, result tables, CSV export into a text area.
  Administration Users, create user, activate and deactivate, reset password, settings, rating factors, system info,
                 audit search, job history, error log.
  Operations     Run one job or the whole batch sequence, show results.

Each component's main controller file states "SOURCE-COMPLETE, NOT RUN" in its header.


2. DATA AND SESSION FLOW
------------------------
- The user signs in through Login. AppGateway.login returns a UiSession that wraps the opaque token. Login publishes it
  to the Shell, which pushes it to every area component through SessionAware.
- Views read the session from their component controller. They never store a password. LoginView clears the password
  attributes after every attempt, success or failure.
- Table nodes are filled from back-end Row lists. Column names equal the SQL aliases of the service queries. Money is
  long cents in the back end and shown as currency text; amounts typed by the user are passed as text and parsed by the
  back end helper (Money.parse, Money.parsePositive). Dates are yyyy-MM-dd text.
- Temporary passwords (create user, reset password) appear once in the user message. They are not logged, not stored in
  the context and not written to any file.
- Errors: a PiException message is safe for users and is shown as is. Any other exception is logged server-side with
  AppLog and the user sees a generic message. Stack traces never reach the browser.
- Duplicate submission: ViewSupport.run() refuses a re-entrant call and sets Ui.SubmitEnabled to false while the call
  runs. Buttons bind "enabled" to that attribute. Web Dynpro renders after the action returns, so the disabled state may
  not be visible during the same round trip; the busy guard, cleared inputs after create actions and back-end
  duplicate rules are the real protection.


3. UNVERIFIED WD4J APIS (confirm in NWDS)
-----------------------------------------
Search the tree for the phrase "UNVERIFIED WD4J API". Groups:
  a) WdAdapter: IWDContextNode.getChildNode(name, LEAD_SELECTION), getCurrentElement, createElement, addElement,
     removeAllElements, setLeadSelection, size, bindElement; IWDContextElement.getAttributeValue and setAttributeValue.
     These are the dynamic context APIs. If your NWDS version generates typed node accessors, replace the adapter body.
  b) ViewSupport: IWDMessageManager reportSuccess, reportWarning and reportError (some releases name the error call
     reportException); the cast of the generated context root to IWDContextNode; IWDViewController.getComponent()
     .getMessageManager().
  c) Generated names in each view and component: IPrivate<View>, IPrivate<View>.IContextNode, wdGetContext(),
     wdGetAPI(), wdGet<Area>Controller(), and the IWDCustomEvent action signature. Real NWDS projects generate these
     from the view's metadata and may use different method names or require the logic in a generated class skeleton.
  d) Lifecycle hooks wdDoInit and wdDoExit in every component and view.
  e) Binary context attributes with FileUpload and FileDownload UI elements (Documents), including how the file name
     and content type are exposed.
  f) Used-component wiring in the Shell (ShellComponent.register and the public interfaces): in a real project the
     objects come from the generated used-component API.

The package names com.pi.wd.<area> and the IPrivate / IPublic types in the .java files are placeholders until the
components are created in NWDS.


4. HOW IT WOULD BE DEPLOYED
---------------------------
1. Create a Web Dynpro project in NWDS (Java EE 5 / NetWeaver 7.x). Create one Development Component (DC) per component:
   Shell, Login, Customers, Policies, Underwriting, Claims, Billing, Reinsurance, Documents, Workflow, Reports,
   Administration, Operations. Define Shell as the application and the others as used components.
2. Put the back end (src/main/java/com/pi) and src/webdynpro/java/com/pi/web in a library DC, or in a shared Java library
   that every component DC references, so the gateway is a single instance per server node.
3. Create each component in NWDS with the view context, windows and plugs described in <Area>.component.txt and
   <Area>View.layout.txt, then copy the logic from <Area>View.java and <Area>Component.java into the generated
   skeletons.
4. Database: the gateway opens the back-end database with Database.open(dir, false) and AppConfig.load. On NetWeaver the
   database location and settings come from pi.properties; set the system property pi.home to the folder that contains
   the project root (AppGateway.resolveProjectRoot reads it, default is the working directory). The config folder under
   the project root must hold pi.properties, or the template that AppConfig.load falls back to. A JNDI datasource is not
   wired. The embedded database driver (Derby) jar must be on the library path.
5. Build and deploy the EAR with the NetWeaver deployment tools, then start the Shell application.
6. The first administrator account is created by the back end's own seeding and setup code (see src/main/java/com/pi/seed
   and com.pi.cli), not by this layer. src/webdynpro defines no account, secret or demo credential, and the seeding
   path must be reviewed before any non-demo deployment.


5. WHAT IS NOT IMPLEMENTED
--------------------------
- No real NWDS metadata (component, view, window and context XML in valid NWDS format). The .component.txt and .layout.txt files
  are plain-text design notes.
- No compilation, no unit tests, no integration tests, no UI test scripts.
- No theming, no internationalisation (texts are English literals), no accessibility review.
- No JNDI or data source lookup; the embedded database is opened directly through the gateway.
- No dropdown value lists loaded from the database (roles, templates, territories); the layout notes name the values.
- No paging of large result sets beyond the search limit the back end applies.
- Document upload and download rely on unverified FileUpload and FileDownload bindings.
- Back-end methods not exposed because they are job-internal or take a Principal: PolicyService.expireOverdue,
  PolicyService.renewPolicy(Principal, long), ClaimService.screenForFraud, ClaimService.reviewReserves,
  BillingService.paymentReminders, AuthService.adminResetPassword. The jobs call them through JobService.
- No session timeout handling in the browser beyond the back end's sliding expiry; an expired token produces the
  back end's "please sign in" message and the Shell shows the Login area on the next refresh.
