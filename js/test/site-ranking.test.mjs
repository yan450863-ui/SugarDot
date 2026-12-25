import test from 'node:test'
import assert from 'node:assert/strict'
import { parseQuery } from '../packages/plugin-search/query.js'
import { rankSearchResults } from '../packages/plugin-search/results.js'
import { publicSearchRoutes, publicSearchUrl, catalogueResults } from '../packages/plugin-search/public-sources.js'
for (const [query, site, path, other] of [['Python tutorial','docs.python.org','/3/tutorial/','/3/reference/'], ['IANA example domains','iana.org','/help/example-domains','/other/']]) {
  test(`rank ${site} by path and reject suffix spoofing`, () => {
    const plan = parseQuery(query, {site})
    const sources = [other, path].map(s => ({url:`https://${site}${s}`, title:query}))
    sources.push({url:`https://${site}.invalid${path}`, title:query})
    const r = rankSearchResults({sources}, 5, plan)
    assert.equal(r.sources[0].url, `https://${site}${path}`)
    assert.equal(r.sources.length, 2)
  })
}
test('MDN uses approved endpoint and article links only', () => {
  const plan = parseQuery('mdn javascript')
  const route = publicSearchRoutes(plan.wire, plan)[0]
  assert.equal(publicSearchUrl(route.id,route.endpoint,plan.wire),'https://developer.mozilla.org/api/v1/search?locale=en-US&q=javascript')
  const documents = ['/en-US/docs/Web/JavaScript','//bad.example/','/en-US/docs/../../account'].map(mdn_url => ({mdn_url,title:'JavaScript'}))
  assert.equal(catalogueResults(route,{documents},s=>s).length,1)
})
import { weightedRoutes, recordRoute } from '../packages/plugin-search/search.js'
test('direct failure does not poison proxy or permanently exclude a provider', () => {
 const routes=[{id:'ddg'},{id:'bing'}]
 recordRoute(false,'ddg',-1,4500,100)
 assert.equal(weightedRoutes(routes,false,101)[0].id,'bing')
 assert.equal(weightedRoutes(routes,true,101)[0].id,'ddg')
 assert.equal(weightedRoutes(routes,false,91000)[0].id,'ddg')
})
