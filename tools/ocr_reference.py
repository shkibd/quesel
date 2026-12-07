"""Reference PP-OCRv5 pipeline (PaddleOCR-equivalent DB post-process + CTC) for desktop checks.
Usage: python ocr_reference.py <det.onnx> <rec.onnx> <rec.yml> <image>..."""
import sys, yaml, numpy as np, cv2, onnxruntime as ort, pyclipper
from shapely.geometry import Polygon

det = ort.InferenceSession(sys.argv[1]); rec = ort.InferenceSession(sys.argv[2])
chars = [""] + [str(c) for c in yaml.safe_load(open(sys.argv[3]))["PostProcess"]["character_dict"]] + [" "]

def detect(img, limit=960):
    h, w = img.shape[:2]; r = min(1.0, limit / max(h, w))
    nh, nw = max(32, int(round(h * r / 32)) * 32), max(32, int(round(w * r / 32)) * 32)
    x = cv2.resize(img, (nw, nh)).astype(np.float32) / 255.
    x = (x - [0.485, 0.456, 0.406]) / [0.229, 0.224, 0.225]
    prob = det.run(None, {"x": x.transpose(2, 0, 1)[None].astype(np.float32)})[0][0, 0]
    cnts, _ = cv2.findContours((prob > 0.3).astype(np.uint8), cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    boxes = []
    for c in cnts:
        rect = cv2.minAreaRect(c)
        if min(rect[1]) < 3: continue
        m = np.zeros_like(prob, np.uint8); cv2.fillPoly(m, [c], 1)
        if prob[m > 0].mean() < 0.6: continue
        poly = Polygon(cv2.boxPoints(rect)); dist = poly.area * 1.5 / poly.length
        off = pyclipper.PyclipperOffset(); off.AddPath(cv2.boxPoints(rect).astype(np.int64).tolist(), pyclipper.JT_ROUND, pyclipper.ET_CLOSEDPOLYGON)
        ex = np.array(off.Execute(dist)[0]); bx = cv2.boxPoints(cv2.minAreaRect(ex))
        bx[:, 0] = np.clip(bx[:, 0] / nw * w, 0, w); bx[:, 1] = np.clip(bx[:, 1] / nh * h, 0, h)
        boxes.append(bx)
    return sorted(boxes, key=lambda b: (b[:, 1].min() // 10, b[:, 0].min()))

def recognize(crop):
    h, w = crop.shape[:2]; nw = max(8, int(np.ceil(48 * w / h)))
    x = cv2.resize(crop, (nw, 48)).astype(np.float32) / 255.
    x = (x - 0.5) / 0.5
    p = rec.run(None, {"x": x.transpose(2, 0, 1)[None].astype(np.float32)})[0][0]
    ids = p.argmax(-1); out = []; prev = -1
    for i in ids:
        if i != 0 and i != prev: out.append(chars[i])
        prev = i
    return "".join(out)

for path in sys.argv[4:]:
    img = cv2.imread(path)  # BGR, as PaddleOCR expects
    print("==", path)
    for b in detect(img):
        x0, y0 = b.min(0).astype(int); x1, y1 = np.ceil(b.max(0)).astype(int)
        print(f"  [{x0},{y0},{x1},{y1}] {recognize(img[y0:y1, x0:x1])!r}")
