#!/usr/bin/env python3
"""Reúne las licencias de todo lo que viaja en el APK en `android/app/src/main/assets/licenses.txt`.

    scripts/update-licenses.py

Ejecutarlo al añadir o actualizar una dependencia. Lee las de Rust de `cargo metadata`, así que
necesita las dependencias ya bajadas, y las de Android de la lista de abajo.
"""

import json
import pathlib
import subprocess
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
TARGET = ROOT / "android/app/src/main/assets/licenses.txt"
SHIPPED = {"uniffi-bridge", "termux-agent"}
SPDX = "https://raw.githubusercontent.com/spdx/license-list-data/v3.27.0/text/"
OFL = "https://raw.githubusercontent.com/JetBrains/JetBrainsMono/v2.304/OFL.txt"
ANDROID = [
    ("AndroidX y Jetpack Compose", "Apache-2.0", "https://android.googlesource.com/platform/frameworks/support"),
    ("Kotlin y kotlinx.coroutines", "Apache-2.0", "https://github.com/JetBrains/kotlin"),
    ("JetBrains Annotations", "Apache-2.0", "https://github.com/JetBrains/java-annotations"),
    ("Guava ListenableFuture", "Apache-2.0", "https://github.com/google/guava"),
    ("AndroidSVG", "Apache-2.0", "https://github.com/BigBadaboom/androidsvg"),
    ("Java Native Access (JNA)", "Apache-2.0", "https://github.com/java-native-access/jna"),
]
RULE = "=" * 80


def fetch(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        return response.read().decode()


def shipped_crates():
    """Las dependencias que acaban en los binarios, sin las que solo sirven para compilar."""
    command = ["cargo", "metadata", "--format-version", "1", "--locked", "--filter-platform", "aarch64-linux-android"]
    metadata = json.loads(subprocess.run(command, cwd=ROOT, check=True, capture_output=True).stdout)
    packages = {package["id"]: package for package in metadata["packages"]}
    nodes = {node["id"]: node for node in metadata["resolve"]["nodes"]}
    pending = [id for id, package in packages.items() if package["name"] in SHIPPED]
    seen = set()
    while pending:
        id = pending.pop()
        if id in seen:
            continue
        seen.add(id)
        pending += [d["pkg"] for d in nodes[id]["deps"] if any(kind["kind"] is None for kind in d["dep_kinds"])]
    crates = [packages[id] for id in seen if packages[id]["source"]]
    return sorted(crates, key=lambda crate: (crate["name"], crate["version"]))


def license_files(crate):
    folder = pathlib.Path(crate["manifest_path"]).parent
    names = ("LICENSE", "LICENCE", "COPYING", "UNLICENSE", "NOTICE", "COPYRIGHT")
    return [file.read_text(errors="replace").strip() for file in sorted(folder.iterdir())
            if file.is_file() and file.name.upper().startswith(names)]


def main():
    texts = {}  # texto de licencia -> a quiénes se aplica
    for crate in shipped_crates():
        name = f"{crate['name']} {crate['version']} ({crate['license']})\n    {crate['repository'] or 'https://crates.io/crates/' + crate['name']}"
        found = license_files(crate)
        if not found:
            # Declara la licencia pero no trae su texto: va el oficial, con sus autores.
            license = "MPL-2.0" if "MPL" in crate["license"] else "MIT" if "MIT" in crate["license"] else "Apache-2.0"
            authors = ", ".join(author.split(" <")[0] for author in crate["authors"]) or f"los autores de {crate['name']}"
            text = fetch(SPDX + license + ".txt") if license not in OFFICIAL else OFFICIAL[license]
            OFFICIAL[license] = text
            found = [text.replace("<year> <copyright holders>", authors).strip()]
        for text in found:
            texts.setdefault(text, []).append(name)
    apache = fetch(SPDX + "Apache-2.0.txt").strip()
    texts.setdefault(apache, []).extend(f"{name} ({license})\n    {url}" for name, license, url in ANDROID)
    texts[fetch(OFL).strip()] = ["JetBrains Mono (OFL-1.1)\n    https://github.com/JetBrains/JetBrainsMono"]
    texts[(ROOT / "assets/icons/seti/LICENSE.txt").read_text().strip()] = ["Iconos de archivo Seti (MIT)\n    https://github.com/jesseweed/seti-ui"]
    texts[(ROOT / "assets/vscode/LICENSES.md").read_text().strip()] = ["Gramáticas, snippets y temas de VS Code (MIT y otras, detalladas abajo)\n    https://github.com/microsoft/vscode"]

    parts = [
        "Licencias de terceros incluidas en ValCode",
        "ValCode se distribuye con licencia MIT. Contiene además lo que sigue, cada parte con la suya.\n"
        "El código fuente de cada componente está en la dirección que lo acompaña.",
        (ROOT / "NOTICE").read_text().strip(),
    ]
    for text, users in sorted(texts.items(), key=lambda item: item[1][0].lower()):
        parts.append(f"{RULE}\n" + "\n".join(users) + f"\n{RULE}\n\n{text}")
    TARGET.write_text("\n\n\n".join(parts) + "\n")
    print(f"{TARGET.relative_to(ROOT)}: {len(texts)} textos, {TARGET.stat().st_size // 1024} KB")


OFFICIAL = {}

if __name__ == "__main__":
    main()
