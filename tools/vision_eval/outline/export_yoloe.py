#!/usr/bin/env python3
"""YOLOE-26s, prompt-free (Ultralytics, AGPL-3.0) as the two ncnn networks of the outlines pack.

usage: export_yoloe.py yoloe-26s-seg-pf.pt PNNX OUTDIR
Needs torch and ultralytics (8.4.254 made the published files) and the pnnx program; reads the
kinds of names from yoloe_names.tsv beside it, in the vocabulary's own order.

outline.param/.bin: the network without its vocabulary, for a 288 x 640 picture (RGB, 0 to 1). For
  each of the strides 8, 16 and 32: box distances in cells, one number for "there is an object",
  32 mask coefficients, 128 numbers for the name; last the 32 mask prototypes. Stored in fp16.
names.param/.bin: the vocabulary, one per stride. in0 to in2 are rows of 128 numbers; out0 to out2
  give for each row how well the best name of a thing, a loose one and scenery fits (logits).
"""
import shutil
import subprocess
import sys
from pathlib import Path

import numpy as np
import torch
from ultralytics import YOLO

HEIGHT, WIDTH = 640, 288
KINDS = ("thing", "loose", "scenery")
FP16_TAG = 0x01306B47  # ncnn's mark for weights stored in fp16


class Finder(torch.nn.Module):
    """The head's branches up to where the vocabulary would be multiplied in."""

    def __init__(self, net, vocabulary):
        super().__init__()
        head = net.model[-1]
        self.layers, self.save, self.sources = net.model[:-1], net.save, head.f
        self.box, self.name, self.shape = head.cv2, head.cv3, head.cv5
        self.sure = torch.nn.ModuleList([v.pf for v in vocabulary])
        self.side = torch.nn.ModuleList([v.loc for v in vocabulary])
        self.proto = head.proto

    def forward(self, x):
        kept = []
        for m in self.layers:
            if m.f != -1:
                x = kept[m.f] if isinstance(m.f, int) else [x if j == -1 else kept[j] for j in m.f]
            x = m(x)
            kept.append(x if m.i in self.save else None)
        levels = [kept[j] for j in self.sources]
        out = []
        for i, level in enumerate(levels):
            name = self.name[i](level)
            out += [self.side[i](self.box[i](level)), self.sure[i](name)[:, :1], self.shape[i](level), name]
        masks = self.proto(levels)
        return (*out, masks[0] if isinstance(masks, (tuple, list)) else masks)


def export_finder(net, vocabulary, pnnx: Path, out: Path) -> None:
    work = out / "work"
    work.mkdir(parents=True, exist_ok=True)
    traced = torch.jit.trace(Finder(net, vocabulary).eval(), torch.rand(1, 3, HEIGHT, WIDTH), check_trace=False)
    traced.save(str(work / "outline.pt"))
    subprocess.run([str(pnnx.resolve()), "outline.pt", f"inputshape=[1,3,{HEIGHT},{WIDTH}]", "fp16=1"], cwd=work, check=True)
    for part in ("param", "bin"):
        shutil.copy(work / f"outline.ncnn.{part}", out / f"outline.{part}")


def export_names(vocabulary, kinds: np.ndarray, out: Path) -> None:
    order = np.concatenate([np.nonzero(kinds == k)[0] for k in KINDS])
    count = [int((kinds == k).sum()) for k in KINDS]
    lines, weights, blobs = [], b"", 0

    def layer(kind, name, inputs, outputs, params=""):
        nonlocal blobs
        lines.append(f"{kind} {name} {len(inputs)} {len(outputs)} {' '.join(inputs + outputs)} {params}".rstrip())
        blobs += len(outputs)

    for q in range(3):
        layer("Input", f"in{q}", [], [f"in{q}"])
    for q, level in enumerate(vocabulary):
        w = level.vocab.weight.detach().numpy().reshape(len(kinds), -1)[order].astype(np.float16)
        bias = level.vocab.bias.detach().numpy() if level.vocab.bias is not None else np.zeros(1)
        raw = w.tobytes()
        weights += np.uint32(FP16_TAG).tobytes() + raw + b"\0" * (-len(raw) % 4)
        weights += np.broadcast_to(bias, len(kinds))[order].astype(np.float32).tobytes()
        layer("InnerProduct", f"names{q}", [f"in{q}"], [f"all{q}"], f"0={len(kinds)} 1=1 2={w.size}")
        layer("Slice", f"kinds{q}", [f"all{q}"], [f"t{q}", f"l{q}", f"s{q}"], f"-23300=3,{count[0]},{count[1]},{count[2]} 1=1")
        for c in "tls":  # the maximum along each row
            layer("Reduction", f"{c}max{q}", [f"{c}{q}"], [f"{c}m{q}"], "0=4 1=0 -23303=1,1 4=1 5=1")
        layer("Concat", f"best{q}", [f"tm{q}", f"lm{q}", f"sm{q}"], [f"out{q}"], "0=1")
    (out / "names.param").write_text(f"7767517\n{len(lines)} {blobs}\n" + "\n".join(lines) + "\n")
    (out / "names.bin").write_bytes(weights)


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    checkpoint, pnnx, out = map(Path, sys.argv[1:])
    out.mkdir(parents=True, exist_ok=True)
    kinds = np.array([line.split("\t")[0] for line in Path(__file__).with_name("yoloe_names.tsv").read_text().splitlines()])
    net = YOLO(str(checkpoint)).model.eval()
    net.fuse()
    vocabulary = net.model[-1].lrpc
    export_names(vocabulary, kinds, out)
    with torch.no_grad():
        export_finder(net, vocabulary, pnnx, out)


if __name__ == "__main__":
    main()
