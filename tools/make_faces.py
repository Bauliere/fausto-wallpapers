"""Generate the two self-contained OmaLauncher faces from the Android artwork and shaders."""
import base64
import io
from pathlib import Path
import re
import textwrap
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
TOOLS = Path(__file__).resolve().parent


def image_asset(name, path, maximum, *, lossless=False):
    with Image.open(path) as src:
        src.thumbnail(maximum, Image.Resampling.LANCZOS)
        data = io.BytesIO()
        src.save(data, "WEBP", lossless=lossless, quality=88, method=6)
    return f'  asset {name} = base64"{base64.b64encode(data.getvalue()).decode()}"'


def tap_table():
    # Project touches in empty space onto the nearest occupied portrait cell.
    cols, rows = 20, 36
    with Image.open(ROOT / "android/jr-tray/assets/silueta.png") as mask:
        small = mask.convert("L").resize((cols, rows), Image.Resampling.BOX)
        occupied = [i for i in range(cols * rows) if small.getpixel((i % cols, i // cols)) >= 180]
    nearest = []
    for i in range(cols * rows):
        x, y = i % cols, i // cols
        nearest.append(min(occupied, key=lambda j: (j % cols - x)**2 + (j // cols - y)**2))
    return "let hits = [" + ", ".join(map(str, nearest)) + "]"


def shader_for(slug):
    assets = ROOT / "android" / slug / "assets"
    if slug == "jr-tray":
        code = (assets / "trama.agsl").read_text(encoding="utf-8")
        code = re.sub(r"\bsize\b", "subjectSize", code)
        code = re.sub(r"\btime\b", "lightPhase", code)
        code = code.replace("uniform float2 photoSize;", "const float2 photoSize = float2(1512.0, 2688.0);")
        code = code.replace("uniform float2 matteScale;", "")
        code = code.replace("pos * matteScale", "uv").replace("(pos+stepUV)*matteScale", "(pos+stepUV)/photoSize")
        for sample in ["center", "pos"]:
            code = code.replace(f"photo.eval({sample})", f"photo.eval(clamp({sample}/photoSize, 0.0001, 0.9999))")
        code = code.replace("matte.eval((pos+stepUV)/photoSize)", "matte.eval(clamp((pos+stepUV)/photoSize, 0.0001, 0.9999))")
        code = code.replace("uniform float lightPaper;", "").replace("1.0 - value, lightPaper", "1.0 - value, step(0.52, dot(paper.rgb, half3(0.2126,0.7152,0.0722)))")
    else:
        code = (assets / "warp.agsl").read_text(encoding="utf-8")
        code = code.replace("uniform shader signalTexture;", "uniform float4 channelSeed;")
        code = code.replace("half4 main(float2 px)", (TOOLS / "crt-cell.agsl").read_text() + "\nhalf4 main(float2 px)")
        code = code.replace("signalTexture.eval", "cellSignal")
        code = code.replace("uniform float lightMode;", "").replace("lightMode > 0.5", "dot(paper.rgb,half3(0.2126,0.7152,0.0722)) > 0.52")
    return code.replace("layout(color) ", "").replace("uniform float2 screenSize;", "").replace("screenSize", "size").strip()


def build(slug, name, description, settings, handler, uniforms):
    assets = ROOT / "android" / slug / "assets"
    poster = assets / ("poster" if slug == "jr-tray" else "") / "oh-no-syzygy.png"
    files = [image_asset("coverArt", poster, (360, 800))]
    if slug == "jr-tray":
        files += [image_asset("portrait", assets / "SYZYGY.jpeg", (864, 1536)),
                  image_asset("maskArt", assets / "silueta.png", (756, 1344), lossless=True)]
    notices = (assets / "notices" / "React-Bits.txt").read_text(encoding="utf-8")
    notice_comments = "\n".join(("  // " + line).rstrip() for line in notices.splitlines())
    face = f'''face "{name}" {{
  // Instagram: @Bauliere_
  // Adaptations of React Bits visual effects. See README.md for credits and terms.
  meta {{ owl: 22; description: "{description}"; version: "1.0.0"; license: "Fausto Personal Use / React Bits"; category: "fun" }}
{notice_comments}
{chr(10).join(files)}
  source modes = android.modes
  edge: true
  statusBar: true
  padding: 0
  fps: modes.saver ? 10 : 24
  state t = 0
  every frame {{ t = t + dt }}
{textwrap.indent(settings.strip(), "  ")}
  Box {{
    fill: true
    ripple: false
    onTap: {{
{textwrap.indent(handler.strip(), "      ")}
    }}
    Image {{ fill: true; src: coverArt; fit: cover }}
    Shader {{
      fill: true
      fallback: #00000000
      uniforms: {{ {uniforms} }}
      code: """
{textwrap.indent(shader_for(slug), "        ")}
      """
    }}
  }}
}}
'''
    out = ROOT / "faces" / "bauliere" / slug
    out.mkdir(parents=True, exist_ok=True)
    (out / "face.owl").write_text(face, encoding="utf-8", newline="\n")
    if (out / "preview.png").exists():
        return
    with Image.open(poster) as image:
        image.thumbnail((270, 600), Image.Resampling.LANCZOS)
        image.convert("RGB").save(out / "preview.png", optimize=True)


if __name__ == "__main__":
    build("syzygy", "SYZYGY", "Animated phosphor patterns, scanning lines and tap-to-tune channels.",
          """
state channel = [0, 0, 0, 0]
state tapped = -3
let age = clamp((t - tapped) / 0.8, 0, 1)
let wave = sin(age * 3.14159265)
let roll = age >= 1 ? 0 : age * age * (3 - 2 * age)
""", """
channel = [random() * 6.283, random() * 6.283, random() * 6.283, random() * 6.283]
tapped = t
""", "seconds: t, channelSeed: channel, roll: roll, tear: wave * 0.6, staticMix: wave * 0.75, changeGain: 1 - wave * 0.3, ink: accent, paper: background, backdrop: surface")
    build("jr-tray", "Jr Tray", "A halftone portrait with moving corner lights and touch-driven photographic reveals.",
          """
let W = max(1, tileWidth ?? 360)
let H = max(1, tileHeight ?? 800)
let fw = min(W, 1.33 * H * 1512 / 2688)
let fh = fw * 2688 / 1512
state current = [0.5, 0.56, -4, 0]
state previous = [0.5, 0.56, -4, 0]
""" + tap_table(), """
previous = current
let u = clamp((x - (W - fw) * 0.5) / fw, 0, 0.9999)
let v = clamp((y - H + fh) / fh, 0, 0.9999)
let i = floor(v * 36) * 20 + floor(u * 20)
let j = hits[i]
current = [i == j ? u : (j % 20 + 0.5) / 20, i == j ? v : (floor(j / 20) + 0.5) / 36, t, random() * 6.283]
""", "seconds: t, photo: portrait, matte: maskArt, tapA: [current[0], current[1], t - current[2], current[3]], tapB: [previous[0], previous[1], t - previous[2], previous[3]], paper: background, ink: accent, highlight: foreground")
