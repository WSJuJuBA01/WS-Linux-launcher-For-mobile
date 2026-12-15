
#!/usr/bin/env python3
# WS Linux - QEMU runtime downloader
# ARM64 + x86_64

import gzip
import hashlib
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request

from collections import defaultdict, deque
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]

ASSETS = ROOT / "app" / "src" / "main" / "assets"
PREFIX = ASSETS / "qemu-prefix"
DEBS = ROOT / ".qemu-debs"

BASE = "https://packages.termux.dev/apt/termux-main"
INDEX_URL = BASE + "/dists/stable/main/binary-aarch64/Packages.gz"

TERMUX_PREFIX = "/data/data/com.termux/files/usr"

USER_AGENT = "WS-Linux-VM-Builder/2.2"

ROOT_PACKAGES = [
    "qemu-system-x86-64-headless",
    "qemu-system-aarch64-headless",
    "libandroid-shmem",
    "ca-certificates",
]


# --------------------------------------------------
# DOWNLOAD
# --------------------------------------------------

def fetch_bytes(url, attempts=3):

    last_error = None

    for attempt in range(1, attempts + 1):

        try:

            request = urllib.request.Request(
                url,
                headers={"User-Agent": USER_AGENT}
            )

            with urllib.request.urlopen(
                request,
                timeout=120
            ) as response:

                return response.read()

        except Exception as exc:

            last_error = exc

            print(
                f"WARNING: попытка {attempt}/{attempts}: {exc}",
                flush=True
            )

            if attempt < attempts:
                time.sleep(attempt * 2)

    raise RuntimeError(
        f"Не удалось скачать {url}: {last_error}"
    )


# --------------------------------------------------
# PACKAGE INDEX
# --------------------------------------------------

def parse_index(raw):

    packages = {}

    for block in re.split(rb"\n\s*\n", raw):

        fields = {}
        current_key = None

        for line in block.decode(
            "utf-8",
            "replace"
        ).splitlines():

            if line.startswith((" ", "\t")) and current_key:

                fields[current_key] += " " + line.strip()

            elif ": " in line:

                current_key, value = line.split(": ", 1)
                fields[current_key] = value

        name = fields.get("Package")

        if name and fields.get("Filename"):
            packages[name] = fields

    return packages


# --------------------------------------------------
# DEPENDENCIES
# --------------------------------------------------

def dependency_groups(value):

    groups = []

    for group in (value or "").split(","):

        alternatives = []

        for alt in group.split("|"):

            alt = re.sub(r"\([^)]*\)", " ", alt)
            alt = re.sub(r"\[[^]]*\]", " ", alt)
            alt = re.sub(r"<[^>]*>", " ", alt)

            match = re.search(
                r"[A-Za-z0-9][A-Za-z0-9+.-]*",
                alt
            )

            if match:
                alternatives.append(match.group(0))

        if alternatives:
            groups.append(alternatives)

    return groups


def build_providers(packages):

    providers = defaultdict(list)

    for name, metadata in packages.items():

        for group in dependency_groups(
            metadata.get("Provides", "")
        ):

            for provided in group:
                providers[provided].append(name)

    return providers


def resolve_dependency(alternatives, packages, providers):

    for name in alternatives:

        if name in packages:
            return name

        candidates = providers.get(name, [])

        if candidates:
            return candidates[0]

    return None


# --------------------------------------------------
# PACKAGE DOWNLOAD
# --------------------------------------------------

def download_package(name, metadata, destination):

    filename = metadata["Filename"].lstrip("/")
    url = BASE + "/" + filename

    payload = fetch_bytes(url)

    expected = metadata.get("SHA256", "").strip().lower()
    actual = hashlib.sha256(payload).hexdigest()

    if not expected or actual != expected:

        raise RuntimeError(
            f"SHA256 не совпал для {name}"
        )

    destination.write_bytes(payload)


# --------------------------------------------------
# SYMLINK HELPERS
# --------------------------------------------------

def map_termux_target(raw_target, link_path):

    if raw_target.startswith(TERMUX_PREFIX + "/"):

        return (
            PREFIX /
            raw_target[len(TERMUX_PREFIX) + 1:]
        )

    if raw_target == TERMUX_PREFIX:
        return PREFIX

    if os.path.isabs(raw_target):
        return None

    return link_path.parent / raw_target


def inside_prefix(path):

    try:

        path.relative_to(PREFIX.resolve())
        return True

    except ValueError:
        return False


# --------------------------------------------------
# SYMLINK PROCESSING
# --------------------------------------------------

def flatten_symlinks():

    print(
        "Обрабатываю символические ссылки...",
        flush=True
    )

    for current, dirs, files in os.walk(
        PREFIX,
        topdown=False,
        followlinks=False
    ):

        for name in dirs + files:

            item = Path(current) / name

            if not item.is_symlink():
                continue

            raw_target = os.readlink(item)

            candidate = map_termux_target(
                raw_target,
                item
            )

            # External absolute link
            if candidate is None:

                print(
                    f"[SKIP] Внешняя ссылка: "
                    f"{item.relative_to(PREFIX)}",
                    flush=True
                )

                item.unlink()
                continue

            # Missing optional link
            try:

                target = candidate.resolve(strict=True)

            except (OSError, RuntimeError):

                print(
                    f"[SKIP] Недоступная ссылка: "
                    f"{item.relative_to(PREFIX)}",
                    flush=True
                )

                item.unlink()
                continue

            # Do not copy anything outside runtime
            if not inside_prefix(target):

                print(
                    f"[SKIP] Внешняя цель: "
                    f"{item.relative_to(PREFIX)}",
                    flush=True
                )

                item.unlink()
                continue

            # Remove the link before creating its replacement
            item.unlink()

            if target.is_dir():

                shutil.copytree(
                    target,
                    item,
                    symlinks=False
                )

            elif target.is_file():

                shutil.copy2(
                    target,
                    item
                )

            else:

                print(
                    f"[SKIP] Неизвестная цель: {item}",
                    flush=True
                )

                continue

            print(
                f"[LINK] {item.relative_to(PREFIX)}",
                flush=True
            )

    # Final check
    remaining = []

    for current, dirs, files in os.walk(
        PREFIX,
        followlinks=False
    ):

        for name in dirs + files:

            path = Path(current) / name

            if path.is_symlink():
                remaining.append(str(path))

    if remaining:

        raise RuntimeError(
            "Остались символические ссылки: "
            + ", ".join(remaining[:20])
        )


# --------------------------------------------------
# MAIN
# --------------------------------------------------

def main():

    print()
    print("================================")
    print(" WS LINUX QEMU RUNTIME BUILDER")
    print(" ARM64 + x86_64")
    print("================================")
    print()

    # 1. Download package index

    print("[1/5] Загружаю индекс Termux...", flush=True)

    raw = fetch_bytes(INDEX_URL)

    packages = parse_index(
        gzip.decompress(raw)
    )

    providers = build_providers(packages)

    for name in ROOT_PACKAGES:

        if name not in packages:

            raise RuntimeError(
                f"Не найден обязательный пакет: {name}"
            )

    # 2. Resolve dependencies

    print("[2/5] Разрешаю зависимости...", flush=True)

    selected = set()
    queue = deque(ROOT_PACKAGES)

    while queue:

        name = queue.popleft()

        if name in selected:
            continue

        metadata = packages.get(name)

        if metadata is None:

            raise RuntimeError(
                f"Пакет отсутствует в индексе: {name}"
            )

        selected.add(name)

        dependencies = ",".join(
            value
            for value in (
                metadata.get("Pre-Depends", ""),
                metadata.get("Depends", "")
            )
            if value
        )

        for alternatives in dependency_groups(dependencies):

            dependency = resolve_dependency(
                alternatives,
                packages,
                providers
            )

            if dependency is None:

                raise RuntimeError(
                    f"Не удалось разрешить зависимость "
                    f"{name}: {' | '.join(alternatives)}"
                )

            if dependency not in selected:
                queue.append(dependency)

    print(
        f"Всего пакетов: {len(selected)}",
        flush=True
    )

    # 3. Prepare directories

    if PREFIX.exists():
        shutil.rmtree(PREFIX)

    if DEBS.exists():
        shutil.rmtree(DEBS)

    PREFIX.mkdir(
        parents=True,
        exist_ok=True
    )

    DEBS.mkdir(
        parents=True,
        exist_ok=True
    )

    # 4. Download and extract

    print("[3/5] Скачиваю и распаковываю пакеты...", flush=True)

    for index, name in enumerate(
        sorted(selected),
        start=1
    ):

        metadata = packages[name]

        deb = DEBS / f"{name}.deb"

        print(
            f"[{index}/{len(selected)}] {name}",
            flush=True
        )

        download_package(
            name,
            metadata,
            deb
        )

        subprocess.run(
            [
                "dpkg-deb",
                "-x",
                str(deb),
                str(PREFIX)
            ],
            check=True
        )

    # 5. Prepare runtime

    print("[4/5] Обрабатываю runtime...", flush=True)

    flatten_symlinks()

    # Remove development-only files

    for relative in (
        "share/man",
        "share/doc",
        "include",
        "lib/pkgconfig"
    ):

        path = PREFIX / relative

        if path.exists():
            shutil.rmtree(path)

    # Check QEMU binaries

    binaries = [
        PREFIX / "bin/qemu-system-aarch64",
        PREFIX / "bin/qemu-system-x86_64"
    ]

    for binary in binaries:

        if not binary.is_file():

            raise RuntimeError(
                f"Не найден QEMU-бинарник: {binary}"
            )

        if binary.stat().st_size == 0:

            raise RuntimeError(
                f"Пустой QEMU-бинарник: {binary}"
            )

        binary.chmod(
            binary.stat().st_mode | 0o111
        )

    # Check certificates

    cert_file = PREFIX / "etc/tls/cert.pem"

    if cert_file.exists():

        print(
            "CA certificates: OK",
            flush=True
        )

    else:

        print(
            "WARNING: cert.pem не найден",
            flush=True
        )

    # Cleanup

    shutil.rmtree(
        DEBS,
        ignore_errors=True
    )

    print("[5/5] Сборка runtime завершена!", flush=True)

    print()
    print("ARM64:", binaries[0])
    print("x86_64:", binaries[1])
    print("PREFIX:", PREFIX)
    print()
    print("SUCCESS")


if __name__ == "__main__":

    try:

        main()

    except Exception as exc:

        print(
            f"ERROR: {exc}",
            file=sys.stderr,
            flush=True
        )

        sys.exit(1)
