"""Independent synthetic-fixture oracle, no PC repository or real weights."""
import cv2
import numpy as np


def preprocess(image, mode, window, offset):
    assert mode == "adaptive"
    gray = cv2.cvtColor(image, cv2.COLOR_RGB2GRAY)
    binary = cv2.adaptiveThreshold(
        gray, 255, cv2.ADAPTIVE_THRESH_GAUSSIAN_C, cv2.THRESH_BINARY, window, offset
    )
    return np.repeat(binary[:, :, None], 3, axis=2)


def tiled_predict(image, predict, tile, halo, padding, stitch):
    assert padding == "edge" and stitch == "blend" and halo == 64
    h, w = image.shape[:2]
    step = tile - 2 * halo
    margin = 32
    n = step + 2 * margin
    weights = np.minimum(
        1,
        np.minimum(
            (np.arange(n, dtype=np.float32) + 0.5) / 64,
            (n - np.arange(n, dtype=np.float32) - 0.5) / 64,
        ),
    )
    rgb = np.zeros((h, w, 3), np.float32)
    scores = np.zeros((h, w), np.float32)
    denom = np.zeros((h, w), np.float32)
    for y in range(0, h, step):
        for x in range(0, w, step):
            patch = image[
                np.clip(np.arange(y - halo, y - halo + tile), 0, h - 1)[:, None],
                np.clip(np.arange(x - halo, x - halo + tile), 0, w - 1)[None, :],
            ]
            result, score = predict(patch)
            top, bottom = max(0, y - margin), min(h, y + step + margin)
            left, right = max(0, x - margin), min(w, x + step + margin)
            weight = (
                weights[top - y + margin : bottom - y + margin, None]
                * weights[None, left - x + margin : right - x + margin]
            )
            sl = np.s_[top - y + halo : bottom - y + halo, left - x + halo : right - x + halo]
            rgb[top:bottom, left:right] += result[sl] * weight[:, :, None]
            scores[top:bottom, left:right] += score[sl] * weight
            denom[top:bottom, left:right] += weight
    return np.rint(rgb / denom[:, :, None]).astype(np.uint8), scores / denom
