import json
import re
from urllib.parse import urlparse

import httpx


class AllowlistedClient:
    """HTTP client whose method/path allowlist is checked before transport."""
    GET_PATHS = {
        "/api/v1/runs/{runId}", "/api/v1/limits", "/api/v1/limits/check",
        "/api/v1/limits/contributions", "/api/v1/book/summary", "/api/v1/proposals",
    }
    POST_PATHS = {"/api/v1/var/runs", "/api/v1/proposals", "/api/v1/agent/audit"}

    def __init__(self, base_url, token=None, transport=None, timeout=30.0):
        self.base_url = base_url.rstrip("/")
        self.token = token
        self.client = httpx.Client(transport=transport, timeout=timeout)

    def request(self, method, path, *, params=None, json_body=None):
        path = "/" + path.lstrip("/")
        allowed = self.GET_PATHS if method.upper() == "GET" else self.POST_PATHS if method.upper() == "POST" else set()
        dynamic_run = method.upper() == "GET" and re.fullmatch(r"/api/v1/runs/[A-Za-z0-9_-]+", path)
        if path not in allowed and not dynamic_run:
            raise ValueError("HTTP method/path is not allowlisted")
        headers = {}
        if method.upper() == "POST" and self.token:
            headers["X-CRL-Token"] = self.token
        response = self.client.request(method.upper(), self.base_url + path, params=params,
                                       json=json_body, headers=headers)
        response.raise_for_status()
        return response

    def get_json(self, path, params=None):
        response = self.request("GET", path, params=params)
        return response.json(), response.content

    def post_json(self, path, body):
        response = self.request("POST", path, json_body=body)
        return response.json() if response.content else {}, response.content, response.status_code

    def close(self):
        self.client.close()
