#!/usr/bin/env bash
# Stage the few Debian 13 (trixie) arm64 libraries that the T3 Code runtime needs.
#
#   arm64-glibc.sh lock    Resolve the pins from gpgv-verified Debian indexes and print
#                          them (paste them into PINS below).
#   arm64-glibc.sh fetch   Download the pinned packages, check them and stage the
#                          libraries in $JESUSOS_LOCAL/base/usr/lib/aarch64-linux-gnu.
#   arm64-glibc.sh check   Re-hash the staged libraries.
#
# This is not a root filesystem. It installs nothing on the host, runs nothing from the
# packages, reads no apt state and never replaces or deletes a staged file. Package
# copyright files are kept in $JESUSOS_LOCAL/base/usr/share/doc; gcc-14-base is pinned only
# because it holds the one for libgcc and libstdc++.
set -euo pipefail
umask 022
export LC_ALL=C

fail() {
  echo "$*" >&2
  exit 1
}

[[ ${JESUSOS_ARCH:-} == arm64 ]] || fail "Set JESUSOS_ARCH=arm64"
root=${JESUSOS_LOCAL:?arm64 needs its own JESUSOS_LOCAL directory}
work=$root/glibc-work
snapshot=20261225T000000Z # the same day as rootfs.sh
keyring=/usr/share/keyrings/debian-archive-keyring.gpg

# archive package version sha256 path
PINS='debian gcc-14-base 14.2.0-19 34ee90679b018c0e64234747a4c4c0ae6b7f63541115037465a8627c2dfbc594 pool/main/g/gcc-14/gcc-14-base_14.2.0-19_arm64.deb
debian-security libc6 2.41-12+deb13u6 ebcfd639bfc151e63d4826ea573aebc2a1cda2e0558b544fe712ea0fbd58ac30 pool/updates/main/g/glibc/libc6_2.41-12+deb13u6_arm64.deb
debian libgcc-s1 14.2.0-19 1108bc87879833d6d9a145f22a4a15cddb34e065b4b5f4b97bee586adbac2851 pool/main/g/gcc-14/libgcc-s1_14.2.0-19_arm64.deb
debian libstdc++6 14.2.0-19 6669b0c52a2e7c6af9adfdabce3ff6e286065cdfbc7b85280862b5f799daebee pool/main/g/gcc-14/libstdc++6_14.2.0-19_arm64.deb'

# SHA-256 of each staged library.
LIBS='e2fa552fc16cd677a7a2642944da3c00f8e53613d49d39ae6274c2e551d0fade  ld-linux-aarch64.so.1
8023ba7cb6ecabb57d1910ecd24ce347cba5653d1b547d9c7950301ed59716ca  libdl.so.2
a8afb2d1f4a0c5e14c0fc82f794ec839eafe29738907aa92895410f57630bbe2  libm.so.6
fff1f0050a33ddf29c44634c7639ac16e2573a61e3daab4fcc4c007b432ccf19  libstdc++.so.6
9a146967dc38c3820c5dc21c3209812655f66b6551264072b187bd0e787947e0  libgcc_s.so.1
b4f0bcbb029e42861545757592356a490d87ef42cfa8a7f2d4295846e42698b5  libpthread.so.0
a4b07c4b8bf45da4ec97170e6cd15097c42af1f94124a9ab251551a9a0a79556  librt.so.1
7a9ee1e1a208b3721b1cacc5c68beb8f03c588cc270da5842af0c2de368d5354  libutil.so.1
fc40e38df5df54fccfaa4fc3040dba6e299721a3d3e7b1024da8ae0ccd584170  libc.so.6'

get() { # get FILE URL...: the first URL that works
  local out=$1 url
  shift
  for url in "$@"; do
    curl -fsSL --proto '=https' --proto-redir '=https' --max-time 300 --retry 2 -o "$out" "$url" && return 0
    echo "Not available: $url" >&2
  done
  return 1
}

lock() {
  local dir suite archive base status
  dir=$(mktemp -d "$work/lock.XXXXXX")
  for suite in trixie trixie-updates trixie-security; do
    archive=debian
    [[ $suite != trixie-security ]] || archive=debian-security
    base=https://snapshot.debian.org/archive/$archive/$snapshot/dists/$suite
    get "$dir/$suite.InRelease" "$base/InRelease" || fail "No index: $suite"
    # Decrypting to a file leaves only the signed text to parse.
    status=$(gpgv --status-fd 1 --keyring "$keyring" --output "$dir/$suite.Release" \
      "$dir/$suite.InRelease" 2>/dev/null) || fail "Bad signature: $suite"
    grep -q '^\[GNUPG:\] VALIDSIG ' <<<"$status" || fail "No valid signature: $suite"
    echo "Signature ok: $suite" >&2
    get "$dir/$suite.Packages.xz" "$base/main/binary-arm64/Packages.xz" || fail "No package list: $suite"
  done
  python3 -I - "$dir" <<'PY'
from pathlib import Path
import hashlib, lzma, re, subprocess, sys
folder, best = Path(sys.argv[1]), {}
for suite in ("trixie", "trixie-updates", "trixie-security"):
    release = (folder / f"{suite}.Release").read_text()
    data = (folder / f"{suite}.Packages.xz").read_bytes()
    if not re.search(rf"^Codename: {suite}$", release, re.M):
        sys.exit(f"Unexpected release: {suite}")
    want = re.search(r"^ ([0-9a-f]{64}) +(\d+) main/binary-arm64/Packages\.xz$",
                     release.split("\nSHA256:", 1)[1], re.M)
    if not want or (want[1], int(want[2])) != (hashlib.sha256(data).hexdigest(), len(data)):
        sys.exit(f"Package list does not match the signed release: {suite}")
    archive = "debian-security" if suite == "trixie-security" else "debian"
    for stanza in lzma.decompress(data).decode().split("\n\n"):
        f = dict(line.split(": ", 1) for line in stanza.splitlines() if line[:1] != " " and ": " in line)
        if f.get("Package") not in ("gcc-14-base", "libc6", "libgcc-s1", "libstdc++6"):
            continue
        if f["Architecture"] != "arm64":
            sys.exit("Unexpected architecture")
        old = best.get(f["Package"])
        if old is None or not subprocess.run(["dpkg", "--compare-versions", f["Version"], "gt", old[2]]).returncode:
            best[f["Package"]] = (archive, f["Package"], f["Version"], f["SHA256"], f["Filename"])
for name in sorted(best):
    print(*best[name])
PY
}

check() { # check BASE
  local count libs=$1/usr/lib/aarch64-linux-gnu
  (cd "$libs" && sha256sum -c --strict <<<"$LIBS") || fail "Staged libraries do not match the pins"
  count=$(find "$libs" -mindepth 1 | wc -l)
  [[ $count == "$(wc -l <<<"$LIBS")" && -z $(find "$libs" -mindepth 1 ! -type f) ]] ||
    fail "Unexpected file in $libs"
}

fetch() {
  local archive package version sha path deb partial new
  while read -r archive package version sha path; do
    deb=$work/debs/$sha.deb
    if [[ ! -e $deb ]]; then
      partial=$(mktemp "$work/debs/$sha.XXXXXX")
      get "$partial" "https://deb.debian.org/$archive/$path" \
        "https://snapshot.debian.org/archive/$archive/$snapshot/$path" || fail "Download failed: $package"
      echo "$sha  $partial" | sha256sum -c --quiet || fail "Bad download kept at $partial"
      mv -n "$partial" "$deb"
    fi
    echo "$sha  $deb" | sha256sum -c --quiet || fail "Hash mismatch: $deb"
    [[ $(dpkg-deb -f "$deb" Package) == "$package" && $(dpkg-deb -f "$deb" Version) == "$version" &&
    $(dpkg-deb -f "$deb" Architecture) == arm64 ]] || fail "Package does not match its pin: $package"
  done <<<"$PINS"
  if [[ ! -e $root/base ]]; then
    new=$(mktemp -d "$work/base.XXXXXX")
    python3 -I - "$new" "$work/debs" "$PINS" "$LIBS" <<'PY'
from pathlib import Path
import posixpath, subprocess, sys, tarfile
new, debs, pins, libs = Path(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
want = {line.split()[1] for line in libs.splitlines()}
prefix = "usr/lib/aarch64-linux-gnu/"
for _, package, _, sha, _ in map(str.split, pins.splitlines()):
    files, links = {}, {}
    with subprocess.Popen(["dpkg-deb", "--fsys-tarfile", f"{debs}/{sha}.deb"], stdout=subprocess.PIPE) as proc:
        with tarfile.open(fileobj=proc.stdout, mode="r|") as tar:
            for m in tar:
                name = m.name.removeprefix("./")
                if m.issym():
                    links[name] = posixpath.normpath(posixpath.join(posixpath.dirname(name), m.linkname))
                elif m.isreg() and (posixpath.dirname(name) + "/" == prefix or name.endswith("/copyright")):
                    files[name] = tar.extractfile(m).read()
    if proc.returncode:
        sys.exit(f"dpkg-deb failed: {package}")
    # Store plain files under the names that programs ask for.
    chosen = {prefix + lib: files[links.get(prefix + lib, prefix + lib)] for lib in sorted(want)
              if prefix + lib in files or links.get(prefix + lib) in files}
    want -= {name.removeprefix(prefix) for name in chosen}
    chosen |= {name: data for name, data in files.items() if name.endswith("/copyright")}
    for name, data in chosen.items():
        (new / name).parent.mkdir(parents=True, exist_ok=True)
        with (new / name).open("xb") as f:
            f.write(data)
if want:
    sys.exit(f"Missing libraries: {sorted(want)}")
PY
    check "$new" >&2
    mv -nT "$new" "$root/base"
  fi
  check "$root/base"
}

mkdir -p "$work/debs" "$work/tmp"
export TMPDIR=$work/tmp
case ${1:-} in
lock) lock ;;
fetch) fetch ;;
check) check "$root/base" ;;
*) fail "Usage: arm64-glibc.sh lock|fetch|check" ;;
esac
