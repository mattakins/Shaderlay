"""Copy selected slang-shaders presets plus every file they reference.

Usage: python3 tools/bundle_shaders.py <slang-shaders checkout> app/src/main/assets/shaders tools/bundled-presets.txt
"""
import os, re, shutil, sys

src_root, dst_root, list_file = sys.argv[1:4]
src_root = os.path.realpath(src_root)
presets = [l.strip() for l in open(list_file) if l.strip() and not l.startswith("#")]
needed = set()

def norm(base, rel):
    rel = rel.strip().strip('"')
    return os.path.realpath(os.path.join(os.path.dirname(base), rel))

def visit_slang(path):
    if path in needed:
        return
    if not os.path.isfile(path):
        sys.exit(f"missing {path}")
    needed.add(path)
    for line in open(path, errors="ignore"):
        m = re.match(r'\s*#include\s+"([^"]+)"', line)
        if m:
            visit_slang(norm(path, m.group(1)))

def visit_preset(path):
    if path in needed:
        return
    if not os.path.isfile(path):
        sys.exit(f"missing preset {path}")
    needed.add(path)
    textures = []
    kv = {}
    for line in open(path, errors="ignore"):
        s = line.strip()
        m = re.match(r'#reference\s+"?([^"]+)"?', s)
        if m:
            visit_preset(norm(path, m.group(1)))
            continue
        if not s or s.startswith("#") or "=" not in s:
            continue
        k, v = s.split("=", 1)
        kv[k.strip()] = v.split("#")[0].strip().strip('"')
    for k, v in kv.items():
        if re.fullmatch(r"shader\d+", k):
            visit_slang(norm(path, v))
    for t in kv.get("textures", "").split(";"):
        t = t.strip()
        if t and t in kv:
            f = norm(path, kv[t])
            if not os.path.isfile(f):
                sys.exit(f"missing texture {f}")
            needed.add(f)

for p in presets:
    visit_preset(os.path.join(src_root, p))

shutil.rmtree(dst_root, ignore_errors=True)
total = 0
for f in sorted(needed):
    rel = os.path.relpath(f, src_root)
    assert not rel.startswith(".."), rel
    out = os.path.join(dst_root, rel)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    shutil.copy2(f, out)
    total += os.path.getsize(f)
print(f"{len(presets)} presets, {len(needed)} files, {total/1e6:.1f} MB")
