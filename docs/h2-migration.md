# H2 Database Migration Tool

## Overview

`marauroa.tools.h2.H2LegacyMigration` is an explicit offline conversion tool for
migrating Marauroa H2 databases from version 1.4.198 to 2.5.252. It runs entirely
outside the application lifecycle.

**This tool has not migrated any production database.** It operates only on
explicitly supplied synthetic test fixtures or operator-provided copies.

## Prerequisites

- Java 21
- An explicitly built `Marauroa-<version>.jar` (or equivalent classpath containing
  compiled classes)
- H2 1.4.198 JAR (for the export step)
- H2 2.5.252 JAR (for the import step)
- The application server must be **completely stopped** before operating on its database

## Command grammar

### Export (old driver)

```
java -cp <old-driver-jar>:<marauroa-jar>:<other-deps> \
     marauroa.tools.h2.H2LegacyMigration \
     export \
     <owned-copy.mv.db> \
     <staging-dir> \
     1.4.198 \
     <jdbc-user> \
     [--allow-card-non-keywords]
```

- `<owned-copy.mv.db>`: absolute path to an **owned copy** of the source database
  (not the live production file). The source is opened read-only and must not
  change during export.
- `<staging-dir>`: a new, empty directory for export output. Must not contain
  the source file.
- `1.4.198`: required exact numeric version for the old driver. The tool verifies
  the actual loaded driver matches before writing any output.
- `<jdbc-user>`: the JDBC username (typically `sa`).
- `--allow-card-non-keywords`: optional. Appends `;NON_KEYWORDS=VALUE` to the JDBC
  URL only. This is the established card scratch workaround, not a general SQL
  compatibility mode.

**Password**: set the environment variable `H2_MIGRATION_PASSWORD` to the JDBC
password before running. It is never passed as a command-line argument and never
printed.

```bash
export H2_MIGRATION_PASSWORD=<jdbc-password>
```

### Import (new driver)

```
java -cp <new-driver-jar>:<marauroa-jar>:<other-deps> \
     marauroa.tools.h2.H2LegacyMigration \
     import \
     <staging-dir> \
     <new-target.mv.db> \
     2.5.252 \
     <jdbc-user> \
     [--allow-card-non-keywords]
```

- `<staging-dir>`: the same directory produced by the export step. Must contain
  a `script.sql` and a completed `source-manifest.properties` (`complete=true`).
- `<new-target.mv.db>`: absolute path for the new database file. Must **not** exist.
  The import creates it from scratch and never overlays an existing file.
- `2.5.252`: required exact numeric version for the new driver.

## Expected behavior

### On success

Export produces:
- `<staging-dir>/script.sql` — SQL dump of the entire source database
- `<staging-dir>/source-manifest.properties` — provenance manifest with
  `complete=true`, source and script SHA-256 hashes, schema signature, and
  logical table digests

Import produces:
- `<new-target.mv.db>` — the converted database opened successfully by H2 2.5.252
- `<staging-dir>/migration-report.properties` — written last, only on full success

### On failure

Any failure produces a non-zero exit code. No partial output is marked complete.
`migration-report.properties` is not created for a failed import. The source file
is never modified.

## Failure behavior and what NOT to do

If the tool exits non-zero, **stop** and investigate the error output before
proceeding. Do not:

- Retry import with different SQL mode flags or broad compatibility switches
- Use `Recover` to manufacture a database from a failed export
- Rewrite the SQL dump manually
- Delete and recreate the source database

A failure may indicate a dialect incompatibility that requires a renewed design
decision.

## Security and sensitivity

Export output (`script.sql`) contains all application rows, including account
credentials and character data. The tool applies owner-only file permissions
(`-rw-------`) where the platform supports POSIX permissions.

- Never commit the SQL dump, the staging directory, or any export output to version
  control.
- Keep staging output in protected local storage.
- Delete or archive staging output after the migration is validated and deployed.

## Output file permissions

The tool sets POSIX owner-only permissions (`rwx------` for the directory,
`rw-------` for files) where supported. On non-POSIX systems (e.g. Windows), this
step is skipped silently.

## Backup and deployment procedure (for a future operator)

1. **Stop the application server completely.**
2. **Back up** the production database file to a separate location before anything
   else.
3. **Copy** the production database to an isolated working location (`<owned-copy.mv.db>`).
   Do not use the production file directly.
4. Run the **export** command against the copy. Verify `complete=true` in the manifest.
5. Run the **import** command to produce `<new-target.mv.db>`. Verify the report.
6. **Validate** the new database independently before deploying it.
7. Only after validation: replace the production database with the new file and
   restart the server.
8. Keep the original backup until the new deployment is confirmed stable.

This tool and document do not authorize any in-place swap, server restart, or
production deployment. Deployment requires a separately authorized operator
decision.

## Supported old driver versions

- `1.4.198` (Marauroa fork)
- `2.2.220` (parent / Simple Server; probe only via locally built fork tool)

## Target version

- `2.5.252`

## Testing

The migration is verified by `H2LegacyMigrationTest` using genuine H2 1.4.198
fixture data captured by `LegacyH2FileCaptureTest`. Two isolated child JVMs are
launched (one per driver version) via `H2MigrationProcess`. No mocked H2 state,
no SQL fabrication, no cross-driver classpath sharing.

Required Maven system properties for tests (populated at `generate-test-sources`):

- `h2.driver.old` — path to H2 1.4.198 JAR
- `h2.driver.new` — path to H2 2.5.252 JAR
