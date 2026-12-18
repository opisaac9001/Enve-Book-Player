"""Regenerate Enve's local frequency tables from the wordfreq 3.1.1 wheel using msgpack."""
import gzip
import hashlib
import struct
import sys
import zipfile
from pathlib import Path

import msgpack

output = Path(__file__).resolve().parents[1] / 'enve/Resources'
wheel = Path(sys.argv[1])
if hashlib.sha256(wheel.read_bytes()).hexdigest() != '4b1c6ecffc6198be3396d5cf871c4423ca71c907c231348d352dd54d62b97473':
    raise ValueError('Expected PyPI wordfreq 3.1.1 universal wheel')

with zipfile.ZipFile(wheel) as archive:
    source = archive.read('wordfreq-3.1.1.dist-info/METADATA').decode()
    notice = """Enve word frequency tables
Adapted from wordfreq 3.1.1 by Robyn Speer and contributors.
https://pypi.org/project/wordfreq/3.1.1/
The English, Swedish, Finnish, German, Spanish and French large lists are
converted to hashed word keys and Zipf scores. These tables remain available
under CC BY-SA 4.0. No software from the package is bundled.

"""
    (output / 'ReadingFrequencyCredits.txt').write_text((notice + source[source.index('## License'):]).rstrip() + '\n')
    for language in ['en', 'sv', 'fi', 'es', 'fr', 'de']:
        packed = archive.read(f'wordfreq/data/large_{language}.msgpack.gz')
        header, *buckets = msgpack.unpackb(gzip.decompress(packed))
        assert header == {'format': 'cB', 'version': 1}
        scores = {}
        for i, words in enumerate(buckets):
            for word in words:
                key = 14695981039346656037
                for byte in word.encode():
                    key = ((key ^ byte) * 1099511628211) & 0xffffffffffffffff
                key &= ~1023
                if key in scores:
                    raise ValueError('Frequency key collision')
                scores[key] = 900 - i
        with (output / f'ReadingFrequency-{language}.bin').open('wb') as f:
            for key in sorted(scores):
                f.write(struct.pack('<Q', key | scores[key]))
        print(language, len(scores))
