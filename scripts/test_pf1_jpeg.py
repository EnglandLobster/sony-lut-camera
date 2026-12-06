#!/usr/bin/env python3
"""Synthetic camera JPEG, stream/metadata assertions, and shared API10 fixture."""
import argparse
import hashlib
import io
from pathlib import Path
import struct
import subprocess
import tempfile

from PIL import Image, JpegImagePlugin

ROOT = Path(__file__).resolve().parents[1]
SIZE = (4912, 3264)
SOURCE_RGB = (62, 112, 174)
GRADE_RGB = (204, 77, 26)
MAKER = b"Sony fixture\x00"
DATE = b"2026:12:06 12:00:00\x00"


def jpeg(size):
    out = io.BytesIO()
    Image.new("RGB", size, SOURCE_RGB).save(out, "JPEG", quality=97, subsampling=1)
    return out.getvalue()


def segment(code, data):
    return bytes((255, code)) + struct.pack(">H", len(data) + 2) + data


def fixture(folder):
    folder.mkdir(parents=True, exist_ok=True)
    thumb = jpeg((160, 120))
    # TIFF IFD0 contains orientation, DateTime and an Exif IFD pointer.
    # Exif IFD contains dimensions and MakerNote. IFD1's thumbnail is last.
    ifd0, exif, ifd1 = 8, 50, 92
    date_at, maker_at, thumb_at = 122, 142, 155

    def ifd(entries, next_at):
        return struct.pack("<H", len(entries)) + b"".join(
            struct.pack("<HHII", *entry) for entry in entries
        ) + struct.pack("<I", next_at)

    metadata = (
        b"Exif\0\0II" + struct.pack("<HI", 42, ifd0)
        + ifd([(0x112, 3, 1, 6), (0x132, 2, len(DATE), date_at), (0x8769, 4, 1, exif)], ifd1)
        + ifd([(0x927C, 7, len(MAKER), maker_at), (0xA002, 4, 1, SIZE[0]), (0xA003, 4, 1, SIZE[1])], 0)
        + ifd([(0x201, 4, 1, thumb_at), (0x202, 4, 1, len(thumb))], 0)
        + DATE + MAKER + thumb
    )
    assert metadata[6 + thumb_at:] == thumb
    source = jpeg(SIZE)
    (folder / "SOURCE.JPG").write_bytes(
        source[:2] + segment(0xE1, metadata) + segment(0xE2, b"ICC_PROFILE\0\x01\x01test")
        + segment(0xE2, b"MPF\0offsets into the camera file") + segment(0xE3, b"Sony APP3 fixture")
        + segment(0xFE, b"camera comment") + source[2:] + b"\0" * 128
    )
    lut = "LUT_3D_SIZE 2\n" + "0.8 0.3 0.1\n" * 8
    (folder / "GRADE.CUB").write_text(lut, encoding="ascii")
    return hashlib.sha256(lut.encode("ascii")).hexdigest()


def close_color(actual, expected):
    assert max(abs(a - b) for a, b in zip(actual, expected)) <= 5, (actual, expected)


def verify(folder):
    for strength in (0, 50, 100):
        path = folder / f"grade{strength}.jpg"
        expected = tuple((a * (100 - strength) + b * strength + 50) // 100 for a, b in zip(SOURCE_RGB, GRADE_RGB))
        with Image.open(path) as image:
            assert image.size == SIZE and JpegImagePlugin.get_sampling(image) == 1
            assert image.getexif()[0x112] == 6 and image.getexif()[0x132] == DATE[:-1].decode()
            assert image.getexif().get_ifd(0x8769)[0x927C] == MAKER
            assert image.getexif().get_ifd(0x8769)[0xA002] == SIZE[0]
            assert "jfif" not in image.info and "mp" not in image.info
            assert ("APP3", b"Sony APP3 fixture") in image.applist
            assert image.info["icc_profile"] == b"test" and image.info["comment"] == b"camera comment"
            close_color(image.getpixel((2456, 1632)), expected)
            exif = image.info["exif"][6:]
            ifd1 = struct.unpack_from("<I", exif, 46)[0]
            assert ifd1 == 92
            offset, length = (struct.unpack_from("<I", exif, ifd1 + i)[0] for i in (10, 22))
            assert offset + length == len(exif)
            with Image.open(io.BytesIO(exif[offset:offset + length])) as thumbnail:
                assert thumbnail.size == (160, 120)
                close_color(thumbnail.getpixel((80, 60)), expected)
        with path.open("rb") as file:
            file.seek(-2, 2)
            assert file.read() == b"\xff\xd9"
    assert not (folder / "bad.jpg").exists()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--fixture", type=Path, help="write the camera JPEG and cube for the API10 JNI suite")
    args = parser.parse_args()
    if args.fixture:
        print(fixture(args.fixture))
        return
    for name in ("file-tests", "file-tests-sanitize"):
        with tempfile.TemporaryDirectory(prefix="pf1-jpeg-") as temp:
            folder = Path(temp)
            digest = fixture(folder)
            subprocess.run(
                [ROOT / "out" / name, folder / "SOURCE.JPG", folder / "GRADE.CUB",
                 folder / "grade.lbc", digest, folder], check=True,
            )
            verify(folder)
    print("PASS_PF1_STREAM full-resolution row budget, 0/50/100 strength, compiled LUT, EXIF/thumbnail and APP markers")


if __name__ == "__main__":
    main()
