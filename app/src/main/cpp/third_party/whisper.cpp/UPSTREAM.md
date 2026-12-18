Upstream: https://github.com/ggml-org/whisper.cpp
Pinned release: v1.9.6
Pinned commit: 96ec4d9823e9d0211944172da35f9f29134af990
Only CMake/build sources, ggml, public headers, and whisper core sources are vendored; no upstream example UI, sample audio, or model weights are included. See LICENSE for the upstream MIT license.

The offline base model is not bundled. Import accepts only `ggml-base.bin` with
SHA-256 `60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe`,
matching the `ggerganov/whisper.cpp` base model at Hugging Face revision
`fb5ed9369c26eaf08392504d8446da431e0fffb9`. It is copied into app-private
storage and rechecked before inference.
