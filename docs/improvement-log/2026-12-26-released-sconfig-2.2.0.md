# Released sconfig instead of the fork

sconfig 2.2.0 carries `ConfigDocument.format` (ekrich/sconfig#655) for the JVM, Scala.js and Scala
Native, so every module depends on it from Maven Central. The fork bootstrap, its CI steps and the
guard waiting for `setKeepDetachedComments` (ekrich/sconfig#647) are gone: the document engine keeps
detached comments without that option.

## Refusals measured again

The 1,257 paths of the [2026-10-13 measurement](2026-10-13-release-scope-and-refusals.md), same
checkouts, `Verdict.of(bytes, name)` with default options on the JVM:

| verdict | 2026-10-13 | 2026-12-26 |
|---|---|---|
| refused | 310 (24.7%) | 67 (5.3%) |
| needs formatting | 869 | 911 |
| already formatted | 78 | 279 |

65 refusals are `NotHocon`, 2 are `NotUtf8`. `ConfigDocumentFactory.parseString` of lightbend/config
1.4.2 rejects the same 65. By repository: emqx 34, emqx-hocon 26, lagom 2 (archetype templates),
pekko-connectors 2, alpakka 2, akka 1 (Squid, Mosquitto and BIND configuration).

`docs/limitations.md`, the release notes and the page no longer list refusals of the resolving
render; the page's defect table is gone with them, because its rows all format.

sconfig 2.2.0 is built with Scala.js 1.23 and Scala Native 0.5.13, so both plugins move with it.
Scala.js 1.22 refuses to link it (`IRVersionNotSupportedException`).

**Look at again before a release:** mixed line endings in CRLF files that hold comments, and the
crash rate that made the Native CLI examine files one by one, last measured on Scala Native 0.5.12.
