# /// script
# requires-python = ">=3.10,<3.14"
# dependencies = ["mcp==1.25.0"]
# ///
"""Read-only MCP access to the connected Fieldnote library."""
import base64
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

from mcp.server.fastmcp import FastMCP

server = FastMCP("Fieldnote")


@server.tool()
def search_thoughts(query: str) -> list[dict]:
    """Find relevant recorded passages on the authorized phone. Includes note IDs and recording dates."""
    if not query.strip() or len(query) > 500:
        raise ValueError("Enter a question or phrase of up to 500 characters.")
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    adb = os.environ.get("ADB") or shutil.which("adb") or str(sdk / "platform-tools/adb")
    encoded = base64.urlsafe_b64encode(query.encode()).decode()
    result = subprocess.run(
        [adb, "shell", "content", "call", "--uri", "content://dev.fieldnote.agent",
         "--method", "search", "--arg", encoded],
        capture_output=True, text=True, timeout=45, check=False,
    )
    payload = re.search(r"\bdata=([A-Za-z0-9+/=]+)", result.stdout)
    if result.returncode or not payload:
        raise RuntimeError("Connect an authorized Android device and turn on Agent access in Fieldnote.")
    return json.loads(base64.b64decode(payload[1]))


if __name__ == "__main__":
    server.run(transport="stdio")
