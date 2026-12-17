#!/usr/bin/env python3
"""No SDK, credentials, APK, signing key, emulator or game data required."""
from pathlib import Path
import re
import runpy
import struct
import unittest

TOOLS = Path(__file__).resolve().parent
ELF = runpy.run_path(str(TOOLS.parent / "audit-native-apk.py"))
OFFLINE = runpy.run_path(str(TOOLS / "check-offline-apk.py"))
APK = runpy.run_path(str(TOOLS / "check-standalone-apk.py"))
JNI = runpy.run_path(str(TOOLS / "check-unity-jni.py"))


class AcceptanceToolsTest(unittest.TestCase):
    def test_distinct_slots(self):
        slot = OFFLINE["validation_identity"]
        self.assertEqual(slot(None)[1], "kivotosrig-qa")
        self.assertEqual(slot("c17")[1], "kivotosrig-c17-qa")
        self.assertEqual(slot("repair1216"), ("io.github.kivotos.studio.repair1216.validation", "kivotosrig-repair1216"))
        self.assertEqual(slot("scopedr7"), ("io.github.kivotos.studio.scopedr7.validation", "kivotosrig-scopedr7"))
        with self.assertRaises(ValueError):
            slot("unknown")

    def test_fixture_exclusions_have_no_runtime_reader(self):
        self.assertIn("exCamera.json", APK["fixtures"](True))
        self.assertNotIn("jpEx.json", APK["fixtures"](True))

    def test_bridge_includes_direct_and_partial_class_calls(self):
        player = TOOLS.parents[1] / "unity-player/Assets/CutInPlayer.cs"
        bridge, expected, partials = JNI["bridge_calls"](player)
        self.assertEqual(bridge, "io.github.kivotos.studio.UnityBundleBridge")
        self.assertIn("CutInActorSticker.cs", partials)
        self.assertIn("CutInLiveReplacement.cs", partials)
        source = TOOLS.parent / "app/src/main/java/io/github/kivotos/studio/UnityBundleBridge.kt"
        exported = set(re.findall(r"@JvmStatic\s+fun\s+(\w+)", source.read_text(encoding="utf-8")))
        # These older entry points are retained for previous Unity players.
        legacy = {"sourceModelRootName", "replacementModelRootName", "sourceHaloRendererPaths",
                  "replacementHaloRendererPaths", "liveHaloEvidence", "originalActorStickerProof"}
        self.assertEqual(set(expected), exported - legacy)
        self.assertEqual(expected["readBundle"], "(Ljava/lang/String;)[B")
        self.assertEqual(expected["replacementPoseFromUnity"], "(FI[F)[F")
        self.assertEqual(expected["captureFailed"], "(ILjava/lang/String;)V")
        with self.assertRaises(ValueError):
            JNI["descriptor"]("x", ", unknown")

    def test_reject_invalid_loads(self):
        def fake(alignment=16384, addr=0, size=120):
            buf = bytearray(120)
            buf[:6] = b"\x7fELF\x02\x01"
            struct.pack_into("<Q", buf, 32, 64)
            struct.pack_into("<HH", buf, 54, 56, 1)
            struct.pack_into("<II6Q", buf, 64, 1, 5, 0, addr, 0, size, size, alignment)
            return buf

        self.assertEqual(ELF["loads"](fake()), 1)
        for data in (b"bad", fake(4096), fake(16384, 1), fake(size=121)):
            with self.assertRaises(ValueError):
                ELF["loads"](data)


if __name__ == "__main__":
    unittest.main()
