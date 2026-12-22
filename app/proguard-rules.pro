# Keep only rules that are proven necessary by release verification.

# The control journal and the device report name errors by class (docs/SYNC.md 8.2); without this
# SyncCallException reads "t35" in a release build.
-keepnames class * extends java.lang.Throwable
