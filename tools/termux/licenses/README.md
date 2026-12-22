# Runtime license inventory

[CPython 3.14.10](<CPython-3.14.10.txt>) is the unmodified license text from `share/doc/python/LICENSE` in the experimental `python_3.14.10-2_aarch64.deb`. Its SHA-256 is `b0e25a78cffb43f4d92de8b61ccfa1f1f98ecbc22330b54b5251e7b6ba010231`. The copy at `lib/python3.14/LICENSE.txt` in the same package has the same digest.

Preserve each wheel's complete `.dist-info` directory when packaging the experimental runtime.

| Python package | Notice files relative to `.dist-info` |
| --- | --- |
| pypdf 7.1.0 | `licenses/LICENSE` |
| openpyxl 3.1.5 | `LICENCE.rst` |
| et_xmlfile 2.0.0 | `AUTHORS.txt`, `LICENCE.python`, `LICENCE.rst` |
| defusedxml 0.7.1 | `LICENSE` |

The experimental ARM64 dependency packages include the following notices under `share/doc/`. These copies preserve the package bytes.

| Package file | Copy | SHA-256 |
| --- | --- | --- |
| `libandroid-support/LICENSE.txt` | [AOSP and third-party notices](libandroid-support-29-1-LICENSE.txt) | `76fc4416b6b20b4223bee8cc5b1ab41e1066a55ee23454f857c74bfbd9c3c2d5` |
| `libandroid-support/LICENSE.txt.1` | [Termux libandroid-support notices](libandroid-support-29-1-LICENSE.txt.1) | `80786a6b45d7dc1a4e604c85f779af6b1069bf900eda37684045463d81627314` |
| `libexpat/copyright` | [Expat notice](libexpat-2.11.0.txt) | `31b15de82aa19a845156169a17a5488bf597e561b2c318d159ed583139b25e87` |
| `zlib/copyright` | [zlib notice](zlib-1.4.txt) | `e32ff4e00d9d94930537635291da39e7e612703334bf6fde8c7f1686fe8a45a2` |

The OpenSSL and SQLite packages link their `share/doc/*/copyright` files to `share/LICENSES/`. The copies below come from `packages/termux-licenses/LICENSES/` at Termux recipe commit [`ee0f661`](https://github.com/termux/termux-packages/tree/ee0f661dc396036e091e0c2b46d6bf7f0923c8e1/packages/termux-licenses/LICENSES), which also pins the inspected OpenSSL and SQLite versions.

| Package notice target | Copy | SHA-256 |
| --- | --- | --- |
| `Apache-2.0.txt` | [OpenSSL license text](openssl-3.6.5-Apache-2.0.txt) | `cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30` |
| `Public Domain.txt` | [SQLite public domain text](libsqlite-3.54.1-2-Public-Domain.txt) | `a2010f343487d3f7618affe54f789f5487602331c0a8d03f49e9a7c547cf0499` |

Release packaging still needs to verify the notice set against all pinned sources and include it in the delivered payload.
