"""Rebuild from the pinned Linked.Archi Turtle export. See docs/workspace-format-1.0.md."""
import hashlib
import pathlib
import re
import sys

source = pathlib.Path(sys.argv[1]).read_bytes()
if hashlib.sha256(source).hexdigest() != 'a52d7e892e132b0b3e3851281eb8757fe43148547e1891cac20ce34022102bc9':
    raise ValueError('Unreviewed source revision')
rows = {}
for block in source.decode().split('\n\n'):
    head = re.match(r'(?:am4|arch):(\w+)\n', block)
    if not head:
        continue
    for direct, kind, targets in re.findall(r':permits(Direct)?(\w+)\s+([^;.]+)',block):
        for target in re.findall(r'(?:arch|am4):(\w+)', targets):
            key = (head[1], kind, target)
            rows[key] = 'D' if direct else 'I'
assert len({k[0] for k in rows}) == 43
assert len({k[1] for k in rows}) == 11
print('# Adapted from Linked.Archi 4.0 Relationship Tables by Kalin Maldzhanski, CC BY 4.0')
print('# https://meta.linked.archi/archimate4/relationship-tables/ontology.ttl')
print('# https://creativecommons.org/licenses/by/4.0/  D=direct, I=derived only')
for key in sorted(rows):
    print(*key,rows[key])
