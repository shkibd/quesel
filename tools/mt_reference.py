"""Build reference tokenization + greedy translations for core tests (desktop only).
Usage: python mt_reference.py <model_dir>   (needs onnxruntime, transformers, sentencepiece)"""
import json, sys, numpy as np, onnxruntime as ort
from transformers import MarianTokenizer

d = sys.argv[1]
tok = MarianTokenizer(source_spm=f"{d}/source.spm", target_spm=f"{d}/target.spm", vocab=f"{d}/vocab.json")
enc = ort.InferenceSession(f"{d}/encoder_model_quantized.onnx")
dec = ort.InferenceSession(f"{d}/decoder_model_merged_quantized.onnx")
cfg = json.load(open(f"{d}/config.json"))
start, eos, pad = cfg["decoder_start_token_id"], cfg["eos_token_id"], cfg["pad_token_id"]
L, H = cfg["decoder_layers"], cfg["decoder_attention_heads"]; hd = cfg["d_model"] // H

def greedy(ids, max_new=128):
    ids = np.array([ids], dtype=np.int64); mask = np.ones_like(ids)
    hs = enc.run(None, {"input_ids": ids, "attention_mask": mask})[0]
    past = {}
    for i in range(L):
        for k in ("decoder.key", "decoder.value", "encoder.key", "encoder.value"):
            past[f"past_key_values.{i}.{k}"] = np.zeros((1, H, 0, hd), np.float32)
    out, cur, use_cache = [], start, False
    names = [o.name for o in dec.get_outputs()]
    for _ in range(max_new):
        feeds = {"encoder_attention_mask": mask, "input_ids": np.array([[cur]], np.int64),
                 "encoder_hidden_states": hs, "use_cache_branch": np.array([use_cache]), **past}
        res = dict(zip(names, dec.run(None, feeds)))
        logits = res["logits"][0, -1].copy(); logits[pad] = -np.inf  # bad_words_ids
        cur = int(logits.argmax())
        if cur == eos: break
        out.append(cur)
        for i in range(L):
            past[f"past_key_values.{i}.decoder.key"] = res[f"present.{i}.decoder.key"]
            past[f"past_key_values.{i}.decoder.value"] = res[f"present.{i}.decoder.value"]
            if not use_cache:
                past[f"past_key_values.{i}.encoder.key"] = res[f"present.{i}.encoder.key"]
                past[f"past_key_values.{i}.encoder.value"] = res[f"present.{i}.encoder.value"]
        use_cache = True
    return out

sents = [
    "Hallo Welt!",
    "Das ist ein Test.",
    "Ich möchte heute Abend ins Kino gehen, aber es regnet.",
    "Die Größe der Datei beträgt 12,5 MB und der Download dauert ungefähr drei Minuten.",
    "Straße, Übermut, Ärger – „Anführungszeichen“ und 1.234,56 €.",
    "Klicken Sie auf „Einstellungen“, um die Netzwerkregeln zu ändern.",
    "   Mehrere   Leerzeichen   zwischen   Wörtern   ",
    "E-Mail: info@example.de, Tel. +49 30 1234567",
]
ref = []
for s in sents:
    ids = tok(s)["input_ids"]
    pieces = tok.convert_ids_to_tokens(ids)
    out = greedy(ids)
    ref.append({"src": s, "input_ids": ids, "pieces": pieces, "output_ids": out,
                "text": tok.decode(out, skip_special_tokens=True)})
    print(s, "->", ref[-1]["text"])
json.dump(ref, open(f"{d}/reference.json", "w"), ensure_ascii=False, indent=1)
