# Model file deletion safety — containment on the real device filesystem

Status: **PARTIALLY_COMPLETED** (task R9). The filesystem premise behind the fix is now validated on
the device; the application code itself is still only validated on the JVM.

Context: branch-audit defect **D-9** replaced `java.nio.file`-based link detection in
`ModelFileCleaner` (which requires API 26 and would have crashed on this app's `minSdk 24`) with
link detection built on `File.getCanonicalFile()`. Ten adversarial unit tests cover it
(`ModelFileCleanerPathSafetyTest.kt`, task R7). Those run on the desktop JVM, which left one
question open: **does canonical-path link detection behave the same way on Android?**

## What was measured

A probe inside the app's **own cache directory** on the tablet
(`run-as app.surrealar`, `/data/data/app.surrealar/cache/r9probe`, created and removed by the
probe). No user data, no model directory and no database was touched.

| Probe | Result |
|---|---|
| Filesystem type | **f2fs** |
| App can create a **symlink** in its own sandbox | **yes** |
| `readlink -f` on that symlink | resolves **out of the tree**, to the real target |
| App can create a **hard link** in its own sandbox | **no** — refused |
| App can create a **directory symlink** | **yes** |
| `readlink -f` through the directory symlink | resolves **out of the tree** |

`readlink -f` and `File.getCanonicalFile()` both resolve through `realpath(3)`, so the second and
last rows are the behaviour the fix depends on.

## What this establishes

**1. The attack surface is real, not theoretical.** An application-created symlink inside the app
sandbox succeeds on this device. Link-aware deletion containment is therefore necessary, not
defensive decoration.

**2. The fix's detection mechanism works on this filesystem.** Canonical resolution follows both
file and directory symlinks out of the tree, which is exactly what `strictlyInside()` and
`isLink()` rely on. The three layers in `deletionTarget()` each have a case they uniquely catch:

- `strictlyInside()` — canonical containment — refuses anything whose resolved path leaves the
  root, including `..` traversal and the directory-symlink escape probed above.
- the file → root walk refuses a link at **any** level, which is what catches a symlink pointing
  *back inside* the root. Canonical containment alone would accept that one, and the code says so
  in its own comment.
- the leaf `isLink()` check catches a symlink at the final path component when the parent chain is
  clean.

**3. The one gap in the approach is closed by the platform.** Canonical-path comparison **cannot**
detect a *hard* link — a hard link's canonical path is itself, so it is indistinguishable from a
real file. On this device hard-link creation inside the app sandbox is **refused**, so that gap is
not exploitable here. This is a platform guarantee, not something the code enforces, and it is
worth knowing rather than assuming.

## What is still not validated

The probe exercises the **filesystem**, not `ModelFileCleaner`. Running the actual cleaner against
real device storage needs an instrumented (`androidTest`) run, which was not attempted: it installs
a second test APK and restarts the application process, which would have ended the continuous soak
(`continuous-soak.md`) that was the P3 deliverable in flight. That remains the correct next step and
is recorded in `manual-validation-required.md`.

Also unvalidated on device: `ModelOrphanSweeper`, deletion under concurrent access, and behaviour
when the models root itself is missing or is a link.
