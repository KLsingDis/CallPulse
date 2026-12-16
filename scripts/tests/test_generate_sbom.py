from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import generate_sbom  # noqa: E402


class SbomTests(unittest.TestCase):
    def test_collects_gradle_and_python_dependencies(self):
        root = Path(__file__).resolve().parents[2]
        sbom = generate_sbom.build_sbom(root)
        names = {component["name"] for component in sbom["components"]}
        self.assertEqual(sbom["bomFormat"], "CycloneDX")
        self.assertIn("androidx.core:core-ktx", names)
        self.assertIn("fastapi", names)
        self.assertTrue(
            all(component.get("version") for component in sbom["components"])
        )
        self.assertTrue(
            all(
                not str(component["version"]).startswith("{")
                for component in sbom["components"]
            )
        )


if __name__ == "__main__":
    unittest.main()
