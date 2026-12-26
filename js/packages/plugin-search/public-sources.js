// Shared by the search plugin and the Android privacy transport. No network access here.
// Only these exact URLs may receive a query, and only after the privacy pass.
const engines = {
  iana: { label: 'IANA', urls: ['https://www.iana.org/help'], html: true, host: 'iana.org', terms: ['iana'] },
  bing: { label: 'Bing', urls: ['https://www.bing.com/search?format=rss'] },
  ddg: { label: 'DuckDuckGo', urls: ['https://html.duckduckgo.com/html/'], html: true },
  bingNews: { label: 'Bing 新闻', urls: ['https://www.bing.com/news/search?format=rss'] },
  googleNews: { label: 'Google 新闻', urls: ['https://news.google.com/rss/search?hl=zh-CN&gl=CN&ceid=CN:zh-Hans',
    'https://news.google.com/rss/search?hl=en-US&gl=US&ceid=US:en'] },
  wikipedia: { label: 'Wikipedia', urls: ['https://zh.wikipedia.org/w/rest.php/v1/search/page?limit=10',
    'https://en.wikipedia.org/w/rest.php/v1/search/page?limit=10'], host: 'wikipedia.org', terms: ['wikipedia', '维基百科'] },
  github: { label: 'GitHub', urls: ['https://api.github.com/search/repositories?per_page=10'],
    host: 'github.com', terms: ['github', '开源项目', '开源仓库'] },
  mdn: { label: 'MDN', urls: ['https://developer.mozilla.org/api/v1/search?locale=en-US'], host: 'developer.mozilla.org', terms: ['mdn'] },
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
  // The official directory is static. No query or site operator leaves the device.
  if (id === 'iana') return endpoint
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

export function publicSearchRoutes(query, plan) {
  const zh = /\p{Script=Han}/u.test(query)
  const route = (id, index = 0) => {
    const e = engines[id]
    return { id, endpoint: e.urls[index], label: e.label, format: e.html ? 'html' : e.host ? 'json' : 'rss', catalogue: Boolean(e.host) }
  }
  const routes = [route('ddg'), route('bing')]
  const dated = plan?.after || plan?.before || /(?:^|\s)(?:after|before):/i.test(query)
  const recent = /新闻|快讯|新规|公告|今日|最新|\b(?:news|latest|today)\b/i.test(plainTerms(query).join(' '))
  if (dated || recent) {
    const news = [route('bingNews')]
    // Google News links point to the aggregator, so they cannot satisfy a publisher site filter.
    if (!plan?.site) news.push(route('googleNews', zh ? 0 : 1))
    routes.splice(dated ? 0 : 1, 0, ...news)
  }
  if (!plan) return routes
  const words = plainTerms(query).map(term => term.toLowerCase())
  if (/(?:^|\s)stack overflow(?=\s|$)/i.test(query)) words.push('stackoverflow')
  for (const [id, engine] of Object.entries(engines)) {
    if (id === 'iana' && !['iana.org', 'www.iana.org'].includes(plan.site)) continue
    if (!engine.host || !specialtyTerms(engine, query)) continue
    if (plan.site ? !onHost(plan.site, engine.host) : !engine.terms.some(term => words.includes(term))) continue
    if (plan.site) routes.splice(0, routes.length, ...routes.filter(item => item.id !== 'ddg'))
    const englishWiki = plan.site === 'en.wikipedia.org' || (!zh && plan.site !== 'zh.wikipedia.org')
    routes.unshift(route(id, id === 'wikipedia' && englishWiki ? 1 : 0))
    break
  }
  return routes
}

// Return publisher URLs only. Never follow redirects or interpret provider HTML as code.
export function ianaHelpResults(html, cleanText) {
  const pages = new Map()
  for (const [, path, label] of html.matchAll(/<a\b[^>]{0,512}\shref=["'](\/help\/[a-z0-9-]{1,160})["'][^>]{0,512}>([^<]{1,256})<\/a>/gi)) {
    const title = cleanText(label)
    if (title) pages.set(path, { url: 'https://www.iana.org' + path, title })
  }
  return [...pages.values()]
}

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
  const rows = { mdn: data?.documents, github: data?.items, npm: data?.objects, wikipedia: data?.pages,
    crossref: data?.message?.items, stackoverflow: data?.items }[id]
  if (!Array.isArray(rows)) return
  const sources = []
  const text = s => typeof s === 'string' ? cleanText(s.slice(0, 4000)) : undefined
  for (const row of rows.slice(0, 20)) {
    if (!row || typeof row !== 'object') continue
    if (id === 'mdn') {
      const title = text(row.title)
      if (!title || typeof row.mdn_url !== 'string' || !/^\/en-US\/docs\/[\w./%-]+$/i.test(row.mdn_url)) continue
      const url = new URL(row.mdn_url, endpoint)
      if (url.pathname.startsWith('/en-US/docs/')) sources.push({ url: url.href, title, snippet: text(row.summary) })
    } else if (id === 'github') {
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
