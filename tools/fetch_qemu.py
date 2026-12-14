
#!/usr/bin/env python3
"""Download Termux/aarch64 QEMU and its runtime dependencies."""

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

USER_AGENT = "WS-Linux-VM-Builder/2.1"


def fetch_bytes(url, attempts=3):
    last_error = None

    for attempt in range(1, attempts + 1):
        try:
            request = urllib.request.Request(
                url,
                headers={"User-Agent": USER_AGENT}
            )

            with urllib.request.urlopen(request, timeout=120) as response:
                return response.read()

        except Exception as exc:
            last_error = exc

            if attempt < attempts:
                time.sleep(attempt * 2)

    raise RuntimeError(
        f"Не удалось скачать {url}: {last_error}"
    )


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


def split_dependency_groups(value):
    groups = []

    if not value:
        return groups

    for group in value.split(","):
        alternatives = []

        for alternative in group.split("|"):
            item = re.sub(r"\([^)]*\)", " ", alternative)
            item = re.sub(r"\[[^]]*\]", " ", item)
            item = re.sub(r"<[^>]*>", " ", item)

            match = re.search(
                r"[A-Za-z0-9][A-Za-z0-9+.-]*",
                item
            )

            if match:
                alternatives.append(match.group(0))

        if alternatives:
            groups.append(alternatives)

    return groups


def build_providers(packages):
    providers = defaultdict(list)

    for package_name, metadata in packages.items():
        groups = split_dependency_groups(
            metadata.get("Provides", "")
        )

        for group in groups:
            for provided_name in group:
                providers[provided_name].append(package_name)

    return providers


def resolve_package_name(alternatives, packages, providers):
    for name in alternatives:
        if name in packages:
            return name

        candidates = providers.get(name, [])

        if candidates:
            return candidates[0]

    return None


def download_package(name, metadata, destination):
    filename = metadata["Filename"].lstrip("/")
    url = BASE + "/" + filename

    payload = fetch_bytes(url)

    expected = metadata.get("SHA256", "").strip().lower()
    actual = hashlib.sha256(payload).hexdigest()

    if not expected or actual != expected:
        raise RuntimeError(
            f"SHA256 не совпал для {name}: "
            f"ожидался {expected or 'пустой хэш'}, "
            f"получен {actual}"
        )

    destination.write_bytes(payload)


def resolve_termux_symlink(link_path, raw_target, prefix_root):
    if os.path.isabs(raw_target):

        if raw_target == TERMUX_PREFIX:
            candidate = prefix_root

        elif raw_target.startswith(TERMUX_PREFIX + "/"):
            candidate = (
                prefix_root /
                raw_target[len(TERMUX_PREFIX) + 1:]
            )

        else:
            candidate = Path(raw_target)

    else:
        candidate = link_path.parent / raw_target

    resolved = candidate.resolve(strict=True)
    root_resolved = prefix_root.resolve()

    try:
        resolved.relative_to(root_resolved)

    except ValueError as exc:
        raise RuntimeError(
            f"Ссылка выходит за пределы QEMU runtime: "
            f"{link_path} -> {raw_target}"
        ) from exc

    return resolved


def flatten_symlinks(prefix_root):
    """Replace symlinks with real files for Android APK assets."""

    for current, dirs, files in os.walk(
        prefix_root,
        topdown=False,
        followlinks=False
    ):

        for name in dirs + files:
            item = Path(current) / name

            if not item.is_symlink():
                continue

            raw_target = os.readlink(item)

            target = resolve_termux_symlink(
                item,
                raw_target,
                prefix_root
            )

            if target == item:
                raise RuntimeError(
                    f"Циклическая ссылка: {item}"
                )

            item.unlink()

            if target.is_dir():

                shutil.copytree(
                    target,
                    item,
                    symlinks=False
                )

            elif target.is_file():

                shutil.copy2(target, item)

            else:
                raise RuntimeError(
                    f"Неизвестный тип цели ссылки: {target}"
                )

    remaining = []

    for current, dirs, files in os.walk(
        prefix_root,
        followlinks=False
    ):

        for name in dirs + files:
            item = Path(current) / name

            if item.is_symlink():
                remaining.append(
                    str(item.relative_to(prefix_root))
                )

    if remaining:
        raise RuntimeError(
            "Не удалось преобразовать символические ссылки: "
            + ", ".join(remaining[:20])
        )


def main():

    print("[1/5] Загружаю индекс Termux...", flush=True)

    index_raw = fetch_bytes(INDEX_URL)

    try:
        index_raw = gzip.decompress(index_raw)

    except OSError as exc:
        raise RuntimeError(
            "Индекс Termux повреждён или не является gzip"
        ) from exc

    packages = parse_index(index_raw)
    providers = build_providers(packages)

    roots = [
        "qemu-system-x86-64-headless",
        "qemu-system-aarch64-headless",
        "libandroid-shmem",
    ]

    for root_name in roots:

        if root_name not in packages:
            raise RuntimeError(
                f"В индексе Termux не найден пакет {root_name}. "
                "Проверь доступность репозитория."
            )

    print("[2/5] Разрешаю зависимости QEMU...", flush=True)

    selected = set()
    queue = deque(roots)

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

        depends = ",".join(
            part
            for part in (
                metadata.get("Pre-Depends", ""),
                metadata.get("Depends", ""),
            )
            if part
        )

        for alternatives in split_dependency_groups(depends):

            dependency = resolve_package_name(
                alternatives,
                packages,
                providers
            )

            if dependency is None:
                raise RuntimeError(
                    f"Не удалось разрешить зависимость {name}: "
                    f"{' | '.join(alternatives)}"
                )

            if dependency not in selected:
                queue.append(dependency)

    print(
        f"Будет загружено пакетов: {len(selected)}",
        flush=True
    )

    if PREFIX.exists():
        shutil.rmtree(PREFIX)

    if DEBS.exists():
        shutil.rmtree(DEBS)

    PREFIX.mkdir(parents=True, exist_ok=True)
    DEBS.mkdir(parents=True, exist_ok=True)

    print("[3/5] Скачиваю и распаковываю пакеты...", flush=True)

    for index, name in enumerate(sorted(selected), start=1):

        metadata = packages[name]
        deb_path = DEBS / f"{name}.deb"

        print(
            f"[{index}/{len(selected)}] {name}",
            flush=True
        )

        download_package(
            name,
            metadata,
            deb_path
        )

        subprocess.run(
            [
                "dpkg-deb",
                "-x",
                str(deb_path),
                str(PREFIX)
            ],
            check=True
        )

    print(
        "[4/5] Подготавливаю runtime для Android...",
        flush=True
    )

    flatten_symlinks(PREFIX)

    for relative in (
        "share/man",
        "share/doc",
        "include",
        "lib/pkgconfig",
    ):

        path = PREFIX / relative

        if path.exists():
            shutil.rmtree(path)

    arm_binary = PREFIX / "bin/qemu-system-aarch64"
    x86_binary = PREFIX / "bin/qemu-system-x86_64"

    for binary in (arm_binary, x86_binary):

        if not binary.is_file() or binary.stat().st_size == 0:
            raise RuntimeError(
                f"Не найден бинарник QEMU: {binary}"
            )

        binary.chmod(
            binary.stat().st_mode | 0o111
        )

    qemu_data = PREFIX / "share/qemu"

    if not qemu_data.exists():
        print(
            "WARNING: share/qemu отсутствует; "
            "потребуется отдельная проверка каталога данных QEMU.",
            flush=True
        )

    shutil.rmtree(DEBS, ignore_errors=True)

    print("[5/5] QEMU runtime готов.", flush=True)

    print(f"ARM64 binary: {arm_binary}", flush=True)
    print(f"x86_64 binary: {x86_binary}", flush=True)


if __name__ == "__main__":

    try:
        raise SystemExit(main())

    except Exception as error:

        print(
            f"ERROR: {error}",
            file=sys.stderr,
            flush=True
        )

        raise SystemExit(1)
