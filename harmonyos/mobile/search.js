// Public snippets only. Do not construct a document, load images, or execute provider markup.
function webQuery(raw) {
  if (typeof raw!=='string' || !raw.trim() || raw.length>220 || /[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069\uD800-\uDFFF]/u.test(raw))
    throw Error('请输入 1 至 220 个字符的搜索词');
  return raw.trim();
}
function sourceUrl(raw) {
  if (typeof raw!=='string' || raw.length>2048 || !/^https:\/\//i.test(raw) || /[\x00-\x20\\]/.test(raw)) return;
  try {
    const url = new URL(raw);
    if (url.protocol!=='https:' || url.username || url.password || url.port || !url.hostname.includes('.') ||
        !/^[a-z0-9.-]+\.[a-z]{2,}$/i.test(url.hostname) || /\.(local|internal|localhost|lan|home|onion)$/i.test(url.hostname)) return;
    return url;
  } catch {}
}
function resultText(markup) {
  const entities={amp:'&',quot:'"',apos:"'",lt:'<',gt:'>',nbsp:' '};
  return markup.replace(/<[^>]{0,1000}>/g,'').replace(/&(#(?:x[0-9a-f]{1,6}|\d{1,7})|amp|quot|apos|lt|gt|nbsp);/gi,(_,name)=>{
    if(name[0]!=='#')return entities[name.toLowerCase()];
    const code=name[1].toLowerCase()==='x'?parseInt(name.slice(2),16):Number(name.slice(1));
    return code<=0x10ffff && !(code>=0xd800 && code<=0xdfff) ? String.fromCodePoint(code) : '';
  }).replace(/[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]/g,' ').replace(/\s+/g,' ').trim();
}
function webResults(html) {
  if (typeof html!=='string' || html.length>524288) throw Error('搜索响应不完整');
  const items=[], seen=new Set();
  const rows=html.split(/<a\b[^>]{0,2048}?class=["']result__a["']/i).slice(1,30);
  for (const row of rows) {
    const first=row.slice(0,5500).match(/^[^>]*?href=["']([^"']+)["'][^>]*>([\s\S]{1,1500}?)<\/a>/i);
    if (!first) continue;
    let link=resultText(first[1]);
    try {
      const url=new URL(link,'https://duckduckgo.com');
      if (url.hostname==='duckduckgo.com' && url.pathname==='/l/') link=url.searchParams.get('uddg');
    } catch {continue;}
    const url=sourceUrl(link), title=resultText(first[2]).slice(0,200);
    if (!url || !title || seen.has(url.href) || /(^|\.)duckduckgo\.com$/i.test(url.hostname)) continue;
    const snippet=row.slice(0,14000).match(/class=["']result__snippet["'][^>]*>([\s\S]{1,5000}?)<\/a>/i)?.[1]||'';
    items.push({title,url:url.href,snippet:resultText(snippet).slice(0,440)});seen.add(url.href);
    if(items.length>=8)break;
  }
  if (!items.length && !/no-results__|No results found for/i.test(html)) throw Error('搜索服务暂未返回可用结果，请稍后重试');
  return items;
}

// The Agent advertises one search tool. Match its routes to the native endpoint allowlist.
function publicRoutes(term) {
  const plan=publicPlugin.parseQuery(webQuery(term));
  const routes=publicPlugin.publicSearchRoutes(plan.wire,plan);
  const allowed=new Set(['iana','mdn','npm','ddg','bing','bingNews']);
  const list=routes.filter(r=>allowed.has(r.id));
  if (!list.some(r=>r.id==='ddg')) list.splice(1,0,publicPlugin.publicSearchRoutes(plan.wire).find(r=>r.id==='ddg'));
  const selected=list.slice(0,2);
  return {plan,selected};
}
function engineList(term) {return publicRoutes(term).selected.map(r=>r.label).join('、');}
function rssResults(raw) {
  const field=(body,key)=>{
    const match=body.match(new RegExp('<'+key+'(?: [^>]*)?>([\\s\\S]*?)</'+key+'>','i'));
    return match?resultText(match[1].replace(/^<!\[CDATA\[([\s\S]*)\]\]>$/,'$1')):'';
  };
  return raw.split(/<item\b[^>]*>/i).slice(1,31).map(v=>{
    const item=v.split('</item>')[0];
    const date=Date.parse(field(item,'pubDate'));
    return {url:field(item,'link'),title:field(item,'title'),snippet:field(item,'description'),
      ...(Number.isFinite(date)?{publishedAt:new Date(date).toISOString()}: {})};
  });
}
async function searchPublic(term, request, signal) {
  const {plan,selected}=publicRoutes(term);
  let lastError,empty=false;
  for (const route of selected) {
    signal?.throwIfAborted();
    try {
      const address=publicPlugin.publicSearchUrl(route.id,route.endpoint,plan.wire);
      if (!address) continue;
      const q=route.id==='iana'?'':new URL(address).searchParams.get(route.id==='npm'?'text':'q');
      const raw=await request(route.id,q,signal);
      signal?.throwIfAborted();
      if (typeof raw!=='string' || raw.length>524288) throw Error('未取得完整搜索结果。');
      const plain=value=>typeof value==='string'?resultText(value):'';
      let rows;
      if (route.id==='ddg') {
        rows=publicPlugin.duckResults(raw,plain);
        if (!rows.length) rows=webResults(raw);
      } else if (route.id==='iana') rows=publicPlugin.ianaHelpResults(raw,plain);
      else if (route.format==='json') rows=publicPlugin.catalogueResults(route,JSON.parse(raw),plain);
      else if (/<rss\b/i.test(raw)) rows=rssResults(raw);
      if(!rows) throw Error('搜索服务响应格式有变');
      const sources=rows.filter(row=>sourceUrl(row.url) && row.title);
      const ranked=publicPlugin.rankSearchResults({sources},8,plan).sources;
      if (ranked.length) return ranked.map(row=>({...row,engine:route.label}));
      empty=true;
    } catch(error) { signal?.throwIfAborted(); lastError=error; }
  }
  if (!empty && lastError) throw Error('暂时无法获取公开搜索结果，请稍后重试。');
  return [];
}

// These are generic descriptions, never extra names, domains or user data. Keep quoted
// phrases, filters, dates and exclusions intact. Only simplify a well-identified subject.
const searchHints=new Set(['概述','简介','介绍','官方文档','文档','官网','官方网站','官方','使用指南',
  'overview','documentation','docs','official','website','guide','introduction']);
function topicQuery(term) {
  if (/["“”:]|(?:^|\s)-/.test(term)) return term;
  const topic=term.split(/\s+/u), count=topic.length;
  // Only trim the trailing request for a description. Preserve names such as Google Docs API.
  while (topic.length>2 && searchHints.has(topic.at(-1).toLowerCase())) topic.pop();
  return topic.length<count && topic.every(p=>/\p{L}/u.test(p))
    ? topic.join(' ') : term;
}
function searchQuestion(session) {
  const last=session.messages.at(-1);
  return last?.role==='user' ? last.content.split('\n[附件：')[0].toLowerCase() : '';
}
// Narrow optional model expansions to the user's terms. Never broaden explicit filters or phrases.
function searchTopic(term,session,queries) {
  const safe=searchPermission(term,session);
  let query=topicQuery(term);
  if (/["“”:]|(?:^|\s)-/.test(term)) return {query,safe};
  if (!safe) {
    const question=searchQuestion(session);
    const shared=query.split(/\s+/u).filter(p=>/^[\p{L}\p{N}+#._-]+$/u.test(p) &&
      question.includes(p.toLowerCase()) && !searchHints.has(p.toLowerCase()));
    if (!shared.some(p=>/\p{L}/u.test(p) && p.length>=2) || shared.join('').length<4)
      return {query,safe:false};
    query=shared.join(' ');
    if (!searchPermission(query,session)) return {query:term,safe:false};
  }
  // If a model issues two searches for the same words in a different order,
  // return the actual earlier query and do not send a second request.
  const key=q=>q.toLowerCase().split(/\s+/u).sort().join(' ');
  for (const [previous,results] of queries) {
    if (results.length && key(previous)===key(query)) return {query:previous,safe:true};
  }
  return {query,safe:true};
}
// Only words already in the question plus fixed generic descriptions may be sent automatically.
function searchPermission(term,session) {
  if (/\{\{DSH_VALUE_|\b(?:[\w-]+\.)+(?:local|lan|internal|home)\b|(?:^|[\s[/])(?:f[cd][0-9a-f]{2}:|fe[89ab][0-9a-f]:|::1\b)|\b(?:bearer\s+\S+|169\.254\.)/i.test(term))
    throw Error('搜索词疑似包含隐私内容，请只保留公开关键词。');
  const masked=vault().maskText(term);
  if (masked!==term || /(?:[\w.+-]+@[\w.-]+\.[a-z]+|[\uE000-\uF8FF]|\b(?:bearer|password|api[_ -]?key|token)\s*[:=]|(?:\d[ -]?){10,}|\b(?:localhost|127\.|10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.)|(?:[a-z]:[\\/]|\/data\/|\/Users\/|\/home\/)|\b(?:sk-|ghp_|github_pat_)[\w-]{8,})/i.test(term))
    throw Error('搜索词疑似包含隐私内容，请只保留公开关键词。');
  const question=searchQuestion(session);
  if (/(?:不要|不允许|禁止|不准|无需|不必|别)(?:再|去|进行|使用|上网)?(?:联网|上网|搜索|检索|外发)|\b(?:do not|don.t|never|no) (?:search|browse|web|internet)\b/i.test(question))
    throw Error('本轮用户要求不联网。');
  const words=term.toLowerCase().match(/[\p{Script=Han}]+|[\p{Script=Latin}\p{N}]+|[\p{L}]+/gu)||[];
  if (!words.length || /[?=&%\\@]/.test(term)) return false;
  if (words.every(w=>question.includes(w))) return true;
  // A descriptor may be added as a separate word, never as part of a URL or identifier.
  const topic=term.toLowerCase().split(/\s+/u).filter(w=>!searchHints.has(w));
  return topic.some(w=>/\p{L}/u.test(w)) && topic.every(w=>question.includes(w));
}
