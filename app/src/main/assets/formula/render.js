'use strict';
const root = document.querySelector('main');
function showMath(parts, font, color) {
  root.style.color = color;
  root.style.fontSize = `${font}px`;
  root.replaceChildren();
  for (const part of parts) {
    const el = document.createElement(part.code ? 'code' : part.bold ? 'strong' : 'span');
    if (part.math) {
      el.className = part.display ? 'math display' : 'math';
      try {
        katex.render(part.value, el, {
          displayMode: part.display, output: 'htmlAndMathml', throwOnError: true,
          trust: false, strict: 'error', maxSize: 16, maxExpand: 250, globalGroup: false
        });
      } catch (_) {
        el.textContent = part.raw;
      }
    } else {
      el.textContent = part.value;
    }
    root.appendChild(el);
  }
  const height = () => Math.ceil(root.getBoundingClientRect().height);
  if (window.formulaSize) {
    const report = () => window.formulaSize.postMessage(String(height()));
    new ResizeObserver(report).observe(root);
    document.fonts.ready.then(report);
  }
  return height();
}
