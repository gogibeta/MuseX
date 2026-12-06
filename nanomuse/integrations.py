"""JEV / DREX Decision Engine + Free Monid Web Search/Fetch + Apify REST v2 integration (Python)."""

from __future__ import annotations

import os
import re
import time
from typing import Any
from urllib.parse import quote

import httpx

DEFAULT_JEV_BASE_URL = "https://api.typesafe.ai"
DEFAULT_DREX_BASE_URL = "https://console.nace.ai"
MONID_RUN_URL = "https://api.monid.ai/v1/run"
MONID_RUNS_URL = "https://api.monid.ai/v1/runs"
APIFY_API_BASE = "https://api.apify.com/v2"


def normalize_decision_base_url(provider: str, base_url: str | None = None) -> str:
    default = DEFAULT_DREX_BASE_URL if provider.lower() == "drex" else DEFAULT_JEV_BASE_URL
    raw = (base_url or "").strip()
    if not raw:
        return default
    raw = re.sub(r"/+$", "", raw)
    raw = re.sub(r"/v1/systemone$", "", raw, flags=re.IGNORECASE)
    raw = re.sub(r"/v1/models$", "", raw, flags=re.IGNORECASE)
    raw = re.sub(r"/v1$", "", raw, flags=re.IGNORECASE)
    return raw


def decide_systemone(
    provider: str,
    prompt: str,
    choices: list[str],
    *,
    base_url: str | None = None,
    api_key: str | None = None,
    model: str | None = None,
) -> dict[str, Any]:
    url = f"{normalize_decision_base_url(provider, base_url)}/v1/systemone"
    chosen_model = model or ("drex-latest" if provider.lower() == "drex" else "jev-latest")
    headers = {"Accept": "application/json"}
    if api_key and api_key.strip():
        headers["Authorization"] = f"Bearer {api_key.strip()}"
    payload = {
        "model": chosen_model,
        "state": {"prompt": prompt},
        "questions": {
            "decision": {
                "type": "choice",
                "instructions": prompt,
                "criteria": {c: c for c in choices},
            }
        },
    }
    with httpx.Client(timeout=30.0) as client:
        r = client.post(url, headers=headers, json=payload)
        r.raise_for_status()
        return r.json()


def monid_free_run(api_key: str, endpoint: str, run_input: dict[str, Any]) -> dict[str, Any]:
    headers = {"Authorization": f"Bearer {api_key.strip()}", "Accept": "application/json"}
    body = {"provider": "tinyfish", "endpoint": endpoint, "input": run_input, "maxCost": 0}
    with httpx.Client(timeout=60.0) as client:
        r = client.post(MONID_RUN_URL, headers=headers, json=body)
        if r.status_code not in (200, 201, 202):
            r.raise_for_status()
        run = r.json()
        run_id = run.get("runId")
        deadline = time.monotonic() + 45.0
        while (run.get("status") or "").upper() not in {"COMPLETED", "FAILED", "BLOCKED", "STOPPED", "TIMED_OUT"} and run_id and time.monotonic() < deadline:
            time.sleep(1.0)
            pr = client.get(f"{MONID_RUNS_URL}/{run_id}", headers=headers)
            pr.raise_for_status()
            run = pr.json()
        if (run.get("status") or "").upper() != "COMPLETED":
            raise RuntimeError(f"Monid run failed: {run.get('status')} {run.get('reason', '')}")
        return run.get("output") or {}


def apify_run_actor(api_token: str, actor_id: str, actor_input: dict[str, Any] | None = None, timeout_s: int = 120) -> Any:
    norm = actor_id.strip().lstrip("@").replace("/", "~")
    if not norm or ".." in norm or not re.match(r"^[A-Za-z0-9._~-]+$", norm):
        raise ValueError(f"Invalid Apify actor ID: {actor_id}")
    url = f"{APIFY_API_BASE}/acts/{quote(norm, safe='~')}/run-sync-get-dataset-items?timeout={max(10, min(300, timeout_s))}"
    with httpx.Client(timeout=max(30.0, float(timeout_s) + 30.0)) as client:
        r = client.post(url, headers={"Authorization": f"Bearer {api_token.strip()}"}, json=actor_input or {})
        r.raise_for_status()
        return r.json()
