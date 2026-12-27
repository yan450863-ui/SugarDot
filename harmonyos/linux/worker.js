// Runs entirely in a disposable dedicated Worker. No relay, disks, 9p mount, fetch or host callbacks.
self.onmessage = ({ data: { images, language, code, input } }) => {
  const image = (n) => ({ buffer: images[n] });
  const vm = new self.V86({
    wasm_fn: async (imports) =>
      (await WebAssembly.instantiate(images['cpu.wasm'], imports)).instance.exports,
    bios: image('bios.bin'),
    vga_bios: image('vga.bin'),
    bzimage: image('kernel.bin'),
    initrd: image('initrd.gz'),
    memory_size: 192 * 1024 * 1024,
    autostart: true,
    disable_keyboard: true,
    disable_speaker: true,
    disable_mouse: true,
    cmdline:
      'console=ttyS0,115200n8 rdinit=/init tsc=reliable random.trust_cpu=on quiet loglevel=1 nokaslr',
  });
  let pending = [],
    line = '',
    ready = false,
    done = false;
  function queue(s) {
    const bytes = new TextEncoder().encode(s);
    for (let i = 0; i < bytes.length; i += 360) {
      pending.push('+' + btoa(String.fromCharCode(...bytes.subarray(i, i + 360))));
    }
  }
  if (input) {
    queue(input);
    pending.push('input');
  }
  queue(code);
  pending.push(language);
  vm.add_listener('serial0-output-byte', (b) => {
    if (done || b === 13) return;
    if (b !== 10) {
      if (line.length < 34000) line += String.fromCharCode(b);
      return;
    }
    const s = line;
    line = '';
    if (!ready && s === 'SD:READY') {
      ready = true;
      self.postMessage({ state: 'running' });
    } else if (!ready || s !== 'SD:ACK') {
      const match = s.match(/^SD:OUT:(\d+):([a-zA-Z0-9+/=]*)$/);
      if (!match || pending.length || !ready) return;
      const bytes = Uint8Array.from(atob(match[2]), (c) => c.charCodeAt(0));
      done = true;
      self.postMessage({
        exitCode: Number(match[1]),
        output: new TextDecoder().decode(bytes.subarray(0, 24000)),
        truncated: bytes.length > 24000,
      });
      return;
    }
    if (pending.length) vm.serial0_send(pending.shift() + '\n');
  });
};
self.onunhandledrejection = (e) => {
  self.postMessage({ error: '虚拟机启动失败：' + String(e.reason).slice(0, 120) });
};
