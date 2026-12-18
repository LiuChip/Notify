#!/usr/bin/env bash
# Reassemble the emulator-tested r30 payload from cached binary inputs.
set -euo pipefail
if [[ $# != 4 ]]; then
    echo "Usage: $0 DEB_DIR WHEEL_DIR NDK_DIR NEW_OUTPUT_DIR" >&2
    exit 2
fi
root=$(cd "$(dirname "$0")" && pwd -P)
debs=$(cd "$1" && pwd -P)
wheels=$(cd "$2" && pwd -P)
ndk=$(cd "$3" && pwd -P)
out=$(cd "$(dirname "$4")" && printf '%s/%s' "$PWD" "$(basename "$4")")
[[ ! -e "$out" && ! -L "$out" ]] || { echo "Output already exists: $out" >&2; exit 2; }
shopt -s nullglob
readelf=("$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-readelf)
[[ ${#readelf[@]} == 1 && -x ${readelf[0]} ]] || { echo 'Expected one NDK llvm-readelf' >&2; exit 2; }
export PATH="${readelf[0]%/*}:$PATH" LC_ALL=C
mkdir "$out"
stage="$out/stage"
native="$out/payload/jniLibs/arm64-v8a"
mkdir -p "$stage/bin" "$stage/lib/python3/site-packages" "$native"

docker run --rm -i --platform linux/amd64 --network none \
    --mount "type=bind,src=$debs,dst=/debs,readonly" \
    --mount "type=bind,src=$stage,dst=/stage" \
    --mount "type=bind,src=$native,dst=/native" \
    --entrypoint /bin/bash \
    ghcr.io/termux/package-builder@sha256:8ccc8295d548427a202f81e798badf4a2b55193f91887c0cfa06ef5542da80aa -s <<'BUILDER'
set -euo pipefail
cd /debs
sha256sum -c <<'HASHES'
a9558683c63e5900eb771f0fc6162743c3900ea7fbb4afbceb44083e33778c56  python_3.14.10-2_aarch64.deb
f2f145d6135ad4843ac9670153be3e3944dc1e6f1736d46d2306c28f2b86f517  libandroid-support_29-1_aarch64.deb
e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e  zlib_1.4_aarch64.deb
a2fb7856875e63ef6b90442752e05974813372c3ca86d2513a78ea43c67a0f8b  openssl_1:3.6.5_aarch64.deb
3f6368dbaa1faf4d6edf2844f6312d5eea25ebf1aea5912bd5cf622f7cb0083c  libsqlite_3.54.1-2_aarch64.deb
ac744cb7cd047997da4410ca11d356ca9c952aa474b14a0032414d5677e0fbf1  libexpat_2.11.0_aarch64.deb
HASHES
scratch=$(mktemp -d)
for package in python_3.14.10-2 libandroid-support_29-1 zlib_1.4 openssl_1:3.6.5 libsqlite_3.54.1-2 libexpat_2.11.0; do
    dpkg-deb --fsys-tarfile "${package}_aarch64.deb" | bsdtar -xf - -C "$scratch"
done
cd "$scratch/data/data/com.termux/files/usr"
[[ $(patchelf --version) == 'patchelf 0.18.0' ]]
stage_elf() {
    local source=$1 name=$2 page=16384 dependency mapped
    local target="/native/$name"
    case "$name" in
        libtermux_expat.so|libpython_ext_binascii.so|libpython_ext_pyexpat.so) page=65536 ;;
    esac
    cp -L "$source" "$target"
    case "$name" in
        libtermux_*) patchelf --page-size "$page" --set-soname "$name" "$target" ;;
    esac
    if [[ -n $(patchelf --print-rpath "$target") ]]; then
        patchelf --page-size "$page" --remove-rpath "$target"
    fi
    for dependency in $(patchelf --print-needed "$target"); do
        case "$dependency" in
            libexpat.so.1) mapped=libtermux_expat.so ;;
            libz.so.1) mapped=libtermux_z.so ;;
            libssl.so.3) mapped=libtermux_ssl.so ;;
            libcrypto.so.3) mapped=libtermux_crypto.so ;;
            *) continue ;;
        esac
        patchelf --page-size "$page" --replace-needed "$dependency" "$mapped" "$target"
    done
}
stage_elf bin/python3.14 libpython3.so
for name in libpython3.14.so libandroid-support.so libsqlite3.so; do
    stage_elf "lib/$name" "$name"
done
stage_elf lib/libexpat.so.1 libtermux_expat.so
stage_elf lib/libz.so.1 libtermux_z.so
stage_elf lib/libssl.so.3 libtermux_ssl.so
stage_elf lib/libcrypto.so.3 libtermux_crypto.so
for module in _ssl _socket _struct binascii math pyexpat _bisect _csv _decimal array \
              _blake2 _md5 _posixsubprocess _random _sha1 _sha2 _sha3 select unicodedata _sqlite3 zlib; do
    stage_elf "lib/python3.14/lib-dynload/$module.cpython-314-aarch64-linux-android.so" "libpython_ext_$module.so"
done
cp /native/libpython3.so /stage/bin/python3
cd lib/python3.14
python3 - <<'PY'
from pathlib import Path
from zipfile import ZipFile, ZipInfo

excluded = {'site-packages', 'test', 'config-3.14-aarch64-linux-android', 'lib-dynload'}
with ZipFile('/stage/lib/python3/python314.zip', 'x') as archive:
    for path in sorted(Path('.').rglob('*.py')):
        if path.is_file() and not path.is_symlink() and excluded.isdisjoint(path.parts):
            archive.writestr(ZipInfo(path.as_posix()), path.read_bytes())
    if len(archive.namelist()) != 564:
        raise SystemExit('Unexpected CPython standard-library member count')
PY
BUILDER

python3 - "$wheels" "$stage" <<'PY'
from hashlib import sha256
from pathlib import Path
import sys
from zipfile import ZipFile

wheel_dir, stage = map(Path, sys.argv[1:])
wheels = {
    'defusedxml-0.7.1-py2.py3-none-any.whl': 'a352e7e428770286cc899e2542b6cdaedb2b4953ff269a210103ec58f6198a61',
    'et_xmlfile-2.0.0-py3-none-any.whl': '7a91720bc756843502c3b7504c77b8fe44217c85c537d85037f0f536151b2caa',
    'openpyxl-3.1.5-py2.py3-none-any.whl': '5282c12b107bffeef825f4617dc029afaf41d0ea60823bbb665ef3079dc79de2',
    'pypdf-7.1.0-py3-none-any.whl': '47cca6b24bdcf4c4d65b5f7b8b972535c61710a061261e737688777cfd9a7bfb',
}
site = stage / 'lib/python3/site-packages'
for name, digest in wheels.items():
    path = wheel_dir / name
    if sha256(path.read_bytes()).hexdigest() != digest:
        raise SystemExit(f'Incorrect wheel SHA-256: {name}')
    with ZipFile(path) as archive:
        archive.extractall(site)
with (stage / 'MANIFEST.sha256').open('x', encoding='ascii') as manifest:
    print('# Experimental Termux r30 payload. Native provenance not fully verified.', file=manifest)
    for name, digest in wheels.items():
        print(f'# wheel {digest} {name}', file=manifest)
    for path in sorted(p for p in stage.rglob('*') if p.is_file() and p.name != 'MANIFEST.sha256'):
        print(f'{sha256(path.read_bytes()).hexdigest()}  {path.relative_to(stage).as_posix()}', file=manifest)
PY
SOURCE_DATE_EPOCH=0 bash "$root/build_bootstrap.sh" "$ndk" "$stage" "$out/payload"
bash "$root/verify_bootstrap.sh" "$out/payload"
(cd "$native" && shasum -a 256 *.so) > "$out/payload/NATIVE-SHA256SUMS"
expected_zip=118730b6d70a6db335e9b67de9bdcd0666ff3a9c80442c8da7d9df65366ef351
(cd "$out/payload" && printf '%s  bootstrap-arm64-v8a.zip\n' "$expected_zip" | shasum -a 256 -c -)
