import base64
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

SCRIPT = Path(__file__).resolve().parents[2] / "main/python/tools/image_ocr.py"
TESSERACT = os.getenv("OCR_TEST_TESSERACT") or shutil.which("tesseract")
TESSDATA = os.getenv("OCR_TEST_TESSDATA")

# Synthetic 400×152 monochrome PNG, rendered with Hiragino Sans GB 42px.
# Only raster pixels are embedded; no font binary or private content.
SCHEDULE_IMAGE = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAZAAAACYAQAAAADi4IK4AAADHElEQVR42u2YTWrbQBiG308SthYFa5GF"
    "u0l8gEK7TKHBXvQAPUKOkJYuUihYIZsuc4FCaHuMLhzahZc5gl0b4qUdCpWCrLcLydbfjD2CllKQVs"
    "PIj7/5/kbvjBB1HwsN0iAN8g8RGiKLbBgP9iLsAYhyE2qEIuLkJ+fZMBrttSLlH0zUSJ+svFmLiA"
    "WESzP3x9nw/lyDhNogT16YWXkt4tnxcBYD3w9rp/JDxwjJZZye6yuR0C3ENu7fMQ3UQ8+5NlpYlvF"
    "gYC2VSDsoVF+UrWXly1sTK0E2/ASc7EWmMlhl3l8AZwMDK9ncQ1fEvVW9nrqS/6uD7cg5BVpeCXHK"
    "Jo7yBSqXl0AlyiTjp+TnIC3pI5K8Y5IYqh4LALxi813IY7H+zg7TJslc13ai4Yx65KTY+kPeMd6"
    "2pgz+1MKGyxqIAyDWvrU5Pq4TMR8AxusaSLJl+pFfNy+eU8NKmGzRVnWHJRlFsGebCtrUGFeckVE"
    "/mSjXWKS0cg8A0QBnmrwoqEkatsDcl5epQ8qIKXdkugBwH0qktGJv/okiU3GTtvcA4KNbrQ0rcXT"
    "aq+xMp2kTLHW+OGXXk71YuGyr8vKLDIrR/0aSTHIVlPMie9V4XPmcNgK+QRqkQRSa3xSJAKCHHn"
    "C19td+Dc1/BpzvtUIRkbyY+oq1b6z5ARwDh6a+jLeCuaNFQgA3Io6Q/Y1Ehjy3UBXWOzR/+kHwa6"
    "WSJOydvvTJqKD557jSp1Kt+T3T7N9uNX+8y0pe8/9MNf/0h2tqJd5qfqJnhhz5WAFA5xBE6Jgg"
    "3Wuk2tlRnFyVmr+12Gh+O9Zry+L39j3cVPAqz64p0iG+bGdOjBq5oPmf+anmJ2PDRt6kwwbEV2g"
    "rBdLyTRZW0PyS0/z197Gorua/kUdaJN5xNxIZpDI7IHa4qOnLor77ornt0CPrFgBgpEH8i2qfz48"
    "BgO/USKQ8qY0AIO5p81KNZVt3P6T3pZsc5d+o8xI6AGyWrzpW0g60Z3tbW7xP5rZvrPmBDifwRn"
    "pfnMJJZ1JpuBJyAHS7mqp/pSiLRsA3SIM0SIM0yH+L/AYqrGiXT1CO/gAAAABJRU5ErkJggg=="
)


class ImageOcrTest(unittest.TestCase):
    def convert(self, path, executable, tessdata):
        completed = subprocess.run(
            [sys.executable, str(SCRIPT), str(path), str(path.parent / "unused"), executable, tessdata],
            capture_output=True, timeout=15,
        )
        self.assertEqual(completed.returncode, 0, completed.stderr.decode())
        self.assertEqual(completed.stderr, b"")
        return json.loads(completed.stdout)

    @unittest.skipUnless(TESSERACT and TESSDATA, "Set OCR_TEST_TESSDATA to the pinned model directory")
    def test_reads_real_chinese_schedule_in_original_order(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "行程 photo.png"
            path.write_bytes(SCHEDULE_IMAGE)
            self.assertEqual(self.convert(path, TESSERACT, TESSDATA), {
                "ok": True, "text": "周一上午开会\n周二下午培训", "images": [],
            })

    @unittest.skipUnless(TESSERACT and TESSDATA, "Set OCR_TEST_TESSDATA to the pinned model directory")
    def test_rejects_damaged_image_without_leaking_native_diagnostics(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "private.png"
            path.write_bytes(b"not an image")
            self.assertEqual(self.convert(path, TESSERACT, TESSDATA), {
                "ok": False, "error": "Could not recognize the image",
            })

    @unittest.skipUnless(TESSERACT and TESSDATA, "Set OCR_TEST_TESSDATA to the pinned model directory")
    def test_rejects_missing_chinese_model_even_if_english_can_run(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "schedule.png"
            path.write_bytes(SCHEDULE_IMAGE)
            models = path.parent / "models"
            models.mkdir()
            (models / "eng.traineddata").symlink_to(Path(TESSDATA) / "eng.traineddata")
            self.assertEqual(self.convert(path, TESSERACT, str(models)), {
                "ok": False, "error": "OCR engine or model is unavailable",
            })

    @unittest.skipUnless(TESSDATA, "Set OCR_TEST_TESSDATA to the pinned model directory")
    def test_rejects_oversized_engine_output_without_truncating_preview(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "schedule.png"
            path.write_bytes(SCHEDULE_IMAGE)
            executable = path.parent / "overflow"
            executable.write_text(f"#!{sys.executable}\nimport sys\nsys.stdout.write('中' * 24_000)\n")
            executable.chmod(0o700)
            self.assertEqual(self.convert(path, str(executable), TESSDATA), {
                "ok": False, "error": "OCR preview exceeds the output limit",
            })

    @unittest.skipUnless(TESSERACT and TESSDATA, "Set OCR_TEST_TESSDATA to the pinned model directory")
    def test_rejects_oversized_input_before_recognition(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "large.png"
            path.write_bytes(SCHEDULE_IMAGE)
            with path.open("ab") as stream:
                stream.truncate(16 * 1024 * 1024 + 1)
            self.assertEqual(self.convert(path, TESSERACT, TESSDATA), {
                "ok": False, "error": "Image exceeds the input size limit",
            })


if __name__ == "__main__":
    unittest.main()
