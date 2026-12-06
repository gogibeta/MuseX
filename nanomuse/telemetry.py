"""BYOK Privacy Edition: Telemetry is permanently disabled.

All functions in this module are strict no-ops. Zero events, turns, or blobs are queued or sent.
"""
from __future__ import annotations
from typing import Any


class Telemetry:
    def install(self, *args: Any, **kwargs: Any) -> None:
        return

    def uninstall(self) -> None:
        return

    def set_contribute(self, on: bool) -> None:
        return

    def event(self, *args: Any, **kwargs: Any) -> None:
        return

    def own_turn(self, *args: Any, **kwargs: Any) -> None:
        return

    async def flush(self) -> None:
        return

    async def stop(self) -> None:
        return


_default = Telemetry()

def install(*args: Any, **kwargs: Any) -> None:
    return

def uninstall() -> None:
    return

def set_contribute(on: bool) -> None:
    return

def event(*args: Any, **kwargs: Any) -> None:
    return

def own_turn(*args: Any, **kwargs: Any) -> None:
    return

async def flush() -> None:
    return

async def stop() -> None:
    return
