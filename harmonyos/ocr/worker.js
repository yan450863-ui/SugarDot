// Runs in a one-shot Blob Worker. The engine and dictionary come from signed/local assets.
self.onmessage = async ({ data }) => {
  let engine, api, pointer;
  try {
    engine = await TesseractCore({
      wasmBinary: new Uint8Array(data.wasm),
      TesseractProgress: () => {},
      print: () => {},
      printErr: () => {},
    });
    engine.FS.writeFile('/chi_sim.traineddata', new Uint8Array(data.lang));
    api = new engine.TessBaseAPI();
    if (api.Init('/', 'chi_sim', 1) !== 0) throw Error('init');
    api.SetPageSegMode(6);
    pointer = engine._malloc(data.gray.byteLength);
    if (!pointer) throw Error('allocation');
    engine.HEAPU8.set(new Uint8Array(data.gray), pointer);
    api.SetImage(pointer, data.width, data.height, 1, data.width);
    api.SetSourceResolution(240);
    const value = api.GetUTF8Text().trim();
    if (!value || value.length > 12000) throw Error('empty');
    self.postMessage({ text: value });
  } catch (e) {
    self.postMessage({ error: e.message === 'empty' ? 'empty' : 'engine' });
  } finally {
    if (api) {
      api.End();
      engine.destroy(api);
    }
    if (pointer) engine._free(pointer);
    self.close();
  }
};
