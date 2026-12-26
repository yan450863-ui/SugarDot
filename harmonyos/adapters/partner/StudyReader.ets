import { image } from '@kit.ImageKit';
// The integration build has no OCR engine, even for the normal edition's optional image entry points.
class StudyReader {
  readonly webOCR: boolean = false;
  available(): boolean { return false; }
  screen(_image: image.PixelMap): Promise<string> { return Promise.reject(new Error('仅支持点球直读')); }
  read(_bytes: ArrayBuffer): Promise<string> { return Promise.reject(new Error('仅支持点球直读')); }
}
export const studyReader = new StudyReader();
