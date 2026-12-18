#!/usr/bin/env python3
"""Lists the blocks of a Minecraft version that the acoustic material database does not name.

Given the game's classpath (jars separated by ':') and the database file. Every block has a
file under assets/minecraft/blockstates/ in the game's jar, so those file names are the full
list of blocks. A block the database does not name still gets a guess in game (from its tags,
sounds and texture); this is for giving new blocks proper values when a new version comes out.
"""
import json
import sys
import zipfile

classpath, database = sys.argv[1], sys.argv[2]
blocks = set()
for jar in classpath.split(":"):
    if not jar.endswith(".jar"):
        continue
    try:
        with zipfile.ZipFile(jar) as z:
            for name in z.namelist():
                if name.startswith("assets/minecraft/blockstates/") and name.endswith(".json"):
                    blocks.add("minecraft:" + name.rsplit("/", 1)[1][:-5])
    except (OSError, zipfile.BadZipFile):
        pass

# These have a blockstates file (for their model) but are not blocks: item frames are entities.
NOT_BLOCKS = {"minecraft:item_frame", "minecraft:glow_item_frame"}

with open(database, encoding="utf-8") as f:
    db = json.load(f)
known = set(db["block_mapping"]) | set(db.get("unmapped_non_physical", [])) | NOT_BLOCKS
unknown = sorted(blocks - known)
gone = sorted(k for k in db["block_mapping"] if k.startswith("minecraft:") and k not in blocks)

print(f"{len(blocks)} blocks in the game, {len(unknown)} not named in the database:")
for b in unknown:
    print("  " + b)
if blocks:
    print(f"{len(gone)} named in the database but not in this version of the game" + (":" if gone else "."))
    for b in gone[:400]:
        print("  " + b)
