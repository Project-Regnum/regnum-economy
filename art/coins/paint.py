#!/usr/bin/env python3
"""Generate polished medieval hammered coin textures for Regnum Economy.

Directly preserves the authentic 14x14 hammered metallic silhouette, natural diagonal
lighting, and 12-tone metal patina of the original a7beab6 coin set, with restrained
refinements to rim crispness, inner-field depth, and stamped emblem legibility.
"""
from pathlib import Path
from PIL import Image

OUT = Path(__file__).resolve().parents[2] / "src/main/resources/assets/regnum-economy/textures/item"

# 12-tone metal ramps derived directly from a7beab6, with slightly deeper rim shadow
# (0, 1) and subtly crisper highlight separation (3, 2, 7) — staying purely metallic.
PALETTES = {
    "copper_coin": {
        "0": "#743b2c",  # warm bronze upper-left rim
        "1": "#3a1f18",  # deep oxidized bronze lower-right rim (not black)
        "2": "#f8bc85",  # bright copper catchlight
        "3": "#ffd8a6",  # specular copper glint
        "4": "#e69c66",  # lit hammered copper
        "5": "#b36240",  # mid hammered copper field
        "6": "#964a32",  # shaded copper recess
        "7": "#5c2c21",  # deep stamped copper shadow
        "8": "#c4744a",  # warm lit copper field
        "9": "#7e3f30",  # weathered bronze bevel shadow
        "a": "#a5563b",  # matte copper grain
        "b": "#dd8f5a",  # embossed copper relief face
    },
    "silver_coin": {
        "0": "#4e5b6a",  # cool pewter upper-left rim
        "1": "#27303d",  # deep slate-silver lower-right rim (not black)
        "2": "#e5eff3",  # bright silver catchlight
        "3": "#f7fbf9",  # specular silver glint
        "4": "#c5d4e2",  # lit hammered silver
        "5": "#8f9cb0",  # mid hammered silver field
        "6": "#707c92",  # shaded silver recess
        "7": "#3d475b",  # deep stamped silver shadow
        "8": "#a2b0c2",  # cool lit silver field
        "9": "#5b687f",  # weathered silver bevel shadow
        "a": "#7d8ba0",  # matte silver grain
        "b": "#cbd5de",  # embossed silver relief face
    },
    "gold_coin": {
        "0": "#82511f",  # antique gold upper-left rim
        "1": "#422914",  # deep burnished gold lower-right rim (not black)
        "2": "#fad87a",  # bright gold catchlight
        "3": "#ffeca8",  # specular gold glint
        "4": "#efc05a",  # lit hammered gold
        "5": "#c78e33",  # mid hammered gold field
        "6": "#a46b26",  # shaded gold recess
        "7": "#6b421b",  # deep stamped gold shadow
        "8": "#d5a343",  # warm lit gold field
        "9": "#915b23",  # weathered gold bevel shadow
        "a": "#b77f2d",  # matte gold grain
        "b": "#f2c65e",  # embossed gold relief face
    },
}

# Hand-polished 16x16 grids based directly on a7beab6's hammered coin blank & motifs:
# - Closed 14x14 metallic rim (fixes open bright pixel at (2,4))
# - Natural hammered field texture preserved across all quadrants
# - Gently sharpened stamped emblems: lozenge (copper), shield (silver), crown (gold)
GRIDS = {
    "copper_coin": [
        "................",
        ".....000001.....",
        "...0023324401...",
        "..024455554671..",
        "..045888885671..",
        ".02588a24856971.",
        ".04a8a23b6a6971.",
        ".04a823bb756971.",
        ".0458a4b7656971.",
        ".1a588a76556971.",
        ".1a5585555a6971.",
        "..194555556971..",
        "..169a55456991..",
        "...1779699911...",
        ".....111111.....",
        "................",
    ],
    "silver_coin": [
        "................",
        ".....000001.....",
        "...0023324401...",
        "..024455554671..",
        "..045888885671..",
        ".025a23244a6971.",
        ".04a82bb4666971.",
        ".04a84b8b756971.",
        ".0448a4b7656971.",
        ".1a588a67556971.",
        ".1a5585695a6971.",
        "..194555556971..",
        "..169a55456991..",
        "...1779699911...",
        ".....111111.....",
        "................",
    ],
    "gold_coin": [
        "................",
        ".....000001.....",
        "...0023324401...",
        "..024455454671..",
        "..045888885671..",
        ".025a26362a6971.",
        ".04a82a2a466971.",
        ".044a42b2476971.",
        ".045a4bbb476971.",
        ".1a5a2444276971.",
        ".1a5567997a6971.",
        "..1945555a6971..",
        "..169a55456991..",
        "...1779699911...",
        ".....111111.....",
        "................",
    ],
}


def hex_rgba(code: str) -> tuple[int, int, int, int]:
    c = code.lstrip("#")
    return (int(c[0:2], 16), int(c[2:4], 16), int(c[4:6], 16), 255)


def render(name: str) -> Image.Image:
    pal = {k: hex_rgba(v) for k, v in PALETTES[name].items()}
    grid = GRIDS[name]
    im = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for y, row in enumerate(grid):
        for x, ch in enumerate(row):
            if ch != ".":
                im.putpixel((x, y), pal[ch])
    return im


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for name in ("copper_coin", "silver_coin", "gold_coin"):
        im = render(name)
        im.save(OUT / f"{name}.png")
        print(f"Wrote {OUT / (name + '.png')}")


if __name__ == "__main__":
    main()
