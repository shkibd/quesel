# CLD3 language identification

Quesel ports Google's [CLD3](https://github.com/google/cld3) inference to pure Kotlin in
`core/src/main/kotlin/org/quesel/core/langid/` and ships its trained weights as one asset:
`app/src/main/assets/langid/cld3.bin` (Apache-2.0; see `NOTICE.md`).

## Pinned upstream

Upstream commit: `b48dc46512566f5a2d41118c8c1116c4f96dc661` (2022-03-30, the archived
repository's last commit). The parameter and language files are byte-identical to the
`3.0.13` tag, which is the version of the PyPI binding used for the reference fixture.

SHA-256 of the four files the converter reads:

```
00b2ea875cfee3a0756076945d430fe65b10886f04d333f8ed7652652dcb4ae2  src/lang_id_nn_params.cc
a6a98dd55f1c93e1de914bb54a435e67db5fc07e7160d8e476b45fa863dccb8b  src/lang_id_nn_params.h
e14baefc4817cc59310f097b30f9f83ec34c56ebe4fc8d04d89a1bbd10800b5c  src/task_context_params.cc
edd9441747d352efb9ff811c5b29b7bac0977a1f4ff3e81ceb17dc5cb8952f3f  src/task_context_params.h
```

SHA-256 of the inference files the port was written against:

```
b72ecaabf424f336d387ebdd938b0f124b520895cc2604b7022d5f0fdfd57d70  src/nnet_language_identifier.cc
da7ccf337eeb803b782a951eb4fc73d739841dcd2feb80bd1d61dc89a1572fab  src/nnet_language_identifier.h
a66ca0eae4800b015c67ff8b4d8119946b96d05b2905c9b03e776ca4bd32bc2d  src/feature_extractor.cc
6f9aaef9279e4ef474f9b36a7c097841f6a4074990b81b53395ee0fb4ccfe0c3  src/feature_extractor.h
2f68bd48838d9dfdf8aa5698a38e4ce85475d3a710e340b0c13e72a63638f8ee  src/embedding_feature_extractor.cc
8eb2fdbcdd2623cb6df058316dab76ecf861f7aa96128baa0833f34c53e96544  src/embedding_feature_extractor.h
a182c55694a57b4ca232f89198bba3e458ba28a49d3d6464c5e1f628b568a074  src/embedding_network.cc
011dcff2b05dc667890136d8e0fa84510187ded7f9120de571e09f406c4dbe3b  src/embedding_network.h
e1a96af2de9eec9c8b70a9d851ab04881aa01a96197332deb2f1132f0a44f45e  src/embedding_network_params.h
025348481a6de73a4bc0ec3a6221a4b3b436f48ca791ff0e052b198480a5bdde  src/language_identifier_features.cc
6430df7fc42c85f0b5237ab0f5f2ba297ca442eb8974245fa28736e05327ca6e  src/language_identifier_features.h
c6af79c54c873679f171f29abb7a0f3202a507db413c2c74e43e4f5ff2f3bb8e  src/relevant_script_feature.cc
d309f8ca1efc282fabd69bed15c895cd259ce955f28fe525e6435546490cc470  src/relevant_script_feature.h
0b7ef3436f8e41d30c666fa0aaa8ed067ca9ecd2c6699de1bc012e7e70bf4d69  src/sentence_features.cc
6258d757b3d24bd61b150b14cadd2ef90d0b8256cca25b4ad9186a7813bf0998  src/sentence_features.h
794abaf0f9851e283c20e5bbc50fb50009c3d9ef0190f3bae052d99d08ec95cc  src/feature_types.cc
716bdd404bf5365856ae9a5abc98519d05e081563c237585f2caf7b494451492  src/feature_types.h
ed1cb6545808501dedc5a0712c2f66fd848107d5ecc5e803fef6a2cbf92393be  src/script_detector.h
63d9525f7bef762a5e424c96b572d45541d42d70b4910fcc1441a8045c8628dd  src/utils.cc
93aa72f4f426b605c50b57cbba3d75e8089d98ab468921ff016c45d9fd081e8a  src/utils.h
b065897c9d19fce0b877988bf6c15351db3f5150f0316f54052b718a24e0ef2e  src/float16.h
358d7d6b95a6c79f76b9533611746f3d308fcd802b61e767f62667e828e8d676  src/simple_adder.h
cca02cdbaede168b536a7ee57aef7b3263eb24384b92e020eb48cf0e8f075404  src/script_span/getonescriptspan.cc
9eac5c26a37e2c799d11b2178b226af058eb4341471f152a4dec1b6dff75380c  src/script_span/getonescriptspan.h
fe938520a7ab12dc31a852fec1a2275eed11d13d0a0c374df8ae9cd4d03c1ee4  src/script_span/text_processing.cc
73cd17cf78e8c1e68e8c8965cff238818ac8424d1423f31bf5022d00edb44cbb  src/script_span/text_processing.h
d39aa06ef33bcd9bfff2774a720c7a244f192849cedd2a1fd030c46bab1f668a  src/script_span/generated_ulscript.h
90cd6eff82d6b38f5722db6c5e2df1e568aae508e8da050bc1bce7e9db1bfffe  src/script_span/utf8statetable.cc
5d1137a8b6c6a02a30220885356ba2c49dec01d66905888c21c965ec65be0f81  src/script_span/utf8statetable.h
e6e521ff94d42a9406ef9d201529c109e4245044aea6e0c084ca53b7e112b551  src/script_span/utf8acceptinterchange.h
2e82abe0c115ba36d96b7c459dd33dcad4f55ad56bc1e80570341ed13280e8cc  src/script_span/utf8prop_lettermarkscriptnum.h
89e774e683be2687e0acdd42cc8901222d9d52ee45d8b0fb0b4028fe9895f5c8  src/script_span/utf8repl_lettermarklower.h
1cefb5acf1f731a9e5f4ec2be3e57cec9621a7924a5f3484bea1064fc64be39b  src/script_span/utf8scannot_lettermarkspecial.h
```

The Kotlin port was written against `nnet_language_identifier.cc`,
`embedding_network.cc`, `language_identifier_features.cc`,
`relevant_script_feature.cc`, `script_detector.h`, `script_span/getonescriptspan.cc`,
`script_span/text_processing.cc`, `utils.cc` and `float16.h` at the same commit. The
cleaning and script detection use the JVM's Unicode data instead of CLD2's generated
Unicode 6.2 state tables; the reference test measures that difference.

## Reproduce the asset

```sh
git clone https://github.com/google/cld3 /tmp/cld3
git -C /tmp/cld3 checkout b48dc46512566f5a2d41118c8c1116c4f96dc661
timeout 120 python3 tools/cld3/convert.py --upstream /tmp/cld3 \
    --out app/src/main/assets/langid/cld3.bin --hashes
```

Output: 360168 bytes, SHA-256
`0c586ac12c491282d958d95b301ac0125170290b2f1f2d45b5f23674718da7cf`.
The script is deterministic (same inputs, same bytes) and uses only the Python standard
library.

## Asset format

All integers little-endian; strings are UTF-8.

| Field | Type |
|---|---|
| magic | 4 bytes `CLD3` |
| version | u32 = 1 |
| language count | u32 = 109 |
| languages | each: u16 length, bytes (softmax row order) |
| embedding matrices | u32 = 6 |
| per matrix | u32 rows, u32 cols, u32 feature spaces, u32 dim, u32 domain size, u32 concat offset, u32 quantisation (1 = uint8), u32 scale count |
| weights | rows × cols uint8, then rows × u16 (upstream `float16`: high 16 bits of an IEEE-754 float) |
| hidden | u32 rows, u32 cols, rows × cols float32 |
| hidden bias | u32 size, float32 |
| softmax | u32 rows, u32 cols, rows × cols float32 |
| softmax bias | u32 size, float32 |

The six matrices are, in upstream order: bigrams (1000×16), quadgrams (5000×16),
relevant scripts (12×8), text script (103×8), trigrams (5000×16), unigrams (100×16).
Weights keep the upstream uint8 values and float16 scales; hidden and softmax weights are
the upstream `float` literals written as IEEE-754 float32. Nothing is re-quantised.

## Reference fixture

`core/src/test/resources/langid/cld3-reference.jsonl` was generated with the official
PyPI binding `gcld3 3.0.13` (Python 3.8.20) at `NNetLanguageIdentifier(0, 700)`. See
`tools/cld3/make_reference.py` for the texts and how to regenerate it.

## Known Unicode-version deviations

The JVM's Unicode data is newer than CLD2's frozen Unicode 6.2 state tables.  On the
independent verifier fixture (`core/src/test/resources/langid-verify/cld3-verify.jsonl`,
1225 texts) 1194 match the binding exactly and 31 differ only for code points assigned after
Unicode 6.2: Georgian Mtavruli U+1C90-U+1CBF, Cherokee U+13A0-U+13F5 and U+AB70-U+ABBF case
mapping, and newer letters/marks (U+1C80, U+AB30, U+08B6, U+A8FE, U+A9E0, U+1AB0).  The
owner accepts these; `Cld3VerifyTest` names the 31 ids and checks that each of their texts
contains a code point from those post-6.2 ranges, so the list cannot hide an older-character
regression.  The port deliberately does not use the old tables.

## Traditional Chinese

CLD3 has one Chinese class and answers `zh` for both scripts.  The old platform classifier
used the locale script; `ChineseScript.isTraditional` in `core/.../langid/` supplies the
missing signal: it counts about 180 frequent character pairs whose Traditional and Simplified
forms differ (shared characters are absent from both sets) and returns Traditional only when
those characters outnumber the Simplified ones; a tie stays Simplified.  `LangId` calls it
only after CLD3 answered `zh`, then maps the result to `zh-Hant` or `zh` for the catalogue.
