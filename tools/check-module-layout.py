"""Guard the physical separation of Y115 extension sources."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/github/zerorooot/nap511/y115"
assert not list(APP.rglob("*.kt")), "Custom sources must be in the extension projects"
modules = [
    ROOT / "y115-api/src/main/kotlin",
    ROOT / "y115-extension/src/main/kotlin",
    ROOT / "y115-extension/host/src/main/kotlin",
]
seen = set()
for source in modules:
    assert source.is_dir(), f"Missing source root: {source}"
    for file in source.rglob("*.kt"):
        assert file.name not in seen, f"Duplicate extension source: {file.name}"
        seen.add(file.name)
        if source == modules[2]:
            continue
        # Standalone libraries may not import the upstream host's packages or R.
        for target in re.findall(r"^import\s+(github\.zerorooot\.nap511\.[^\s]+)", file.read_text(), re.M):
            assert target.startswith("github.zerorooot.nap511.y115."), f"Host import in {file}: {target}"
print(f"Extension source boundaries verified: {len(seen)} files")
