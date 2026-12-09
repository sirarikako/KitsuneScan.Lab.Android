import struct
import unittest

from collect_r8_linkage import dex_classes


class DexLinkageTest(unittest.TestCase):
    def test_definitions_distinguished_from_reference_only_types(self):
        names = [b"Landroidx/tracing/Trace;", b"Ltest/Runner;"]
        data = bytearray(256)
        data[:8] = b"dex\n035\0"
        def put(offset, value):
            struct.pack_into("<I", data, offset, value)
        for offset, value in [(56, 2), (60, 112), (64, 2), (68, 120), (96, 1), (100, 128)]:
            put(offset, value)
        pos = 160
        for i, name in enumerate(names):
            put(112 + i * 4, pos)
            put(120 + i * 4, i)
            encoded = bytes([len(name)]) + name + b"\0"
            data[pos:pos + len(encoded)] = encoded
            pos += len(encoded)
        put(128, 1)
        definitions, references = dex_classes(data)
        self.assertEqual({"Ltest/Runner;"}, definitions)
        self.assertEqual({"Ltest/Runner;", "Landroidx/tracing/Trace;"}, references)
