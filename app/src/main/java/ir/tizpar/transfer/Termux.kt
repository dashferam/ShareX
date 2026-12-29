package ir.tizpar.transfer

/** Scripts run by the user inside Termux. Its packages live in private storage that no other app can read. */
object TermuxScripts {
    const val EXPORT = """#!/data/data/com.termux/files/usr/bin/bash
# ShareX: export the installed tools and the home folder, without credentials.
set -u
OUT=/sdcard/ShareX/TermuxExport
[ -w /sdcard ] || { echo "Run: termux-setup-storage  then run this script again"; exit 1; }
rm -rf "${'$'}OUT"; mkdir -p "${'$'}OUT/debs" || exit 1
ARCH=${'$'}(dpkg --print-architecture)
echo "arch=${'$'}ARCH" > "${'$'}OUT/meta.txt"
apt-mark showmanual > "${'$'}OUT/packages.txt" || exit 1
dpkg-query -W -f='${'$'}{Package} ${'$'}{Version}\n' > "${'$'}OUT/versions.txt"
cp "${'$'}PREFIX"/var/cache/apt/archives/*.deb "${'$'}OUT/debs/" 2>/dev/null
# Fetch packages that are no longer cached, so the other phone can install them offline.
( cd "${'$'}OUT/debs" && dpkg-query -W -f='${'$'}{Package} ${'$'}{Version}\n' | while read -r p v; do
    ls "${'$'}{p}"_*.deb >/dev/null 2>&1 || apt-get download "${'$'}p=${'$'}v" >/dev/null 2>&1 || echo "${'$'}p" >> ../missing.txt
  done )
tar -czf "${'$'}OUT/home.tar.gz" -C "${'$'}HOME" \
  --exclude=./storage --exclude=.ssh --exclude=.gnupg --exclude=.aws --exclude=.kube --exclude=.docker \
  --exclude=.config/gh --exclude=.cache --exclude=.git-credentials --exclude=.gitconfig --exclude=.netrc \
  --exclude=.npmrc --exclude=.pypirc --exclude=.password-store --exclude='*_history' --exclude=.viminfo \
  --exclude='.env' --exclude='.env.*' --exclude='*.pem' --exclude='*.key' --exclude='id_rsa*' --exclude='id_ed25519*' \
  --exclude='*token*' --exclude='*credential*' --exclude='*secret*' . || exit 1
echo done > "${'$'}OUT/complete"
echo "OK. Now open ShareX, choose Termux and send."
"""

    /** [id] ties the result file to one exact package. */
    fun restore(id: String) = """#!/data/data/com.termux/files/usr/bin/bash
# ShareX: restore exported Termux tools.
set -u
cd "${'$'}(dirname "${'$'}0")" || exit 1
fail() { echo "FAIL ${'$'}1" > result.txt; echo "FAILED: ${'$'}1"; exit 1; }
rm -f result.txt
want=${'$'}(sed -n 's/^arch=//p' meta.txt); have=${'$'}(dpkg --print-architecture)
[ "${'$'}want" = "${'$'}have" ] || fail "architecture mismatch: package is ${'$'}want, this phone is ${'$'}have"
sha256sum -c SHA256SUMS >/dev/null || fail "corrupted files"
if ls debs/*.deb >/dev/null 2>&1; then apt-get install -y --no-download ./debs/*.deb || echo "offline install incomplete, trying online"; fi
installed() { [ "${'$'}(dpkg-query -W -f='${'$'}{db:Status-Status}' "${'$'}1" 2>/dev/null)" = installed ]; }
while read -r p; do installed "${'$'}p" || pkg install -y "${'$'}p" </dev/null; done < packages.txt
while read -r p; do installed "${'$'}p" || fail "package not installed: ${'$'}p"; done < packages.txt
tar -xzf home.tar.gz -C "${'$'}HOME" --skip-old-files || fail "home folder"
echo "OK $id" > result.txt
echo "Done. Return to ShareX."
"""
}
