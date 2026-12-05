import struct
import unittest
from verify_native import inspect


def elf(machine=183, align=16384, offset=0, vaddr=0):
    b = bytearray(120)
    b[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<H", b, 18, machine)
    struct.pack_into("<Q", b, 32, 64)
    struct.pack_into("<HH", b, 54, 56, 1)
    struct.pack_into("<IIQQQQQQ", b, 64, 1, 5, offset, vaddr, 0, 0, 0, align)
    return bytes(b)


class VerifyNativeTest(unittest.TestCase):
    def test_arm64_and_x86(self):
        for abi, machine in [("arm64-v8a", 183), ("x86_64", 62)]:
            name = f"lib/{abi}/libc++_shared.so"
            self.assertEqual(inspect(name, elf(machine)), ([16384], [], False))
            self.assertTrue(inspect(name, elf(machine, 4096))[1])
            self.assertTrue(inspect(name, elf(machine, vaddr=4096))[1])
            self.assertTrue(inspect(name, elf(machine)[:70])[1])

    def test_dsp_is_not_a_blanket_exception(self):
        name = "lib/arm64-v8a/libQnnHtpV73Skel.so"
        dsp = bytearray(52)
        dsp[:6] = b"\x7fELF\x01\x01"
        struct.pack_into("<H", dsp, 18, 164)
        self.assertTrue(inspect(name, dsp)[1])
        self.assertEqual(inspect(name, dsp, True), ([], [], True))
        self.assertTrue(inspect("lib/arm64-v8a/libother.so", dsp, True)[1])
        self.assertTrue(inspect(name, elf(183, 4096), True)[1])
        self.assertTrue(inspect("lib/arm64-v8a/libx.so", elf(62), True)[1])


if __name__ == "__main__":
    unittest.main()
