// Shared by the search plugin and the Android privacy transport. No network access here.
// Only these exact URLs may receive a query, and only after the privacy pass.
const engines = {
  bing: { label: 'Bing', urls: ['https://cn.bing.com/search?format=rss', 'https://www.bing.com/search?format=rss'] },
  so360: { label: '360', urls: ['https://m.so.com/s', 'https://www.so.com/s'], html: true },
  ddg: { label: 'DuckDuckGo', urls: ['https://html.duckduckgo.com/html/'], html: true },
  bingNews: { label: 'Bing 新闻', urls: ['https://www.bing.com/news/search?format=rss'] },
  googleNews: { label: 'Google 新闻', urls: ['https://news.google.com/rss/search?hl=zh-CN&gl=CN&ceid=CN:zh-Hans',
    'https://news.google.com/rss/search?hl=en-US&gl=US&ceid=US:en'] },
  wikipedia: { label: 'Wikipedia', urls: ['https://zh.wikipedia.org/w/rest.php/v1/search/page?limit=10',
    'https://en.wikipedia.org/w/rest.php/v1/search/page?limit=10'], host: 'wikipedia.org', terms: ['wikipedia', '维基百科', '百科'] },
  github: { label: 'GitHub', urls: ['https://api.github.com/search/repositories?per_page=10'],
    host: 'github.com', terms: ['github', '开源项目', '开源仓库'] },
  npm: { label: 'npm', urls: ['https://registry.npmjs.org/-/v1/search?size=10'], param: 'text', host: 'npmjs.com', terms: ['npm'] },
  crossref: { label: 'Crossref', urls: ['https://api.crossref.org/works?rows=10&select=DOI,title,published,container-title'],
    param: 'query.bibliographic', host: 'doi.org', terms: ['crossref', '论文', '学术论文', 'paper', 'papers'] },
  stackoverflow: { label: 'Stack Overflow', urls: ['https://api.stackexchange.com/2.3/search/advanced?site=stackoverflow&order=desc&sort=relevance&pagesize=10'],
    host: 'stackoverflow.com', terms: ['stackoverflow'] },
}

const onHost = (host, suffix) => host === suffix || host.endsWith(`.${suffix}`)
const plainTerms = query => (query.match(/-?"[^"]+"|[^\s"]+/g) ?? [])
  .filter(term => !/^(?:-|site:|after:|before:)/i.test(term))

function specialtyTerms(engine, query) {
  const terms = plainTerms(query)
  let text = terms.filter(term => !engine.terms.includes(term.toLowerCase())).join(' ')
  if (engine === engines.stackoverflow) text = text.replace(/(^|\s)stack overflow(?=\s|$)/gi, ' ').trim()
  if (engine === engines.wikipedia) text = text.replace(/^(?:什么是|what is\s+)|是什么[?？]?$/gi, '').trim()
  return text
}

export function publicSearchUrl(id, endpoint, maskedQuery) {
  const engine = Object.hasOwn(engines, id) && engines[id]
  if (!engine || !engine.urls.includes(endpoint) || typeof maskedQuery !== 'string' || !maskedQuery.trim()) return
  const url = new URL(endpoint)
  // Public catalogues do not implement web operators. They are still enforced locally.
  const text = engine.host ? specialtyTerms(engine, maskedQuery) : maskedQuery
  if (!text) return
  url.searchParams.set(engine.param ?? 'q', text)
  return url.href
}

// A catalogue label can be proven by the destination host, never by an arbitrary search snippet.
export function matchesCatalogue(host, term, plan) {
  if ((term === 'stack' || term === 'overflow') && /(?:^|\s)stack overflow(?=\s|$)/i.test(plan.wire)) term = 'stackoverflow'
  return Object.values(engines).some(e => e.host && e.terms.includes(term) && onHost(host, e.host))
}

export function publicSearchRoutes(query, env, plan) {
  const proxy = Boolean(env.https_proxy?.trim() || env.HTTPS_PROXY?.trim())
  const zh = /\p{Script=Han}/u.test(query)
  const route = (id, index = 0) => {
    const e = engines[id]
    return { id, endpoint: e.urls[index], label: e.label, format: e.host ? 'json' : e.html ? 'html' : 'rss' }
  }
  const web = [route('bing', proxy ? 1 : 0), route('so360', zh ? 0 : 1), route('ddg')]
  const news = [route('bingNews'), route('googleNews', zh ? 0 : 1)]
  const recent = plan && (plan.after || plan.before || /新闻|快讯|新规|公告|\bnews\b/i.test(query))
  const routes = plan?.after || plan?.before ? [...news, ...web] :
    recent ? [web[2], news[0], ...web.slice(0, 2), news[1]] : [...web, ...news]
  routes.push(route('so360', zh ? 1 : 0))
  if (!plan) return routes
  const words = plainTerms(query).map(term => term.toLowerCase())
  if (/(?:^|\s)stack overflow(?=\s|$)/i.test(query)) words.push('stackoverflow')
  for (const [id, engine] of Object.entries(engines)) {
    if (!engine.host || !specialtyTerms(engine, query)) continue
    const wikiQuestion = id === 'wikipedia' && /^(?:什么是|what is\s)|是什么[?？]?$/i.test(query)
    if (plan.site ? !onHost(plan.site, engine.host) : !wikiQuestion && !engine.terms.some(term => words.includes(term))) continue
    const englishWiki = plan.site === 'en.wikipedia.org' || (!zh && plan.site !== 'zh.wikipedia.org')
    routes.unshift(route(id, id === 'wikipedia' && englishWiki ? 1 : 0))
    break
  }
  return routes
}

// Return publisher URLs only. Never follow redirects or interpret provider HTML as code.
export function duckResults(html, cleanText) {
  const sources = []
  for (const card of html.split(/<div\b[^>]{0,400}\bclass=["'][^"']*\bresults_links\b[^"']*["'][^>]*>/i).slice(1, 41)) {
    const anchor = /<a\b([^>]{1,4096}\bclass=["'][^"']*\bresult__a\b[^"']*["'][^>]*)>([\s\S]{1,2048}?)<\/a>/i.exec(card)
    if (!anchor) continue
    const href = cleanText(/\bhref=["']([^"']+)["']/i.exec(anchor[1])?.[1])
    if (!href) continue
    try {
      let url = new URL(href, 'https://html.duckduckgo.com/')
      if (url.hostname === 'duckduckgo.com' && url.pathname === '/l/') url = new URL(url.searchParams.get('uddg'))
      if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || onHost(url.hostname, 'duckduckgo.com')) continue
      const title = cleanText(anchor[2])
      const snippet = cleanText(/<a\b[^>]*\bresult__snippet\b[^>]*>([\s\S]{1,6000}?)<\/a>/i.exec(card)?.[1])
      if (title) sources.push({ url: url.href, title, snippet })
    } catch { /* malformed link, continue with the next result */ }
  }
  return sources
}

function publicationDate(parts) {
  // Never pretend a year-only metadata record was published on January 1st.
  if (!Array.isArray(parts) || parts.length !== 3 || !parts.every(Number.isInteger)) return
  const [year, month, day] = parts
  const date = new Date(Date.UTC(year, month - 1, day))
  if (date.getUTCFullYear() === year && date.getUTCMonth() + 1 === month && date.getUTCDate() === day) return date.toISOString().slice(0, 10)
}

export function catalogueResults({ id, endpoint }, data, cleanText) {
  const rows = { github: data?.items, npm: data?.objects, wikipedia: data?.pages,
    crossref: data?.message?.items, stackoverflow: data?.items }[id]
  if (!Array.isArray(rows)) return
  const sources = []
  const text = s => typeof s === 'string' ? cleanText(s.slice(0, 4000)) : undefined
  for (const row of rows.slice(0, 20)) {
    if (!row || typeof row !== 'object') continue
    if (id === 'github') {
      const name = row.full_name
      if (typeof name !== 'string' || !/^[\w-]+\/(?!\.{1,2}$)[\w.-]+$/.test(name) || row.private === true) continue
      sources.push({ url: `https://github.com/${name}`, title: name, snippet: text(row.description) })
    } else if (id === 'npm') {
      const pkg = row.package
      if (typeof pkg?.name !== 'string' || !/^(?:@[\w.-]+\/)?[\w-][\w.-]*$/.test(pkg.name)) continue
      sources.push({ url: `https://www.npmjs.com/package/${pkg.name}`, title: pkg.name,
        snippet: [text(pkg.version), text(pkg.description)].filter(Boolean).join(' · '), publishedAt: text(pkg.date) })
    } else if (id === 'wikipedia') {
      const title = text(row.title)
      if (!title || typeof row.key !== 'string' || !row.key || /^\.{1,2}$/.test(row.key)) continue
      sources.push({ url: `${new URL(endpoint).origin}/wiki/${encodeURIComponent(row.key)}`, title,
        snippet: text(row.excerpt) || text(row.description) })
    } else if (id === 'crossref') {
      const title = text(row.title?.[0])
      if (!title || typeof row.DOI !== 'string' || !/^10\.\d{4,9}\/\S+$/i.test(row.DOI) || /(?:^|\/)\.{1,2}(?:\/|$)/.test(row.DOI)) continue
      sources.push({ url: `https://doi.org/${row.DOI.split('/').map(encodeURIComponent).join('/')}`, title,
        snippet: text(row['container-title']?.[0]), publishedAt: publicationDate(row.published?.['date-parts']?.[0]) })
    } else if (id === 'stackoverflow') {
      const title = text(row.title)
      if (!title || !Number.isSafeInteger(row.question_id) || row.question_id <= 0) continue
      const time = row.creation_date
      sources.push({ url: `https://stackoverflow.com/questions/${row.question_id}`, title,
        snippet: Array.isArray(row.tags) ? row.tags.slice(0, 8).map(text).join(' · ') : undefined,
        publishedAt: Number.isInteger(time) && time > 0 && time < 1e11 ? new Date(time * 1000).toISOString().slice(0, 10) : undefined })
    }
  }
  return sources
}
