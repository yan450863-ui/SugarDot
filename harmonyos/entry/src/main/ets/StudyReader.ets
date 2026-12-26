import { textRecognition } from '@kit.CoreVisionKit';
import { image } from '@kit.ImageKit';

class TextBox {
  x: number = 0;
  y: number = 0;
  height: number = 0;
  text: string = '';
}
// Preserve the physical row order across OCR blocks. Split columns even if OCR gave us
// every left-hand option before all right-hand options; join detached letter bubbles to text.
function optionMarker(text: string): boolean {
  return /^(?:[A-HＡ-Ｈ](?:[.,，、．:：)）\s0-9+\-−\u4e00-\u9fff]|$)|[a-h][.、．:：)）]|[Ⓐ-Ⓗⓐ-ⓗ]|[（(【\[]\s*[A-Ha-h]\s*[）)】\]])/.test(text);
}
function screenLines(result: textRecognition.TextRecognitionResult): string {
  if (!result.blocks || !result.blocks.length) return result.value;
  const boxes: TextBox[] = [];
  for (const block of result.blocks) {
    let option: TextBox | undefined;
    let bottom = 0;
    for (const line of block.lines) {
      const pts = line.cornerPoints;
      if (!pts || pts.length !== 4) return result.value;
      const box = new TextBox();
      box.x = Math.min(pts[0].x, pts[3].x);
      const top = Math.min(pts[0].y, pts[1].y);
      box.height = Math.max(pts[2].y, pts[3].y) - top;
      box.y = top + box.height / 2;
      box.text = line.value.trim();
      if (!box.text) continue;
      const marker = optionMarker(box.text);
      // Only allow a wrapped option inside its original OCR block and text column.
      // A heading, footer, neighbouring column or a large vertical gap starts a fresh row.
      if (
        option &&
        !marker &&
        box.x - option.x > box.height * 0.35 &&
        box.x - option.x < box.height * 3 &&
        box.y - bottom > box.height * 0.55 &&
        box.y - bottom < box.height * 1.65 &&
        !/^(?:上一题|下一题|提交|答题|查看|解析|正确答案|收藏|反馈|[0-9]+[.、]|第\d+题)/.test(
          box.text
        )
      ) {
        const gap = /[a-zA-Z0-9]$/.test(option.text) && /^[a-zA-Z0-9]/.test(box.text) ? ' ' : '';
        option.text += gap + box.text;
      } else {
        boxes.push(box);
        option = marker ? box : undefined;
      }
      bottom = box.y;
    }
  }
  if (!boxes.length) return result.value;
  boxes.sort((a: TextBox, b: TextBox) => a.y - b.y);
  const lines: string[] = [];
  let valueX = -1;
  let lastY = 0;
  let lastHeight = 0;
  for (let i = 0; i < boxes.length; ) {
    const first = boxes[i++];
    const row: TextBox[] = [first];
    while (
      i < boxes.length &&
      boxes[i].y - first.y < 0.45 * Math.min(first.height, boxes[i].height)
    ) {
      row.push(boxes[i++]);
    }
    row.sort((a: TextBox, b: TextBox) => a.x - b.x);
    let text = '';
    for (const box of row) {
      if (text && optionMarker(box.text)) {
        lines.push(text);
        text = '';
      }
      text += (text ? ' ' : '') + box.text;
    }
    // A detached letter and its text can be in separate OCR blocks. Use the observed
    // value column (not a guessed indent) to recover tightly wrapped continuations.
    const delta = first.y - lastY;
    if (valueX >= 0 && row.length === 1 && Math.abs(first.x - valueX) < first.height * 0.45 &&
      first.height > lastHeight * 0.75 && first.height < lastHeight * 1.25 &&
      delta > lastHeight * 0.8 && delta < lastHeight * 1.65 && !optionMarker(text) &&
      !/^(?:上一题|下一题|提交|答题|查看|解析|正确答案|收藏|反馈|分享|返回|笔记|确认|[0-9]+[.、]|第\d+题)|[：:]/.test(text)) {
      const prev = lines[lines.length - 1];
      lines[lines.length - 1] += (/[a-zA-Z0-9]$/.test(prev) && /^[a-zA-Z0-9]/.test(text) ? ' ' : '') + text;
    } else {
      lines.push(text);
      valueX = row.length === 2 && /^[A-HＡ-ＨⒶ-Ⓗ][.、．:：)）]?$/.test(row[0].text) &&
        !optionMarker(row[1].text) ? row[1].x : -1;
    }
    lastY = first.y;
    lastHeight = first.height;
  }
  return lines.join('\n');
}
class StudyReader {
  readonly webOCR: boolean = false;
  private active: boolean = false;
  available(): boolean {
    return canIUse('SystemCapability.AI.OCR.TextRecognition');
  }
  private async recognize(pixels: image.PixelMap, layout: boolean): Promise<string> {
    if (!(await textRecognition.init())) throw new Error('init');
    try {
      const input: textRecognition.VisionInfo = { pixelMap: pixels };
      const config: textRecognition.TextRecognitionConfiguration = {
        isDirectionDetectionSupported: !layout,
      };
      const result = await textRecognition.recognizeText(input, config);
      const value = (layout ? screenLines(result) : result.value).trim();
      if (!value) throw new Error('empty');
      if (value.length > 12000) throw new Error('tooLong');
      return value;
    } finally {
      await textRecognition.release();
    }
  }
  // Prefer the original, uncompressed RGBA frame. Other formats use the bounded decoder.
  async screen(pixels: image.PixelMap): Promise<string> {
    if (this.active || !this.available()) throw new Error('ocr');
    this.active = true;
    try {
      const info = await pixels.getImageInfo();
      if (
        info.pixelFormat === image.PixelMapFormat.RGBA_8888 &&
        info.size.width * info.size.height <= 10000000
      )
        return await this.recognize(pixels, true);
      const packer = image.createImagePacker();
      let encoded: ArrayBuffer;
      try {
        const options: image.PackingOption = { format: 'image/jpeg', quality: 94 };
        encoded = await packer.packToData(pixels, options);
      } finally {
        await packer.release();
      }
      return await this.decode(encoded, true);
    } finally {
      this.active = false;
    }
  }
  async read(buffer: ArrayBuffer): Promise<string> {
    if (this.active || !this.available()) throw new Error('ocr');
    this.active = true;
    try {
      return await this.decode(buffer, false);
    } finally {
      this.active = false;
    }
  }
  private async decode(buffer: ArrayBuffer, layout: boolean): Promise<string> {
    const source = image.createImageSource(buffer);
    try {
      const info = await source.getImageInfo();
      const w = info.size.width;
      const h = info.size.height;
      if (w * h > 24000000 || w < 32 || h < 32) throw new Error('size');
      const factor = Math.min(1, 2400 / Math.max(w, h));
      const options: image.DecodingOptions = {
        desiredSize: { width: Math.round(w * factor), height: Math.round(h * factor) },
        desiredPixelFormat: image.PixelMapFormat.RGBA_8888,
      };
      const pixels = await source.createPixelMap(options);
      try {
        return await this.recognize(pixels, layout);
      } finally {
        await pixels.release();
      }
    } finally {
      await source.release();
    }
  }
}
export const studyReader = new StudyReader();
