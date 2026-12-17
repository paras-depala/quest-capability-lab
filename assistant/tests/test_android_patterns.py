"""Quick Android regex compatibility check using the host's built-in ICU."""
import ctypes
from pathlib import Path
import re
import sys
import unittest


SOURCES = Path(__file__).resolve().parents[1] / "app/src/main/java/dev/quest/assistant"
# Only complete, literal raw strings. Concatenations and Kotlin interpolation
# require the runtime value and must be tested separately.
RAW = re.compile(r'\bRegex\("""((?:(?!""").)*)"""(?=\s*[,)\n])', re.S)


@unittest.skipUnless(sys.platform == "win32", "uses Windows system ICU")
class AndroidPatterns(unittest.TestCase):
    def test_fixed_raw_patterns_compile_on_icu(self):
        # Android Pattern uses ICU. The desktop JVM can accept invalid ICU
        # expressions, including a literal unescaped closing brace.
        try:
            lib = ctypes.WinDLL("icu.dll", winmode=0x800)  # LOAD_LIBRARY_SEARCH_SYSTEM32
        except OSError:
            self.skipTest("Windows system ICU unavailable")
        compile_pattern = lib.uregex_open
        compile_pattern.argtypes = [ctypes.c_wchar_p, ctypes.c_int32, ctypes.c_uint32,
                                     ctypes.c_void_p, ctypes.POINTER(ctypes.c_int32)]
        compile_pattern.restype = ctypes.c_void_p
        close = lib.uregex_close
        close.argtypes = [ctypes.c_void_p]
        close.restype = None
        count = 0
        for path in SOURCES.glob("*.kt"):
            source = path.read_text(encoding="utf-8")
            for match in RAW.finditer(source):
                pattern = match[1]
                if re.search(r"\$(?:[a-zA-Z_]|\{)", pattern):
                    continue
                count += 1
                with self.subTest(file=path.name, line=1 + source.count("\n", 0, match.start())):
                    error = ctypes.c_int32()
                    expression = compile_pattern(pattern, -1, 0, None, ctypes.byref(error))
                    if expression:
                        close(expression)
                    self.assertLessEqual(error.value, 0, "ICU rejected a Kotlin regular expression")
                    self.assertIsNotNone(expression)
        self.assertGreater(count, 0)
