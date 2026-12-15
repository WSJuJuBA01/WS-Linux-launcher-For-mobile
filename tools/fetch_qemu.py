
#!/usr/bin/env python3
# WS Linux - QEMU Runtime Builder
# ARM64 host / ARM64 + x86_64 guest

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


# ==================================================
# PATHS
# ==================================================

ROOT = Path(__file__).resolve().parents[1]

ASSETS = ROOT / "app" / "src" / "main" / "assets"
PREFIX = ASSETS / "qemu-prefix"
DEBS = ROOT / ".qemu-debs"

TERMUX_PREFIX = "/data/data/com.termux/files/usr"

BASE = "https://packages.termux.dev/apt/termux-main"

INDEX_URL = (
    BASE
    + "/dists/stable/main/binary-aarch64/Packages.gz"
)

USER_AGENT = "WS-Linux-Builder/3.0"


ROOT_PACKAGES = [
    "qemu-system-x86-64-headless",
    "qemu-system-aarch64-headless",
    "libandroid-shmem",
    "ca-certificates",
]


# ==================================================
# DOWNLOAD
# ==================================================

def fetch_bytes(url, attempts=3):

    last_error = None

    for attempt in range(1, attempts + 1):

        try:

            request = urllib.request.Request(
                url,
                headers={
                    "User-Agent": USER_AGENT
                }
            )

            with urllib.request.urlopen(
                request,
                timeout=120
            ) as response:

                return response.read()

        except Exception as exc:

            last_error = exc

            print(
                f"[WARNING] Попытка {attempt}/{attempts}: {exc}",
                flush=True
            )

            if attempt < attempts:
                time.sleep(attempt * 2)

    raise RuntimeError(
        f"Не удалось скачать {url}: {last_error}"
    )


# ==================================================
# PACKAGE INDEX
# ==================================================

def parse_index(raw):

    packages = {}

    content = raw.decode(
        "utf-8",
        "replace"
    )

    for block in re.split(
        r"\n\s*\n",
        content
    ):

        fields = {}
        current_key = None

        for line in block.splitlines():

            if line.startswith((" ", "\t")) and current_key:

                fields[current_key] += " " + line.strip()

            elif ": " in line:

                current_key, value = line.split(
                    ": ",
                    1
                )

                fields[current_key] = value

        name = fields.get("Package")

        if name and fields.get("Filename"):
            packages[name] = fields

    return packages


# ==================================================
# DEPENDENCIES
# ==================================================

def dependency_groups(value):

    groups = []

    for group in (value or "").split(","):

        alternatives = []

        for alt in group.split("|"):

            alt = re.sub(
                r"\([^)]*\)",
                " ",
                alt
            )

            alt = re.sub(
                r"\[[^]]*\]",
                " ",
                alt
            )

            alt = re.sub(
                r"<[^>]*>",
                " ",
                alt
            )

            match = re.search(
                r"[A-Za-z0-9][A-Za-z0-9+.-]*",
                alt
            )

            if match:

                alternatives.append(
                    match.group(0)
                )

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


def resolve_dependency(
    alternatives,
    packages,
    providers
):

    for name in alternatives:

        if name in packages:
            return name

        candidates = providers.get(
            name,
            []
        )

        if candidates:
            return candidates[0]

    return None


# ==================================================
# PACKAGE DOWNLOAD
# ==================================================

def download_package(
    name,
    metadata,
    destination
):

    filename = metadata["Filename"].lstrip("/")

    url = BASE + "/" + filename

    payload = fetch_bytes(url)

    expected = metadata.get(
        "SHA256",
        ""
    ).strip().lower()

    actual = hashlib.sha256(
        payload
    ).hexdigest()

    if not expected:

        raise RuntimeError(
            f"Для пакета {name} отсутствует SHA256"
        )

    if actual != expected:

        raise RuntimeError(
            f"SHA256 не совпал для {name}"
        )

    destination.write_bytes(payload)


# ==================================================
# NORMALIZE TERMUX PREFIX
# ==================================================

def normalize_termux_prefix():

    print(
        "Нормализую структуру Termux...",
        flush=True
    )

    nested = (
        PREFIX
        / "data"
        / "data"
        / "com.termux"
        / "files"
        / "usr"
    )

    # Already normalized

    if not nested.is_dir():

        if (PREFIX / "bin").is_dir():

            print(
                "[OK] PREFIX уже находится в правильной структуре.",
                flush=True
            )

            return

        raise RuntimeError(
            "Не найдена папка распаковки Termux:\n"
            + str(nested)
        )

    # Move usr contents to PREFIX root

    items = list(nested.iterdir())

    for item in items:

        destination = PREFIX / item.name

        if destination.exists() or destination.is_symlink():

            if (
                item.is_dir()
                and not item.is_symlink()
                and destination.is_dir()
                and not destination.is_symlink()
            ):

                shutil.copytree(
                    item,
                    destination,
                    dirs_exist_ok=True,
                    symlinks=True
                )

                shutil.rmtree(item)

            else:

                raise RuntimeError(
                    "Конфликт при переносе Termux-файлов:\n"
                    + str(destination)
                )

        else:

            shutil.move(
                str(item),
                str(destination)
            )

    # Remove old nested tree

    old_data = PREFIX / "data"

    if old_data.exists():
        shutil.rmtree(old_data)

    print(
        "[OK] Termux PREFIX перенесён в корень.",
        flush=True
    )


# ==================================================
# SYMLINK HELPERS
# ==================================================

def map_termux_target(
    raw_target,
    link_path
):

    if raw_target.startswith(
        TERMUX_PREFIX + "/"
    ):

        relative = raw_target[
            len(TERMUX_PREFIX) + 1:
        ]

        return PREFIX / relative

    if raw_target == TERMUX_PREFIX:
        return PREFIX

    if os.path.isabs(raw_target):
        return None

    return link_path.parent / raw_target


def inside_prefix(path):

    try:

        path.relative_to(
            PREFIX.resolve()
        )

        return True

    except ValueError:
        return False


# ==================================================
# SYMLINK PROCESSING
# ==================================================

def flatten_symlinks():

    print(
        "Обрабатываю символические ссылки...",
        flush=True
    )

    # Several passes are needed because a copied
    # directory can contain additional symlinks.

    for pass_number in range(1, 11):

        print(
            f"Проход {pass_number}/10...",
            flush=True
        )

        found = 0

        for current, dirs, files in os.walk(
            PREFIX,
            topdown=False,
            followlinks=False
        ):

            for name in dirs + files:

                item = Path(current) / name

                if not item.is_symlink():
                    continue

                found += 1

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

                # Resolve link

                try:

                    target = candidate.resolve(
                        strict=True
                    )

                except (OSError, RuntimeError):

                    print(
                        f"[SKIP] Недоступная ссылка: "
                        f"{item.relative_to(PREFIX)}",
                        flush=True
                    )

                    item.unlink()
                    continue

                # Prevent copying outside PREFIX

                if not inside_prefix(target):

                    print(
                        f"[SKIP] Внешняя цель: "
                        f"{item.relative_to(PREFIX)}",
                        flush=True
                    )

                    item.unlink()
                    continue

                # Prevent copying a parent directory
                # into its own child.

                if target == item or target in item.parents:

                    print(
                        f"[SKIP] Циклическая ссылка: "
                        f"{item.relative_to(PREFIX)}",
                        flush=True
                    )

                    item.unlink()
                    continue

                # Remove original symlink

                item.unlink()

                # Copy actual target

                if target.is_dir():

                    shutil.copytree(
                        target,
                        item,
                        symlinks=True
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

        if found == 0:
            break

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
            "Остались символические ссылки:\n"
            + "\n".join(remaining[:20])
        )

    print(
        "[OK] Символические ссылки обработаны.",
        flush=True
    )


# ==================================================
# FIND QEMU BINARIES
# ==================================================

def find_qemu_binary(name):

    expected = PREFIX / "bin" / name

    if expected.is_file():
        return expected

    print(
        f"[SEARCH] Ищу {name}...",
        flush=True
    )

    matches = []

    for path in PREFIX.rglob(name):

        if path.is_file() and not path.is_symlink():
            matches.append(path)

    if not matches:

        print(
            "[DEBUG] Найденные QEMU-файлы:",
            flush=True
        )

        for path in PREFIX.rglob("*qemu*"):

            if path.is_file():

                print(
                    "  " + str(path.relative_to(PREFIX)),
                    flush=True
                )

        raise RuntimeError(
            f"Не найден QEMU-бинарник: {name}"
        )

    source = matches[0]

    print(
        f"[FOUND] {source.relative_to(PREFIX)}",
        flush=True
    )

    expected.parent.mkdir(
        parents=True,
        exist_ok=True
    )

    shutil.copy2(
        source,
        expected
    )

    return expected


def verify_qemu_binaries():

    print(
        "Проверяю QEMU-бинарники...",
        flush=True
    )

    names = [
        "qemu-system-aarch64",
        "qemu-system-x86_64"
    ]

    binaries = []

    for name in names:

        binary = find_qemu_binary(name)

        if not binary.exists():

            raise RuntimeError(
                f"Файл не существует: {binary}"
            )

        if binary.stat().st_size == 0:

            raise RuntimeError(
                f"Пустой бинарник: {binary}"
            )

        binary.chmod(
            binary.stat().st_mode | 0o111
        )

        print(
            f"[OK] {name}: "
            f"{binary.stat().st_size} bytes",
            flush=True
        )

        binaries.append(binary)

    return binaries


# ==================================================
# MAIN
# ==================================================

def main():

    print()
    print("========================================")
    print("       WS LINUX QEMU BUILDER")
    print("       ARM64 + x86_64")
    print("========================================")
    print()

    # ------------------------------------------------
    # 1. Download package index
    # ------------------------------------------------

    print(
        "[1/5] Загружаю индекс Termux...",
        flush=True
    )

    raw = fetch_bytes(INDEX_URL)

    packages = parse_index(
        gzip.decompress(raw)
    )

    if not packages:

        raise RuntimeError(
            "Индекс Termux пустой или не распознан."
        )

    providers = build_providers(
        packages
    )

    print(
        f"Найдено пакетов: {len(packages)}",
        flush=True
    )

    for name in ROOT_PACKAGES:

        if name not in packages:

            raise RuntimeError(
                f"Не найден обязательный пакет: {name}"
            )

    # ------------------------------------------------
    # 2. Resolve dependencies
    # ------------------------------------------------

    print(
        "[2/5] Разрешаю зависимости...",
        flush=True
    )

    selected = set()

    queue = deque(
        ROOT_PACKAGES
    )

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

        for alternatives in dependency_groups(
            dependencies
        ):

            dependency = resolve_dependency(
                alternatives,
                packages,
                providers
            )

            if dependency is None:

                raise RuntimeError(
                    "Не удалось разрешить зависимость "
                    f"{name}: {' | '.join(alternatives)}"
                )

            if dependency not in selected:
                queue.append(dependency)

    print(
        f"Всего пакетов для установки: {len(selected)}",
        flush=True
    )

    # ------------------------------------------------
    # 3. Prepare directories
    # ------------------------------------------------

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

    # ------------------------------------------------
    # 4. Download and extract packages
    # ------------------------------------------------

    print(
        "[3/5] Скачиваю и распаковываю пакеты...",
        flush=True
    )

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

    # ------------------------------------------------
    # 5. Prepare runtime
    # ------------------------------------------------

    print(
        "[4/5] Подготавливаю runtime...",
        flush=True
    )

    normalize_termux_prefix()

    flatten_symlinks()

    # Remove unnecessary development files

    for relative in (
        "share/man",
        "share/doc",
        "include",
        "lib/pkgconfig"
    ):

        path = PREFIX / relative

        if path.exists():
            shutil.rmtree(path)

    # Find and verify binaries

    binaries = verify_qemu_binaries()

    # Check certificates

    cert_candidates = [
        PREFIX / "etc/tls/cert.pem",
        PREFIX / "etc/tls/certificates.pem",
        PREFIX / "etc/ssl/cert.pem"
    ]

    cert_found = any(
        path.is_file()
        for path in cert_candidates
    )

    if cert_found:

        print(
            "[OK] CA certificates найдены.",
            flush=True
        )

    else:

        print(
            "[WARNING] CA certificates не найдены.",
            flush=True
        )

    # Cleanup downloaded packages

    shutil.rmtree(
        DEBS,
        ignore_errors=True
    )

    # ------------------------------------------------
    # DONE
    # ------------------------------------------------

    print(
        "[5/5] Runtime подготовлен!",
        flush=True
    )

    print()
    print("========================================")
    print("             BUILD SUCCESS")
    print("========================================")

    print()
    print("QEMU ARM64:")
    print(binaries[0])

    print()
    print("QEMU x86_64:")
    print(binaries[1])

    print()
    print("PREFIX:")
    print(PREFIX)

    print()


# ==================================================
# ENTRY POINT
# ==================================================

if __name__ == "__main__":

    try:

        main()

    except KeyboardInterrupt:

        print(
            "\nОперация отменена.",
            file=sys.stderr
        )

        sys.exit(130)

    except Exception as exc:

        print(
            f"\nERROR: {exc}",
            file=sys.stderr,
            flush=True
        )

        sys.exit(1)
