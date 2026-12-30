#!/usr/bin/env python3
"""Draw docs/logo.svg and the plugin icons. Needs only Python 3.

The motif follows the Dafny logo: a girl on the right with long brown hair and the sea behind her.
The figure stays inside the keylines at 186 and 838. The right one cuts the face in half.
"""
from math import dist, pi, sqrt
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
START, END, MIDDLE = 186, 838, 512


# SVG helpers

def squircle(x, y, width, radius):
    """A square with continuous corners: three curves with matching tangents at the joins."""
    right, bottom = x + width, y + width
    a, b, c, f, g, h, k = (v * radius for v in (1.52866, 1.08849, .8515, .63149, .07491, .3728, .1629))

    def n(*values):
        return " ".join(f"{v:.1f}".rstrip("0").rstrip(".") for v in values)

    return (
        f"M{n(x + a, y)}H{n(right - a)}"
        f"C{n(right - b, y, right - c, y, right - f, y + g)}"
        f"C{n(right - h, y + k, right - k, y + h, right - g, y + f)}"
        f"C{n(right, y + c, right, y + b, right, y + a)}V{n(bottom - a)}"
        f"C{n(right, bottom - b, right, bottom - c, right - g, bottom - f)}"
        f"C{n(right - k, bottom - h, right - h, bottom - k, right - f, bottom - g)}"
        f"C{n(right - c, bottom, right - b, bottom, right - a, bottom)}H{n(x + a)}"
        f"C{n(x + b, bottom, x + c, bottom, x + f, bottom - g)}"
        f"C{n(x + h, bottom - k, x + k, bottom - h, x + g, bottom - f)}"
        f"C{n(x, bottom - c, x, bottom - b, x, bottom - a)}V{n(y + a)}"
        f"C{n(x, y + b, x, y + c, x + g, y + f)}"
        f"C{n(x + k, y + h, x + h, y + k, x + f, y + g)}"
        f"C{n(x + c, y, x + b, y, x + a, y)}Z"
    )


def gradient(name, x1, y1, x2, y2, *stops):
    colors = "".join(f'<stop offset="{offset}" stop-color="{color}"/>' for offset, color in stops)
    return (f'<linearGradient id="{name}" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}" '
            f'gradientUnits="userSpaceOnUse">{colors}</linearGradient>')


def blur(name, deviation):
    return (f'<filter id="{name}" x="0" y="0" width="1024" height="1024" filterUnits="userSpaceOnUse" '
            f'color-interpolation-filters="sRGB"><feGaussianBlur stdDeviation="{deviation}"/></filter>')


def clip(name, *paths):
    return f'<clipPath id="{name}">{"".join(paths)}</clipPath>'


def mix(first, second, amount):
    channels = ((int(first[i:i + 2], 16), int(second[i:i + 2], 16)) for i in (1, 3, 5))
    return "#" + "".join(f"{round(a + (b - a) * amount):02X}" for a, b in channels)


# Skin and sea

SKIN = 'transform="translate(24.8 24.7) scale(.867)"'
BODY = "M452 960L458 912C466 850 490 800 556 772C626 744 720 756 760 722C776 706 780 660 780 560H960V960Z"
FACE = "M960 270H740V470C750 590 850 676 960 680Z"
CRESTS = (
    "M150 640C200 574 268 566 322 604C376 642 432 640 482 590C520 556 580 560 640 600",
    "M150 742C214 676 284 668 336 706C392 746 450 742 520 690L640 690",
)
SEA = [crest + "V842H232L170 780Z" for crest in CRESTS]


# Hair: every lock follows the flow between the outer contour and the edge next to the face.

def curve(start, *segments, steps=40):
    """Return a function from 0..1 to the point at that share of the length of a Bezier path."""
    points = [start]
    for a, b, c in segments:
        p = points[-1]
        for t in (i / steps for i in range(1, steps + 1)):
            points.append(tuple((1 - t) ** 3 * p[k] + 3 * (1 - t) ** 2 * t * a[k]
                                + 3 * (1 - t) * t * t * b[k] + t ** 3 * c[k] for k in (0, 1)))
    lengths = [0]
    for p, q in zip(points, points[1:]):
        lengths.append(lengths[-1] + dist(p, q))

    def at(share):
        target = share * lengths[-1]
        i = next((i for i in range(1, len(lengths)) if lengths[i] >= target), len(lengths) - 1)
        k = (target - lengths[i - 1]) / (lengths[i] - lengths[i - 1])
        return tuple(points[i - 1][j] + (points[i][j] - points[i - 1][j]) * k for j in (0, 1))
    return at


OUTER = curve((862, 186), ((838, 186), (806, 186), (776, 186)), ((676, 188), (582, 272), (562, 402)),
              ((549, 490), (580, 550), (565, 642)), ((555, 702), (524, 746), (474, 778)))
INNER = curve((862, 292), ((804, 310), (738, 372), (730, 462)), ((724, 540), (772, 590), (764, 668)),
              ((757, 734), (716, 786), (652, 806)))

# Where a lock starts and ends between the contours (0..1), and its length.
# Listed from the face outwards, so that each lock lies on the previous one.
LOCKS = [(.58, 1, .97), (.25, .7, 1), (0, .37, .96)]
UNDERLAYER = (.1, .9, .84)
SHADES = 22


def smooth(points):
    path = ""
    for i in range(len(points) - 1):
        a, b, c, d = points[max(i - 1, 0)], points[i], points[i + 1], points[min(i + 2, len(points) - 1)]
        path += "C" + " ".join(f"{v:.0f}" for v in (
            b[0] + (c[0] - a[0]) / 6, b[1] + (c[1] - a[1]) / 6,
            c[0] - (d[0] - b[0]) / 6, c[1] - (d[1] - b[1]) / 6, c[0], c[1]))
    return path


def lock(start, end, length, left=0, right=1, steps=13):
    """The strip left..right (0..1) of a lock. The lock narrows to a point at its end."""
    def side(across):
        points = []
        for i in range(steps + 1):
            u = i / steps
            taper = max(0, (u - .5) / .5)
            width = (1 - taper ** 3.2) ** .8 if taper < 1 else 0
            middle = (start + end) / 2 - (end - start) * .3 * taper ** 2
            t = middle + (across - .5) * (end - start) * width
            a, b = OUTER(u * length), INNER(u * length)
            points.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
        return points

    a, b = side(left), side(right)
    return f"M{a[0][0]:.0f} {a[0][1]:.0f}" + smooth(a) + smooth(b[::-1]) + "Z"


def shade(index):
    """One strip of a flat ribbon. The tone runs one way, from the shade under the neighbour to the lit edge."""
    q = index / (SHADES - 1)
    light = q * q * (3 - 2 * q)

    def color(brightness, gloss):
        base = mix("#3A1D0C", mix("#54301A", "#8E5730", light), brightness)
        return mix(base, "#D79A5E", (.35 + .65 * light) * gloss)

    return gradient(f"h{index}", 830, 190, 560, 790, (0, color(.85, 0)), (.32, color(1, .3)),
                    (.6, color(.9, .02)), (.76, color(1, .12)), (1, color(.6, 0)))


def draw_lock(number, shape):
    outer = number == len(LOCKS) - 1
    strips = ""
    for j in range(SHADES):
        # The outer lock has no neighbour above it, so it starts from a lighter tone.
        tone = 9 + j * (SHADES - 10) // (SHADES - 1) if outer else j
        strips += f'<path d="{lock(*shape, j / SHADES if j else -.2, 1.2)}" fill="url(#h{tone})"/>'
    outline = lock(*shape)
    # The strips melt into each other inside the crisp outline.
    return (clip(f"l{number}", f'<path d="{outline}"/>') + f'<path d="{outline}" fill="url(#h{SHADES // 2})"/>'
            f'<g clip-path="url(#l{number})"><g filter="url(#b6)">{strips}</g>'
            f'<path d="{lock(*shape, .965, 1.02)}" fill="#E9BC88" fill-opacity=".55"/></g>')


# Icon grid

def dash(period, first):
    """Centre a dash at the distance `first`, so that lines meet dash to dash at every crossing."""
    length = period * .56
    return (f'stroke-dasharray="{length:.2f} {period - length:.2f}" '
            f'stroke-dashoffset="{(length / 2 - first) % period:.2f}"')


def grid():
    size, low, high = END - START, 112, 912
    lines = "".join(
        f'<path d="{path}" {dash(size / 28, START - low)}/>'
        for v in (START, MIDDLE, END) for path in (f"M{low} {v}H{high}", f"M{v} {low}V{high}"))
    diagonals = "".join(
        f'<path d="{path}" {dash(size * sqrt(2) / 40, 0)}/>'
        for path in (f"M{START} {START}L{END} {END}", f"M{END} {START}L{START} {END}"))
    circles = ""
    for radius in (size / 2, size / 2 / sqrt(2), 116):
        around = 2 * pi * radius
        circles += (f'<circle cx="{MIDDLE}" cy="{MIDDLE}" r="{radius:.1f}" '
                    f'{dash(around / (8 * round(around / 8 / 23.3)), 0)}/>')
    # One layer, so nothing gets darker where the lines cross.
    return f'<g stroke="url(#grid)" stroke-width="4" opacity=".22">{lines}{diagonals}{circles}</g>'


# Pictures

TILE = (gradient("y", 512, 24, 512, 1000, (0, "#FFF25C"), (.5, "#FFDD1A"), (1, "#FFB300"))
        + gradient("ink", 512, 80, 512, 944, (0, "#22B9BE"), (.5, "#1A8DB4"), (1, "#1560A6")))
FAR_WAVE = gradient("w0", 186, 560, 300, 838, (0, "#4FDCCB"), (1, "#1A9DB8"))


def logo():
    skin = f'<path d="{BODY}" {SKIN}/><path d="{FACE}" {SKIN}/>'
    hair = "".join(f'<path d="{lock(*shape)}"/>' for shape in (UNDERLAYER, *LOCKS[::-1]))
    defs = "".join((
        TILE, FAR_WAVE,
        gradient("grid", 512, 80, 512, 944, (0, "#5560E6"), (1, "#262A86")),
        gradient("rim", 512, 24, 512, 1000, (0, "#FFFFFF"), (.25, "#FFF6A0"), (.8, "#F2A200"), (1, "#FFDF70")),
        gradient("sd", 800, 300, 700, 940, (0, "#F0923A"), (1, "#D9660F")),
        gradient("sl", 800, 300, 700, 940, (0, "#FFCB80"), (.55, "#FFAA4C"), (1, "#F68A24")),
        gradient("w1", 186, 660, 300, 850, (0, "#22B9BE"), (1, "#1560A6")),
        gradient("foam", 186, 680, 556, 680, (0, "#7FF3DC"), (1, "#62C6F5")),
        *(shade(i) for i in range(SHADES)),
        blur("b6", 6), blur("b14", 14), blur("b16", 16),
        clip("box", f'<path d="{squircle(START, START, END - START, 72)}"/>'),
        clip("skin", skin), clip("body", f'<path d="{BODY}"/>'), clip("face", f'<path d="{FACE}"/>'),
    ))

    def lit(path):
        return (f'<path d="{path}" fill="url(#sd)"/>'
                f'<path d="{path}" fill="url(#sl)" transform="translate(6 12)" filter="url(#b14)"/>')

    sea = "".join(
        f'<path d="{water}" fill="url(#w{i})"/>' + clip(f"s{i}", f'<path d="{water}"/>')
        + f'<g clip-path="url(#s{i})"><path d="{crest}" stroke="url(#foam)" stroke-opacity=".75" stroke-width="46" '
        f'filter="url(#b14)"/><path d="{crest}" stroke="#E9FFFA" stroke-opacity=".9" stroke-width="9"/></g>'
        for i, (water, crest) in enumerate(zip(SEA, CRESTS)))
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="0 0 1024 1024" fill="none">
<title>Dafny plugin logo</title>
<defs>{defs}</defs>
<path d="{squircle(24, 24, 976, 218)}" fill="url(#y)"/>
<path d="{squircle(28, 28, 968, 215)}" stroke="url(#rim)" stroke-width="8"/>
<path d="{squircle(80, 80, 864, 172)}" stroke="url(#ink)" stroke-width="12"/>
{grid()}
<g transform="translate(0 16)" filter="url(#b16)" opacity=".5"><g clip-path="url(#box)" fill="#A85F00"><path d="{SEA[0]}"/>{skin}{hair}</g></g>
<g clip-path="url(#box)">
{sea}
<path d="{BODY}" {SKIN[:-1]} translate(-10 6)" fill="#0B3F78" fill-opacity=".45" filter="url(#b14)"/>
<g {SKIN}><g clip-path="url(#body)">{lit(BODY)}<path d="{FACE}" fill="#A8480A" fill-opacity=".6" transform="translate(4 8)" filter="url(#b14)"/></g><g clip-path="url(#face)">{lit(FACE)}</g></g>
<g clip-path="url(#skin)"><g transform="translate(5 10)" fill="#8A3406" opacity=".6" filter="url(#b6)">{hair}</g></g>
<path d="{lock(*UNDERLAYER)}" fill="#3B1C0A"/>
{"".join(draw_lock(i, shape) for i, shape in enumerate(LOCKS))}
</g>
</svg>
'''


def icon():
    """The 40 px icon has no grid or filters. The IDE does not smooth clip paths, so the tile covers the overflow."""
    defs = "".join((
        TILE,
        gradient("k", 800, 300, 700, 940, (0, "#FFBE68"), (1, "#F07C1A")),
        gradient("h", 800, 190, 590, 790, (0, "#75451F"), (.33, "#9A6234"), (.6, "#75451F"), (1, "#4A290F")),
        FAR_WAVE, gradient("w1", 186, 660, 300, 850, (0, "#1FAFBE"), (1, "#1560A6")),
    ))
    hair = "".join(f'<path d="{lock(*shape, steps=9)}" fill="{fill}"/>'
                   for shape, fill in zip(LOCKS, ("url(#h)", "#5E3415", "url(#h)")))
    frame = squircle(112, 112, 800, 162)
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40" viewBox="0 0 1024 1024" fill="none">
<defs>{defs}</defs>
<path d="{squircle(52, 52, 920, 206)}" fill="url(#y)"/>
<g transform="translate(-20.5 -20.5) scale(1.04)"><path d="{SEA[0]}" fill="url(#w0)"/><path d="{SEA[1]}" fill="url(#w1)"/><g {SKIN}><path d="{BODY}" fill="#EE7F1E"/><path d="{FACE}" fill="url(#k)"/></g>{hair}</g>
<path d="{frame}{squircle(172.9, 172.9, 678.1, 74.9)}" fill="url(#y)" fill-rule="evenodd"/>
<path d="{frame}" stroke="url(#ink)" stroke-width="26"/>
</svg>
'''


if __name__ == "__main__":
    (ROOT / "docs/logo.svg").write_text(logo())
    for name in ("pluginIcon.svg", "pluginIcon_dark.svg"):
        (ROOT / "src/main/resources/META-INF" / name).write_text(icon())
