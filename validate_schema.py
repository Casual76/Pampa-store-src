import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "plugins/pampa-store-publisher/mcp"))
from server import TOOLS

missing = False
for t in TOOLS:
    props = t['inputSchema'].get('properties', {})
    for k, v in props.items():
        if 'type' not in v and 'anyOf' not in v:
            print(f"Tool {t['name']} property {k} is missing type.")
            missing = True

if missing:
    raise SystemExit(1)
print("Schemi degli strumenti MCP validi.")
