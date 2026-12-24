"""Refresh the assistant debug build's inbox from a single USB-connected tablet."""
import json
import os
import subprocess
from pathlib import Path

adb = os.environ.get("ADB", "adb")
package = "com.example.personalassistant"
root = "/sdcard/Android/data/io.zhuliang.pipphotos/files/recycleBin"
raw = subprocess.check_output([adb, "exec-out",
    f"cd {root} && find . -type f -exec stat -c '%s|%Y|%n' {{}} +"]).decode()
rows = []
for line in raw.splitlines():
    size, modified, path = line.split("|", 2)
    if not path.startswith("./"):
        raise ValueError("Incomplete gallery listing")
    rows.append([path[2:], int(size), int(modified)])
payload = json.dumps(rows, ensure_ascii=False).encode()
target = "no_backup/pip-bin.json"
subprocess.run([adb, "shell", "-T", f"run-as {package} sh -c 'mkdir -p no_backup && cat > {target}.tmp && mv {target}.tmp {target}'"],
               input=payload, check=True)
assert subprocess.check_output([adb, "exec-out", "run-as", package, "cat", target]) == payload
print("Verified gallery records:", len(rows))
