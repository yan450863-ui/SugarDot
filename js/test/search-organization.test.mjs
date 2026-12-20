import test from 'node:test'
import assert from 'node:assert/strict'
import { rankSearchResults, mergeRankedSearchResults } from '../packages/plugin-search/results.js'
import { parseQuery } from '../packages/plugin-search/query.js'
import { catalogueResults, publicSearchRoutes } from '../packages/plugin-search/public-sources.js'

test('search organizes excerpts locally by source, cleans markup and duplicate sentences', () => {
  const result = rankSearchResults({ sources: [
    { url: 'https://www.gov.cn/notice', title: '官方公告', snippet: '电热毯 3C 新规。' },
    { url: 'https://news.google.com/rss/1', title: '标题 - Google 新闻',
      snippet: '<em>电热毯</em> 3C 新规 &amp; 细节。电热毯 3C 新规 &amp; 细节。', news: true },
    { url: 'https://example.test/a', title: '另一篇', snippet: '电热毯 3C 新规，网页摘要。' },
    { url: 'https://example.test/a?utm_source=tracking', title: '另一篇', snippet: '电热毯 3C 新规，网页摘要。' },
  ] }, 6, parseQuery('电热毯 3C 新规'))
  assert.equal(result.sources.length, 3)
  assert.equal(result.sources[0].url, 'https://www.gov.cn/notice')
  assert.equal(result.sources.find(source => source.news).snippet, '电热毯 3C 新规 & 细节。')
  assert.match(result.content, /政府网站/)
  assert.match(result.content, /新闻报道/)
  assert.match(result.content, /未经核实/)
  assert.match(result.content, /\[1\]/)
})

test('search overview rebuilds source positions after alternative queries merge', () => {
  const result = mergeRankedSearchResults([
    rankSearchResults({ sources: [{ url: 'https://www.gov.cn/a', title: '政府规则', snippet: '规则摘要。' }] }, 3),
    rankSearchResults({ sources: [{ url: 'https://stackoverflow.com/questions/42', title: '社区问题', snippet: '回答摘要。' }] }, 3),
  ], 5)
  assert.match(result.content, /政府网站 \[1\]/)
  assert.match(result.content, /社区问答 \[2\]/)
})

test('ordinary questions skip unused news and encyclopedia sources', () => {
  assert.deepEqual(publicSearchRoutes('Android', parseQuery('Android')).map(route => route.id), ['ddg', 'bing'])
  const timely = publicSearchRoutes('Android after:2025-01-01', parseQuery('Android after:2025-01-01'))
  assert.deepEqual(timely.slice(0, 2).map(route => route.id), ['bingNews', 'googleNews'])
  const wiki = publicSearchRoutes('site:zh.wikipedia.org 光合作用', parseQuery('site:zh.wikipedia.org 光合作用'))
  assert.equal(wiki[0].id, 'wikipedia')
})

test('repository, package, academic and community sources keep their canonical citation hosts', () => {
  const cases = [
    [{ id: 'github' }, { items: [{ full_name: 'square/okhttp', description: 'Android client.' }] }, 'github.com'],
    [{ id: 'npm' }, { objects: [{ package: { name: 'typescript', version: '5.0', description: 'JavaScript types.' } }] }, 'www.npmjs.com'],
    [{ id: 'stackoverflow' }, { items: [{ title: 'Use okhttp', question_id: 42, tags: ['android'] }] }, 'stackoverflow.com'],
    [{ id: 'crossref' }, { message: { items: [{ DOI: '10.1234/sample', title: ['Android client'],
      published: { 'date-parts': [[2025, 1, 2]] } }] } }, 'doi.org'],
  ]
  for (const [route, response, host] of cases) {
    const parsed = catalogueResults(route, response, value => value)
    assert.ok(parsed.length)
    assert.equal(new URL(parsed[0].url).hostname, host)
  }
})
