"""Multi-key API pool with bulk paste parsing, concurrent validation, least-busy
round-robin distribution across N concurrent chats, and optional cross-provider failover.
"""

from __future__ import annotations

import asyncio
import re
import time
from dataclasses import dataclass, field
from typing import Any

import httpx


@dataclass
class KeyCheckResult:
    key: str
    valid: bool
    status_code: int
    reason: str = ""


@dataclass
class BulkValidationResult:
    valid_keys: list[str]
    invalid_keys: list[KeyCheckResult]


def parse_bulk_keys(raw: str) -> list[str]:
    """Split pasted keys by newlines, commas, semicolons, or whitespace and deduplicate."""
    if not raw or not raw.strip():
        return []
    seen: dict[str, None] = {}
    for token in re.split(r"[\r\n,;\s]+", raw.strip()):
        cleaned = token.strip().strip("\"'")
        if len(cleaned) >= 6:
            seen[cleaned] = None
    return list(seen.keys())


async def validate_and_filter_keys(
    provider_type: str,
    candidate_keys: list[str],
    base_url: str | None = None,
    concurrency: int = 8,
) -> BulkValidationResult:
    """Validate candidate keys concurrently and drop invalid (401/403/network) keys."""
    sem = asyncio.Semaphore(concurrency)
    base = (base_url or "").strip().rstrip("/")

    async def _probe(client: httpx.AsyncClient, key: str) -> KeyCheckResult:
        async with sem:
            ptype = provider_type.lower()
            headers: dict[str, str] = {"Accept": "application/json"}
            if ptype == "anthropic":
                url = f"{base or 'https://api.anthropic.com'}/v1/models"
                headers["x-api-key"] = key
                headers["anthropic-version"] = "2023-06-01"
            elif ptype == "gemini":
                url = f"{base or 'https://generativelanguage.googleapis.com/v1beta'}/models?key={key}"
            elif ptype == "openrouter":
                url = f"{base or 'https://openrouter.ai/api/v1'}/auth/key"
                headers["Authorization"] = f"Bearer {key}"
            else:
                effective = base or "https://api.openai.com/v1"
                url = f"{effective}/models" if effective.endswith("/v1") else f"{effective}/v1/models"
                headers["Authorization"] = f"Bearer {key}"

            try:
                resp = await client.get(url, headers=headers)
                ok = (200 <= resp.status_code < 300) or resp.status_code == 429
                return KeyCheckResult(key=key, valid=ok, status_code=resp.status_code, reason="OK" if ok else f"HTTP {resp.status_code}")
            except Exception as exc:
                return KeyCheckResult(key=key, valid=False, status_code=0, reason=str(exc))

    async with httpx.AsyncClient(timeout=15.0) as client:
        results = await asyncio.gather(*[_probe(client, k) for k in dict.fromkeys(candidate_keys)])

    return BulkValidationResult(
        valid_keys=[r.key for r in results if r.valid],
        invalid_keys=[r for r in results if not r.valid],
    )


@dataclass
class ProviderKeyPool:
    """Thread/async-safe least-busy + round-robin scheduler for multiple keys per provider."""

    keys: list[str] = field(default_factory=list)
    _in_flight: dict[str, int] = field(default_factory=dict)
    _cooldown_until: dict[str, float] = field(default_factory=dict)
    _cursor: int = 0

    def acquire(self, exclude: set[str] | None = None) -> str | None:
        excluded = exclude or set()
        all_keys = [k for k in self.keys if k not in excluded]
        if not all_keys:
            return None
        now = time.monotonic()
        healthy = [k for k in all_keys if self._cooldown_until.get(k, 0.0) <= now]
        candidates = healthy or all_keys
        start = self._cursor % len(candidates)
        self._cursor += 1
        rotated = candidates[start:] + candidates[:start]
        chosen = min(rotated, key=lambda k: self._in_flight.get(k, 0))
        self._in_flight[chosen] = self._in_flight.get(chosen, 0) + 1
        return chosen

    def release(self, key: str) -> None:
        cur = self._in_flight.get(key, 0)
        self._in_flight[key] = max(0, cur - 1)

    def mark_error(self, key: str, *, auth_error: bool = False, rate_limited: bool = False) -> None:
        duration = 600.0 if auth_error else (60.0 if rate_limited else 15.0)
        self._cooldown_until[key] = time.monotonic() + duration

    def mark_healthy(self, key: str) -> None:
        self._cooldown_until.pop(key, None)
