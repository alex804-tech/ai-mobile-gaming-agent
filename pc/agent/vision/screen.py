"""„Ochii” AI-ului: funcții rapide de analiză a imaginilor cu OpenCV."""
from __future__ import annotations

import cv2
import numpy as np


def resize_max(img: np.ndarray, max_side: int) -> np.ndarray:
    h, w = img.shape[:2]
    scale = max_side / max(h, w)
    if scale >= 1:
        return img
    return cv2.resize(img, (int(w * scale), int(h * scale)), interpolation=cv2.INTER_AREA)


def to_jpeg(img: np.ndarray, max_side: int = 720, quality: int = 70) -> bytes:
    ok, buf = cv2.imencode(".jpg", resize_max(img, max_side), [cv2.IMWRITE_JPEG_QUALITY, quality])
    if not ok:
        raise ValueError("Nu pot codifica imaginea")
    return buf.tobytes()


def _small_gray(img: np.ndarray, size=(48, 80)) -> np.ndarray:
    h, w = img.shape[:2]
    if w > h:  # ecran pe orizontală
        size = (size[1], size[0])
    g = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY) if img.ndim == 3 else img
    return cv2.resize(g, size, interpolation=cv2.INTER_AREA)


def frame_diff(a: np.ndarray, b: np.ndarray, pixel_threshold: int = 25) -> float:
    """Ce parte din ecran s-a schimbat vizibil (0 = nimic, 1 = tot ecranul)."""
    if a is None or b is None:
        return 1.0
    sa, sb = _small_gray(a, (90, 160)), _small_gray(b, (90, 160))
    if sa.shape != sb.shape:
        return 1.0
    return float(np.count_nonzero(cv2.absdiff(sa, sb) > pixel_threshold)) / sa.size


def dhash(img: np.ndarray, hash_size: int = 8) -> int:
    """Amprentă vizuală a ecranului: ecrane asemănătoare => amprente apropiate."""
    g = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY) if img.ndim == 3 else img
    small = cv2.resize(g, (hash_size + 1, hash_size), interpolation=cv2.INTER_AREA)
    bits = (small[:, 1:] > small[:, :-1]).flatten()
    return int("".join("1" if b else "0" for b in bits), 2)


def hamming(a: int, b: int) -> int:
    return bin(a ^ b).count("1")


def is_black(img: np.ndarray, threshold: float = 8.0) -> bool:
    """Unele aplicații blochează capturile (ecran negru). Îl detectăm."""
    return float(np.mean(img)) < threshold


def find_color_blobs(img: np.ndarray, ranges: list, min_area: int = 300,
                     top_ignore: float = 0.0) -> list[dict]:
    """Găsește pete de o anumită culoare.

    ranges: listă de intervale HSV [[h,s,v],[h,s,v]] (OpenCV: H 0-179, S/V 0-255).
    Returnează [{'x','y','area','bbox'}], sortate descrescător după arie.
    """
    hsv = cv2.cvtColor(img, cv2.COLOR_BGR2HSV)
    mask = np.zeros(hsv.shape[:2], np.uint8)
    for lo, hi in ranges:
        mask |= cv2.inRange(hsv, np.array(lo, np.uint8), np.array(hi, np.uint8))
    if top_ignore > 0:
        mask[: int(img.shape[0] * top_ignore)] = 0
    mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
    n, _, stats, cents = cv2.connectedComponentsWithStats(mask)
    blobs = []
    for i in range(1, n):
        x, y, w, h, area = stats[i]
        if area >= min_area:
            blobs.append({"x": int(cents[i][0]), "y": int(cents[i][1]), "area": int(area),
                          "bbox": (int(x), int(y), int(w), int(h))})
    blobs.sort(key=lambda b: -b["area"])
    return blobs


def find_ui_candidates(img: np.ndarray, max_items: int = 40) -> list[dict]:
    """Găsește zone care ARATĂ a butoane / obiecte apăsabile (fără să știe jocul).

    Combină: contururi (margini) + zone colorate intens. Coordonatele sunt în
    pixelii imaginii originale.
    """
    small = resize_max(img, 480)
    scale = img.shape[1] / small.shape[1]
    sh, sw = small.shape[:2]
    screen_area = sh * sw
    gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
    edges = cv2.Canny(gray, 60, 160)
    edges = cv2.dilate(edges, np.ones((3, 3), np.uint8), iterations=2)
    hsv = cv2.cvtColor(small, cv2.COLOR_BGR2HSV)
    vivid = cv2.inRange(hsv, (0, 120, 120), (179, 255, 255))
    vivid = cv2.morphologyEx(vivid, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))

    boxes = []
    for mask, src in ((edges, "edge"), (vivid, "color")):
        contours, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        for c in contours:
            x, y, w, h = cv2.boundingRect(c)
            area = w * h
            if area < screen_area * 0.002 or area > screen_area * 0.3:
                continue
            if w / max(h, 1) > 12 or h / max(w, 1) > 12:
                continue
            if y < sh * 0.035:  # bara de stare a telefonului
                continue
            boxes.append((x, y, w, h, area, src))

    # eliminăm dublurile (cutii care se suprapun mult)
    boxes.sort(key=lambda b: -b[4])
    kept: list[tuple] = []
    for b in boxes:
        if all(_iou(b, k) < 0.5 for k in kept):
            kept.append(b)
        if len(kept) >= max_items:
            break
    return [{"x": int((x + w / 2) * scale), "y": int((y + h / 2) * scale),
             "w": int(w * scale), "h": int(h * scale), "source": src}
            for x, y, w, h, _, src in kept]


def _iou(a, b) -> float:
    ax, ay, aw, ah = a[:4]
    bx, by, bw, bh = b[:4]
    ix = max(0, min(ax + aw, bx + bw) - max(ax, bx))
    iy = max(0, min(ay + ah, by + bh) - max(ay, by))
    inter = ix * iy
    union = aw * ah + bw * bh - inter
    return inter / union if union else 0.0
