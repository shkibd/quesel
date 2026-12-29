# Engine patches

`marian-arm-shared-weights.patch` applies to `3rd_party/marian-dev` (MIT) of the pinned bergamot-translator
checkout; `scripts/patch-bergamot.py` applies it. Only the Arm build behaves differently:

1. One `ruy::Context` per graph instead of one per multiplication, which allocated and freed its working
   memory for every matrix product.
2. Packed copies of constant weights are kept. Each weight matrix was packed again for every product, which
   for one short label cost more than the product itself.
3. The operands are swapped (B'A' instead of AB), so a single row, which is every decoder step of a single
   label, uses ruy's matrix-times-vector kernel.
4. Weights are used in place from the buffer the model file was loaded into, and all worker threads share it.
5. The embedding stays in 8 bits: only the rows a sentence needs are turned into floats.
