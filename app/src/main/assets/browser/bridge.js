(() => {
  const existing = window.__dshBrowser;
  if (existing && existing.version === 6 && existing.document === document) {
    return JSON.stringify(existing.status());
  }

  const interactiveSelector = 'a[href],button,summary,input:not([type="hidden"]),textarea,select,[role="button"],[role="link"],[role^="menuitem"],[role="option"],[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[role="textbox"],[role="combobox"],[role="listbox"],[onclick],[tabindex]:not([tabindex="-1"]),[contenteditable="true"],[contenteditable=""]';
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
  let frameInfo = [];
  let scanTruncated = false;
  const rootPaths = new WeakMap();

  const fail = (code, error) => ({ ok: false, code, error, documentId });
  const normalize = value => String(value || '').replace(/\s+/g, ' ').trim();
  const ownerWindow = element => element.ownerDocument?.defaultView || window;
  const parentElement = element => element.parentElement || element.getRootNode()?.host || ownerWindow(element).frameElement;
  const isElement = element => element?.nodeType === 1;

  function visible(element) {
    if (!element.isConnected) return false;
    const bounds = element.getBoundingClientRect();
    if (bounds.width < 1 || bounds.height < 1 || element.getClientRects().length === 0) return false;
    let current = element;
    while (current) {
      const style = ownerWindow(current).getComputedStyle(current);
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
    const text = element.matches('input,textarea,select') || element.isContentEditable ? '' : element.innerText || element.textContent;
    const buttonValue = element.matches('input[type=button],input[type=submit],input[type=reset]') ? element.value : '';
    return normalize(element.getAttribute('aria-label') || labelledBy || associated || text ||
      element.getAttribute('placeholder') || buttonValue || element.getAttribute('title') || element.getAttribute('alt')).slice(0, 160);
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
    const identity = `${element.getAttribute('name') || ''} ${element.id || ''}`.toLowerCase();
    if (element.type === 'password' || autocomplete.some(value =>
      ['current-password', 'new-password', 'one-time-code', 'webauthn'].includes(value)) ||
      element.matches('input,textarea') && /(?:^|[\s_-])(?:otp|captcha|verification-code|security-code)(?:$|[\s_-])/.test(identity)) return 'sign_in';
    if (autocomplete.some(value => value.startsWith('cc-')) ||
      element.matches('input,textarea') && /(?:card-number|cardnumber|credit-card|cvc|cvv)/.test(identity)) return 'payment';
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

  function topBounds(element) {
    const rect = element.getBoundingClientRect();
    let left = rect.left, top = rect.top;
    for (let frame = ownerWindow(element).frameElement; frame; frame = ownerWindow(frame).frameElement) {
      const bounds = frame.getBoundingClientRect();
      left += bounds.left + (frame.clientLeft || 0);
      top += bounds.top + (frame.clientTop || 0);
    }
    return { left, top, right: left + rect.width, bottom: top + rect.height };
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

  function readText(scope, currentRoots = roots(), region = null) {
    const parts = [];
    let length = 0, inspected = 0;
    for (const root of currentRoots) {
      const start = root.nodeType === 9 ? root.body : root;
      if (!start) continue;
      const walker = (root.ownerDocument || root).createTreeWalker(start, 4 /* SHOW_TEXT */);
      for (let node; (node = walker.nextNode()) && length < 65536 && inspected++ < 20000;) {
        const parent = node.parentElement;
        if (!parent || parent.closest('script,style,template,noscript,input,textarea,select,option,[contenteditable]')) continue;
        if (region && !region.some(item => {
          for (let current = parent; current; current = parentElement(current)) if (current === item) return true;
          return false;
        })) continue;
        let hidden = false;
        for (let current = parent; current; current = parentElement(current)) {
          const style = ownerWindow(current).getComputedStyle(current);
          if (current.hidden || current.getAttribute('aria-hidden') === 'true' || style.display === 'none' ||
              style.visibility === 'hidden' || style.visibility === 'collapse' || style.opacity === '0') { hidden = true; break; }
        }
        if (hidden || scope === 'viewport' && (!visible(parent) || !inViewport(topBounds(parent)))) continue;
        const text = normalize(node.nodeValue).slice(0, 65536 - length);
        if (text) { parts.push(text); length += text.length + 1; }
      }
    }
    return parts.join('\n');
  }

  function condition(text, elementId = null, state = 'visible', expectedDocument = null) {
    const query = normalize(text).slice(0, 160).toLowerCase();
    if (expectedDocument && expectedDocument !== documentId) return fail('stale_element', 'The document changed while waiting. Read it again.');
    let matched;
    if (elementId !== null) {
      const element = elements.get(Number(elementId));
      matched = Boolean(element?.isConnected) && (state === 'enabled' ? visible(element) && !disabled(element) :
        state === 'selected' ? element.checked === true || element.selected === true || element.getAttribute('aria-selected') === 'true' || element.getAttribute('aria-checked') === 'true' :
        state === 'expanded' ? expandedState(element) === 'true' : visible(element));
    } else matched = query ? normalize(readText('page')).toLowerCase().includes(query) : document.readyState === 'complete';
    return { ...status(), matched };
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
    const observer = new MutationObserver(records => {
      if (!records.length) return;
      lastMutation = Date.now();
      revision++;
    });
    observer.observe(root, { childList: true, subtree: true, characterData: true, attributes: true });
    observers.set(root, observer);
  }

  function roots() {
    const found = [document];
    const seen = new Set(found);
    rootPaths.set(document, []);
    frameInfo = [];
    scanTruncated = false;
    let inspected = 0;
    for (let index = 0; index < found.length && index < 100; index++) {
      const root = found[index];
      observe(root);
      for (const element of root.querySelectorAll('*')) {
        if (++inspected > 20000) { scanTruncated = true; return found; }
        const add = (next, path) => {
          if (next && !seen.has(next)) {
            if (found.length >= 100) { scanTruncated = true; return; }
            seen.add(next); found.push(next); rootPaths.set(next, path);
          }
        };
        if (element.shadowRoot) add(element.shadowRoot, rootPaths.get(root) || []);
        if (element.matches('iframe,frame')) {
          if (frameInfo.length >= 32) { scanTruncated = true; continue; }
          const path = [...(rootPaths.get(root) || []), frameInfo.length];
          let child;
          try { child = element.contentDocument; if (child) void child.defaultView.location.href; } catch (_) { child = null; }
          frameInfo.push({ path, title: normalize(element.getAttribute('title')).slice(0, 120), accessible: Boolean(child) });
          add(child, path);
        }
      }
    }
    for (const [root, observer] of observers) {
      if (root !== document && !(root.host || root.defaultView?.frameElement)?.isConnected) {
        observer.disconnect();
        observers.delete(root);
      }
    }
    if (found.length > 100) scanTruncated = true;
    return found;
  }

  function status() {
    for (const observer of observers.values()) if (observer.takeRecords().length) { revision++; lastMutation = Date.now(); }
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
      element.matches('input,textarea') && !controlKind(element) ? element.value : null,
      element.matches('select') ? Array.from(element.options).slice(0, 100).map(option =>
        [option.value, option.label, option.disabled, option.selected,
          Boolean(option.parentElement?.matches('optgroup[disabled]'))]) : null,
    ]);
  }

  function snapshot(maxChars = 8000, options = {}) {
    status();
    const limit = Number.isFinite(Number(maxChars)) ? Math.max(500, Math.min(40000, Math.floor(Number(maxChars)))) : 8000;
    const scope = options.scope === 'viewport' ? 'viewport' : 'page';
    const query = normalize(options.query).slice(0, 160).toLowerCase();
    const filterRole = normalize(options.role).slice(0, 32).toLowerCase();
    const requestedLimit = options.limit ?? options.maxElements;
    const maxElements = Number.isFinite(requestedLimit) ? Math.max(1, Math.min(200, Math.floor(requestedLimit))) : 48;
    const cursorKey = [documentId, revision, query, filterRole, scope, options.section || 'overview'];
    let offset = 0;
    if (options.cursor) {
      let cursor;
      try { cursor = JSON.parse(options.cursor); } catch (_) { return fail('invalid_cursor', 'Use the returned nextCursor.'); }
      if (!Array.isArray(cursor) || JSON.stringify(cursor.slice(0, 6)) !== JSON.stringify(cursorKey) ||
          !Number.isSafeInteger(cursor[6]) || cursor[6] < 0) return fail('stale_cursor', 'The page or query changed. Read its first page again.');
      offset = cursor[6];
    }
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
        if (scope === 'viewport' && !inViewport(topBounds(element))) continue;
        const role = roleOf(element);
        if (filterRole && role !== filterRole) continue;
        const matchedName = query ? label(element) : null;
        if (matchedName !== null && !matchedName.toLowerCase().includes(query)) continue;
        if (!visible(element)) continue;
        total++;
        if (total <= offset) continue;
        if (items.length >= maxElements) continue;
        const item = { id: idFor(element), tag: element.tagName.toLowerCase(), role,
          label: matchedName ?? label(element), name: matchedName ?? label(element), type: element.getAttribute('type') || '',
          visible: true, disabled: disabled(element), inViewport: inViewport(topBounds(element)), frame: rootPaths.get(root) || [] };
        if (element.matches('a[href]')) item.href = element.href;
        const manual = controlKind(element);
        if (manual) { item.manual = manual; item.needsUser = true; }
        item.editable = !manual && !item.disabled && !element.readOnly && (element.isContentEditable || element.matches('textarea') ||
          element.matches('input') && ['text', 'search', 'email', 'url', 'tel', 'number'].includes(element.type));
        item.actions = manual || item.disabled ? [] : ['click', 'press'];
        if (!manual && !item.disabled) {
          if (item.editable) item.actions.push('type');
          if (element.matches('select')) item.actions.push('select');
          if (['checkbox', 'radio', 'switch'].includes(role)) item.actions.push('check');
          if (element.scrollHeight > element.clientHeight || element.scrollWidth > element.clientWidth) item.actions.push('scroll');
        }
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
    const bodyText = readText(scope, currentRoots, region);
    const textIndex = query ? bodyText.toLowerCase().indexOf(query) : -1;
    const textStart = textIndex >= limit ? Math.max(0, textIndex - Math.floor(limit / 3)) : 0;
    const snapshotId = `${documentId}:${revision}:${++snapshotSequence}`;
    latestSnapshot = { id: snapshotId, url: location.href, revision, createdAt: Date.now(), targets, openPopups: popups.length };
    const blockedFrames = frameInfo.some(frame => !frame.accessible);
    return { ...status(), status: document.readyState === 'loading' ? 'loading' : 'ready', snapshotId, scope, section: options.section || 'overview',
      text: bodyText.slice(textStart, textStart + limit), textTruncated: bodyText.length > limit,
      openPopups: popups.length,
      elements: items, matchedElements: total, elementsTruncated: total > offset + items.length || scanTruncated,
      nextCursor: total > offset + items.length ? JSON.stringify([...cursorKey, offset + items.length]) : null,
      viewport: metrics(), targetState: document.readyState === 'loading' ? 'document_not_ready' :
        window.innerWidth <= 0 || window.innerHeight <= 0 ? 'viewport_unavailable' : items.length ? 'available' : blockedFrames ? 'unsupported_frame' : 'no_targets',
      frames: frameInfo, limitations: [...(blockedFrames ? ['Cross-origin or inaccessible frame contents are unavailable.'] : []),
        ...(scanTruncated ? ['DOM scan limit reached; refine the query or region.'] : []), 'Closed shadow roots and trusted input are unavailable.'] };
  }

  function target(id, snapshotId) {
    if (!Number.isSafeInteger(Number(id)) || Number(id) <= 0) return fail('invalid_id', 'Use an element id returned by browser_read.');
    if (!latestSnapshot || latestSnapshot.id !== snapshotId || latestSnapshot.url !== location.href ||
        latestSnapshot.revision !== revision || Date.now() - latestSnapshot.createdAt > 60000 ||
        !latestSnapshot.targets.has(Number(id))) return fail('stale_snapshot', 'Read the page again and use the latest snapshotId and element ID.');
    const element = elements.get(Number(id));
    if (!element || !element.isConnected) return fail('stale_element', 'The element no longer exists. Read the page again.');
    if (!visible(element)) return fail('hidden_element', 'The element is hidden. Read the page again.');
    if (disabled(element)) return fail('disabled_element', 'The element is disabled.');
    if (latestSnapshot.targets.get(Number(id)) !== semantics(element)) return fail('stale_element', 'The element changed. Read the page again.');
    return element;
  }

  function hitsTarget(element, x, y) {
    let hit = element.ownerDocument.elementFromPoint(x, y);
    while (hit?.shadowRoot?.elementFromPoint) {
      const inner = hit.shadowRoot.elementFromPoint(x, y);
      if (!inner || inner === hit) break;
      hit = inner;
    }
    // Follow composed descendants, never a neighbouring option or an unrelated overlay.
    for (let node = hit; node; node = node.parentElement || node.getRootNode().host) {
      if (node === element) return true;
      if (node.matches('label') && node.control === element) return true;
      if (node.matches(interactiveSelector)) return false;
    }
    return false;
  }

  function reachable(element) {
    const rect = element.getBoundingClientRect(), view = ownerWindow(element);
    const left = Math.max(0, rect.left), top = Math.max(0, rect.top);
    const width = Math.min(view.innerWidth, rect.right) - left;
    const height = Math.min(view.innerHeight, rect.bottom) - top;
    if (width <= 0 || height <= 0) return false;
    return [[.5,.5], [.2,.5], [.8,.5], [.5,.2], [.5,.8]].some(([u, v]) => {
      let x = left + width * u, y = top + height * v;
      if (!hitsTarget(element, x, y)) return false;
      for (let frame = view.frameElement; frame; frame = ownerWindow(frame).frameElement) {
        const bounds = frame.getBoundingClientRect();
        x += bounds.left + frame.clientLeft;
        y += bounds.top + frame.clientTop;
        if (!hitsTarget(frame, x, y)) return false;
      }
      return true;
    });
  }

  function prepareInput(element) {
    // Scrolling an already reachable menu can move its anchor or dismiss it.
    if (typeof element.ownerDocument.elementFromPoint === 'function' && !reachable(element)) {
      element.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'instant' });
      if (!reachable(element)) return fail('occluded_element', 'The target is covered. Read section=popup or the current page again.');
    }
    latestSnapshot = null;
    return null;
  }

  function click(id, snapshotId) {
    status();
    const element = target(id, snapshotId);
    if (!isElement(element)) return element;
    const manual = controlKind(element);
    if (manual) return fail(manual === 'payment' ? 'manual_payment_required' : 'manual_signin_required', 'This field needs the user. Show the browser and let them take over.');
    const blocked = prepareInput(element);
    if (blocked) return blocked;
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
    status();
    const element = target(id, snapshotId);
    if (!isElement(element)) return element;
    if (typeof text !== 'string') return fail('invalid_text', 'Text must be a string.');
    if (text.length > 100000) return fail('text_too_long', 'Text is limited to 100000 characters.');
    if (element.readOnly) return fail('readonly_element', 'The field is read-only.');
    const manual = controlKind(element);
    if (manual) return fail(manual === 'payment' ? 'manual_payment_required' : 'manual_signin_required', 'This field needs the user. Show the browser and let them take over.');
    if (element.matches('input') && !['text', 'search', 'email', 'url', 'tel', 'number'].includes(element.type)) {
      return fail('unsupported_input', 'This input type cannot be filled with browser_type.');
    }
    if (!element.isContentEditable && !element.matches('input,textarea')) return fail('not_editable', 'The element is not an editable field.');
    const blocked = prepareInput(element);
    if (blocked) return blocked;
    element.focus({ preventScroll: true });
    if (element.isContentEditable) {
      const selection = element.ownerDocument.getSelection();
      const range = element.ownerDocument.createRange();
      range.selectNodeContents(element);
      selection.removeAllRanges();
      selection.addRange(range);
      if (!element.ownerDocument.execCommand?.('insertText', false, text)) {
        element.textContent = text;
        element.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: null }));
      }
    } else if (element.matches('input,textarea')) {
      const prototype = element.matches('textarea') ? ownerWindow(element).HTMLTextAreaElement.prototype : ownerWindow(element).HTMLInputElement.prototype;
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
    return { ok: true, documentId, id: Number(id), submitted: Boolean(submit), dispatched: true,
      verified: (element.isContentEditable ? element.textContent : element.value) === text, effect: 'input', expectsNavigation: Boolean(submit) };
  }

  function metrics() {
    const root = document.scrollingElement || document.documentElement;
    return { width: window.innerWidth, height: window.innerHeight, scrollX: window.scrollX, scrollY: window.scrollY,
      scrollMaxX: Math.max(0, root.scrollWidth - root.clientWidth), scrollMaxY: Math.max(0, root.scrollHeight - root.clientHeight) };
  }

  function scroll(direction, id = null, snapshotId = null) {
    const numeric = typeof direction === 'number' || typeof direction === 'string' && /^-?\d+$/.test(direction) ? Number(direction) : null;
    if (!['up', 'down', 'top', 'bottom'].includes(direction) && !(Number.isInteger(numeric) && numeric !== 0 && Math.abs(numeric) <= 1000))
      return fail('invalid_direction', 'Use up, down, top, bottom, or a nonzero delta of at most 1000 CSS pixels.');
    const element = id === null ? null : target(id, snapshotId);
    if (element && !isElement(element)) return element;
    if (element) { const blocked = prepareInput(element); if (blocked) return blocked; }
    else latestSnapshot = null;
    const before = element ? { x: element.scrollLeft, y: element.scrollTop } : { x: window.scrollX, y: window.scrollY };
    const options = { behavior: 'instant' };
    const scrollable = element || window;
    if (direction === 'top' || direction === 'bottom') scrollable.scrollTo({ ...options, top: direction === 'top' ? 0 : (element || document.documentElement).scrollHeight });
    else scrollable.scrollBy({ ...options, top: numeric ?? (element?.clientHeight || window.innerHeight) * (direction === 'up' ? -0.8 : 0.8) });
    const after = element ? { x: element.scrollLeft, y: element.scrollTop } : { x: window.scrollX, y: window.scrollY };
    const maxY = element ? Math.max(0, element.scrollHeight - element.clientHeight) : metrics().scrollMaxY;
    const moved = Math.abs(after.y - before.y) > 0.5;
    const upward = direction === 'up' || direction === 'top' || numeric < 0;
    const state = moved ? 'moved' : (upward ? after.y <= 0.5 : after.y >= maxY - 0.5) ? 'at_boundary' : 'no_movement';
    return { ok: true, documentId, dispatched: true, verified: state !== 'no_movement', effect: state, scroll: { state, before, after, maxY }, ...metrics() };
  }

  function select(id, snapshotId, value) {
    status();
    const element = target(id, snapshotId);
    if (!isElement(element)) return element;
    if (!element.matches('select')) return fail('not_select', 'The element is not a select field.');
    if (element.multiple) return fail('multiple_select', 'Only single-selection fields are supported.');
    if (typeof value !== 'string') return fail('invalid_value', 'Choose a string value from the listed options.');
    const option = Array.from(element.options).find(item => item.value === value);
    if (!option) return fail('option_missing', 'This option does not exist. Read the page again.');
    if (option.disabled || option.parentElement?.matches('optgroup[disabled]')) return fail('option_disabled', 'The option is disabled.');
    const blocked = prepareInput(element);
    if (blocked) return blocked;
    element.focus({ preventScroll: true });
    Object.getOwnPropertyDescriptor(ownerWindow(element).HTMLSelectElement.prototype, 'value').set.call(element, value);
    element.dispatchEvent(new Event('input', { bubbles: true }));
    element.dispatchEvent(new Event('change', { bubbles: true }));
    return { ok: true, documentId, id: Number(id), dispatched: true, verified: element.value === value, effect: 'selection' };
  }

  function check(id, snapshotId, value) {
    status();
    const element = target(id, snapshotId);
    if (!isElement(element)) return element;
    const role = roleOf(element);
    if (!['checkbox', 'radio', 'switch'].includes(role)) return fail('not_checkable', 'Choose a checkbox, radio button, or switch.');
    if (![true, false, 'true', 'false'].includes(value)) return fail('invalid_value', 'Use true or false.');
    const desired = value === true || value === 'true';
    if (role === 'radio' && !desired) return fail('unsupported_action', 'Select another radio button to change the group.');
    const blocked = prepareInput(element);
    if (blocked) return blocked;
    const current = () => element.matches('input') ? element.checked : element.getAttribute('aria-checked') === 'true';
    if (current() !== desired) element.click();
    return { ok: true, documentId, dispatched: true, verified: current() === desired, effect: 'checked' };
  }

  function press(id, snapshotId, value, submit = false) {
    status();
    const element = target(id, snapshotId);
    if (!isElement(element)) return element;
    const manual = controlKind(element);
    if (manual) return fail('manual_signin_required', 'This field needs the user.');
    if (!['Enter', 'Escape', 'Tab', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Space'].includes(value))
      return fail('unsupported_key', 'Choose Enter, Escape, Tab, an arrow key, or Space.');
    if (value === 'Enter' && !submit) return fail('submit_required', 'Enter requires submit=true.');
    const blocked = prepareInput(element);
    if (blocked) return blocked;
    element.focus({ preventScroll: true });
    const key = value === 'Space' ? ' ' : value;
    const before = semantics(element);
    const options = { key, code: value, bubbles: true, cancelable: true };
    const allowed = element.dispatchEvent(new (ownerWindow(element).KeyboardEvent)('keydown', options));
    if (allowed && value === 'Enter' && submit && element.form) element.form.requestSubmit();
    if (allowed && value === 'Space' && ['checkbox', 'radio', 'switch'].includes(roleOf(element))) element.click();
    element.dispatchEvent(new (ownerWindow(element).KeyboardEvent)('keyup', options));
    return { ok: true, documentId, dispatched: true, verified: semantics(element) !== before,
      effect: semantics(element) !== before ? 'state_changed' : 'dispatched_unverified', expectsNavigation: Boolean(submit) };
  }

  function describeTarget(id, snapshotId) {
    status();
    const element = id === null ? null : target(id, snapshotId);
    if (element && !isElement(element)) return element;
    return { ok: true, documentId, origin: location.origin, name: element ? label(element) : document.title,
      href: element?.closest('a[href]')?.href || null, formAction: element?.form?.action || null,
      manual: element ? controlKind(element) : '', submits: Boolean(element?.form && element.matches('button:not([type=button]),input[type=submit]')) };
  }

  function act(action, id, snapshotId, value, submit = false) {
    const before = { ...status(), viewport: metrics(), openPopups: sections(roots(), popupSelector).length };
    if (action === 'click' && id !== null) {
      const detail = describeTarget(id, snapshotId);
      if (!detail.ok) return detail;
      if (detail.submits && !submit) return fail('submit_required', 'This control submits a form. Use submit=true only when requested.');
    }
    const operation = { click, type, select, check, press, scroll }[action];
    if (!operation) return fail('invalid_action', 'Choose a supported browser action.');
    const result = action === 'scroll' ? scroll(value, id, snapshotId) : operation(id, snapshotId, value, submit);
    if (!result.ok) return result;
    const after = { ...status(), viewport: metrics(), openPopups: sections(roots(), popupSelector).length };
    const effect = before.url !== after.url ? 'navigation' : after.openPopups > before.openPopups || result.expanded ? 'popup' :
      result.effect || (after.revision !== before.revision ? 'dom_changed' : 'dispatched_unverified');
    const verified = result.verified ?? (effect !== 'dispatched_unverified');
    return { ...result, action, status: verified ? 'observed' : 'dispatched', dispatched: result.dispatched ?? true,
      verified, effect, before, after };
  }

  const safe = operation => (...args) => {
    try { return operation(...args); }
    catch (_) { return fail('page_action_failed', 'The page could not complete this action. Read the page again.'); }
  };
  observe(document);
  const bridge = Object.freeze({ version: 6, document, documentId,
    snapshot: safe(snapshot), condition: safe(condition), click: safe(click), type: safe(type), select: safe(select),
    check: safe(check), press: safe(press), scroll: safe(scroll), act: safe(act), describeTarget: safe(describeTarget),
    invalidate: () => { latestSnapshot = null; }, status: safe(status) });
  Object.defineProperty(window, '__dshBrowser', { value: bridge, configurable: true });
  return JSON.stringify(status());
})()
