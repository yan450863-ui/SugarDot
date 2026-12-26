"""Prepare offline OCR assets from the versions listed in THIRD_PARTY.txt."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import tarfile
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parent
GUEST = ROOT.parent / 'entry/src/main/resources/rawfile/guest'
PINS = json.loads((ROOT / 'sha256.json').read_text())
CORE = 'https://registry.npmjs.org/tesseract.js-core/-/tesseract.js-core-6.0.0.tgz'
DATA = ('https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/'
        '87416418657359cb625c412a48b6e1d6d41c29bd/chi_sim.traineddata')


def download(url):
    with urlopen(url, timeout=120) as response:
        return response.read()


def check(file, content):
    if hashlib.sha256(content).hexdigest() != PINS[file.name]:
        raise ValueError(f'Unexpected SHA-256: {file.name}')
    return content


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--traineddata', type=Path, help='Local copy of the pinned chi_sim.traineddata')
    args = parser.parse_args()
    GUEST.mkdir(parents=True, exist_ok=True)
    outputs = {}
    core = {ROOT / 'tesseract-core-lstm.js': 'package/tesseract-core-lstm.js',
            GUEST / 'reader.wasm': 'package/tesseract-core-lstm.wasm'}
    if not all(file.is_file() for file in core):
        with tarfile.open(fileobj=io.BytesIO(download(CORE)), mode='r:gz') as archive:
            for file, member in core.items():
                outputs[file] = check(file, archive.extractfile(member).read())
    data = GUEST / 'chi_sim.traineddata'
    if not data.is_file():
        outputs[data] = check(data, args.traineddata.read_bytes() if args.traineddata else download(DATA))
    for file in [*core, data]:
        if file not in outputs:
            check(file, file.read_bytes())
    for file, content in outputs.items():
        file.write_bytes(content)
    print('Offline OCR assets verified.')


if __name__ == '__main__':
    main()
