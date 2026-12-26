# Dependencies provide their own consumer rules. Keep this file explicit so
# OTA-only shrinking can add narrowly scoped exceptions if runtime tests expose
# reflection that R8 cannot infer.

# Skip R8 code optimization: a release build takes about 40s instead of 110s, for a few MB of APK. Unused code and resources are still removed.
-dontoptimize
