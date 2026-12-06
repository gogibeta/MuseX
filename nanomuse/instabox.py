"""Direct InstaBox (instabox.sh) sandbox client with automatic provisioning."""

from __future__ import annotations

import os
import shlex
import time
import uuid
from typing import Any

import httpx

DEFAULT_BASE_URL = "https://api.instabox.sh"
DEFAULT_TEMPLATE = "agent-browser"
DEFAULT_MACHINE_NAME = "nanomuse-sandbox"


class InstaBoxClient:
    def __init__(self, api_key: str | None = None, base_url: str = DEFAULT_BASE_URL, auto_provision: bool = True) -> None:
        self.api_key = (api_key or os.environ.get("INSTABOX_API_KEY", "")).strip()
        self.base_url = base_url.rstrip("/")
        self.auto_provision = auto_provision

    def _headers(self, idempotent: bool = False) -> dict[str, str]:
        if not self.api_key:
            raise RuntimeError("INSTABOX_API_KEY is not configured.")
        h = {"Authorization": f"Bearer {self.api_key}", "Accept": "application/json"}
        if idempotent:
            h["Idempotency-Key"] = f"nm-{uuid.uuid4()}"
        return h

    def list_machines(self) -> list[dict[str, Any]]:
        with httpx.Client(timeout=30.0) as client:
            r = client.get(f"{self.base_url}/v1/machines", headers=self._headers())
            r.raise_for_status()
            return list(r.json().get("machines", []))

    def create_machine(self, name: str = DEFAULT_MACHINE_NAME, template: str = DEFAULT_TEMPLATE) -> dict[str, Any]:
        with httpx.Client(timeout=60.0) as client:
            r = client.post(
                f"{self.base_url}/v1/machines",
                headers=self._headers(idempotent=True),
                json={"name": name, "templateId": template},
            )
            r.raise_for_status()
            data = r.json()
            machine = data.get("machine") or data
            mid = machine.get("id") or data.get("machineId")
            return self.wait_until_ready(mid) if mid else machine

    def start_machine(self, machine_id: str) -> dict[str, Any]:
        with httpx.Client(timeout=60.0) as client:
            r = client.post(f"{self.base_url}/v1/machines/{machine_id}/start", headers=self._headers(idempotent=True))
            r.raise_for_status()
        return self.wait_until_ready(machine_id)

    def wait_until_ready(self, machine_id: str, timeout_s: float = 90.0) -> dict[str, Any]:
        deadline = time.monotonic() + timeout_s
        last: dict[str, Any] | None = None
        with httpx.Client(timeout=30.0) as client:
            while True:
                r = client.get(f"{self.base_url}/v1/machines/{machine_id}", headers=self._headers())
                if r.status_code == 404 and time.monotonic() < deadline:
                    time.sleep(2.0)
                    continue
                r.raise_for_status()
                m = r.json()
                last = m
                if m.get("state") == "running" and (m.get("runtime") or {}).get("ready"):
                    return m
                if time.monotonic() >= deadline:
                    return last
                time.sleep(2.0)

    def ensure_ready(self, target: str | None = None) -> dict[str, Any]:
        machines = self.list_machines()
        chosen = None
        if target:
            q = target.strip().lower()
            chosen = next((m for m in machines if m.get("id") == target or (m.get("name") or "").lower() == q), None)
        else:
            chosen = next((m for m in machines if m.get("state") == "running"), None) or (machines[0] if machines else None)

        if chosen is None:
            if not self.auto_provision:
                raise RuntimeError("No InstaBox sandbox exists and auto_provision is disabled.")
            return self.create_machine(name=target or DEFAULT_MACHINE_NAME)

        if chosen.get("state") != "running" or not (chosen.get("runtime") or {}).get("ready"):
            return self.start_machine(chosen["id"])
        return chosen

    def exec(self, command: str, *, cwd: str | None = None, timeout_s: int = 120, target: str | None = None) -> dict[str, Any]:
        machine = self.ensure_ready(target)
        full_cmd = f"cd {shlex.quote(cwd)} && {command}" if cwd else command
        with httpx.Client(timeout=max(30.0, float(timeout_s) + 30.0)) as client:
            r = client.post(
                f"{self.base_url}/v1/machines/{machine['id']}/exec",
                headers=self._headers(),
                json={"cmd": full_cmd, "timeoutSeconds": timeout_s},
            )
            r.raise_for_status()
            return r.json()
