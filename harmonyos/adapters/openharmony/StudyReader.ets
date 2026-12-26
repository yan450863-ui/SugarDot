import { image } from '@kit.ImageKit';
import { util } from '@kit.ArkTS';
// In this target the web worker cannot be relied on while the app is backgrounded.
// Retain one size-limited picture in memory until explicit foreground retrieval or expiry.
class StudyReader {
  readonly webOCR: boolean = true;
  available(): boolean {
    return true;
  }
  async screen(pixels: image.PixelMap): Promise<string> {
    const packer = image.createImagePacker();
    try {
      const options: image.PackingOption = { format: 'image/jpeg', quality: 94 };
      return await this.read(await packer.packToData(pixels, options));
    } finally {
      await packer.release();
    }
  }
  async read(buffer: ArrayBuffer): Promise<string> {
    if (!buffer.byteLength || buffer.byteLength > 4194304) throw new Error('image size');
    return new util.Base64Helper().encodeToStringSync(new Uint8Array(buffer));
  }
}
export const studyReader = new StudyReader();
