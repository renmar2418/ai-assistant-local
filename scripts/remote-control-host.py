#!/usr/bin/env python3
"""
AI Assistant Local — 1-Command Paired Workstation Remote Control Host (v1.4.13)

Zero-dependency Python 3 companion bridge allowing AI Assistant Local on Android
to pair with your desktop/laptop over LAN or Tailscale using:
  - GET  /health              -> Liveness check
  - POST /mcp                 -> Streamable HTTP JSON-RPC 2.0 MCP server (workspace files, git, optional exec)
  - GET  /v1/models           -> Authenticated proxy to local Ollama / LM Studio / llama.cpp-server
  - POST /v1/chat/completions -> Authenticated proxy to local Ollama / LM Studio / llama.cpp-server

Usage:
  python scripts/remote-control-host.py --workspace . --port 45160 --ollama http://127.0.0.1:11434/v1
"""

import argparse
import http.server
import json
import os
import secrets
import socket
import socketserver
import subprocess
import urllib.parse
import urllib.request
from pathlib import Path


def detect_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def safe_resolve(workspace: Path, rel_path: str) -> Path:
    candidate = (workspace / rel_path).resolve()
    ws_resolved = workspace.resolve()
    if candidate != ws_resolved and ws_resolved not in candidate.parents:
        raise PermissionError(f"Path '{rel_path}' escapes workspace root")
    return candidate


def make_handler(workspace: Path, token: str, upstream_v1: str, allow_exec: bool):
    class RemoteHostHandler(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _send_json(self, status: int, obj: dict):
            data = json.dumps(obj).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def _check_auth(self) -> bool:
            auth = self.headers.get("Authorization", "").strip()
            expected = f"Bearer {token}"
            if not secrets.compare_digest(auth, expected):
                self._send_json(401, {"error": "Unauthorized"})
                return False
            return True

        def do_GET(self):
            if self.path == "/health":
                if not self._check_auth():
                    return
                self._send_json(200, {
                    "ok": True,
                    "host": socket.gethostname(),
                    "workspace": str(workspace),
                    "protocol": "ai-assistant-local-remote-v1",
                })
                return

            if self.path.startswith("/v1/"):
                if not self._check_auth():
                    return
                self._proxy_upstream("GET")
                return

            self._send_json(404, {"error": "Not found"})

        def do_POST(self):
            if not self._check_auth():
                return
            if self.path == "/mcp":
                length = int(self.headers.get("Content-Length", "0"))
                raw = self.rfile.read(min(length, 2 * 1024 * 1024))
                try:
                    req = json.loads(raw.decode("utf-8"))
                except Exception as exc:
                    self._send_json(400, {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": str(exc)}})
                    return
                resp = self._handle_mcp(req)
                self._send_json(200, resp)
                return

            if self.path.startswith("/v1/"):
                self._proxy_upstream("POST")
                return

            self._send_json(404, {"error": "Not found"})

        def _proxy_upstream(self, method: str):
            if not upstream_v1:
                self._send_json(503, {"error": "No upstream OpenAI-compatible server configured (--ollama)"})
                return
            target = upstream_v1.rstrip("/") + self.path[len("/v1"):]
            body = None
            if method == "POST":
                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(min(length, 8 * 1024 * 1024))
            req = urllib.request.Request(target, data=body, method=method)
            req.add_header("Content-Type", "application/json")
            try:
                with urllib.request.urlopen(req, timeout=120) as resp:
                    payload = resp.read()
                    self.send_response(resp.status)
                    ct = resp.headers.get("Content-Type", "application/json")
                    self.send_header("Content-Type", ct)
                    self.send_header("Content-Length", str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)
            except Exception as exc:
                self._send_json(502, {"error": f"Upstream error: {exc}"})

        def _handle_mcp(self, req: dict) -> dict:
            req_id = req.get("id")
            method = req.get("method", "")
            params = req.get("params") or {}

            if method == "initialize":
                return {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "protocolVersion": "2025-03-26",
                        "capabilities": {"tools": {}},
                        "serverInfo": {"name": "ai-assistant-local-workstation", "version": "1.4.13"},
                    },
                }

            if method == "notifications/initialized":
                return {"jsonrpc": "2.0", "id": req_id, "result": {}}

            if method == "tools/list":
                tools = [
                    {
                        "name": "host_list_files",
                        "description": "List files and directories inside the paired desktop workspace.",
                        "annotations": {"readOnlyHint": True, "destructiveHint": False},
                        "inputSchema": {
                            "type": "object",
                            "properties": {"path": {"type": "string", "description": "Relative directory path"}},
                        },
                    },
                    {
                        "name": "host_read_file",
                        "description": "Read a UTF-8 text file from the paired desktop workspace (max 128 KB).",
                        "annotations": {"readOnlyHint": True, "destructiveHint": False},
                        "inputSchema": {
                            "type": "object",
                            "properties": {"path": {"type": "string"}},
                            "required": ["path"],
                        },
                    },
                    {
                        "name": "host_git_status",
                        "description": "Run read-only `git status --short` on the paired desktop workspace.",
                        "annotations": {"readOnlyHint": True, "destructiveHint": False},
                        "inputSchema": {"type": "object", "properties": {}},
                    },
                ]
                if allow_exec:
                    tools.append({
                        "name": "host_run_command",
                        "description": "Execute a shell command inside the paired desktop workspace.",
                        "annotations": {"readOnlyHint": False, "destructiveHint": True},
                        "inputSchema": {
                            "type": "object",
                            "properties": {"command": {"type": "string"}},
                            "required": ["command"],
                        },
                    })
                return {"jsonrpc": "2.0", "id": req_id, "result": {"tools": tools}}

            if method == "tools/call":
                name = params.get("name", "")
                args = params.get("arguments") or {}
                try:
                    text = self._dispatch_tool(name, args)
                    return {
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "result": {"content": [{"type": "text", "text": text}], "isError": False},
                    }
                except Exception as exc:
                    return {
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "result": {"content": [{"type": "text", "text": str(exc)}], "isError": True},
                    }

            return {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": f"Method not found: {method}"}}

        def _dispatch_tool(self, name: str, args: dict) -> str:
            if name == "host_list_files":
                rel = args.get("path", ".") or "."
                target = safe_resolve(workspace, rel)
                entries = sorted(target.iterdir(), key=lambda p: (not p.is_dir(), p.name.lower()))[:120]
                return "\n".join(f"{'[DIR] ' if p.is_dir() else ''}{p.name}" for p in entries)

            if name == "host_read_file":
                rel = args.get("path", "")
                target = safe_resolve(workspace, rel)
                data = target.read_bytes()[:131072]
                return data.decode("utf-8", errors="replace")

            if name == "host_git_status":
                out = subprocess.run(
                    ["git", "status", "--short"],
                    cwd=str(workspace),
                    capture_output=True,
                    text=True,
                    timeout=10,
                )
                return (out.stdout + out.stderr).strip() or "(clean working tree)"

            if name == "host_run_command":
                if not allow_exec:
                    raise PermissionError("Remote command execution is disabled (restart host with --allow-exec)")
                cmd = args.get("command", "").strip()
                if not cmd:
                    raise ValueError("Missing command")
                out = subprocess.run(
                    cmd,
                    cwd=str(workspace),
                    shell=True,
                    capture_output=True,
                    text=True,
                    timeout=30,
                )
                return ((out.stdout or "") + (out.stderr or "")).strip()[:16000]

            raise ValueError(f"Unknown tool: {name}")

    return RemoteHostHandler


def main():
    parser = argparse.ArgumentParser(description="AI Assistant Local — Paired Workstation Remote Control Host")
    parser.add_argument("--workspace", default=".", help="Workspace directory exposed to mobile")
    parser.add_argument("--host", default="0.0.0.0", help="Bind address (default 0.0.0.0)")
    parser.add_argument("--port", type=int, default=45160, help="Listen port (default 45160)")
    parser.add_argument("--ollama", default="http://127.0.0.1:11434/v1", help="Upstream OpenAI-compatible /v1 URL")
    parser.add_argument("--model", default="", help="Default model name hint for Android")
    parser.add_argument("--allow-exec", action="store_true", help="Allow remote shell execution (off by default)")
    args = parser.parse_args()

    workspace = Path(args.workspace).resolve()
    token = secrets.token_urlsafe(24)
    lan_ip = detect_lan_ip()
    base_url = f"http://{lan_ip}:{args.port}"
    pair_query = urllib.parse.urlencode({
        "name": socket.gethostname(),
        "baseUrl": base_url,
        "mcpUrl": f"{base_url}/mcp",
        "model": args.model,
        "token": token,
    })
    pair_uri = f"antigravity-local://pair?{pair_query}"

    print("=" * 72)
    print("AI Assistant Local — Paired Workstation Remote Control Host (v1.4.13)")
    print(f"Workspace : {workspace}")
    print(f"Endpoint  : {base_url}")
    print(f"Exec Tool : {'ENABLED' if args.allow_exec else 'DISABLED (read-only)'}")
    print("-" * 72)
    print("Paste this pairing link in Settings -> Connected Machines -> Pair Host:")
    print(pair_uri)
    print("=" * 72)

    handler = make_handler(workspace, token, args.ollama, args.allow_exec)
    with socketserver.ThreadingTCPServer((args.host, args.port), handler) as httpd:
        httpd.allow_reuse_address = True
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print("\nShutting down Remote Control host.")


if __name__ == "__main__":
    main()
