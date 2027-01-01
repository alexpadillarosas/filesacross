"""Writes one invented file for the check of files, for infra/tests/check-release.sh:
  python3 -I invented-files.py <kind> <path>
  bomb      a ZIP of some megabytes whose one file becomes 3 GB
  levels    100 ZIPs, each in the next one
  names     a ZIP with 5,001 files
  pages     a PDF with 5,000 pages of text, and somebody's name and date of birth on the last one
  objects   a PDF with 200,000 objects
  packed    a PDF with 50,000 objects, and all but the texts in streams of objects
  pictures  a PDF of 1 GB, with a large picture on each page
  protected a PDF of 3 MB that opens without a password, but doesn't allow everything
All but the first three are as real programs write them, and have to pass.
"""

import hashlib
import io
import os
import sys
import zipfile
import zlib
from pathlib import Path

XML = b'<?xml version="1.0"?><record>'


def zipped(names):
    file = io.BytesIO()
    with zipfile.ZipFile(file, "w", zipfile.ZIP_DEFLATED) as to:
        for name, content in names:
            to.writestr(name, content)
    return file.getvalue()


def bomb(to):
    """The same packed megabyte again and again, so that it is written at once."""
    blank = b" " * (1 << 20)
    packer = zlib.compressobj(9, zlib.DEFLATED, -15)
    first = packer.compress(XML) + packer.flush(zlib.Z_FULL_FLUSH)
    again = packer.compress(blank) + packer.flush(zlib.Z_FULL_FLUSH)
    times = 3 * 1024
    sum_ = zlib.crc32(XML)
    for _ in range(times):
        sum_ = zlib.crc32(blank, sum_)
    last = zlib.compressobj(9, zlib.DEFLATED, -15)
    end = last.compress(b"</record>") + last.flush()
    sum_ = zlib.crc32(b"</record>", sum_)
    size = len(XML) + times * len(blank) + len(b"</record>")
    packed = len(first) + times * len(again) + len(end)
    name = b"record.xml"
    sizes = b"".join(one.to_bytes(4, "little") for one in (sum_, packed, size))
    about = b"\x14\0\0\0\x08\0\0\0\x21\x5b" + sizes + len(name).to_bytes(2, "little") + b"\0\0"
    head = b"PK\x03\x04" + about + name
    to.write(head + first)
    for _ in range(times):
        to.write(again)
    to.write(end)
    index = b"PK\x01\x02\x14\0" + about + bytes(14) + name
    to.write(index + b"PK\x05\x06\0\0\0\0\x01\0\x01\0" + len(index).to_bytes(4, "little"))
    to.write((len(head) + packed).to_bytes(4, "little") + b"\0\0")


def levels(to):
    content, name = XML + b"</record>", "record.xml"
    for _ in range(100):
        content, name = zipped([(name, content)]), "records.zip"
    to.write(content)


def names(to):
    to.write(zipped((f"{number}.xml", XML + b"</record>") for number in range(5001)))


class Pdf:
    """Written from the first byte to the last. With "packed", all that isn't a stream lies in streams of
    100 objects, and the list of the objects is a stream too."""

    def __init__(self, to, packed=False):
        self.to, self.is_packed = to, packed
        self.at, self.count, self.places, self.waiting = 0, 2, {}, []
        self.write(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")

    def write(self, some):
        self.to.write(some)
        self.at += len(some)

    def number(self):
        self.count += 1
        return self.count

    def add(self, content, number=None):
        number = number or self.number()
        if self.is_packed:
            self.waiting.append((number, content))
            if len(self.waiting) == 100:
                self.pack()
        else:
            self.places[number] = (1, self.at, 0)
            self.write(b"%d 0 obj\n%s\nendobj\n" % (number, content))
        return number

    def stream(self, about, content, number=None):
        number = number or self.number()
        self.places[number] = (1, self.at, 0)
        self.write(b"%d 0 obj\n<< %s /Length %d >>\nstream\n" % (number, about, len(content)))
        self.write(content)
        self.write(b"\nendstream\nendobj\n")
        return number

    def pack(self):
        holder, heads, contents = self.number(), b"", b""
        for index, (number, content) in enumerate(self.waiting):
            self.places[number] = (2, holder, index)
            heads += b"%d %d " % (number, len(contents))
            contents += content + b"\n"
        about = b"/Type /ObjStm /N %d /First %d /Filter /FlateDecode" % (len(self.waiting), len(heads))
        self.waiting = []
        self.stream(about, zlib.compress(heads + contents), holder)

    def end(self, pages, more=b""):
        self.add(b"<< /Type /Catalog /Pages 2 0 R >>", 1)
        kids = b" ".join(b"%d 0 R" % page for page in pages)
        self.add(b"<< /Type /Pages /Count %d /Kids [%s] >>" % (len(pages), kids), 2)
        if self.waiting:
            self.pack()
        if self.is_packed:
            number = self.number()
            self.places[number] = (1, self.at, 0)
            table = b"\0" * 7 + b"".join(
                bytes([kind]) + where.to_bytes(4, "big") + index.to_bytes(2, "big")
                for _, (kind, where, index) in sorted(self.places.items()))
            start = self.at
            self.stream(b"/Type /XRef /Size %d /W [1 4 2] /Root 1 0 R /Filter /FlateDecode" % (number + 1),
                        zlib.compress(table), number)
        else:
            start = self.at
            self.write(b"xref\n0 %d\n0000000000 65535 f \n" % (self.count + 1))
            for _, (_, where, _) in sorted(self.places.items()):
                self.write(b"%010d 00000 n \n" % where)
            self.write(b"trailer\n<< /Size %d /Root 1 0 R %s >>\n" % (self.count + 1, more))
        self.write(b"startxref\n%d\n%%%%EOF\n" % start)


FONT = b"/Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
TEXT = b"BT /F 10 Tf 12 TL 50 800 Td\n" + b"".join(
    b"(Seen on 14/08/2025. Invented line %d of a letter.) '\n" % line for line in range(60)) + b"ET"


def page(pdf, resources, content):
    text = pdf.stream(b"/Filter /FlateDecode", zlib.compress(content))
    return pdf.add(b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents %d 0 R "
                   b"/Resources << %s >> >>" % (text, resources))


def pages(to):
    pdf = Pdf(to)
    last = TEXT.replace(b"ET", b"(Patient: Zebedee Quillfeather, born 9 March 1984) '\nET")
    pdf.end([page(pdf, FONT, one) for one in [TEXT] * 4999 + [last]])


def objects(to, count=200_000, packed=False):
    """As a long form or a tagged document has them: small ones that name each other."""
    pdf = Pdf(to, packed)
    all_pages = [page(pdf, FONT, TEXT) for _ in range(500)]
    for number in range(count - 1000):
        pdf.add(b"<< /Type /StructElem /S /Span /K %d /Pg %d 0 R /P %d 0 R /Lang (en-AU) /Alt (Invented %d) >>"
                % (number, all_pages[number % 500], all_pages[0], number))
    pdf.end(all_pages)


def pictures(to):
    pdf, all_pages = Pdf(to), []
    for _ in range(200):
        picture = pdf.stream(
            b"/Type /XObject /Subtype /Image /Width 2480 /Height 3508 /BitsPerComponent 8 "
            b"/ColorSpace /DeviceRGB /Filter /DCTDecode", os.urandom(5_300_000))
        all_pages.append(page(pdf, b"/XObject << /P %d 0 R >>" % picture, b"/P Do"))
    pdf.end(all_pages)


def rc4(key, content):
    state, other = list(range(256)), 0
    for at in range(256):
        other = (other + state[at] + key[at % len(key)]) % 256
        state[at], state[other] = state[other], state[at]
    done, at, other = bytearray(content), 0, 0
    for place, one in enumerate(content):
        at = (at + 1) % 256
        other = (other + state[at]) % 256
        state[at], state[other] = state[other], state[at]
        done[place] = one ^ state[(state[at] + state[other]) % 256]
    return bytes(done)


def protected(to):
    """In the oldest way of the standard, which needs no library here."""
    blank = bytes.fromhex("28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A")
    name, rights = b"invented invented", b"\xc0\xff\xff\xff"
    owner = rc4(hashlib.md5(blank).digest()[:5], blank)
    key = hashlib.md5(blank + owner + rights + name).digest()[:5]
    pdf = Pdf(to)
    of_page = hashlib.md5(key + (3).to_bytes(3, "little") + b"\0\0").digest()[:10]
    text = pdf.stream(b"", rc4(of_page, b"%" + b"-" * 3_000_000 + b"\n"))
    assert text == 3
    only = pdf.add(b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 3 0 R >>")
    pdf.end([only], b"/ID [<%s> <%s>] /Encrypt << /Filter /Standard /V 1 /R 2 /P -64 /O <%s> /U <%s> >>" % tuple(
        one.hex().encode() for one in (name, name, owner, rc4(key, blank))))


KINDS = {one.__name__: one for one in (bomb, levels, names, pages, objects, pictures, protected)}
KINDS["packed"] = lambda to: objects(to, 50_000, packed=True)
with Path(sys.argv[2]).open("wb") as file:
    KINDS[sys.argv[1]](file)
