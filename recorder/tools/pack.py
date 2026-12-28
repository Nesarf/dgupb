"""Repack an APK with a layout Android accepts.

Layout rules:
  * resources.arsc is the first entry and starts at offset 0 (stored)
  * native libraries are stored uncompressed and page aligned, so
    extractNativeLibs=false can mmap them straight out of the APK
"""
import os
import struct
import sys
import zlib

PAGE = 4096


def dos_time():
    return (0, 0, 0, 0)


class Zip:
    def __init__(self, path):
        self.f = open(path, 'wb')
        self.central = []

    def add(self, name, data, store, align=0):
        nb = name.encode('utf-8')
        crc = zlib.crc32(data) & 0xFFFFFFFF
        method = 0 if store else 8
        body = data if store else zlib.compressobj(9, zlib.DEFLATED, -15).compress(data) + zlib.compressobj(9, zlib.DEFLATED, -15).flush() if False else (data if store else zlib.compress(data, 9))
        if not store:
            co = zlib.compressobj(9, zlib.DEFLATED, -15)
            body = co.compress(data) + co.flush()

        offset = self.f.tell()
        extra = b''
        if align:
            header = 30 + len(nb)
            pad = (-(offset + header)) % align
            if pad and pad < 4:
                pad += align
            if pad:
                # private extra field: id 0xFFFF + size + filler
                extra = struct.pack('<HH', 0xFFFF, pad - 4) + b'\x00' * (pad - 4)

        hdr = struct.pack('<IHHHHHIIIHH',
                          0x04034b50, 20, 0, method, 0, 0,
                          crc, len(body), len(data), len(nb), len(extra))
        self.f.write(hdr)
        self.f.write(nb)
        self.f.write(extra)
        self.f.write(body)

        self.central.append((nb, method, crc, len(body), len(data), offset, len(extra)))

    def close(self, comment=b''):
        cd_start = self.f.tell()
        for nb, method, crc, csize, usize, offset, elen in self.central:
            self.f.write(struct.pack('<IHHHHHHIIIHHHHHII',
                                     0x02014b50, 20, 20, 0, method, 0, 0,
                                     crc, csize, usize, len(nb), elen, 0, 0, 0, 0,
                                     offset))
            self.f.write(nb)
            self.f.write(b'\x00' * elen)
        cd_size = self.f.tell() - cd_start
        self.f.write(struct.pack('<IHHHHIIH', 0x06054b50, 0, 0,
                                 len(self.central), len(self.central),
                                 cd_size, cd_start, len(comment)))
        self.f.write(comment)
        self.f.close()


def main(base, out, libdir):
    import zipfile
    src = zipfile.ZipFile(base)
    names = src.namelist()
    order = ['resources.arsc', 'AndroidManifest.xml'] + \
            [n for n in names if n not in ('resources.arsc', 'AndroidManifest.xml')]

    z = Zip(out)
    for name in order:
        data = src.read(name)
        z.add(name, data, store=(name == 'resources.arsc'))

    if os.path.isdir(libdir):
        for fn in sorted(os.listdir(libdir)):
            if not fn.endswith('.so'):
                continue
            with open(os.path.join(libdir, fn), 'rb') as fh:
                z.add('lib/arm64-v8a/' + fn, fh.read(), store=True, align=PAGE)
    z.close()
    print('packed', out, os.path.getsize(out), 'bytes')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], sys.argv[3])
