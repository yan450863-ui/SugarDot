(() => {
  const existing = window.__dshBrowser;
  if (existing && existing.version === 5 && existing.document === document) {
    return JSON.stringify(existing.status());
  }

  const interactiveSelector = 'a[href],button,summary,input:not([type="hidden"]),textarea,select,[role="button"],[role="link"],[role^="menuitem"],[role="option"],[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[onclick],[contenteditable="true"],[contenteditable=""]';
  const popupSelector = '[role="dialog"],[role="alertdialog"],[role="menu"],dialog[open],details[open]' +
    (window.CSS?.supports?.('selector(:popover-open)') ? ',[popover]:popover-open' : '');
  const elementIds = new WeakMap();
  const elements = new Map();
  const observers = new Map();
  const bytes = new Uint32Array(3);
  if (window.crypto && window.crypto.getRandomValues) window.crypto.getRandomValues(bytes);
  else bytes.forEach((_, index) => { bytes[index] = Math.floor(Math.random() * 0xffffffff); });
  const documentId = Array.from(bytes, value => value.toString(36)).join('-');
  let nextId = (bytes[0] & 0x3fffffff) + 1;
  let lastMutation = Date.now();
  let revision = 0;
  let snapshotSequence = 0;
  let latestSnapshot;

  const fail = (code, error) => ({ ok: false, code, error, documentId });
  const normalize = value => String(value || '').replace(/\s+/g, ' ').trim();
  const parentElement = element => element.parentElement || (element.getRootNode() instanceof ShadowRoot ? element.getRootNode().host : null);

  function visible(element) {
    if (!element.isConnected) return false;
    const bounds = element.getBoundingClientRect();
    if (bounds.width < 1 || bounds.height < 1 || element.getClientRects().length === 0) return false;
    let current = element;
    while (current) {
      const style = window.getComputedStyle(current);
      if (current.hidden || current.getAttribute('aria-hidden') === 'true' || style.display === 'none' ||
          style.visibility === 'hidden' || style.visibility === 'collapse' || style.opacity === '0') return false;
      current = parentElement(current);
    }
    return true;
  }

  function disabled(element) {
    if (element.matches(':disabled')) return true;
    let current = element;
    while (current) {
      if (current.hasAttribute('inert') || current.getAttribute('aria-disabled') === 'true') return true;
      current = parentElement(current);
    }
    return false;
  }

  function label(element) {
    const labelledBy = normalize(element.getAttribute('aria-labelledby')).split(' ').filter(Boolean)
      .map(id => element.getRootNode().getElementById?.(id)?.textContent || '').join(' ');
    const associated = element.labels ? Array.from(element.labels, item => item.textContent || '').join(' ') : '';
    const text = element.matches('input,textarea,select') ? '' : element.innerText || element.textContent;
    return normalize(element.getAttribute('aria-label') || labelledBy || associated || text ||
      element.getAttribute('placeholder') || element.getAttribute('title') || element.getAttribute('alt')).slice(0, 160);
  }

  function roleOf(element) {
    const explicit = normalize(element.getAttribute('role')).split(' ')[0];
    if (explicit) return explicit;
    if (element.matches('a[href]')) return 'link';
    if (element.matches('button,summary,input[type=button],input[type=submit],input[type=reset]')) return 'button';
    if (element.matches('input[type=checkbox]')) return 'checkbox';
    if (element.matches('input[type=radio]')) return 'radio';
    if (element.matches('input[type=search]')) return 'searchbox';
    if (element.matches('select')) return element.multiple ? 'listbox' : 'combobox';
    if (element.matches('input,textarea') || element.isContentEditable) return 'textbox';
    return '';
  }

  function controlKind(element) {
    const autocomplete = normalize(element.getAttribute('autocomplete')).toLowerCase().split(' ');
    if (element.type === 'password' || autocomplete.some(value =>
      ['current-password', 'new-password', 'one-time-code', 'webauthn'].includes(value))) return 'sign_in';
    if (autocomplete.some(value => value.startsWith('cc-'))) return 'payment';
    return '';
  }

  function expandedState(element) {
    const details = element.matches('summary') ? element.closest('details') : null;
    return details ? String(details.open) : element.getAttribute('aria-expanded');
  }

  function sections(roots, selector) {
    const result = [];
    for (const root of roots) {
      for (const element of root.querySelectorAll(selector)) {
        if (!visible(element)) continue;
        result.push(element);
        if (result.length >= 16) return result;
      }
    }
    return result;
  }

  function inViewport(bounds) {
    return bounds.bottom > 0 && bounds.right > 0 && bounds.top < window.innerHeight && bounds.left < window.innerWidth;
  }

  function viewportText() {
    if (!document.body) return '';
    const walker = document.createTreeWalker(document.body, 4 /* SHOW_TEXT */);
    const range = document.createRange();
    const parts = [];
    let length = 0;
    for (let i = 0, node; i < 12000 && length < 40001 && (node = walker.nextNode()); i++) {
      const parent = node.parentElement;
      if (!parent || parent.closest('script,style,template,noscript,select,textarea,[contenteditable]') ||
          !inViewport(parent.getBoundingClientRect()) || !visible(parent)) continue;
      range.selectNodeContents(node);
      if (!Array.from(range.getClientRects()).some(inViewport)) continue;
      const text = normalize(node.nodeValue).slice(0, 40001 - length);
      if (text) { parts.push(text); length += text.length + 1; }
    }
    return parts.join('\n');
  }

  function readText(scope) {
    return scope === 'viewport' ? viewportText() : (document.body?.innerText || '').replace(/\n{3,}/g, '\n\n');
  }

  function condition(text) {
    const query = normalize(text).slice(0, 160).toLowerCase();
    return { ...status(), matched: Boolean(query) && normalize(readText('page')).toLowerCase().includes(query) };
  }

  function idFor(element) {
    let id = elementIds.get(element);
    if (id === undefined) {
      id = nextId++;
      elementIds.set(element, id);
    }
    elements.set(id, element);
    return id;
  }

  function observe(root) {
    if (observers.has(root)) return;
    const observer = new MutationObserver(() => {
      lastMutation = Date.now();
      revision++;
    });
    observer.observe(root, { childList: true, subtree: true, characterData: true, attributes: true });
    observers.set(root, observer);
  }

  function roots() {
    const found = [document];
    let inspected = 0;
    for (let index = 0; index < found.length && index < 100; index++) {
      const root = found[index];
      observe(root);
      for (const element of root.querySelectorAll('*')) {
        if (++inspected > 20000) return found;
        if (element.shadowRoot) found.push(element.shadowRoot);
      }
    }
    for (const [root, observer] of observers) {
      if (root !== document && !root.host.isConnected) {
        observer.disconnect();
        observers.delete(root);
      }
    }
    return found;
  }

  function status() {
    return { ok: true, documentId, url: location.href, title: document.title,
      readyState: document.readyState, revision, lastMutation,
      quietMs: Math.max(0, Date.now() - lastMutation) };
  }

  function semantics(element) {
    const form = element.form;
    return JSON.stringify([
      label(element), element.tagName, element.type, element.getAttribute('role'),
      element.closest('a[href]')?.href, element.closest('a[href]')?.target,
      element.getAttribute('name'), form?.action, form?.method,
      element.getAttribute('formaction'), element.getAttribute('formmethod'),
      expandedState(element), element.getAttribute('aria-pressed'),
      element.getAttribute('aria-checked'), element.checked, element.readOnly, controlKind(element),
      element.matches('select') ? Array.from(element.options).slice(0, 100).map(option =>
        [option.value, option.label, option.disabled, option.selected,
          Boolean(option.parentElement?.matches('optgroup[disabled]'))]) : null,
    ]);
  }

  function snapshot(maxChars = 8000, options = {}) {
    const limit = Number.isFinite(Number(maxChars)) ? Math.max(500, Math.min(40000, Math.floor(Number(maxChars)))) : 8000;
    const scope = options.scope === 'viewport' ? 'viewport' : 'page';
    const query = normalize(options.query).slice(0, 160).toLowerCase();
    const filterRole = normalize(options.role).slice(0, 32).toLowerCase();
    const maxElements = Number.isFinite(options.maxElements) ? Math.max(1, Math.min(200, Math.floor(options.maxElements))) : 200;
    const currentRoots = roots();
    const popups = sections(currentRoots, popupSelector);
    const forms = options.section === 'forms' ? sections(currentRoots, 'form') : [];
    const region = options.section === 'popup' ? popups : options.section === 'forms' ? forms : null;
    const inRegion = element => !region || region.some(root => {
      for (let current = element; current; current = parentElement(current)) if (current === root) return true;
      return false;
    });
    elements.clear();
    const items = [];
    const targets = new Map();
    let total = 0;
    for (const root of currentRoots) {
      for (const element of root.querySelectorAll(interactiveSelector)) {
        if (!inRegion(element)) continue;
        if (scope === 'viewport' && !inViewport(element.getBoundingClientRect())) continue;
        const role = roleOf(element);
        if (filterRole && role !== filterRole) continue;
        const matchedName = query ? label(element) : null;
        if (matchedName !== null && !matchedName.toLowerCase().includes(query)) continue;
        if (!visible(element)) continue;
        total++;
        if (items.length >= maxElements) continue;
        const item = { id: idFor(element), tag: element.tagName.toLowerCase(), role,
          label: matchedName ?? label(element), type: element.getAttribute('type') || '', disabled: disabled(element), inViewport: inViewport(element.getBoundingClientRect()) };
        if (element.matches('a[href]')) item.href = element.href;
        const manual = controlKind(element);
        if (manual) item.manual = manual;
        for (const state of ['checked', 'selected', 'expanded', 'pressed']) {
          const value = element.getAttribute(`aria-${state}`);
          if (value !== null) item[state] = value;
        }
        if (element.matches('input[type=checkbox],input[type=radio]')) item.checked = element.checked;
        const expanded = expandedState(element);
        if (expanded !== null) item.expanded = expanded === 'true';
        if (element.matches('select')) item.options = Array.from(element.options).slice(0, 100).map(option => ({
          value: option.value, label: normalize(option.label).slice(0, 160), selected: option.selected,
          disabled: option.disabled || Boolean(option.parentElement?.matches('optgroup[disabled]')),
        }));
        items.push(item);
        targets.set(item.id, semantics(element));
      }
    }
    const bodyText = region ? region.map(element => element.innerText || '').join('\n').slice(0, 40000) : readText(scope);
    const textIndex = query ? bodyText.toLowerCase().indexOf(query) : -1;
    const textStart = textIndex >= limit ? Math.max(0, textIndex - Math.floor(limit / 3)) : 0;
    const frames = Array.from(document.querySelectorAll('iframe')).slice(0, 20).map(element => ({
      title: normalize(element.getAttribute('title')).slice(0, 120), src: element.src,
    }));
    const snapshotId = `${documentId}:${++snapshotSequence}`;
    latestSnapshot = { id: snapshotId, url: location.href, targets, openPopups: popups.length };
    return { ...status(), snapshotId, scope, section: options.section || 'overview',
      text: bodyText.slice(textStart, textStart + limit), textTruncated: bodyText.length > limit,
      openPopups: popups.length,
      elements: items, matchedElements: total, elementsTruncated: total > items.length, frames,
      limitations: frames.length ? ['Frame contents require opening their URL separately. Closed shadow roots are unavailable.'] : ['Closed shadow roots are unavailable.'] };
  }

  function target(id, snapshotId) {
    if (!Number.isSafeInteger(Number(id)) || Number(id) <= 0) return fail('invalid_id', 'Use an element id returned by browser_read.');
    if (!latestSnapshot || latestSnapshot.id !== snapshotId || latestSnapshot.url !== location.href ||
        !latestSnapshot.targets.has(Number(id))) return fail('stale_snapshot', 'Read the page again and use the latest snapshotId and element ID.');
    const element = elements.get(Number(id));
    if (!element || !element.isConnected) return fail('stale_element', 'The element no longer exists. Read the page again.');
    if (!visible(element)) return fail('hidden_element', 'The element is hidden. Read the page again.');
    if (disabled(element)) return fail('disabled_element', 'The element is disabled.');
    if (latestSnapshot.targets.get(Number(id)) !== semantics(element)) return fail('stale_element', 'The element changed. Read the page again.');
    return element;
  }

  function click(id, snapshotId) {
    const element = target(id, snapshotId);
    if (!(element instanceof Element)) return element;
    const manual = controlKind(element);
    if (manual) return fail(manual === 'payment' ? 'manual_payment_required' : 'manual_signin_required', 'This field needs the user. Show the browser and let them take over.');
    element.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
    const link = element.closest('a[href]');
    if (link?.hasAttribute('download') && /^https?:/.test(link.href)) return { ok: true, documentId, directAttachment: link.href };
    const beforeExpanded = expandedState(element);
    const previousPopups = sections(roots(), popupSelector).length;
    const followsLink = link && !link.hasAttribute('download') && /^https?:/.test(link.href) &&
      !link.target.match(/^_(blank|parent|top)$/i) &&
      !(link.href.includes('#') && link.href.split('#', 1)[0] === location.href.split('#', 1)[0]);
    let clickEvent;
    const captureClick = event => { clickEvent = event; };
    element.addEventListener('click', captureClick, true);
    try {
      element.click();
    } finally {
      element.removeEventListener('click', captureClick, true);
    }
    return { ok: true, documentId, id: Number(id), dispatched: Boolean(clickEvent), previousPopups,
      expanded: beforeExpanded !== 'true' && expandedState(element) === 'true',
      expectsNavigation: Boolean(clickEvent && followsLink && !clickEvent.defaultPrevented) };
  }

  function type(id, snapshotId, text, submit = false) {
    const element = target(id, snapshotId);
    if (!(element instanceof Element)) return element;
    if (typeof text !== 'string') return fail('invalid_text', 'Text must be a string.');
    if (text.length > 100000) return fail('text_too_long', 'Text is limited to 100000 characters.');
    if (element.readOnly) return fail('readonly_element', 'The field is read-only.');
    const manual = controlKind(element);
    if (manual) return fail(manual === 'payment' ? 'manual_payment_required' : 'manual_signin_required', 'This field needs the user. Show the browser and let them take over.');
    if (element.matches('input') && !['text', 'search', 'email', 'url', 'tel', 'number'].includes(element.type)) {
      return fail('unsupported_input', 'This input type cannot be filled with browser_type.');
    }
    if (!element.isContentEditable && !element.matches('input,textarea')) return fail('not_editable', 'The element is not an editable field.');
    element.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
    element.focus({ preventScroll: true });
    if (element.isContentEditable) {
      const selection = element.ownerDocument.getSelection();
      const range = document.createRange();
      range.selectNodeContents(element);
      selection.removeAllRanges();
      selection.addRange(range);
      if (!document.execCommand('insertText', false, text)) {
        element.textContent = text;
        element.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: null }));
      }
    } else if (element.matches('input,textarea')) {
      const prototype = element.matches('textarea') ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(prototype, 'value').set.call(element, text);
      element.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: null }));
      element.dispatchEvent(new Event('change', { bubbles: true }));
    } else return fail('not_editable', 'The element is not an editable field.');
    if (submit) {
      if (element.form) element.form.requestSubmit();
      else {
        const options = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
        element.dispatchEvent(new KeyboardEvent('keydown', options));
        element.dispatchEvent(new KeyboardEvent('keyup', options));
      }
    }
    return { ok: true, documentId, id: Number(id), submitted: Boolean(submit) };
  }

  function scroll(direction) {
    if (!['up', 'down', 'top', 'bottom'].includes(direction)) return fail('invalid_direction', 'Use up, down, top or bottom.');
    const options = { behavior: 'instant' };
    if (direction === 'top' || direction === 'bottom') window.scrollTo({ ...options, top: direction === 'top' ? 0 : document.documentElement.scrollHeight });
    else window.scrollBy({ ...options, top: window.innerHeight * (direction === 'up' ? -0.8 : 0.8) });
    return { ok: true, documentId, scrollX: window.scrollX, scrollY: window.scrollY };
  }

  function select(id, snapshotId, value) {
    const element = target(id, snapshotId);
    if (!(element instanceof Element)) return element;
    if (!element.matches('select')) return fail('not_select', 'The element is not a select field.');
    if (element.multiple) return fail('multiple_select', 'Only single-selection fields are supported.');
    if (typeof value !== 'string') return fail('invalid_value', 'Choose a string value from the listed options.');
    const option = Array.from(element.options).find(item => item.value === value);
    if (!option) return fail('option_missing', 'This option does not exist. Read the page again.');
    if (option.disabled || option.parentElement?.matches('optgroup[disabled]')) return fail('option_disabled', 'The option is disabled.');
    element.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
    element.focus({ preventScroll: true });
    Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value').set.call(element, value);
    element.dispatchEvent(new Event('input', { bubbles: true }));
    element.dispatchEvent(new Event('change', { bubbles: true }));
    return { ok: true, documentId, id: Number(id), value };
  }

  const safe = operation => (...args) => {
    try { return operation(...args); }
    catch (_) { return fail('page_action_failed', 'The page could not complete this action. Read the page again.'); }
  };
  observe(document);
  const bridge = Object.freeze({ version: 5, document, documentId,
    snapshot: safe(snapshot), condition: safe(condition), click: safe(click), type: safe(type), select: safe(select), scroll: safe(scroll), status: safe(status) });
  Object.defineProperty(window, '__dshBrowser', { value: bridge, configurable: true });
  return JSON.stringify(status());
})()
