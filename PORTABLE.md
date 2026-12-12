# ERRS portable preview

Use a test shop and offline copies. Imported data is incomplete for accounting and inventory. Do not run a live shop on this preview.

## Run

With Java 21, run `java -jar errs.jar` from a writable directory. With a runtime bundle, use `./errs` or `errs.cmd` from the extracted folder. Use the same directory on each launch. Open http://127.0.0.1:8090/setup if a browser does not open. Set the ERRS_SETUP_TOKEN environment variable to a random secret before first launch. Enter it in Setup authorization, then remove it from the environment after setup. Create a first login and optionally name a new shop. The local profile binds to loopback and uses Spring Security. The initial account has full access. Complete setup before allowing other people access to this machine.

The database lives at `./data/shop.mv.db`. The first launch creates the schema, stock location and 13 default accounts. Review the accounts before testing financial operations. To back up or move the shop, stop ERRS with Ctrl+C and wait for shutdown. Copy the whole data directory and any documents. Use the same ERRS version and a runtime matching the destination platform. Protect these files with OS permissions and disk encryption. The embedded database contains unencrypted business records and the entire imported MDB including any legacy credentials. ERRS never uses those credentials for login.

## First-run import

After portable setup, ERRS signs in the new owner and offers to import a copy of autosdata.mdb or start empty. Close Autos2000 before making that copy. Import keeps your new owner and shop name. Only the first setup session can use this page. Skipping or completing the import closes it. If you skip, use the offline commands below to import into a separate directory later. Shops already imported through the command line go straight to login.

## Experiment mode

Run `java -jar errs.jar --experiment`, `./errs --experiment`, or `errs.cmd --experiment` with ERRS_SETUP_TOKEN set. Every launch starts with a new in-memory database, including first-owner setup and the import choice. In experiment mode the setup form is prefilled with a demo administrator (admin / password123) and the configured setup token so testing can click through; the prefill never appears outside experiment mode. Stopping ERRS discards the experimental shop. Use an ordinary launch to return to your saved shop. Do not combine this switch with a data directory or a server profile. Documents and cache files are outside the database and remain on disk.

## Offline exchange

Close Autos2000 and ERRS. Work from a consistent copy of the data MDB, separate from your live files. With a bundle, replace `java -jar errs.jar` with the launcher. Use absolute paths when running from outside the bundle directory.

```sh
java -jar errs.jar --import-mdb snapshot.mdb imported-shop
java -jar errs.jar --errs.data-dir=imported-shop
# Stop ERRS before exporting
java -jar errs.jar --export-mdb imported-shop reviewed.mdb
```

Use a new destination directory and a new output filename. Leave the shop name blank during imported account setup to keep the baseline. Import prints per-table counts. Missing required tables, linked tables, unsupported formats and invalid records can prevent import. An existing shop is never merged or replaced.

| Source | Available in ERRS |
|---|---|
| tblCustomers, tblVehicles | Selected identity, contact, address, vehicle and ownership fields |
| tblEmployees, tblVendors, tblParts | Selected master data |
| tblWorkorders, tblWOLabor, tblWOParts | Supported numeric orders, stored header totals and selected line fields |
| Remaining tables and fields | Original MDB retained for export only |

The historical view can omit orphan rows, nonnumeric keys, unsupported statuses and incomplete lines. Imported order headers retain source amounts separately from ERRS calculations. Historical orders allow complaint and recommendation edits. Other engine changes to these orders are blocked. No imported AR, AP, GL, stock balances, payment reconciliation or invoice reconstruction. Other reports can be incomplete.

Export needs the snapshot saved by import. It updates selected text fields on existing linked records using the mapping in AutosImport.java. Examples include customer names, vehicle VIN, vendor phone, employee phone, part notes and work-order complaint. New or deleted records, accounting changes, shop renames and unsupported business edits stop export with a list of affected tables. Login and permission changes stay local. Keep the ERRS database as the complete backup. Export checks the embedded source hash, writes a temporary file, reopens it and verifies mapped fields. Check output in an isolated copy of Autos2000 before relying on it. Native Autos2000 acceptance and full historical reconciliation are pending.

## Build and deployment

Run these commands from the repository with a full JDK 21. The initial Maven build needs network access. Runtime operation uses local assets.

```sh
./mvnw -Dtest=EnginePortableTest,EngineTransactionCleanupTest,EngineOnboardingTest clean package
java packaging/Bundle.java
```

The universal artifact is `target/errs.jar`. Build the optional `target/ERRS` runtime directory on each target OS and CPU. Use `mvnw.cmd` on Windows. Keep working shop data outside the build tree because Maven clean removes target. Browser launch can be disabled with `--errs.open-browser=false`.

For an existing provisioned MySQL-compatible ERRS server, set ERRS_DB_URL (jdbc:mysql), ERRS_DB_USER, ERRS_DB_PASSWORD and ERRS_SHOP_ID, then start with `--spring.profiles.active=server`. No server migrations are applied. The dev profile disables authentication and is for disposable local testing only.

The embedded schema adapts the ERRS DB 2.0 baseline through 0006 and application migrations 001–011. It includes the work-order charges, tax rate and invoice terms required by the Java engine. The MariaDB full-text index and binary collation options are omitted. H2 compatibility does not establish equivalent concurrency, queries or accounting across all modules.


## Automated builds

GitHub Actions runs Build ERRS for pushes, pull requests and manual runs. Open the successful workflow run and download the Java 21 JAR or a platform archive from Artifacts. Extract the downloaded artifact and its inner platform archive before launching. The jobs use generated fixtures and local disposable databases. They do not require a shop database or credentials.
