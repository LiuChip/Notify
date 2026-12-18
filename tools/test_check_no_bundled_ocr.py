import unittest

from check_no_bundled_ocr import is_ocr_member


class BundledOcrMemberTest(unittest.TestCase):
    def test_detects_former_script_as_compiled_python(self):
        for path in (
            'assets/tools/image_ocr.pyc',
            'assets/tools/__pycache__/image_ocr.cpython-313.opt-1.pyc',
        ):
            with self.subTest(path=path):
                self.assertTrue(is_ocr_member(path))

    def test_detects_known_payload_members(self):
        for path in (
            'assets/tools/image_ocr.py', 'assets/chi_sim.traineddata',
            'assets/tessdata/configs/custom', 'lib/arm64-v8a/libtesseract.so',
            'lib/arm64-v8a/liblept.so.5',
        ):
            with self.subTest(path=path):
                self.assertTrue(is_ocr_member(path))

    def test_allows_generic_tool_and_library_members(self):
        for path in (
            'assets/tools/image_tools.py', 'assets/tools/__pycache__/image_tools.cpython-313.pyc',
            'assets/tools/image_ocr_helper.pyc', 'lib/arm64-v8a/libpython3.so', 'assets/tessdata/',
        ):
            with self.subTest(path=path):
                self.assertFalse(is_ocr_member(path))
