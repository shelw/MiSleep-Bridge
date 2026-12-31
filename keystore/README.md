# keystore

`misleep-debug.keystore` is a **public debug signing key** (PKCS12, alias `misleep`,
store/key password `android`, certificate `CN=MiSleep Bridge Test`).

It is committed only so `build-apk.sh` can produce an installable debug APK.
It is **not** a release key and must never be used to sign a production release:
anyone with this file can sign an APK with the same package name and signature.

Do not commit real release keystores (`*.jks`, `*.p12`, `keystore/*.keystore` are
git-ignored; only this debug file is explicitly kept).
