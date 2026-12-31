import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, unlinkSync, rmdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { test } from 'node:test'
import { readTar, writeTgz } from '../packages/plugin-extensions/archive.js'
import { resolveSource } from '../packages/plugin-extensions/sources.js'

const commit = '0123456789abcdef0123456789abcdef01234567'
const source = `git+https://github.com/Some-Owner/sample.git#${commit}`

test('pinned GitHub source stages only the selected package from the exact codeload commit', async () => {
  const staging = mkdtempSync(join(tmpdir(), 'dsh-pinned-plugin-'))
  const requests = []
  const packageDir = 'packages/@org/agent+phone'
  const bundle = { name: '@org/agent', version: '1.2.3', dsh: { bundle: { patch: './cordis.patch.yml' } } }
  const tar = writeTgz([
    { path: 'package.json', data: Buffer.from(JSON.stringify({ name: 'other' })) },
    { path: `${packageDir}/package.json`, data: Buffer.from(JSON.stringify(bundle)) },
    { path: `${packageDir}/cordis.patch.yml`, data: Buffer.from('[]') },
  ], `sample-${commit}/`)
  let file
  try {
    const result = await resolveSource(`${source}&path:/${packageDir}`, {
      staging,
      fetchImpl: async url => {
        requests.push(url)
        return new Response(tar)
      },
    })
    assert.deepEqual(requests, [`https://codeload.github.com/Some-Owner/sample/tar.gz/${commit}`])
    file = result.spec.slice('file:'.length)
    assert.equal(dirname(file), staging)
    assert.equal(result.kind, 'github')
    assert.equal(result.display, bundle.name)
    assert.equal(result.updatable, false)
    const contents = readTar(readFileSync(file))
    assert.deepEqual(contents.map(entry => entry.path).sort(), ['package/cordis.patch.yml', 'package/package.json'])
    assert.deepEqual(JSON.parse(contents.find(entry => entry.path === 'package/package.json').data), bundle)
  } finally {
    if (file) unlinkSync(file)
    rmdirSync(staging)
  }
})

test('pinned GitHub rejects other transports and unsafe or unfixed links before fetching', async () => {
  let requested = false
  const fetchImpl = async () => { requested = true }
  const invalid = [
    `${source}&path:/packages/../other`,
    `${source}&path:/packages/%2E%2E/other`,
    `${source}&path:/packages//other`,
    `${source}&path:/packages/p&branch=other`,
    source.replace(commit, 'latest'),
    source.replace('github.com', 'github.com.example.org'),
    source.replace('github.com', 'user@github.com'),
    source.replace('https:', 'http:'),
    source.replace('https:', 'ssh:'),
  ]
  for (const input of invalid) await assert.rejects(resolveSource(input, { fetchImpl }), { code: 'needs-git' })
  assert.equal(requested, false)
})

test('GitHub tree links accept patch-only bundles and require their declared patch', async context => {
  const staging = mkdtempSync(join(tmpdir(), 'dsh-tree-plugin-'))
  const input = 'https://github.com/Some-Owner/sample/tree/v1.0.0/plugins/hello'
  const resolve = files => resolveSource(input, { staging, fetchImpl: async url => {
    assert.equal(url, 'https://codeload.github.com/Some-Owner/sample/tar.gz/v1.0.0')
    return new Response(writeTgz([
      { path: 'package.json', data: JSON.stringify({ name: 'hello', version: '1.0.0', dsh: { bundle: { patch: './plugin.yml' } } }) },
      ...files,
    ], 'sample-1.0.0/plugins/hello/'))
  } })
  context.after(() => rmdirSync(staging))
  await assert.rejects(resolve([]), { code: 'needs-build' })
  const result = await resolve([{ path: 'plugin.yml', data: '[]' }])
  unlinkSync(result.spec.slice(5))
  assert.equal(result.display, 'hello')
})

test('pinned archives still require declared files before staging', async () => {
  for (const manifest of [
    { main: 'dist/index.js', dsh: { bundle: { patch: './cordis.patch.yml' } } },
    { dsh: { bundle: { patch: './generated.patch.yml' } } },
  ]) {
    const tar = writeTgz([
      { path: 'package.json', data: Buffer.from(JSON.stringify({ name: 'sample', ...manifest })) },
      { path: 'cordis.patch.yml', data: Buffer.from('[]') },
    ], `sample-${commit}/`)
    await assert.rejects(resolveSource(source, { fetchImpl: async () => new Response(tar) }), { code: 'needs-build' })
  }
})
