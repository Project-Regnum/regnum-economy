from pathlib import Path
from PIL import Image

source = Path(__file__).resolve().parent
output = source.parents[1] / "src/main/resources/assets/regnum-economy/textures/gui/folio"
output.mkdir(parents=True, exist_ok=True)
sheet = Image.open(source / "merchant-scenes.png").convert("RGB")
width, height = sheet.size
for i, name in enumerate(("market", "ledger", "treasury")):
    strip = sheet.crop((0, round(i*height/3)+2, width, round((i+1)*height/3)-2))
    strip.resize((384, 128), Image.Resampling.BOX).save(output / f"{name}.png")
