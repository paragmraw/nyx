"""Async HTTP client for Ollama Cloud and compatible local Ollama servers."""

from __future__ import annotations

import logging
from dataclasses import dataclass, field
from typing import Any
from urllib.parse import urlparse

import httpx
from pydantic import SecretStr

logger = logging.getLogger("nyx.ollama")


class OllamaConfigurationError(RuntimeError):
    """Raised when Ollama is missing required credentials or has an invalid URL."""


class OllamaUpstreamError(RuntimeError):
    """Raised when the Ollama endpoint returns an error, times out, or replies unexpectedly."""


@dataclass(frozen=True)
class OllamaChatTurn:
    content: str
    tool_calls: list[dict[str, Any]] = field(default_factory=list)


def _clean_optional(value: str | SecretStr | None) -> str | None:
    if value is None:
        return None
    raw = value.get_secret_value() if isinstance(value, SecretStr) else value
    stripped = raw.strip()
    return stripped if stripped else None


def is_cloud_host(base_url: str) -> bool:
    parsed = urlparse(base_url.strip())
    host = (parsed.hostname or "").lower()
    return host == "ollama.com" or host.endswith(".ollama.com")


def build_chat_url(base_url: str) -> str:
    stripped = base_url.strip().rstrip("/")
    parsed = urlparse(stripped)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise OllamaConfigurationError("Invalid Ollama base URL.")
    if stripped.endswith("/api"):
        return f"{stripped}/chat"
    return f"{stripped}/api/chat"


class OllamaClient:
    """Thin async client for the Ollama `/api/chat` endpoint with tool-calling support.

    API keys are kept private and are never included in repr strings, logs, or exceptions.
    """

    def __init__(
        self,
        base_url: str = "https://ollama.com/api",
        default_model: str = "deepseek-v4.1-flash",
        api_key: SecretStr | str | None = None,
        timeout_seconds: float = 90.0,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.strip() or "https://ollama.com/api"
        self.default_model = default_model.strip() or "deepseek-v4.1-flash"
        self._api_key = _clean_optional(api_key)
        self.timeout_seconds = timeout_seconds
        self._transport = transport

    def __repr__(self) -> str:
        return (
            f"OllamaClient(base_url={self.base_url!r}, "
            f"default_model={self.default_model!r}, "
            f"has_api_key={self._api_key is not None})"
        )

    @property
    def is_configured(self) -> bool:
        return self._api_key is not None or not is_cloud_host(self.base_url)

    async def chat_with_tools(
        self,
        messages: list[dict[str, Any]],
        *,
        tools: list[dict[str, Any]] | None = None,
        api_key: str | None = None,
        model: str | None = None,
        base_url: str | None = None,
    ) -> OllamaChatTurn:
        effective_base_url = _clean_optional(base_url) or self.base_url
        effective_model = _clean_optional(model) or self.default_model
        effective_key = _clean_optional(api_key) or self._api_key

        url = build_chat_url(effective_base_url)
        if is_cloud_host(effective_base_url) and effective_key is None:
            raise OllamaConfigurationError(
                "Ollama API key is not configured on the server."
            )

        headers: dict[str, str] = {"Content-Type": "application/json"}
        if effective_key is not None:
            headers["Authorization"] = f"Bearer {effective_key}"

        payload: dict[str, Any] = {
            "model": effective_model,
            "messages": messages,
            "stream": False,
        }
        if tools:
            payload["tools"] = tools

        try:
            async with httpx.AsyncClient(
                timeout=self.timeout_seconds,
                transport=self._transport,
            ) as client:
                response = await client.post(url, headers=headers, json=payload)
        except httpx.TimeoutException as exc:
            logger.warning(
                "Ollama chat request timed out",
                extra={"event": "ollama_timeout", "model": effective_model},
            )
            raise OllamaUpstreamError("Ollama request timed out.") from exc
        except httpx.RequestError as exc:
            logger.warning(
                "Ollama chat request failed at network layer",
                extra={"event": "ollama_network_error", "model": effective_model},
            )
            raise OllamaUpstreamError("Failed to connect to Ollama endpoint.") from exc

        if response.status_code >= 400:
            logger.warning(
                "Ollama chat returned HTTP error",
                extra={
                    "event": "ollama_http_error",
                    "status_code": response.status_code,
                    "model": effective_model,
                },
            )
            if response.status_code in (401, 403):
                raise OllamaUpstreamError(
                    "Ollama rejected the server credentials."
                )
            raise OllamaUpstreamError(
                f"Ollama request failed with HTTP {response.status_code}."
            )

        try:
            data = response.json()
        except ValueError as exc:
            logger.warning(
                "Ollama returned non-JSON response",
                extra={"event": "ollama_invalid_json", "model": effective_model},
            )
            raise OllamaUpstreamError("Ollama returned a non-JSON response.") from exc

        if not isinstance(data, dict):
            raise OllamaUpstreamError("Ollama returned an unexpected response shape.")

        message = data.get("message")
        if not isinstance(message, dict):
            raise OllamaUpstreamError("Ollama response did not include a message object.")

        raw_tool_calls = message.get("tool_calls")
        tool_calls = (
            [tc for tc in raw_tool_calls if isinstance(tc, dict)]
            if isinstance(raw_tool_calls, list)
            else []
        )

        raw_content = message.get("content")
        content = raw_content if isinstance(raw_content, str) else ""
        if not content and not tool_calls:
            raise OllamaUpstreamError("Ollama response did not include message content.")

        return OllamaChatTurn(content=content, tool_calls=tool_calls)

    async def chat(
        self,
        messages: list[dict[str, Any]],
        *,
        api_key: str | None = None,
        model: str | None = None,
        base_url: str | None = None,
    ) -> str:
        turn = await self.chat_with_tools(
            messages,
            api_key=api_key,
            model=model,
            base_url=base_url,
        )
        return turn.content

    async def close(self) -> None:
        return None
