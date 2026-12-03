import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { registerDataCharts } from '../packages/plugin-workspace/data-chart.js'

const require = createRequire(import.meta.url)
const { zipSync, strToU8 } = require('fflate')

async function setup(t) {
  const root = await realpath(await mkdtemp(join(tmpdir(), 'sugardot-chart-test-')))
  t.after(() => rm(root, { recursive: true, force: true }))
  const tools = new Map()
  registerDataCharts({ tools: { register: tool => tools.set(tool.name, tool) }, get: name => name === 'androidRecentSearch' ? () => [
    { url: 'https://example.com/a', title: 'A' }, { url: 'https://example.com/b', title: 'B' }, { url: 'https://other.example/c', title: 'C' },
  ] : undefined }, () => root)
  return { root, inspect: args => tools.get('inspect_data_table').execute(args, {}),
    async generate(args) {
      const tool = tools.get('generate_data_chart')
      const value = await tool.execute(args, {})
      return { outcome: JSON.parse(tool.output.render(args, value)[0].text),
        artifact: JSON.parse(await readFile(join(root, value.artifact), 'utf8')) }
    } }
}

test('file columns drive a monthly comparison without sending raw records', async t => {
  const { root, inspect, generate } = await setup(t)
  const source = 'sales.csv'
  await writeFile(join(root, source), 'date,shop,amount,secret\n2026-1-1,A,42.1,private\n2026-01-18,A,8.2,private\n2026-02-01,A,100,private\n2026-02-02,B,4.1,private\n2026-03-01,A,210,private\n')
  const meta = await inspect({ source })
  assert.deepEqual(meta.columns.map(c => c.kind), ['date', 'text', 'number', 'text'])
  assert.equal(meta.rowCount, 5)
  assert.doesNotMatch(JSON.stringify(meta), /private|210/)
  const { artifact, outcome } = await generate({ source, template: 'line', group: 'c1', bucket: 'month', split: 'c2', aggregate: 'sum', value: 'c3', title: 'Sales',
    filters: [{ column: 'c1', op: 'lte', value: '2026-02-28' }] })
  assert.deepEqual(artifact.rows, [['2026-01', 50.3, null], ['2026-02', 100, 4.1]])
  assert.equal(outcome.matchedRows, 4)
  assert.match(outcome.artifact, /^sugardot-chart-[0-9a-f-]+\.json$/)
  assert.doesNotMatch(JSON.stringify(artifact), /private/)
  await assert.rejects(inspect({ source: '../hidden.csv' }), /relative/)
})

test('observed inline data is calculated and rejected if used to make partial shares', async t => {
  const { generate } = await setup(t)
  const base = { data: { headers: ['DNS', 'Latency'], rows: [['A', '1.711'], ['B', '2.241'], ['C', '0.832']] },
    group: 'c1', aggregate: 'average', value: 'c2', title: 'Latency' }
  const { artifact } = await generate({ ...base, template: 'bar', unit: 'ms' })
  assert.equal(artifact.unit, 'ms')
  assert.deepEqual(artifact.rows, [['A', 1.711], ['B', 2.241], ['C', 0.832]])
  await assert.rejects(generate({ ...base, template: 'pie', limit: 2 }), /include all categories/)
})

test('a pie chart can count current search results by domain without an aggregation argument', async t => {
  const { generate } = await setup(t)
  const { artifact } = await generate({ source_type: 'latest_search', template: 'pie', group: 'c2', title: 'Sources per domain' })
  assert.deepEqual(artifact.rows, [['example.com', 2], ['other.example', 1]])
})

test('Excel sheet selection, cell typing and cached numbers support actual chart runs', async t => {
  const { root, inspect, generate } = await setup(t)
  const source = 'workbook.xlsx'
  const main = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
  const relationships = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
  const files = {
    '[Content_Types].xml': '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>',
    'xl/workbook.xml': `<workbook xmlns="${main}" xmlns:r="${relationships}"><sheets><sheet name="Latency" sheetId="1" r:id="rId1"/></sheets></workbook>`,
    'xl/_rels/workbook.xml.rels': `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="${relationships}/worksheet" Target="worksheets/sheet1.xml"/></Relationships>`,
    'xl/worksheets/sheet1.xml': `<worksheet xmlns="${main}"><dimension ref="A1:B3"/><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>Region</t></is></c><c r="B1" t="inlineStr"><is><t>Requests</t></is></c></row><row r="2"><c r="A2" t="inlineStr"><is><t>East</t></is></c><c r="B2"><f>2+3</f><v>5</v></c></row><row r="3"><c r="A3" t="inlineStr"><is><t>West</t></is></c><c r="B3"><v>12</v></c></row></sheetData></worksheet>`,
  }
  const save = () => writeFile(join(root, source), zipSync(Object.fromEntries(Object.entries(files).map(([k, v]) => [k, strToU8(v)]))))
  await save()
  assert.deepEqual((await inspect({ source })).sheets, ['Latency'])
  const { artifact } = await generate({ source, sheet: 'Latency', template: 'pie', group: 'c1', aggregate: 'sum', value: 'c2', title: 'Requests' })
  assert.deepEqual(artifact.rows, [['East', 5], ['West', 12]])
  files['xl/worksheets/sheet1.xml'] = files['xl/worksheets/sheet1.xml'].replace('A1:B3', 'A1:XFD1048576')
  await save()
  await assert.rejects(inspect({ source }), /64 columns/)
})
