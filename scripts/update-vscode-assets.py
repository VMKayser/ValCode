#!/usr/bin/env python3
"""Baja las gramáticas, los snippets y los temas de color que VS Code trae de fábrica a `assets/vscode/`.

    scripts/update-vscode-assets.py [versión de VS Code, por ejemplo 1.151.1]

Escribe `vscode.zip`, con los archivos y un `package.json` que reúne lo que aportan, y
`LICENSES.md`, con el origen y la licencia de cada una.
"""

import concurrent.futures
import json
import pathlib
import plistlib
import posixpath
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile

VERSION = sys.argv[1] if len(sys.argv) > 1 else "1.151.1"
SOURCE = f"https://raw.githubusercontent.com/microsoft/vscode/{VERSION}/extensions/"
TARGET = pathlib.Path(__file__).resolve().parent.parent / "assets" / "vscode"
EXTENSIONS = """
    bat clojure coffeescript cpp csharp css dart diff docker dotenv fsharp git-base go groovy handlebars hlsl
    html ini java javascript json julia latex less log lua make markdown-basics markdown-math objective-c perl
    php powershell pug python r razor restructuredtext ruby rust scss shaderlab shellscript sql swift
    typescript-basics vb xml yaml
    theme-defaults theme-abyss theme-kimbie-dark theme-monokai theme-monokai-dimmed theme-quietlight theme-red
    theme-solarized-dark theme-solarized-light theme-tomorrow-night-blue
""".split()
# Grandes y de uso muy concreto: sin ellas solo cambian los colores de CUDA y del código dentro de LaTeX.
SKIPPED_SCOPES = {
    "source.c.platform", "source.cpp.embedded.latex", "source.cuda-cpp",
    "source.json.comments.snippets", "text.tex.markdown_latex_combined",
}


def fetch(path: str) -> bytes:
    with urllib.request.urlopen(SOURCE + urllib.parse.quote(path), timeout=30) as response:
        return response.read()


def without_comments(text: str) -> str:
    """Quita comentarios y comas finales sin tocar lo que va entre comillas."""
    text = re.sub(r'("(?:[^"\\]|\\.)*")|//[^\n]*|/\*.*?\*/', lambda m: m[1] or "", text, flags=re.S)
    return re.sub(r'("(?:[^"\\]|\\.)*")|,(?=\s*[}\]])', lambda m: m[1] or "", text, flags=re.S)


def read_theme(path: str) -> dict:
    """El tema con los que incluye ya dentro, en el orden en que mandan."""
    theme = json.loads(without_comments(fetch(path).decode()))
    base = read_theme(posixpath.normpath(posixpath.join(posixpath.dirname(path), theme["include"]))) if "include" in theme else {}
    return {
        "semanticHighlighting": theme.get("semanticHighlighting", base.get("semanticHighlighting", False)),
        "semanticTokenColors": base.get("semanticTokenColors", {}) | theme.get("semanticTokenColors", {}),
        "colors": base.get("colors", {}) | theme.get("colors", {}),
        "tokenColors": base.get("tokenColors", []) + theme.get("tokenColors", []),
    }


def read_origins(name: str) -> list:
    try:
        return json.loads(fetch(f"{name}/cgmanifest.json")).get("registrations", [])
    except urllib.error.HTTPError as error:
        # Los temas que son de VS Code no lo traen.
        if error.code == 404:
            return []
        raise


def read_extension(name: str):
    contributes = json.loads(fetch(f"{name}/package.json")).get("contributes", {})
    grammars = [g for g in contributes.get("grammars", []) if g["scopeName"] not in SKIPPED_SCOPES]
    kept = {g.get("language") for g in grammars}
    languages = [entry for entry in contributes.get("languages", []) if entry["id"] in kept or "extensions" in entry]
    snippets = contributes.get("snippets", [])
    files = {}

    def add(entry: dict, key: str) -> None:
        if key in entry:
            entry[key] = posixpath.normpath(f"{name}/{entry[key]}")
            files[entry[key]] = None

    for entry in grammars:
        add(entry, "path")
        for unused in ("embeddedLanguages", "tokenTypes", "balancedBracketScopes"):
            entry.pop(unused, None)
    for entry in languages:
        add(entry, "configuration")
        entry.pop("icon", None)
    for entry in snippets:
        add(entry, "path")
    for path in files:
        raw = fetch(path)
        content = plistlib.loads(raw) if raw.lstrip().startswith(b"<") else json.loads(without_comments(raw.decode()))
        # Del origen de cada gramática se ocupa LICENSES.md.
        for unused in ("information_for_contributors", "version"):
            content.pop(unused, None)
        files[path] = json.dumps(content, ensure_ascii=False, separators=(",", ":")).encode()
    themes = []
    for entry in contributes.get("themes", []):
        path = posixpath.normpath(f"{name}/{entry['path']}")
        files[path] = json.dumps(read_theme(path), ensure_ascii=False, separators=(",", ":")).encode()
        # Con ese nombre se guarda en `settings.json`.
        themes.append({"label": entry["id"], "uiTheme": entry["uiTheme"], "path": path})
    return {"grammars": grammars, "languages": languages, "snippets": snippets, "themes": themes}, files, read_origins(name)


def license_notes(name: str, origins: list) -> list[str]:
    notes = [f"## {name}", ""]
    for origin in origins:
        component = next((v for v in origin["component"].values() if isinstance(v, dict)), {})
        url = component.get("repositoryUrl") or component.get("downloadUrl") or ""
        commit = component.get("commitHash")
        notes.append(f"- {component.get('name', name)}: {origin.get('license', 'MIT')}, {url}" + (f" ({commit[:12]})" if commit else ""))
        if origin.get("licenseDetail"):
            notes += ["", "  ```text", *(f"  {line}".rstrip() for line in origin["licenseDetail"]), "  ```", ""]
    return [*notes, ""]


def main() -> None:
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        results = list(pool.map(read_extension, EXTENSIONS))
    manifest = {"grammars": [], "languages": [], "snippets": [], "themes": []}
    notes = [
        "# Gramáticas y temas de VS Code", "",
        f"`vscode.zip` sale de las extensiones de [VS Code {VERSION}](https://github.com/microsoft/vscode/tree/{VERSION}/extensions),"
        " © Microsoft Corporation, licencia MIT. Lo genera `scripts/update-vscode-assets.py`, que solo quita espacios y comentarios"
        " y junta cada tema con los que incluye.",
        "Muchas gramáticas vienen a su vez de otros proyectos:", "",
    ]
    TARGET.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(TARGET / "vscode.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        def write(path: str, content: bytes) -> None:
            # Con fecha fija, el mismo contenido da siempre el mismo archivo.
            info = zipfile.ZipInfo(path)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, content)

        for name, (contributed, files, origins) in zip(EXTENSIONS, results):
            for point, entries in contributed.items():
                manifest[point] += entries
            if origins:
                notes += license_notes(name, origins)
            for path, content in files.items():
                write(path, content)
        write("package.json", json.dumps(manifest, ensure_ascii=False, separators=(",", ":")).encode())
    (TARGET / "LICENSES.md").write_text("\n".join(notes))
    print(f"{len(manifest['languages'])} lenguajes, {len(manifest['grammars'])} gramáticas, "
          f"{len(manifest['snippets'])} archivos de snippets, {len(manifest['themes'])} temas, "
          f"{(TARGET / 'vscode.zip').stat().st_size // 1024} KiB")


if __name__ == "__main__":
    main()
