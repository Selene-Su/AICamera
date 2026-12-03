import importlib.util
import json
from pathlib import Path
import sys
import unittest

TOOL_DIR = Path(__file__).resolve().parents[1] / 'tools/filter'
sys.path.insert(0, str(TOOL_DIR))
import generate_luts as generator


class FilterLutGoldenTest(unittest.TestCase):
    def test_checked_in_files_and_generator_match_approved_hashes(self):
        actual = generator.hashes(generator.generated_files())
        approved = json.loads((generator.GOLDEN / 'sha256.json').read_text())
        self.assertEqual(approved, actual)
        for path, data in generator.generated_files().items():
            self.assertEqual(path.read_bytes(), data, str(path))

    def test_identity_hald_layout_and_interpolation(self):
        data = (generator.ASSETS / 'luts/identity_n16.png').read_bytes()
        width, height, pixels = generator.read_png(data)
        self.assertEqual((16, 256), (width, height))
        self.assertEqual((255, 0, 0, 255), pixels[16 * 16 * 15])
        self.assertEqual((0, 255, 0, 255), pixels[16 * 15])
        self.assertEqual((0, 0, 255, 255), pixels[15])
        for x in range(256):
            color = (x, 255 - x, x * 11 % 256, 93)
            self.assertEqual(color, generator.sample(pixels, color))

    def test_png_crc_detects_corruption(self):
        data = bytearray((generator.ASSETS / 'luts/identity_n16.png').read_bytes())
        data[55] ^= 1
        with self.assertRaisesRegex(ValueError, 'CRC'):
            generator.read_png(data)

    def test_catalog_records_origin_domain_and_disabled_default(self):
        catalog = json.loads((generator.ASSETS / 'filter_catalog.json').read_text())
        self.assertFalse(catalog['enabledByDefault'])
        self.assertTrue(catalog['experimental'])
        self.assertEqual('sRGB-encoded', catalog['colorDomain'])
        self.assertEqual(list(generator.PARAMETERS), [preset['id'] for preset in catalog['presets']])
        for preset in catalog['presets']:
            self.assertEqual('project-generated', preset['license'])
            self.assertEqual(64, len(preset['sha256']))
            self.assertEqual(20, len(preset['matrix']))

    def test_multilinear_interpolation_combines_all_eight_corners(self):
        cube = [(255 * r * g * b, 0, 0, 255) for r in (0, 1) for g in (0, 1) for b in (0, 1)]
        self.assertEqual((32, 0, 0, 201), generator.sample(cube, (128, 128, 128, 201), size=2))


if __name__ == '__main__':
    unittest.main()
