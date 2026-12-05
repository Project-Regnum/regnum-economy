"""Editable pixel sources for Regnum Economy minted coins (16x16)."""
from pathlib import Path
from PIL import Image

OUT = Path(__file__).resolve().parents[2] / "src/main/resources/assets/regnum-economy/textures/item"

COINS = {
    "copper_coin": (
        {
            ".": (0, 0, 0, 0),
            "o": (0x2b, 0x16, 0x12, 255),
            "d": (0x6e, 0x35, 0x22, 255),
            "m": (0xa8, 0x56, 0x36, 255),
            "l": (0xd9, 0x82, 0x52, 255),
            "h": (0xf5, 0xb8, 0x86, 255),
        },
        [
            "................",
            "................",
            ".....oooooo.....",
            "...oohhhllloo...",
            "..ohllmmmmllmo..",
            "..olmmmdhmmmmo..",
            "..olmmdhlhmmdo..",
            "..olmdhlhlmdmo..",
            "..olmmdllmmmdo..",
            "..ommmmddmmddo..",
            "..odmmdmmmdddo..",
            "...ooddddddoo...",
            ".....oooooo.....",
            "................",
            "................",
            "................",
        ],
    ),
    "silver_coin": (
        {
            ".": (0, 0, 0, 0),
            "o": (0x1a, 0x21, 0x2b, 255),
            "d": (0x4e, 0x5b, 0x6b, 255),
            "m": (0x84, 0x94, 0xa6, 255),
            "l": (0xbf, 0xcd, 0xdb, 255),
            "h": (0xf0, 0xf7, 0xfc, 255),
        },
        [
            "................",
            ".....oooooo.....",
            "...oohhhhlloo...",
            "..ohllmmmmllmo..",
            "..olmmmdhmmmmo..",
            ".olmmmdhlhmmdmo.",
            ".olmmmdhlhmmdmo.",
            ".olmdhhlhlhhdmo.",
            ".ommmmdllmmdmdo.",
            ".ommmmdllmmdmdo.",
            "..ommmmddmmddo..",
            "..odmmddddmddo..",
            "...ooddddddoo...",
            ".....oooooo.....",
            "................",
            "................",
        ],
    ),
    "gold_coin": (
        {
            ".": (0, 0, 0, 0),
            "o": (0x2b, 0x1b, 0x10, 255),
            "d": (0x85, 0x53, 0x1b, 255),
            "m": (0xc9, 0x8c, 0x2c, 255),
            "l": (0xf2, 0xc7, 0x54, 255),
            "h": (0xff, 0xf3, 0xab, 255),
        },
        [
            "................",
            ".....oooooo.....",
            "...oohhhhlloo...",
            "..ohllmmmmllmo..",
            "..olmdmmmmddmo..",
            ".olmdhdmdhdmdmo.",
            ".olmdhhdhhdmdmo.",
            ".olmdhllllhmdmo.",
            ".ommdhllllmmdmo.",
            ".ommmddddddmmdo.",
            "..ommdllllmddo..",
            "..odmmddddmddo..",
            "...ooddddddoo...",
            ".....oooooo.....",
            "................",
            "................",
        ],
    ),
}


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, (pal, rows) in COINS.items():
        img = Image.new("RGBA", (16, 16))
        for y, row in enumerate(rows):
            assert len(row) == 16, f"{name}:{y}"
            for x, ch in enumerate(row):
                img.putpixel((x, y), pal[ch])
        img.save(OUT / f"{name}.png")


if __name__ == "__main__":
    main()
