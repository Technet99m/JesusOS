#!/bin/bash
# Assemble the pinned Debian 13 (trixie) amd64 glibc userland for the on-device agent.
#
#   rootfs.sh lock              Resolve the package closure from gpgv-verified local apt
#                               indexes and print pins (paste them into PINS below).
#   rootfs.sh build             Download the pins, check SHA256, unpack and audit.
#   rootfs.sh verify [ELF|DIR]  Static audit of the built base; optionally also check that
#                               extra ELF files (e.g. a t3 runtime) can find their libraries.
#
# Nothing from Debian is executed on the host: no chroot, mount, maintainer scripts or
# ldconfig. Packages are therefore unpacked, not "installed"; there is no dpkg database.
# Old trees are renamed into the work directory, never deleted.
#
# Licenses: each package keeps /usr/share/doc/<pkg>/copyright, with common texts in
# /usr/share/common-licenses. Redistribution of the image must satisfy those (GPL/LGPL
# source included); SOURCES.txt next to the tarball lists exact source versions.
set -euo pipefail
umask 022
export LC_ALL=C TZ=UTC

ROOT=${JESUSOS_LOCAL:-/root/dev/JesusOS-local}
WORK=$ROOT/rootfs-work
BASE=$ROOT/base
export TMPDIR=$WORK/tmp
EPOCH=1798070400 # 2026-12-24T00:00:00Z, fixed mtime for the tarball and generated files
SNAPSHOT=20261225T000000Z

WANT="base-files bash dash coreutils ca-certificates git curl grep sed findutils mawk tar gzip
diffutils patch less procps hostname debianutils netbase ncurses-base libc-bin libstdc++6 libgcc-s1 libatomic1"
# Dependencies left out on purpose: only needed by maintainer scripts, docs or Perl-based
# git subcommands (send-email, svn, ...).
SKIP="perl liberror-perl git-man openssl debconf debconf-2.0 install-info init-system-helpers"

# archive package version architecture source source-version sha256 path
PINS=$(
  cat <<'EOF'
debian base-files 13.8+deb13u8 amd64 base-files 13.8+deb13u8 f5a0546098f38bad5843380521781fe7214e5a283d3bed63f79c505545f262af pool/main/b/base-files/base-files_13.8+deb13u8_amd64.deb
debian bash 5.2.37-2+b10 amd64 bash 5.2.37-2 2fd7b04f1b7caa29c4e683f5216e6af354a41e3cdcf6e75394d7cda680f9ab82 pool/main/b/bash/bash_5.2.37-2+b10_amd64.deb
debian ca-certificates 20250419+deb13u1 all ca-certificates 20250419+deb13u1 c10585ac22c7f617a73d394eea29ba71d0356f350ae973b19043d1b017f80f54 pool/main/c/ca-certificates/ca-certificates_20250419+deb13u1_all.deb
debian coreutils 9.7-3 amd64 coreutils 9.7-3 1299ab6f9389a288eb2f5f3dd222c26cc777b9a2d5ecb6ee4cbd340cebcdada2 pool/main/c/coreutils/coreutils_9.7-3_amd64.deb
debian curl 8.14.1-2+deb13u7 amd64 curl 8.14.1-2+deb13u7 135636bd8b713c582d33e50ec4e36ea55cc3c5da3f12bbeb6b87d2bcbd3a0649 pool/main/c/curl/curl_8.14.1-2+deb13u7_amd64.deb
debian dash 0.5.12-12 amd64 dash 0.5.12-12 a8902cb6d8650134764a25fb80aec8589d858ef71ece1680a62e84816c37bb04 pool/main/d/dash/dash_0.5.12-12_amd64.deb
debian debianutils 5.23.2 amd64 debianutils 5.23.2 720e43fda316676076498b4224ad3318049deafe60cc7c601011048de03ee97d pool/main/d/debianutils/debianutils_5.23.2_amd64.deb
debian diffutils 1:3.10-4 amd64 diffutils 1:3.10-4 d3412669f7ae53ba895c3a509620ea7494ec1a36faa204c5215442ced381a479 pool/main/d/diffutils/diffutils_3.10-4_amd64.deb
debian findutils 4.10.0-3 amd64 findutils 4.10.0-3 3edf02b016456b6a98cefdbab99c5ce6f829b786f63affe970badea221aecfc7 pool/main/f/findutils/findutils_4.10.0-3_amd64.deb
debian gcc-14-base 14.2.0-19 amd64 gcc-14 14.2.0-19 5b6825de4263824b78c4c51f6476414f3b4e89c2ab63e81dc8b9b5501e867cf6 pool/main/g/gcc-14/gcc-14-base_14.2.0-19_amd64.deb
debian git 1:2.47.3-0+deb13u1 amd64 git 1:2.47.3-0+deb13u1 3e35662fd5c46add561703e54031a1d8ad9df45811927689f0a51122b13be722 pool/main/g/git/git_2.47.3-0+deb13u1_amd64.deb
debian grep 3.11-4 amd64 grep 3.11-4 2d78ed07d86a530ebf538f05cb2415f37c8daf908596bc32fc2563cc7e88c55a pool/main/g/grep/grep_3.11-4_amd64.deb
debian gzip 1.13-1+deb13u1 amd64 gzip 1.13-1+deb13u1 74cf12212beee4ab8d473bdc0107abf9e8cef737492198e2f4944a19f142b0ac pool/main/g/gzip/gzip_1.13-1+deb13u1_amd64.deb
debian hostname 3.25 amd64 hostname 3.25 9c2a27e5d4d87137211fe46631b05b2ee8892ec76aae926304e4485ba02e1015 pool/main/h/hostname/hostname_3.25_amd64.deb
debian less 668-1 amd64 less 668-1 ba3c216e68298a2d375d4e386baa935e245f0f23ddb74502b12582f8de061d4f pool/main/l/less/less_668-1_amd64.deb
debian libacl1 2.3.2-2+b1 amd64 acl 2.3.2-2 08074f01e384bc07c0c2d79a58cf4a6523f71cf75d1808101c79617656c9a39d pool/main/a/acl/libacl1_2.3.2-2+b1_amd64.deb
debian libatomic1 14.2.0-19 amd64 gcc-14 14.2.0-19 212b399aae2f7299203d261a57e49372e09565a9a5ea971905f94a3960366c05 pool/main/g/gcc-14/libatomic1_14.2.0-19_amd64.deb
debian libattr1 1:2.5.2-3 amd64 attr 1:2.5.2-3 606b5ee12ea2786be607a17f40c1fb5e65c76ceaff66665bdf8f8c6c1b71d1fb pool/main/a/attr/libattr1_2.5.2-3_amd64.deb
debian libbrotli1 1.1.0-2+deb13u1 amd64 brotli 1.1.0-2+deb13u1 db46824c60fee46aff3cc0be3e5f736bc606cae669b1fb17516a41e8073251a9 pool/main/b/brotli/libbrotli1_1.1.0-2+deb13u1_amd64.deb
debian-security libc-bin 2.41-12+deb13u6 amd64 glibc 2.41-12+deb13u6 dd40c7d860e114b554160c0c2834b91dd2d8f01d0ed20c7c429621aee15dd3b0 pool/updates/main/g/glibc/libc-bin_2.41-12+deb13u6_amd64.deb
debian-security libc6 2.41-12+deb13u6 amd64 glibc 2.41-12+deb13u6 e9bb3497fa0def62266ef6300d07ce830ef52d52922352723417d3719ef87f0e pool/updates/main/g/glibc/libc6_2.41-12+deb13u6_amd64.deb
debian libcap2 1:2.75-10+deb13u1+b3 amd64 libcap2 1:2.75-10+deb13u1 89fc4d34fc7a28ad6f0fcd0c561ab253b9dedf6f77f5a000b47c276c8295bf67 pool/main/libc/libcap2/libcap2_2.75-10+deb13u1+b3_amd64.deb
debian libcom-err2 1.47.2-3+b12 amd64 e2fsprogs 1.47.2-3 bd43e020b8fed399db3eebf098111f10fba4c436fff99ccad72cc7e27c9764ec pool/main/e/e2fsprogs/libcom-err2_1.47.2-3+b12_amd64.deb
debian libcurl3t64-gnutls 8.14.1-2+deb13u7 amd64 curl 8.14.1-2+deb13u7 9475c591b338b81859ee6d06bf2a9fbb01b52f184c235afa7f6e7f1652136e55 pool/main/c/curl/libcurl3t64-gnutls_8.14.1-2+deb13u7_amd64.deb
debian libcurl4t64 8.14.1-2+deb13u7 amd64 curl 8.14.1-2+deb13u7 4f89bd3e7a33bbd8f7422817a8a8e2233c9e194fda9c331e33bf98705f525bfc pool/main/c/curl/libcurl4t64_8.14.1-2+deb13u7_amd64.deb
debian libdb5.3t64 5.3.28+dfsg2-9 amd64 db5.3 5.3.28+dfsg2-9 18d02510ee78b67e4504ba050176797a200ff24214a7cd318082ab60ad7bf3fc pool/main/d/db5.3/libdb5.3t64_5.3.28+dfsg2-9_amd64.deb
debian libexpat1 2.9.0-1~deb13u1 amd64 expat 2.9.0-1~deb13u1 feff874772cae904ae4d24e917b35664952bec4b4ae9100a4edda5a7fa746832 pool/main/e/expat/libexpat1_2.9.0-1~deb13u1_amd64.deb
debian libffi8 3.4.8-2 amd64 libffi 3.4.8-2 0ebdc340de33333639c3c63874cd4b15ac2e83dfa1ef3053b7eefaf4919f4f68 pool/main/libf/libffi/libffi8_3.4.8-2_amd64.deb
debian libgcc-s1 14.2.0-19 amd64 gcc-14 14.2.0-19 3c71917b490d1a17aed43196a2787a256ecf060526cdb20216a74bedc061b150 pool/main/g/gcc-14/libgcc-s1_14.2.0-19_amd64.deb
debian libgmp10 2:6.3.0+dfsg-3 amd64 gmp 2:6.3.0+dfsg-3 d0d0265eb01770f17afd0f7c8c0622f80479dcfbbe13653a0debeec61464e622 pool/main/g/gmp/libgmp10_6.3.0+dfsg-3_amd64.deb
debian libgnutls30t64 3.8.9-3+deb13u4 amd64 gnutls28 3.8.9-3+deb13u4 18a8bdfd91c7e3bcb01719d55a2b56849c7160b34f1f52b1c4fdfdd41bf1352b pool/main/g/gnutls28/libgnutls30t64_3.8.9-3+deb13u4_amd64.deb
debian-security libgssapi-krb5-2 1.21.3-5+deb13u2 amd64 krb5 1.21.3-5+deb13u2 92e4d11b61d702ae5bcb4293c9af69625ea1cd62aac0d87db9b0344217d749be pool/updates/main/k/krb5/libgssapi-krb5-2_1.21.3-5+deb13u2_amd64.deb
debian libhogweed6t64 3.10.1-1 amd64 nettle 3.10.1-1 b059ed155115ac09da295322de48ee1ed58ef5fa45edcc9e12ff0e94636ef25f pool/main/n/nettle/libhogweed6t64_3.10.1-1_amd64.deb
debian libidn2-0 2.3.8-2 amd64 libidn2 2.3.8-2 90b039bcdc4578f8e1c4935adf8dbb525e36a164deefdbbb8c45bac347d48278 pool/main/libi/libidn2/libidn2-0_2.3.8-2_amd64.deb
debian-security libk5crypto3 1.21.3-5+deb13u2 amd64 krb5 1.21.3-5+deb13u2 782e113c8186a413b422ff2bf989874f9a5496002fd6f0ca05bd136eaca4b8b3 pool/updates/main/k/krb5/libk5crypto3_1.21.3-5+deb13u2_amd64.deb
debian libkeyutils1 1.6.3-6 amd64 keyutils 1.6.3-6 0b11ad17be0300b63ad4eeb4c6450fed24d34b7b740f23e5363dcb29ee6d5eba pool/main/k/keyutils/libkeyutils1_1.6.3-6_amd64.deb
debian-security libkrb5-3 1.21.3-5+deb13u2 amd64 krb5 1.21.3-5+deb13u2 cf58784dc2160fbab7968edbfa8a789c7149b5c81ae2e8300286f98763c4d92d pool/updates/main/k/krb5/libkrb5-3_1.21.3-5+deb13u2_amd64.deb
debian-security libkrb5support0 1.21.3-5+deb13u2 amd64 krb5 1.21.3-5+deb13u2 b4e2515f3d5ebda994498cee895d7ba3942ac9182570087acbd1638df2b8acf4 pool/updates/main/k/krb5/libkrb5support0_1.21.3-5+deb13u2_amd64.deb
debian libldap2 2.6.10+dfsg-1 amd64 openldap 2.6.10+dfsg-1 60069e4a550ca890113fa89d3001417781b18e146ec5d637d31e368dec9909bd pool/main/o/openldap/libldap2_2.6.10+dfsg-1_amd64.deb
debian libncursesw6 6.5+20250216-2 amd64 ncurses 6.5+20250216-2 47baa2e11579583654583a066b69bd5a5d2f22423081f707ed6c0c3ba6d538b7 pool/main/n/ncurses/libncursesw6_6.5+20250216-2_amd64.deb
debian libnettle8t64 3.10.1-1 amd64 nettle 3.10.1-1 1b03d4a9cd9c8143ba50fe6396f36937e901a317d492d179f4596862c1731cfe pool/main/n/nettle/libnettle8t64_3.10.1-1_amd64.deb
debian libnghttp2-14 1.64.0-1.1+deb13u2 amd64 nghttp2 1.64.0-1.1+deb13u2 a5c10b427f9dc625754a9f323b07f2a76932a10161888e6e040c8f9448c13f05 pool/main/n/nghttp2/libnghttp2-14_1.64.0-1.1+deb13u2_amd64.deb
debian libnghttp3-9 1.8.0-1 amd64 nghttp3 1.8.0-1 388e4c33b72829cbf0d098afdc8539fa5ba7458eddb077f5538fdb4d5538716b pool/main/n/nghttp3/libnghttp3-9_1.8.0-1_amd64.deb
debian libngtcp2-16 1.11.0-1+deb13u1 amd64 ngtcp2 1.11.0-1+deb13u1 627eec81ebbd48c4e6091f5cd9dc5070b792b7075000eed60ab08c7daa961caf pool/main/n/ngtcp2/libngtcp2-16_1.11.0-1+deb13u1_amd64.deb
debian libngtcp2-crypto-gnutls8 1.11.0-1+deb13u1 amd64 ngtcp2 1.11.0-1+deb13u1 2a7f109c0c4db6a800e4661c5e5e34e1f1f83c8162482276183d1ada9da7c96c pool/main/n/ngtcp2/libngtcp2-crypto-gnutls8_1.11.0-1+deb13u1_amd64.deb
debian libp11-kit0 0.25.5-3 amd64 p11-kit 0.25.5-3 784bf2063e166c8bc851a32623b74ebd85c499043a9d57c5bbd64fa63447f45a pool/main/p/p11-kit/libp11-kit0_0.25.5-3_amd64.deb
debian libpcre2-8-0 10.46-1~deb13u3 amd64 pcre2 10.46-1~deb13u3 e226f661d918f04daf38cdbc4806b7ed7d6ef95c7eb0ade692fc350e31970040 pool/main/p/pcre2/libpcre2-8-0_10.46-1~deb13u3_amd64.deb
debian libproc2-0 2:4.0.4-9 amd64 procps 2:4.0.4-9 c9d61caab1b2ddfc3f17edb95be31b9809fcb2daf27d853dff615bc4ebd08b4b pool/main/p/procps/libproc2-0_4.0.4-9_amd64.deb
debian libpsl5t64 0.21.2-1.1+b1 amd64 libpsl 0.21.2-1.1 59d42bb1f9ebc0d1776fe616efb08a7a8568b05982e00f70b03c63863db768ab pool/main/libp/libpsl/libpsl5t64_0.21.2-1.1+b1_amd64.deb
debian librtmp1 2.4+20151223.gitfa8646d.1-2+b5 amd64 rtmpdump 2.4+20151223.gitfa8646d.1-2 93baa2004cbe6c8721b9e81beed078612540aef120970b4751305c51c6697368 pool/main/r/rtmpdump/librtmp1_2.4+20151223.gitfa8646d.1-2+b5_amd64.deb
debian libsasl2-2 2.1.28+dfsg1-9 amd64 cyrus-sasl2 2.1.28+dfsg1-9 66e49d7ae026811b49a0050f18b0325960a2625ffd1ff60d91b7844a815fa9d2 pool/main/c/cyrus-sasl2/libsasl2-2_2.1.28+dfsg1-9_amd64.deb
debian libsasl2-modules-db 2.1.28+dfsg1-9 amd64 cyrus-sasl2 2.1.28+dfsg1-9 a5c38659fbd62c33c6d9bfa2be43e75a572d1818531aad32dd74d0a58cc4bd19 pool/main/c/cyrus-sasl2/libsasl2-modules-db_2.1.28+dfsg1-9_amd64.deb
debian libselinux1 3.8.1-1 amd64 libselinux 3.8.1-1 68bb8d32bd8d6d7d2f5952a169db03d1484b46ae1e52abccdec42a19dccea5d5 pool/main/libs/libselinux/libselinux1_3.8.1-1_amd64.deb
debian libssh2-1t64 1.11.1-1+deb13u2 amd64 libssh2 1.11.1-1+deb13u2 dbb1024c192d4d292b7cfa902b96076cfe81b56a5eed4fb28da36e8bf543e49a pool/main/libs/libssh2/libssh2-1t64_1.11.1-1+deb13u2_amd64.deb
debian-security libssl3t64 3.5.10-1~deb13u1 amd64 openssl 3.5.10-1~deb13u1 0637cf06d62cb22ef7b285b2e9b43a2ad6c27efcd6cc477e4b17115ded573031 pool/updates/main/o/openssl/libssl3t64_3.5.10-1~deb13u1_amd64.deb
debian libstdc++6 14.2.0-19 amd64 gcc-14 14.2.0-19 ab1fa05837aa7a92aae748fd07a18a35f7d18bb4a71c4724fe2bbf0e32089de0 pool/main/g/gcc-14/libstdc++6_14.2.0-19_amd64.deb
debian libsystemd0 257.13-1~deb13u1 amd64 systemd 257.13-1~deb13u1 ab0d4127b5e46e6f8c015a1db15a62ba9ae274cdefa150083adf90ada0600ea1 pool/main/s/systemd/libsystemd0_257.13-1~deb13u1_amd64.deb
debian libtasn1-6 4.20.0-2+deb13u1 amd64 libtasn1-6 4.20.0-2+deb13u1 23fec6e06583ce2bad9b2c04c9b485e90440e259b1abf8677cd80d3ce60831ad pool/main/libt/libtasn1-6/libtasn1-6_4.20.0-2+deb13u1_amd64.deb
debian libtinfo6 6.5+20250216-2 amd64 ncurses 6.5+20250216-2 8b9f6a7983e9418564e48a627518de4c03917b56efe68d7f3e93bd8fffa1cc10 pool/main/n/ncurses/libtinfo6_6.5+20250216-2_amd64.deb
debian libunistring5 1.3-2 amd64 libunistring 1.3-2 6dd3490bef06ea1096f32d10766b7e016cf579bfae8451d1b7df15ce05b8aa46 pool/main/libu/libunistring/libunistring5_1.3-2_amd64.deb
debian-security libzstd1 1.5.7+dfsg-1+deb13u1 amd64 libzstd 1.5.7+dfsg-1+deb13u1 23a6f8a774d5dceda5f759b4ecdcdd652dfbefbf8271912e6a7ab0ee3250dc75 pool/updates/main/libz/libzstd/libzstd1_1.5.7+dfsg-1+deb13u1_amd64.deb
debian mawk 1.3.4.20250131-1 amd64 mawk 1.3.4.20250131-1 ade14470c4dff8921bca6ca8b1ea20eadc0f2178b48caff3c74534b17a633292 pool/main/m/mawk/mawk_1.3.4.20250131-1_amd64.deb
debian ncurses-base 6.5+20250216-2 all ncurses 6.5+20250216-2 190e775260a38973c415a36ae99f33ad1b37ea6ca99929d7c5d53843fc23e914 pool/main/n/ncurses/ncurses-base_6.5+20250216-2_all.deb
debian netbase 6.5 all netbase 6.5 76bafa92947ebd37b0a6f9ec6570412041f56edebc1c66d323731216d318471e pool/main/n/netbase/netbase_6.5_all.deb
debian-security openssl-provider-legacy 3.5.10-1~deb13u1 amd64 openssl 3.5.10-1~deb13u1 15c713d20c7a6793d71cd1fc701410d4dd263ca4dd993361387dce1d48bb0bda pool/updates/main/o/openssl/openssl-provider-legacy_3.5.10-1~deb13u1_amd64.deb
debian patch 2.8-2+deb13u1 amd64 patch 2.8-2+deb13u1 1161166bbb69f0a95ceae88bd98dac4844091aef3b0b59ba33a956c526c460c5 pool/main/p/patch/patch_2.8-2+deb13u1_amd64.deb
debian procps 2:4.0.4-9 amd64 procps 2:4.0.4-9 4db90bb6776772fc52585d6b1fbfc52ec2a85480e1b4363b743fbb2ffa2a5375 pool/main/p/procps/procps_4.0.4-9_amd64.deb
debian sed 4.9-2+deb13u1 amd64 sed 4.9-2+deb13u1 7071270ed4f6adda55bc4f926347fb847bacaffbdee3dff917bc6006ed7e3775 pool/main/s/sed/sed_4.9-2+deb13u1_amd64.deb
debian tar 1.35+dfsg-3.1 amd64 tar 1.35+dfsg-3.1 214c02e1aa291076a3147b8a4c4cae02fadf4c67df629186e3e313726faef1de pool/main/t/tar/tar_1.35+dfsg-3.1_amd64.deb
debian zlib1g 1:1.3.dfsg+really1.3.1-1+deb13u1 amd64 zlib 1:1.3.dfsg+really1.3.1-1+deb13u1 8c27c342230503b73dfde629642c3b352e87b554e06d60cf58772f236a305ceb pool/main/z/zlib/zlib1g_1.3.dfsg+really1.3.1-1+deb13u1_amd64.deb
EOF
)

die() {
  echo "rootfs: $*" >&2
  exit 1
}

lock() {
  local lists=/var/lib/apt/lists d status
  for d in debian_dists_trixie debian_dists_trixie-updates debian-security_dists_trixie-security; do
    # Require a good signature from Debian's own archive keys, whatever apt.conf says.
    status=$(gpgv --status-fd 1 --keyring /usr/share/keyrings/debian-archive-keyring.gpg \
      "$lists/deb.debian.org_${d}_InRelease" 2>/dev/null) || die "bad signature: $d"
    grep -q '^\[GNUPG:\] VALIDSIG ' <<<"$status" || die "no valid signature: $d"
    echo "rootfs: signature ok: $d" >&2
  done
  python3 -I - "$lists" "$WANT" "$SKIP" <<'PY'
import hashlib, re, subprocess, sys
lists, want, skip = sys.argv[1], sys.argv[2].split(), set(sys.argv[3].split())
db, prov = {}, {}
for arch, d in (("debian", "debian_dists_trixie"), ("debian", "debian_dists_trixie-updates"),
                ("debian-security", "debian-security_dists_trixie-security")):
    pre = f"{lists}/deb.debian.org_{d}_"
    data = open(pre + "main_binary-amd64_Packages", "rb").read()
    rel = open(pre + "InRelease").read()
    body = rel.split("\nSHA256:\n", 1)[1]
    m = re.search(r"^ ([0-9a-f]{64}) +(\d+) main/binary-amd64/Packages$", body, re.M)
    if not m or m[1] != hashlib.sha256(data).hexdigest() or int(m[2]) != len(data):
        sys.exit(f"Packages does not match signed InRelease: {d}")
    for st in data.decode().split("\n\n"):
        f = dict(l.split(": ", 1) for l in st.splitlines() if l[:1] not in " \t" and ": " in l)
        n = f.get("Package")
        if not n: continue
        f["_a"] = arch
        old = db.get(n)
        if old is None or subprocess.run(["dpkg", "--compare-versions", f["Version"], "gt", old["Version"]]).returncode == 0:
            db[n] = f
        for p in re.sub(r"\([^)]*\)", "", f.get("Provides", "")).split(","):
            if p.strip(): prov.setdefault(p.strip(), set()).add(n)
sel, queue = {}, list(want)
while queue:
    n = queue.pop(0)
    if n in sel or n in skip: continue
    f = sel[n] = db[n]
    for dep in filter(None, (x.strip() for x in (f.get("Pre-Depends", "") + "," + f.get("Depends", "")).split(","))):
        alts = [re.sub(r"[\s(:].*", "", a.strip()) for a in dep.split("|")]
        chosen = set(sel) | set(queue)
        if any(a in chosen or a in skip or prov.get(a, set()) & chosen for a in alts): continue
        real = [a for a in alts if a in db]
        if not real: sys.exit(f"cannot satisfy {n}: {dep}")
        queue.append(real[0])
for n in sorted(sel):
    f = sel[n]
    s = re.fullmatch(r"(\S+)(?: \((.*)\))?", f.get("Source", n))
    print(f["_a"], n, f["Version"], f["Architecture"], s[1], s[2] or f["Version"], f["SHA256"], f["Filename"])
PY
}

download() { # download <archive> <path> <sha256>
  local out=$WORK/debs/$3.deb url
  [ ! -f "$out" ] || return 0
  for url in "https://deb.debian.org/$1/$2" "https://snapshot.debian.org/archive/$1/$SNAPSHOT/$2"; do
    curl -fsSL --proto '=https' --proto-redir '=https' --retry 2 -o "$out.part" "$url" && break
    echo "rootfs: not available: $url" >&2
  done
  echo "$3  $out.part" | sha256sum -c --quiet - || return 1
  mv "$out.part" "$out"
}

fetch() {
  local arch pkg ver parch _src _sver sha path out
  mkdir -p "$WORK/debs"
  while read -r arch pkg ver parch _src _sver sha path; do
    while (($(jobs -rp | wc -l) >= 6)); do wait -n || true; done
    download "$arch" "$path" "$sha" &
  done <<<"$PINS"
  wait
  # Checked serially so any failed download or stale cache entry stops the build.
  while read -r arch pkg ver parch _src _sver sha path; do
    out=$WORK/debs/$sha.deb
    echo "$sha  $out" | sha256sum -c --quiet - || die "hash mismatch: $pkg"
    [ "$(dpkg-deb -f "$out" Package Version Architecture | sed 's/^[^:]*: //' | xargs)" = "$pkg $ver $parch" ] ||
      die "control fields do not match pin: $pkg"
  done <<<"$PINS"
}

unpack() { # unpack <new root>
  python3 -I - "$1" "$WORK/debs" "$PINS" <<'PY'
import os, posixpath, re, shutil, stat, subprocess, sys, tarfile
root, debs, pins = sys.argv[1:]
owner = {}
DROP = re.compile(r"usr/share/(man|info|locale|lintian|bug|doc-base|bash-completion|zsh|menu|gitweb)(/|$)")
def host(p, pkg):
    """Host path for p; every parent must already be a real directory, never a symlink."""
    cur = root
    for c in p.split("/")[:-1]:
        cur += "/" + c
        if not os.path.lexists(cur): os.mkdir(cur, 0o755)
        if not stat.S_ISDIR(os.lstat(cur).st_mode): sys.exit(f"{pkg}: {p} passes through a non-directory")
    return f"{root}/{p}"
rows = [l.split() for l in pins.splitlines() if l]
rows.sort(key=lambda r: (r[1] != "base-files", r[1]))   # base-files owns the /usr-merge links
for r in rows:
    pkg = r[1]
    proc = subprocess.Popen(["dpkg-deb", "--fsys-tarfile", f"{debs}/{r[6]}.deb"], stdout=subprocess.PIPE)
    with tarfile.open(fileobj=proc.stdout, mode="r|") as tar:
        for m in tar:
            p = m.name.removeprefix("./").rstrip("/")
            if p in ("", "."): continue
            if p.startswith("/") or ".." in p.split("/") or re.search(r"[\x00-\x1f]", p): sys.exit(f"{pkg}: bad path {p!r}")
            if DROP.match(p): continue
            if re.match(r"usr/share/doc/[^/]+/.", p) and posixpath.basename(p) != "copyright": continue
            if m.uid or m.gid: print(f"note: {pkg}: {p} owner {m.uid}:{m.gid} -> 0:0")
            h = host(p, pkg)
            if m.isdir():
                if not os.path.lexists(h): os.mkdir(h, 0o755)
                if not stat.S_ISDIR(os.lstat(h).st_mode): sys.exit(f"{pkg}: directory {p} over non-directory")
                os.chmod(h, m.mode & 0o1777)
                continue
            if os.path.lexists(h): sys.exit(f"{pkg}: {p} already shipped by {owner.get(p)}")
            owner[p] = pkg
            if m.issym():
                t = m.linkname
                if t.startswith("/"): t = posixpath.relpath(t, "/" + posixpath.dirname(p))
                n = posixpath.normpath(posixpath.join(posixpath.dirname(p), t))
                if n == ".." or n.startswith("../"): sys.exit(f"{pkg}: {p} -> {m.linkname} escapes")
                os.symlink(t, h)
            elif m.islnk():
                t = m.linkname.removeprefix("./")
                if owner.get(t) != pkg or os.path.islink(f"{root}/{t}"): sys.exit(f"{pkg}: bad hard link {p} -> {t}")
                os.link(f"{root}/{t}", h)
            elif m.isreg():
                with open(h, "xb") as f: shutil.copyfileobj(tar.extractfile(m), f)
                if m.mode & 0o6000: print(f"note: {pkg}: dropped setuid/setgid on {p}")
                os.chmod(h, m.mode & 0o755)
            else: sys.exit(f"{pkg}: {p} is a special file")
    if proc.wait(): sys.exit(f"dpkg-deb failed: {pkg}")
print(f"unpacked {len(rows)} packages, {len(owner)} files")
PY
}

configure() { # configure <new root>: only what maintainer scripts or an admin would have done
  local r=$1 f
  mkdir -p "$r"/{dev,proc,sys,tmp,run,work,root,home/agent,var/tmp,etc/ssl/certs}
  chmod 0555 "$r/proc" "$r/sys"
  chmod 1777 "$r/tmp" "$r/var/tmp"
  chmod 0700 "$r/root" "$r/home/agent"
  if [ -d "$r/var/lock" ] && [ ! -L "$r/var/lock" ]; then chmod 0755 "$r/var/lock"; fi
  chown 5901:5901 "$r/home/agent" "$r/work"
  printf '%s\n' 'root:x:0:0:root:/root:/usr/sbin/nologin' \
    'agent:x:5901:5901:JesusOS local agent:/home/agent:/bin/bash' \
    'nobody:x:65534:65534:nobody:/nonexistent:/usr/sbin/nologin' >"$r/etc/passwd"
  printf '%s\n' 'root:x:0:' 'inet:x:3003:agent' 'agent:x:5901:' 'nogroup:x:65534:' >"$r/etc/group"
  echo 'nameserver 10.0.2.3' >"$r/etc/resolv.conf"
  printf '%s\n' '127.0.0.1 localhost jesusos' '::1 localhost' >"$r/etc/hosts"
  echo jesusos >"$r/etc/hostname"
  printf '%s\n' 'passwd: files' 'group: files' 'hosts: files dns' 'services: files' 'protocols: files' >"$r/etc/nsswitch.conf"
  # update-alternatives would create these.
  [ -e "$r/usr/bin/awk" ] || ln -s mawk "$r/usr/bin/awk"
  [ -e "$r/usr/bin/which" ] || ln -s which.debianutils "$r/usr/bin/which"
  [ -e "$r/usr/bin/pager" ] || ln -s less "$r/usr/bin/pager"
  # Same bundle update-ca-certificates builds with every Mozilla CA enabled.
  for f in "$r"/usr/share/ca-certificates/mozilla/*.crt; do
    awk '{ print }' "$f"
  done >"$r/etc/ssl/certs/ca-certificates.crt"
  ln -s certs/ca-certificates.crt "$r/etc/ssl/cert.pem"
}

audit() { # audit <root> [extra ELF or directory]
  python3 -I - "$@" <<'PY'
import os, posixpath, re, ssl, stat, subprocess, sys
root, extra = sys.argv[1].rstrip("/"), sys.argv[2:]
bad, dangling, elfs, n, size, seen = [], [], [], 0, 0, set()
def resolve(p):
    """Resolve p as chroot(root) would; None if missing."""
    todo, cur, hops = p.split("/"), "", 0
    while todo:
        c = todo.pop(0)
        if c in ("", "."): continue
        if c == "..": cur = posixpath.dirname(cur); continue
        h = f"{root}{cur}/{c}"
        if not os.path.lexists(h): return None
        if os.path.islink(h):
            hops += 1
            if hops > 40: return None
            t = os.readlink(h)
            if t.startswith("/"): cur = ""
            todo = t.split("/") + todo
        else: cur += "/" + c
    return cur or "/"
def is_elf(h):
    with open(h, "rb") as f: return f.read(4) == b"\x7fELF"
for d, ds, fs in os.walk(root):
    for x in ds + fs:
        h = f"{d}/{x}"; p = h[len(root):]; s = os.lstat(h); n += 1
        if stat.S_ISLNK(s.st_mode):
            t = os.readlink(h)
            lex = posixpath.normpath(posixpath.join(posixpath.dirname(p)[1:], t))
            if t.startswith("/") or lex.startswith(".."): bad.append(f"unsafe link {p} -> {t}")
            if resolve(p) is None: dangling.append(f"{p} -> {t}")
            continue
        if not (stat.S_ISREG(s.st_mode) or stat.S_ISDIR(s.st_mode)): bad.append(f"special file {p}")
        if s.st_mode & 0o6000: bad.append(f"setuid/setgid {p}")
        if s.st_mode & 0o002 and p not in ("/tmp", "/var/tmp"): bad.append(f"world-writable {p}")
        own = (5901, 5901) if p in ("/home/agent", "/work") else (0, 0)
        if (s.st_uid, s.st_gid) != own: bad.append(f"owner {s.st_uid}:{s.st_gid} {p}")
        if stat.S_ISREG(s.st_mode):
            if s.st_ino not in seen: seen.add(s.st_ino); size += s.st_size
            if is_elf(h): elfs.append((h, p))
for x in extra:
    if os.path.isdir(x): elfs += [(f"{d}/{f}",) * 2 for d, _, fs in os.walk(x) for f in fs
                                  if not os.path.islink(f"{d}/{f}") and is_elf(f"{d}/{f}")]
    else: elfs.append((x, x))
LIB = ["/lib/x86_64-linux-gnu", "/usr/lib/x86_64-linux-gnu", "/lib", "/usr/lib"]
def info(h):
    o = subprocess.run(["readelf", "-dlVW", h], capture_output=True, text=True).stdout
    i = re.search(r"interpreter: ([^\]]+)", o)
    ds = o.split("Version definition section")
    need = o.split("Version needs section", 1)
    return (re.findall(r"\(NEEDED\).*\[(.*)\]", o), i and i[1], re.findall(r"\((?:RUNPATH|RPATH)\).*\[(.*)\]", o),
            set(re.findall(r"Name: (GLIBC_[\d.]+|GLIBCXX_[\d.]+|CXXABI_[\d.]+|GCC_[\d.]+) ", need[1])) if len(need) > 1 else set())
have = set()
for so in ("libc.so.6", "libstdc++.so.6", "libgcc_s.so.1"):
    o = subprocess.run(["readelf", "-VW", root + resolve(f"{LIB[0]}/{so}")], capture_output=True, text=True).stdout
    have |= set(re.findall(r"Name: ((?:GLIBC|GLIBCXX|CXXABI|GCC)_[\d.]+)", o))
missing = []
for h, p in elfs:
    needed, interp, rp, vers = info(h)
    if interp and resolve(interp) is None: missing.append(f"{p}: interpreter {interp}")
    rps = [q.replace("$ORIGIN", os.path.dirname(h)).replace("${ORIGIN}", os.path.dirname(h)) for r in rp for q in r.split(":")]
    for so in needed:
        if not (any(resolve(f"{l}/{so}") for l in LIB) or any(os.path.exists(f"{q}/{so}") for q in rps)):
            missing.append(f"{p}: {so}")
    for v in sorted(vers - have): missing.append(f"{p}: symbol version {v}")
for t in ("/bin/sh", "/bin/bash", "/bin/ls", "/usr/bin/env", "/usr/bin/git", "/usr/bin/curl", "/usr/bin/awk",
          "/etc/ssl/cert.pem", "/usr/lib/git-core/git-remote-https", "/lib64/ld-linux-x86-64.so.2"):
    r = resolve(t); print(f"  {t} => {r}")
    if r is None: bad.append(f"missing {t}")
for m in ("/tmp", "/var/tmp"):
    if stat.S_IMODE(os.lstat(root + m).st_mode) != 0o1777: bad.append(f"{m} is not 1777")
for m in ("/dev", "/proc", "/sys"):
    if os.listdir(root + m): bad.append(f"{m} is not empty")
bundle = f"{root}/etc/ssl/certs/ca-certificates.crt"
c = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT); c.load_verify_locations(bundle)
print(f"  CA bundle: {open(bundle).read().count('BEGIN CERTIFICATE')} certificates, {c.cert_store_stats()['x509_ca']} loaded as CAs")
print(f"  {n} entries, {size / 1e6:.1f} MB, {len(elfs)} ELF files checked")
for x in dangling: print("  dangling link:", x)
for x in missing: print("  MISSING", x)
for x in bad: print("  BAD", x)
base_missing = [x for x in missing if x.startswith("/usr/") and not extra]
if bad or base_missing: sys.exit("audit failed")
print("  audit ok" + (" (see MISSING lines above)" if missing else ""))
PY
}

build() {
  [[ $PINS != @* ]] || die "no pins embedded; run lock first"
  local stamp new out
  stamp=$(date +%Y%m%dT%H%M%S).$$
  new=$WORK/build.$stamp/base
  out=$WORK/out
  mkdir -p "$new" "$out"
  chmod 0755 "$new"
  fetch
  unpack "$new"
  configure "$new"
  find "$new" -exec touch -h -d "@$EPOCH" {} +
  audit "$new"
  tar --sort=name --format=gnu --numeric-owner --mtime="@$EPOCH" -C "$new" -cf "$out/base.tar.$stamp" .
  awk '{print $2, $3, $4, "source=" $5, $6, "sha256=" $7}' <<<"$PINS" >"$out/SOURCES.txt"
  mv "$out/base.tar.$stamp" "$out/base.tar"
  (cd "$out" && sha256sum base.tar SOURCES.txt | tee SHA256SUMS)
  if [ -e "$BASE" ]; then mv -T "$BASE" "$WORK/previous-base.$stamp"; fi
  mv -T "$new" "$BASE"
  echo "rootfs: $BASE ready"
}

mkdir -p "$TMPDIR"
case ${1:-} in
lock) lock ;;
build) build ;;
verify)
  shift
  audit "$BASE" "$@"
  ;;
*) die "usage: rootfs.sh lock | build | verify [ELF|DIR]" ;;
esac
