#!/usr/bin/env python3
"""
Nova Layer 3 Autonomous AI Coder (runs inside GitHub Actions `nova-self-code.yml`).
Reads GEMINI_API_KEY from environment (never hardcoded or logged), inspects allowed
project files, generates clean Kotlin + JUnit test changes for the feature spec,
and enforces the Hard Protected-Path Guard before touching disk.
"""

import argparse
import json
import os
import posixpath
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Dict, List, Optional, Tuple

PROTECTED_EXACT_BASENAMES = {
    "mainactivity.kt",
    "novanotificationlistener.kt",
    "novaunittests.kt",
    "securevault.kt",
    "prefs.kt",
    "wakewordengine.kt",
    "openwakewordengine.kt",
    "voskwakeengine.kt",
    "wakestopdetector.kt",
    "acousticfeatureextractor.kt",
    "build.yml",
    "nova-self-code.yml",
    "proguard-rules.pro",
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradle.properties",
    "local.properties",
    "debug.keystore",
    "release.keystore",
}

ALLOWED_ROOT_PREFIXES = (
    "app/src/main/java/com/nova/assistant/",
    "app/src/test/java/com/nova/assistant/",
    "app/src/main/res/layout/",
    "app/src/main/res/drawable/",
    "app/src/main/res/values/",
)

SECRET_LEAK_REGEX = re.compile(
    r"(AIza[0-9A-Za-z_\-]{20,}|sk-[0-9A-Za-z_\-]{20,}|ghp_[0-9A-Za-z_]{20,}|github_pat_[0-9A-Za-z_]{20,})"
)


def normalize_repo_path(raw_path: str) -> str:
    cleaned = raw_path.strip().replace("\\", "/")
    cleaned = re.sub(r"^\./+", "", cleaned)
    return posixpath.normpath(cleaned)


def is_protected_path(raw_path: str) -> Tuple[bool, str]:
    norm = normalize_repo_path(raw_path)
    if not norm or norm == "." or norm.startswith("/") or norm.startswith("..") or "/../" in norm:
        return True, f"Invalid or path-traversal path rejected: {raw_path}"

    low = norm.lower()
    base = posixpath.basename(low)

    if base in PROTECTED_EXACT_BASENAMES:
        return True, f"Protected file cannot be modified: {norm}"

    if any(low.endswith(ext) for ext in (".keystore", ".jks", ".p12", ".pem", ".key")):
        return True, f"Signing/key material cannot be modified: {norm}"

    if low.startswith(".github/"):
        return True, f"Workflow files cannot be modified: {norm}"

    if "wake" in base and "echo" in base:
        return True, f"Wake/echo-lock file cannot be modified: {norm}"

    if not any(norm.startswith(prefix) for prefix in ALLOWED_ROOT_PREFIXES):
        return True, f"Path outside allowed Kotlin/res source roots: {norm}"

    return False, ""


def collect_repo_context(repo_root: Path, spec: str, error_log: str) -> str:
    main_dir = repo_root / "app/src/main/java/com/nova/assistant"
    test_dir = repo_root / "app/src/test/java/com/nova/assistant"
    main_files = sorted(f.name for f in main_dir.glob("*.kt")) if main_dir.exists() else []
    test_files = sorted(f.name for f in test_dir.glob("*.kt")) if test_dir.exists() else []

    snippets: List[str] = []
    search_blob = f"{spec}\n{error_log}".lower()
    candidate_files = list(main_dir.glob("*.kt")) + list(test_dir.glob("*.kt"))
    selected: List[Path] = []
    for p in candidate_files:
        blocked, _ = is_protected_path(str(p.relative_to(repo_root)))
        if blocked:
            continue
        stem = p.stem.lower()
        if stem in search_blob or p.name in error_log or stem in (
            "novaagents", "resolver", "commandparser", "actionexecutor", "listenservice"
        ):
            selected.append(p)

    for p in selected[:8]:
        rel = p.relative_to(repo_root).as_posix()
        txt = p.read_text(encoding="utf-8", errors="ignore")
        snippets.append(f"--- FILE: {rel} ---\n{txt[:7500]}")

    return (
        f"Main Kotlin files: {', '.join(main_files)}\n"
        f"Test Kotlin files: {', '.join(test_files)}\n\n"
        + "\n\n".join(snippets)
    )


def call_gemini(api_key: str, model: str, system_prompt: str, user_prompt: str) -> dict:
    url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
    payload = {
        "systemInstruction": {"parts": [{"text": system_prompt}]},
        "contents": [{"role": "user", "parts": [{"text": user_prompt}]}],
        "generationConfig": {
            "temperature": 0.15,
            "maxOutputTokens": 8192,
            "responseMimeType": "application/json",
        },
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "x-goog-api-key": api_key,
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=90) as resp:
            raw = resp.read().decode("utf-8")
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="ignore")
        raise RuntimeError(f"Gemini HTTP {exc.code}: {body[:300]}") from exc

    outer = json.loads(raw)
    parts = outer.get("candidates", [{}])[0].get("content", {}).get("parts", [])
    text = "".join(p.get("text", "") for p in parts if not p.get("thought")).strip()
    start = text.find("{")
    end = text.rfind("}")
    if start < 0 or end <= start:
        raise RuntimeError("Gemini did not return valid JSON changes.")
    return json.loads(text[start : end + 1])


def apply_changes(repo_root: Path, response_json: dict) -> List[str]:
    changes = response_json.get("changes", [])
    if not isinstance(changes, list) or not changes:
        raise RuntimeError("No file changes returned by AI coder.")

    validated: List[Tuple[str, str, str]] = []
    for ch in changes:
        if not isinstance(ch, dict):
            continue
        raw_path = str(ch.get("path", ""))
        action = str(ch.get("action", "replace")).strip().lower()
        content = str(ch.get("content", ""))

        blocked, reason = is_protected_path(raw_path)
        if blocked:
            raise RuntimeError(f"HARD GUARD REJECTED: {reason}")
        norm = normalize_repo_path(raw_path)

        if action != "delete":
            if not content.strip():
                raise RuntimeError(f"Empty content returned for {norm}")
            if SECRET_LEAK_REGEX.search(content):
                raise RuntimeError(f"Potential secret literal detected in generated file {norm}")

        validated.append((norm, action, content))

    written: List[str] = []
    for norm, action, content in validated:
        target = repo_root / norm
        if action == "delete":
            if target.exists():
                target.unlink()
                written.append(norm)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
            written.append(norm)
    return written


def main() -> int:
    parser = argparse.ArgumentParser(description="Nova Layer 3 Self-Coder")
    parser.add_argument("--slug", required=True)
    parser.add_argument("--title", required=True)
    parser.add_argument("--spec", required=True)
    parser.add_argument("--error-log", default="")
    args = parser.parse_args()

    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    if not api_key:
        print("ERROR: GEMINI_API_KEY environment variable is missing.", file=sys.stderr)
        return 1

    model = os.environ.get("GEMINI_MODEL", "gemini-2.5-flash").strip() or "gemini-2.5-flash"
    repo_root = Path.cwd()
    err_text = ""
    if args.error_log and Path(args.error_log).exists():
        err_text = Path(args.error_log).read_text(encoding="utf-8", errors="ignore")

    repo_context = collect_repo_context(repo_root, args.spec, err_text)

    system_prompt = """You are Nova's Senior Android Kotlin Feature Engineer running in an isolated CI branch.
Generate minimal, clean, production Kotlin feature code + isolated JUnit unit tests.

STRICT PROTECTED-PATH RULES (NEVER MODIFY):
- NEVER touch MainActivity.kt, NovaNotificationListener.kt, NovaUnitTests.kt, SecureVault.kt, Prefs.kt.
- NEVER touch WakeWordEngine.kt, OpenWakeWordEngine.kt, VoskWakeEngine.kt, WakeStopDetector.kt, AcousticFeatureExtractor.kt.
- NEVER touch .github/workflows/*, *.keystore, *.jks, proguard-rules.pro, build.gradle.kts, gradle.properties.
- ONLY create or edit Kotlin/XML files under app/src/main/java/com/nova/assistant/, app/src/test/java/com/nova/assistant/, or app/src/main/res/.
- Write an isolated test class in app/src/test/java/com/nova/assistant/ verifying your new code.
- Never hardcode secrets or API keys.

Return ONLY valid JSON:
{
  "summary": "Brief description of implemented files",
  "changes": [
    {
      "path": "app/src/main/java/com/nova/assistant/ExampleFeature.kt",
      "action": "replace",
      "content": "full Kotlin file content"
    }
  ]
}"""

    user_prompt = (
        f"Feature Slug: {args.slug}\n"
        f"Feature Title: {args.title}\n"
        f"Feature Specification:\n{args.spec}\n\n"
        + (f"Previous Gradle Compile/Test Error Log (last 120 lines — fix cleanly):\n{err_text}\n\n" if err_text else "")
        + f"Repository Context:\n{repo_context}"
    )

    resp = call_gemini(api_key, model, system_prompt, user_prompt)
    written = apply_changes(repo_root, resp)
    print(f"Summary: {resp.get('summary', '')}")
    print("Applied safe changes:")
    for w in written:
        print(f" - {w}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
