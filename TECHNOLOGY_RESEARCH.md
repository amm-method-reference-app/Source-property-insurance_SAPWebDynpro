# Technology research

Request: UI / Front end, enterprise UI stack, **SAP Web Dynpro**, era **2005-2015**. Nothing was substituted.

## How the research was done, and what failed

- The web-search tool was used once (query: "SAP Web Dynpro for Java NetWeaver 7.0 NWDS Java version"). It returned
  **HTTP 400**. All later research used direct page fetches. No project source, data or credential was sent anywhere.
- Pages fetched (Wikipedia pages are secondary sources): Web Dynpro, SAP NetWeaver, SAP NetWeaver Application Server,
  SAP NetWeaver Portal, NetWeaver Developer Studio, ABAP, Java version history, Java SE, Java EE, Eclipse, Apache Derby,
  Windows 7, Windows Server 2008 R2, a SAP community post on Web Dynpro Java end of life, and the Maven Central
  directory listings for Derby 10.8.3.0 and JUnit 4.12. The Adoptium API was queried for the JDK build.
- Several SAP help pages, SCN wiki pages and an archived help frameset were unreachable or returned only a title.
  **Release-specific Web Dynpro Java and NWDS facts could therefore not be confirmed from SAP's own documentation.**
  Anything below from that area is labelled unverified.

## Facts used (each from a fetched page unless marked)

| Fact | Source type |
|---|---|
| Web Dynpro for Java appeared around 2003 and was in maintenance mode by about 2010 | Wikipedia, SAP community post |
| NetWeaver 2004 became available 2004-03-31; NetWeaver 7.0 ("2004s") on 2005-10-24 | Wikipedia |
| Java SE 5 2004-09-30; Java SE 6 2006-12-11; Java SE 7 2011-07-28; Java SE 8 2014-03-18 | Wikipedia (Java version history) |
| J2EE 1.4 2003-11-11; Java EE 5 2006-05-11; Java EE 6 2009-12-10 | Wikipedia |
| Eclipse 3.2 2006-06-26; Eclipse 3.6 2010-06-23 | Wikipedia |
| Java DB (Derby) was bundled with JDK 6 | Wikipedia |
| Derby 10.8.3.0 and JUnit 4.12 exist on Maven Central | Maven directory listings |

## Unverified or not found

- Exact JDK version used by each NetWeaver 7.0x support package (assumed Java 5 or 6 level for the server, from
  general knowledge, **not confirmed**).
- Exact NWDS release for each NetWeaver release, and the generated API names of Web Dynpro Java (`IPrivate...View`,
  `wdGet...Controller`, `IWDContextNode` versus `IWDNode`). The code marks these `UNVERIFIED WD4J API`.
- Derby 10.1 and 10.5 release dates (not needed for the build).
- SAP licensing terms for NetWeaver and NWDS. They are proprietary and were not accessed or bypassed.

## Choices that follow

| Layer | Era-intended profile | What this host actually used |
|---|---|---|
| UI | SAP Web Dynpro for Java on NetWeaver AS Java 7.0x, authored in NWDS | Source written, **not compiled or run** |
| Language level | Java 5 or 6 | Java 6 syntax (`-source 1.6 -target 1.6`) |
| JVM | Java 5/6 SAP JVM | Temurin OpenJDK 1.8.0_514 (host compatibility choice, not era-accurate) |
| Database | Era-typical SAP databases (not selected) | Apache Derby 10.8.3.0 embedded, because it is free, runs here, and was part of Java 6 as Java DB |
| Tests | JUnit 4 | JUnit 4.12 with Hamcrest 1.3 |
| Password storage | Not specified by the platform | PBKDF2WithHmacSHA1, 20,000 iterations, 256-bit key, 16-byte salt |

## Design consequence

Business rules and permission checks sit in the back end (`com.pi.*`), which does not depend on any SAP library. The
Web Dynpro layer is a thin client of that back end through `AppGateway`. That is why the back end could be genuinely
built and tested here while the Web Dynpro views could not.

## Licensing and support

SAP NetWeaver and NWDS are proprietary and were not downloaded. Web Dynpro for Java is documented as out of mainstream
development; this sample is for training and screenshots only.
