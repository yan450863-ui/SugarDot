## 4.0.10

- Prevent image processing from crashing when Android compatibility mode exposes WebAssembly but cannot run it.
- Probe WebAssembly compilation, instantiation, and function invocation at startup. Report `IMAGE_RUNTIME_UNAVAILABLE` when Sharp or the image runtime is unavailable.
- Image privacy scanning continues to fail closed. Video generation is not included in this release.
