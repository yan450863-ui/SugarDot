import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdir, mkdtemp, realpath, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { pathToFileURL } from 'node:url'
import { assistants } from '../assistants.js'
import { pairingManager } from '../pairing.js'

test('Windows manual preview works with tools off and read-only Codex, within the device grant',
  { skip: process.platform !== 'win32' }, async t => {
    const dir = await realpath(await mkdtemp(path.join(tmpdir(), 'sugardot-preview-')))
    const life = new AbortController()
    const prior = process.env.LOCALAPPDATA
    t.after(async () => {
      life.abort()
      if (prior === undefined) delete process.env.LOCALAPPDATA
      else process.env.LOCALAPPDATA = prior
      await rm(dir, { recursive: true, force: true })
    })
    process.env.LOCALAPPDATA = dir
    const settings = path.join(dir, 'SugarDot', 'Bridge')
    const root = path.join(dir, 'project'), cwd = path.join(root, '文档')
    await mkdir(settings, { recursive: true })
    await mkdir(cwd, { recursive: true })
    await writeFile(path.join(settings, 'tools.off'), 'off')
    const file = path.join(cwd, '报告 1.md')
    await writeFile(file, '预览正文')
    await writeFile(path.join(dir, 'outside.md'), 'outside')

    const device = { username: 'phone', fileSharing: true, allFolders: false, controlRoot: null, allowFull: false }
    const manager = pairingManager({ root, fixedRoot: true, user: 'sugardot-codex',
      record: { devices: [device] }, save: async () => {}, disconnect() {} })
    const thread = { id: 'demo', cwd, turns: [], updatedAt: 1 }
    manager.codexStart = async () => async () => ({ thread })
    const route = user => assistants(null, root, manager, user, life.signal)
    const phone = route('phone'), id = 'codex:demo'
    const page = await phone('read', { id, workspace: 1 })
    assert.equal(page.permissions.current, 'read-only')
    assert.equal(page.permissions.writable, false)
    assert.equal(page.preview, 'available')
    const link = pathToFileURL(file).href + '#L1'
    const [entry] = (await phone('files', { id, link })).files
    assert.equal(entry.path, '文档/报告 1.md')
    const preview = () => phone('preview', { id, path: entry.path, render: 1 })
    assert.equal((await preview()).document.content, '预览正文')
    const block = await phone('fileFetch', { id, path: entry.path, transfer: 'test', previewOnly: 1, offset: 0 })
    assert.equal(Buffer.from(block.data, 'base64').toString(), '预览正文')
    assert.equal((await phone('files', { id, link: '../../outside.md' })).error, 'files-locked')
    assert.equal((await route('unknown')('read', { id })).error, 'locked')
    const off = path.join(settings, 'files.off')
    await writeFile(off, 'off')
    assert.equal((await preview()).error, 'files-locked')
    await rm(off)
    assert.equal((await preview()).document.content, '预览正文')
    await manager.handle('files:' + JSON.stringify({ username: 'phone', directory: root, enable: false }))
    assert.equal((await preview()).error, 'files-locked')
  })
