"use strict";

const element = (id) => document.getElementById(id);
const scope = () => element("scope").value.trim();
const conversation = () => element("conversation").value.trim();
const scoped = (extra = {}) => new URLSearchParams({scope_id: scope(), conversation_id: conversation(), ...extra});
const locationBody = () => ({scope_id: scope(), conversation_id: conversation()});
let activePanel = "chat";
let activeStream;
let settings;
let surface;
let editing;

function add(parent, tag, text, className) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (className) node.className = className;
  parent.append(node);
  return node;
}

function button(parent, label, action) {
  const node = add(parent, "button", label);
  node.type = "button";
  node.addEventListener("click", () => run(action));
  return node;
}

function notice(text, error = false) {
  element("notice").textContent = text;
  element("notice").classList.toggle("error", error);
}

async function run(action) {
  notice("");
  try { await action(); }
  catch (error) { notice(error.message, true); }
}

function listen(id, event, action) {
  element(id).addEventListener(event, (event) => run(() => action(event)));
}

async function api(path, body, method = body === undefined ? "GET" : "POST") {
  const response = await fetch(`/v1${path}`, {
    method,
    ...(body === undefined ? {} : {headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)}),
  });
  if (!response.ok) {
    const data = await response.json().catch(() => ({}));
    const error = new Error(data.message || `请求失败 ${response.status}`);
    error.code = data.code;
    throw error;
  }
  return response.status === 204 || !response.headers.get("content-type") ? undefined : response.json();
}

function pretty(node, value) { add(node, "pre", JSON.stringify(value, null, 2)); }

function bubble(role, content, meta = "") {
  const list = element("messages");
  const card = add(list, "article", undefined, `bubble ${role}`);
  add(card, "small", `${role === "user" ? "用户" : role === "assistant" ? "回复" : "工具"}${meta ? ` · ${meta}` : ""}`);
  const text = add(card, "p", content);
  list.scrollTop = list.scrollHeight;
  return text;
}

async function loadHistory(cursor) {
  if (activeStream) return;
  const list = element("messages");
  const page = await api(`/messages?${scoped(cursor ? {cursor} : {})}`);
  if (!cursor) list.replaceChildren();
  else list.querySelector("[data-page]")?.remove();
  for (const message of page.items) bubble(message.role, message.content, `${message.state} · ${message.id}`);
  if (page.next_cursor) button(list, "读取后续消息", () => loadHistory(page.next_cursor)).dataset.page = "true";
}

listen("chat-form", "submit", async (event) => {
  event.preventDefault();
  if (activeStream) return;
  const input = element("chat-input").value;
  if (!input.trim()) return;
  const request = {
    ...locationBody(), input, incognito: element("incognito").checked,
    include_fiction: element("fiction-chat").checked,
    kind: element("explicit").checked ? "explicit_memory" : "text",
  };
  activeStream = new AbortController();
  element("stop").disabled = false;
  element("chat-form").querySelector("[type=submit]").disabled = true;
  element("chat-input").value = "";
  let reply;
  try {
    const response = await fetch("/v1/chat/completions", {
      method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(request),
      signal: activeStream.signal,
    });
    if (!response.ok) throw new Error((await response.json()).message || `请求失败 ${response.status}`);
    bubble("user", input, request.incognito ? "无痕" : request.kind === "explicit_memory" ? "明确记住" : "");
    reply = bubble("assistant", "", request.incognito ? "无痕" : "");
    let finished = false;
    await readEvents(response, (name, data) => {
      if (name === "delta") {
        reply.textContent += data.text;
        element("messages").scrollTop = element("messages").scrollHeight;
      }
      if (name === "context") renderContext(data.context);
      if (name === "error") throw new Error(data.message);
      if (name === "done") {
        finished = true;
        notice(data.mock ? "本地模拟回复已完成" : "回复已完成");
      }
    });
    if (!finished) throw new Error("流在收到完成确认前中断");
  } catch (error) {
    if (error.name === "AbortError") notice("已停止接收");
    else {
      if (!reply) element("chat-input").value = input;
      throw error;
    }
  } finally {
    activeStream = undefined;
    element("stop").disabled = true;
    element("chat-form").querySelector("[type=submit]").disabled = false;
  }
});

element("stop").addEventListener("click", () => activeStream?.abort());

async function readEvents(response, callback) {
  const stream = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  try {
    while (true) {
      const {value, done} = await stream.read();
      buffer += decoder.decode(value, {stream: !done});
      const records = buffer.split(/\r?\n\r?\n/);
      buffer = records.pop();
      for (const record of records) {
        let name = "message";
        const data = [];
        for (const line of record.split(/\r?\n/)) {
          if (line.startsWith("event:")) name = line.slice(6).trim();
          if (line.startsWith("data:")) data.push(line.slice(5).trimStart());
        }
        if (data.length) callback(name, JSON.parse(data.join("\n")));
      }
      if (done) break;
    }
  } finally {
    await stream.cancel().catch(() => {});
    stream.releaseLock();
  }
}

function sourceLink(parent, id) { button(parent, `原文 ${id}`, () => source(id)); }

async function source(id) {
  const message = await api(`/messages/${encodeURIComponent(id)}?${scoped()}`);
  const panel = element("source-view");
  panel.replaceChildren();
  add(panel, "h2", "原始消息");
  add(panel, "small", `${message.conversation_id} · #${message.seq} · ${message.kind} · ${new Date(message.created_at).toLocaleString()}`);
  add(panel, "pre", message.content);
  button(panel, "更正原文", async () => {
    const content = window.prompt("更正内容", message.content);
    if (content === null || content === message.content) return;
    await api(`/messages/${encodeURIComponent(id)}?${scoped()}`, {expected_revision: message.revision, content}, "PATCH");
    await source(id);
    notice("原文已更正，关联内容将重新整理");
  });
  if (message.revision > 1) button(panel, "原文更正历史",async () => {
    const revisions = await api(`/messages/${encodeURIComponent(id)}/revisions?${scoped()}`);
    const list = add(panel,"div");
    if (!revisions.items.length) add(list,"p","没有原文更正记录");
    for (const revision of revisions.items) {
      const entry = add(list,"details",undefined,"note");
      add(entry,"summary",`版本 ${revision.message.revision} · ${new Date(revision.replaced_at).toLocaleString()}`);
      add(entry,"pre",revision.message.content);
    }
  });
  button(panel, "彻底删除原文", async () => {
    if (!window.confirm("删除这条原文及关联派生内容？")) return;
    await api(`/messages/${encodeURIComponent(id)}?${scoped()}`, undefined, "DELETE");
    panel.replaceChildren();
    notice("原文已删除");
  });
  panel.scrollIntoView({block: "nearest"});
}

listen("search-form", "submit", async (event) => {
  event.preventDefault();
  const from = element("search-from").value;
  const to = element("search-to").value;
  const tag = element("search-tag").value.trim();
  const results = await api("/memory/search", {
    scope_id: scope(), query: element("search-input").value.trim(),
    filters: {include_fiction: element("search-fiction").checked,
      ...(from ? {from: new Date(`${from}T00:00:00`).getTime()} : {}),
      ...(to ? {to: new Date(`${to}T23:59:59.999`).getTime()} : {}), ...(tag ? {tag} : {})},
  });
  const host = element("search-results");
  host.replaceChildren();
  if (!results.items.length) add(host, "p", "没有匹配记录");
  for (const hit of results.items) {
    const item = add(host, "article");
    add(item, "strong", hit.title);
    add(item, "p", hit.summary);
    add(item, "small", `${hit.reality} · ${hit.reason} · ${hit.score.toFixed(4)} · ${hit.path.join(" / ")}`);
    const links = add(item, "div", undefined, "controls");
    if (hit.kind === "node") button(links, "展开目录", () => volumes(hit.id));
    for (const id of hit.source_ids.slice(0, 2)) sourceLink(links, id);
  }
});

function nodeCard(host, node) {
  const card = add(host, "details", undefined, "note");
  add(card, "summary", node.title);
  add(card, "p", node.summary);
  add(card, "small", `${node.reality} · ${node.rule_version} · ${node.topics.join(" / ")}`);
  const items = add(card, "div");
  if (node.has_children) {
    card.addEventListener("toggle", () => {
      if (card.open && !items.childElementCount) run(() => volumes(node.id, items));
    });
  }
  button(card, "定位原文", async () => {
    const target = element("source-view");
    target.replaceChildren();
    await sourcePage(node.id,target);
    target.scrollIntoView({block:"nearest"});
  });
}

async function sourcePage(node, host, cursor) {
  const page = await api(`/library/nodes/${encodeURIComponent(node)}/source?${scoped(cursor ? {cursor} : {})}`);
  for (const item of page.items) {
    const article = add(host,"article");
    add(article,"p",item.content);
    sourceLink(article,item.id);
  }
  if (page.next_cursor) {
    const more = button(host,"更多来源",async () => { more.remove(); await sourcePage(node,host,page.next_cursor); });
  }
}

async function volumes(id = "root", host = element("library-tree"), params = {}) {
  const page = await api(`/library/nodes/${encodeURIComponent(id)}/children?${scoped(params)}`);
  if (!params.cursor) host.replaceChildren();
  if (!page.items.length && !params.cursor) add(host, "p", "暂无目录节点");
  for (const node of page.items) nodeCard(host,node);
  if (page.next_cursor) {
    const more = button(host, "更多节点", async () => { more.remove(); await volumes(id,host,{...params,cursor:page.next_cursor}); });
  }
}

async function listIndex(kind) {
  const host = element("library-tree");
  host.replaceChildren();
  await indexPage(kind,host);
}

async function indexPage(kind, host, cursor) {
  const page = await api(`/library/${kind}?${scoped(cursor ? {cursor} : {})}`);
  if (!page.items.length && !cursor) add(host, "p", "暂无目录记录");
  for (const item of page.items) {
    if (kind === "topics") button(host, `${item.name} · ${item.nodes}`, () => volumes("root",host,{topic:item.name}));
    else button(host, `${item.year_month} · ${item.count}`, async () => {
      const from = new Date(`${item.year_month}-01T00:00:00Z`);
      const to = new Date(from);
      to.setUTCMonth(to.getUTCMonth()+1);
      host.replaceChildren();
      await timelinePage(host, from.getTime(), to.getTime()-1);
    });
  }
  if (page.next_cursor) {
    const more = button(host, "更多目录", async () => { more.remove(); await indexPage(kind,host,page.next_cursor); });
  }
}

async function timelinePage(host,from,to,cursor) {
  const page = await api("/memory/timeline", {scope_id:scope(), from,to,...(cursor ? {cursor} : {})});
  for (const node of page.items) nodeCard(host,node);
  if (page.next_cursor) {
    const more = button(host, "更多卷", async () => { more.remove(); await timelinePage(host,from,to,page.next_cursor); });
  }
}

async function showMemories(cursor) {
  const host = element("library-tree");
  const page = await api(`/memories?${scoped(cursor ? {cursor} : {})}`);
  if (!cursor) host.replaceChildren();
  for (const memory of page.items) {
    const card = add(host, "article");
    add(card, "p", memory.content);
    add(card, "small", `${memory.memory_type} · ${memory.reality} · ${memory.state}`);
    const actions = add(card, "div", undefined, "controls");
    for (const id of memory.source_ids.slice(0,2)) sourceLink(actions,id);
    const path = `/memories/${encodeURIComponent(memory.id)}?${scoped()}`;
    if (memory.state !== "superseded") {
      button(actions, memory.pinned ? "解除核心锁定" : "设为核心记忆",async () => { await api(path,{pinned:!memory.pinned},"PATCH"); await showMemories(); });
      button(actions, memory.state === "muted" ? "允许召回" : "暂停主动召回",async () => { await api(path,{mute:memory.state !== "muted"},"PATCH"); await showMemories(); });
      button(actions, "更正记忆",async () => {
        const content = window.prompt("更正内容",memory.content);
        if (content === null || content === memory.content) return;
        await api(path,{content},"PATCH");
        await showMemories();
      });
      if (memory.state === "active") button(actions,"提升到表层",async () => {
        const current = await api(`/surface?${scoped()}`);
        await api(`/surface?${scoped()}`,{
          expected_revision:current.surface.revision,reason:"用户从深层提升",
          operations:[{op:"append",entry:{section:"来自记忆图书馆",text:memory.content,
            source_refs:memory.source_ids,kind:memory.reality}}],
        },"PATCH");
        notice("已保留来源并加入表层记忆");
      });
    }
    button(actions, "忘记派生记忆",async () => {
      if (!window.confirm("要移除这条派生记忆吗？")) return;
      await api(path,undefined,"DELETE");
      await showMemories();
    });
  }
  if (!page.items.length && !cursor) add(host, "p", "暂无独立记忆");
  if (page.next_cursor) {
    const more = button(host,"更多记忆",async () => { more.remove(); await showMemories(page.next_cursor); });
  }
}

listen("show-volumes","click",() => volumes());
listen("show-topics","click",() => listIndex("topics"));
listen("show-calendar","click",() => listIndex("calendar"));
listen("show-memories","click",() => showMemories());

async function loadSurface() {
  const data = await api(`/surface?${scoped()}`);
  displaySurface(data);
}

function displaySurface(data) {
  surface = data.surface;
  const stats = data.stats;
  element("surface-budget").textContent = `版本 ${surface.revision} · ${stats.tokens} / ${stats.limit} token · 剩余 ${stats.remaining} · ${stats.used_percent}%`;
  element("surface-auto").checked = surface.auto_edit;
  const host = element("surface-list");
  host.replaceChildren();
  for (const entry of surface.entries) {
    const item = add(add(host,"li"),"article");
    add(item,"strong",entry.section);
    add(item,"p",entry.text);
    const actions = add(item,"div",undefined,"controls");
    if (!entry.locked) {
      button(actions,"编辑",() => {
        editing = entry.entry_id;
        element("note-section").value = entry.section;
        element("note-text").value = entry.text;
        element("note-sources").value = entry.source_refs.join(", ");
        element("note-save").textContent = "保存笔记";
        element("note-reset").hidden = false;
        element("note-text").focus();
      });
      button(actions,"归档",() => patchNotes([{op:"archive",entry_id:entry.entry_id}],"用户归档"));
      button(actions,"彻底删除",() => {
        if (window.confirm("清除这条笔记及关联版本吗？")) return patchNotes([{op:"delete",entry_id:entry.entry_id,purge:true}],"用户删除");
      });
    }
    button(actions,entry.locked ? "解锁" : "锁定",() => patchNotes([{op:"lock",entry_id:entry.entry_id,locked:!entry.locked}],"用户更新锁定"));
  }
  if (!surface.entries.length) add(host,"li","暂无表层笔记");
}

async function patchNotes(operations,reason) {
  const data = await api(`/surface?${scoped()}`,{expected_revision:surface.revision,reason,operations},"PATCH");
  displaySurface(data);
}

function resetNote() {
  editing = undefined;
  element("note-text").value = "";
  element("note-sources").value = "";
  element("note-save").textContent = "添加笔记";
  element("note-reset").hidden = true;
}

listen("surface-auto","change",() => patchNotes([{op:"auto_edit",enabled:element("surface-auto").checked}],"用户更新自主笔记权限"));
listen("note-reset","click",resetNote);
listen("surface-form","submit",async (event) => {
  event.preventDefault();
  const entry = {section:element("note-section").value,text:element("note-text").value,
    source_refs:element("note-sources").value.split(",").map((id) => id.trim()).filter(Boolean),kind:"opinion"};
  await patchNotes([editing ? {op:"edit",entry_id:editing,entry} : {op:"append",entry}],"用户编辑笔记");
  resetNote();
});

listen("revisions","click",async () => {
  const data = await api(`/surface/revisions?${scoped()}`);
  const host = element("surface-revisions");
  host.replaceChildren();
  for (const revision of data.items) {
    const card = add(host,"details",undefined,"note");
    add(card,"summary",`${revision.revision} · ${revision.reason} · ${revision.actor}`);
    const current = new Map(surface.entries.map((entry) => [entry.entry_id, entry]));
    const old = new Map(revision.snapshot.entries.map((entry) => [entry.entry_id,entry]));
    const diff = [];
    for (const [id,entry] of old) {
      if (JSON.stringify(entry) !== JSON.stringify(current.get(id))) diff.push({原版本:entry,当前:current.get(id)});
    }
    for (const [id,entry] of current) if (!old.has(id)) diff.push({新增:entry});
    pretty(card,diff);
    button(card,"回滚到此版",async () => {
      const data = await api(`/surface/rollback?${scoped()}`,{
        expected_revision:surface.revision,to_revision:revision.revision,reason:"用户回滚笔记",
      });
      displaySurface(data);
      host.replaceChildren();
    });
  }
});

function renderContext(context) {
  const host = element("context-output");
  host.replaceChildren();
  add(host,"h2","Token 分区");
  pretty(host,context.token_breakdown);
  if (context.warnings.length) add(host,"p",context.warnings.join(" · "));
  const trace = add(host,"details",undefined,"note");
  add(trace,"summary","召回来源和取舍");
  pretty(trace,context.recall_trace);
  const content = add(host,"details",undefined,"note");
  add(content,"summary","组装消息");
  pretty(content,context.messages);
}

listen("context-form","submit",async (event) => {
  event.preventDefault();
  if (!settings) await loadSettings();
  renderContext(await api("/context/build", {...locationBody(),current_input:element("context-input").value,model_profile:settings.profile}));
});

async function loadJobs() {
  const [stats, data] = await Promise.all([api(`/stats?${scoped()}`),api(`/jobs?${scoped()}`)]);
  element("archive-window").textContent = `B ${stats.window.budget} · T ${stats.archive.active_tokens} · 触发 ${stats.window.high} · 保护 ${stats.window.low} · 待归档 ${stats.archive.pending_messages} 条 / ${stats.archive.pending_tokens} token`;
  const host = element("jobs");
  host.replaceChildren();
  if (!data.items.length) add(host,"p","暂无压缩任务");
  for (const job of data.items) {
    const entry = add(host,"article");
    add(entry,"strong",`${job.state} · ${job.conversation_id} #${job.range.from_seq}–${job.range.to_seq}`);
    add(entry,"p",`分片 ${job.validated_parts}/${job.parts} · 尝试 ${job.attempts} · ${job.before_tokens} → ${job.retained_tokens} token${job.last_error ? ` · ${job.last_error}` : ""}`);
    if (["retry_wait","cancelled","failed"].includes(job.state)) button(entry,"重试",async () => {
      await api(`/jobs/${job.id}/retry?${scoped()}`,{});
      await loadJobs();
    });
    if (["queued","running","retry_wait","staged","validated"].includes(job.state)) button(entry,"取消",async () => {
      await api(`/jobs/${job.id}/cancel?${scoped()}`,{});
      await loadJobs();
    });
  }
}

listen("queue","click",async () => {
  const result = await api("/jobs/compact",locationBody());
  await loadJobs();
  notice(`归档任务 ${result.job_id}`);
});
listen("refresh-archive","click",loadJobs);
listen("fixture","click",async () => {
  const location = await api(`/stats?${scoped()}`);
  const sample = `lab-${Date.now()}`;
  const conversation_id = "sample";
  element("scope").value = sample;
  element("conversation").value = conversation_id;
  for (let turn = 0; turn < 10; turn++) {
    const turn_id = `turn-${turn}`;
    const content = turn === 0 ? "南山咖啡样本。联络员在杭州灵隐路见面。" : `合成测试轮次 ${turn}。`;
    const padding = " sample archive context".repeat(Math.ceil(location.window.budget / 190));
    for (const role of ["user","assistant"]) {
      await api("/messages",{id:`${turn_id}-${role}`,scope_id:sample,conversation_id,turn_id,
        role,content:`${content}${padding}`,kind:"text",complete_turn:role === "assistant"});
    }
  }
  await loadJobs();
  notice(`在 ${sample} 写入 20 条合成消息`);
});

const roles = [["chat","聊天"],["memory","后台整理"],["embedding","向量"]];
function providerFields() {
  const host = element("provider-settings");
  for (const [role,title] of roles) {
    const fieldset = add(host,"fieldset");
    add(fieldset,"legend",title);
    const row = add(fieldset,"div",undefined,"controls");
    const label = add(row,"label","模式 ");
    const select = add(label,"select");
    select.id = `${role}-mode`;
    for (const [value,text] of [["disabled","关闭"],["mock","本地模拟"],["openai","OpenAI 兼容"]]) {
      if (role === "embedding" && value === "mock") continue;
      add(select,"option",text).value = value;
    }
    for (const [name,title,type] of [["base_url","接口","url"],["model","模型","text"],["key","密钥（本次运行）","password"]]) {
      const input = add(add(row,"label",title),"input");
      input.id = `${role}-${name}`;
      input.type = type;
      if (type === "password") input.autocomplete = "new-password";
    }
    const consent = add(row,"label");
    const check = add(consent,"input");
    check.type = "checkbox";
    check.id = `${role}-external`;
    add(consent,"span","允许向该外部接口发送数据");
    if (role === "embedding") {
      const dimension = add(add(row,"label","维度"),"input");
      dimension.id = "embedding-dimension";
      dimension.type = "number";
      dimension.min = "0";
      dimension.max = "8192";
    }
  }
}

async function loadSettings() {
  const fields = element("settings-fields");
  fields.disabled = true;
  try {
    const [current, privacy] = await Promise.all([api("/settings"), api(`/settings/conversation?${scoped()}`)]);
    displaySettings(current);
    element("background").checked = privacy.allow_background;
  } finally {
    fields.disabled = !settings;
  }
}

function displaySettings(current) {
  settings = current.settings;
  element("mode").textContent = `聊天 ${modeName(settings.chat.mode)} · 归档 ${modeName(settings.memory.mode)} · ${current.tokenizer.exact_text_tokenizer ? "外部 tokenizer" : "保守估算"}`;
  element("rules-version").textContent = `${current.rules.version} · ${current.rules.hash.slice(0,16)}`;
  element("capacity").value = settings.profile.context_limit;
  element("schedule").value = settings.archive.schedule;
  element("advanced-settings").value = JSON.stringify(settings,null,2);
  for (const [role] of roles) {
    const config = settings[role];
    element(`${role}-mode`).value = config.mode;
    element(`${role}-base_url`).value = config.base_url;
    element(`${role}-model`).value = config.model;
    element(`${role}-external`).checked = config.allow_external;
    element(`${role}-key`).value = "";
  }
  element("embedding-dimension").value = settings.embedding.embedding_dimension;
}

function modeName(mode) { return {disabled:"关闭",mock:"本地模拟",openai:"OpenAI 兼容"}[mode] || mode; }

listen("settings-form","submit",async (event) => {
  event.preventDefault();
  const advanced = element("apply-advanced").checked;
  const next = advanced ? JSON.parse(element("advanced-settings").value) : structuredClone(settings);
  const write_credentials = {};
  if (!advanced) {
    next.profile.context_limit = Number(element("capacity").value);
    next.archive.schedule = element("schedule").value;
  }
  for (const [role] of roles) {
    if (!advanced) {
      const config = next[role];
      for (const name of ["mode","base_url","model"]) config[name] = element(`${role}-${name}`).value.trim();
      config.allow_external = element(`${role}-external`).checked;
    }
    const key = element(`${role}-key`).value;
    if (key) write_credentials[role] = key;
  }
  if (!advanced) next.embedding.embedding_dimension = Number(element("embedding-dimension").value);
  await api("/settings",{settings:next,write_credentials},"PATCH");
  await api("/settings/conversation",{...locationBody(),allow_background:element("background").checked},"PATCH");
  element("apply-advanced").checked = false;
  await loadSettings();
  notice("本机设置已保存");
});

async function loadStats() {
  const stats = await api(`/stats?${scoped()}`);
  const host = element("stats-summary");
  host.replaceChildren();
  for (const [label,value] of [["可执行文件字节",stats.executable_bytes],["数据库字节",stats.database_bytes],
    ["WAL 字节",stats.wal_bytes],["原文条数",stats.database.messages],["卷",stats.database.volumes],["独立记忆",stats.database.memories]]) {
    add(host,"dt",label);
    add(host,"dd",String(value ?? "未知"));
  }
  element("stats-output").textContent = JSON.stringify(stats.database.providers,null,2);
}

listen("refresh-stats","click",loadStats);
listen("export","click",async () => {
  const bundle = await api("/export",locationBody());
  const url = URL.createObjectURL(new Blob([JSON.stringify(bundle,null,2)],{type:"application/json"}));
  const link = document.createElement("a");
  link.download = `SugarDot-Memory-${scope()}.json`;
  link.href = url;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url),1000);
  notice("已生成作用域导出");
});
listen("import","click",async () => {
  const file = element("import-file").files[0];
  if (!file) throw new Error("请选择导出文件");
  const bundle = JSON.parse(await file.text());
  await api("/import",{scope_id:scope(),bundle});
  await loadStats();
  notice("作用域已导入");
});
listen("backup","click",async () => {
  const result = await api("/backup",{});
  notice(`本机备份已创建：${result.path}`);
});
listen("index","click",async () => {
  const result = await api("/memory/embeddings/index",{...locationBody(),limit:16});
  notice(`已更新 ${result.indexed} 条向量`);
});

async function showPanel(panel) {
  activePanel = panel;
  for (const control of document.querySelectorAll("nav button")) {
    element(control.dataset.panel).hidden = panel !== control.dataset.panel;
    if (panel === control.dataset.panel) control.setAttribute("aria-current","page");
    else control.removeAttribute("aria-current");
  }
  const loaders = {chat:loadHistory,library:() => volumes(),surface:loadSurface,archive:loadJobs,settings:loadSettings,stats:loadStats};
  if (loaders[panel]) await loaders[panel]();
}

for (const control of document.querySelectorAll("nav button")) control.addEventListener("click",() => run(() => showPanel(control.dataset.panel)));
for (const id of ["scope","conversation"]) {
  listen(id,"change",() => { resetNote(); return showPanel(activePanel); });
}
providerFields();
run(async () => { await Promise.all([loadSettings(),loadHistory()]); });
