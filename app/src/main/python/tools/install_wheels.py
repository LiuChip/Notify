"""One-shot installer for the pinned APK pip. Never import the downloaded code here."""
import hashlib
import importlib.metadata as metadata
import json
import os
from pathlib import Path
import stat
import sys
from urllib.parse import urlsplit
from zipfile import ZipFile

PIP_SHA256 = 'bdb1b08f4274833d62c1aa29e20907365a2ceb950410df15fc9521bad440122b'
BUNDLED = ('openpyxl', 'pypdf', 'et-xmlfile', 'defusedxml')
RESERVED = sys.stdlib_module_names | {'pip', 'sitecustomize', 'usercustomize', 'et_xmlfile', *BUNDLED}
MAX_PACKAGES = 32


class Rejected(Exception):
    pass


def inspect_files(wheels, max_bytes=48 * 1024 * 1024):
    files = set()
    for wheel in wheels:
        with ZipFile(wheel) as archive:
            for entry in archive.infolist():
                path = entry.orig_filename.removesuffix('/')
                parts = path.split('/')
                if (set(parts) & {'', '.', '..'} or '\\' in path or '\0' in path
                        or stat.S_ISLNK(entry.external_attr >> 16) or parts[0].endswith('.data')):
                    raise Rejected()
                if entry.is_dir():
                    continue
                max_bytes -= entry.file_size
                if (max_bytes < 0 or len(files) >= 6000 or path in files
                        or parts[0].removesuffix('.py') in RESERVED
                        or path.lower().endswith(('.so', '.dll', '.pyd', '.dylib', '.pyc', '.pth'))):
                    raise Rejected()
                files.add(path)
                with archive.open(entry) as stream:
                    if stream.read(4) == b'\x7fELF':
                        raise Rejected()


def allowed_url(url):
    parsed = urlsplit(url)
    return parsed.scheme == 'https' and parsed.netloc in {'pypi.org', 'files.pythonhosted.org'}


def restrict_pip():
    # These hooks are scoped to this process and this exact pip wheel. Include redirects
    # and streaming downloads, not just the index URL and Content-Length header.
    from pip._internal.network.session import PipSession
    from pip._internal.operations.install import wheel
    from pip._vendor.urllib3.response import HTTPResponse
    send = PipSession.send
    stream = HTTPResponse.stream
    remaining = 32 * 1024 * 1024

    def checked_send(session, request, **kwargs):
        if not allowed_url(request.url):
            raise Rejected()
        return send(session, request, **kwargs)

    def checked_stream(response, *args, **kwargs):
        nonlocal remaining
        for chunk in stream(response, *args, **kwargs):
            remaining -= len(chunk)
            if remaining < 0:
                raise Rejected()
            yield chunk

    PipSession.send = checked_send
    HTTPResponse.stream = checked_stream
    # Only importable modules are needed. Do not generate any console/GUI launchers.
    wheel.get_entrypoints = lambda distribution: ({}, {})


def install(work, previous, specs):
    pip = Path(sys.prefix) / 'lib/python3/pip.whl'
    if not pip.is_file() or hashlib.sha256(pip.read_bytes()).hexdigest() != PIP_SHA256:
        return 10
    # All temporary files, including extracted TLS roots, live under the disposable work dir.
    os.chdir(work)
    os.environ.update(HOME=str(work), TMPDIR=str(work), PIP_CONFIG_FILE=os.devnull)
    sys.path.insert(0, str(pip))
    from pip._internal.cli.main import main
    from pip._vendor.packaging.requirements import Requirement, InvalidRequirement
    from pip._vendor.packaging.utils import canonicalize_name, parse_wheel_filename
    from pip._vendor.packaging.version import Version
    restrict_pip()
    try:
        requested = [Requirement(spec) for spec in specs]
    except InvalidRequirement:
        return 11
    if not requested or any(r.url or r.marker or r.extras for r in requested):
        return 11
    bundled = {name: metadata.version(name) for name in BUNDLED}
    old = json.loads(previous.read_text()) if previous.is_file() else {}
    pins = dict(old)
    for req in requested:
        name = canonicalize_name(req.name)
        if name in BUNDLED:
            if Version(bundled[name]) not in req.specifier:
                return 12
        elif name not in old or Version(old[name]['version']) not in req.specifier:
            pins.pop(name, None)
    if all(canonicalize_name(req.name) in pins.keys() | bundled.keys() for req in requested):
        return 0  # Already satisfied; Kotlin leaves the active tree untouched.

    constraints = work / 'constraints.txt'
    constraints.write_text(''.join(f'{name}=={version}\n' for name, version in bundled.items()))
    common = ['--isolated', '--no-input', '--no-cache-dir', '--disable-pip-version-check',
              '--progress-bar', 'off', '--only-binary=:all:', '--quiet']
    locked = [f"{name}=={Version(data['version'])}" for name, data in pins.items()]
    downloads = work / 'wheels'
    if main(['download', *common, '--platform', 'any', '--abi', 'none', '--implementation', 'py',
             '--index-url', 'https://pypi.org/simple/', '--timeout', '12', '--retries', '1',
             '--resume-retries', '0', '--dest', str(downloads), '-c', str(constraints),
             *locked, *specs]):
        return 13
    wheels = []
    resolved = {}
    for path in sorted(downloads.iterdir()):
        name, version, _, tags = parse_wheel_filename(path.name)
        if name in BUNDLED and str(version) == bundled[name]:
            continue  # The trusted document libraries are already on the runner's path.
        if (name in resolved or name in RESERVED or len(resolved) >= MAX_PACKAGES
                or len(name) > 100 or len(str(version)) > 80
                or any(tag.platform != 'any' or tag.abi != 'none' for tag in tags)):
            raise Rejected()
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if name in pins and pins[name]['sha256'] != digest:
            raise Rejected()
        resolved[name] = {'version': str(version), 'sha256': digest}
        wheels.append(path)
    if not pins.keys() <= resolved.keys() or not all(
            canonicalize_name(req.name) in resolved.keys() | bundled.keys() for req in requested):
        raise Rejected()
    inspect_files(wheels)
    candidate = work / 'candidate'
    target = candidate / 'packages'
    if main(['install', *common, '--no-index', '--no-deps', '--no-compile', '--ignore-installed',
             '--target', str(target), *map(str, wheels)]):
        return 14
    # Read the installed metadata without adding the writable target to sys.path.
    installed = {canonicalize_name(dist.name): dist.version
                 for dist in metadata.distributions(path=[str(target)])}
    if installed.keys() != resolved.keys() or any(
            Version(installed[name]) != Version(data['version']) for name, data in resolved.items()):
        raise Rejected()
    (candidate / 'lock.json').write_text(json.dumps(resolved, sort_keys=True))
    return 0


if __name__ == '__main__':
    try:
        sys.exit(install(Path(__file__).parent, Path(sys.argv[1]), sys.argv[2:]))
    except Rejected:
        sys.exit(15)
