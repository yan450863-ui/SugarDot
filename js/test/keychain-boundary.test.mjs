// Source contracts only. Android authentication and persistence require device tests.
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
const source = path => readFileSync(new URL('../../app/src/main/' + path, import.meta.url), 'utf8')
const kotlin = path => source('java/io/github/jackwener/dsh/' + path + '.kt')
const ui = kotlin('feature/settings/KeychainScreen')
const store = kotlin('core/data/KeychainStore')
test('entry point is private and the vault never joins provider exports', () => {
  const entry = source('AndroidManifest.xml').match(/<activity\s+android:name="\.feature\.settings\.KeychainActivity"[^>]+\/>/g)
  assert.equal(entry?.length, 1)
  assert.match(entry[0], /android:exported="false"/)
  assert.match(store, /noBackupFilesDir, "local-keychain.enc"/)
  assert.match(store, /setUserAuthenticationRequired\(true\)/)
  assert.match(store, /AndroidKeyStore/)
  assert.match(store, /AES\/GCM\/NoPadding/)
  assert.doesNotMatch(store + ui, /SecretStore|ClipboardManager|ProcessBuilder|Log\.[vdiew]\(|rememberSaveable|EngineManager/)
  assert.doesNotMatch(kotlin('core/data/SecretStore'), /local-keychain|KeychainStore/)
})
test('screen tool, teaching and snapshot paths guard the protected window', () => {
  assert.match(ui, /FLAG_SECURE/)
  assert.match(ui, /LocalSaveableStateRegistry provides null/)
  assert.match(ui, /import android.os.Bundle/)
  assert.match(ui, /BiometricPrompt\.Builder/)
  assert.match(ui, /if \(epoch != token\) return@launch/)
  assert.match(kotlin('core/capability/tools/ScreenTools'), /KeychainWindow.active\)\s+return ToolResult.error\("secure_page"/)
  const service = kotlin('service/DshAccessibilityService')
  for (const name of ['onAccessibilityEvent', 'snapshot', 'launchPackage', 'launchSnapshot']) {
    const entry = service.split('fun ' + name + '(')[1]?.split('{')[1]?.trimStart()
    assert.match(entry, /^if \([^{}]*?KeychainWindow\.active\)\s+return/, name)
  }
})
test('three locales cover all referenced keychain strings', () => {
  const used = [...new Set(Array.from((ui + kotlin('feature/settings/SettingsScreen')).matchAll(/R\.string\.(kc_\w+)/g), m => m[1]))].sort()
  assert.ok(used.length > 20)
  for (const locale of ['', '-en', '-ru']) {
    const xml = source(`res/values${locale}/strings_keychain.xml`)
    assert.deepEqual(Array.from(xml.matchAll(/<string name="(kc_\w+)"/g), m => m[1]).sort(), used)
    assert.match(xml, /name="kc_confirm">[^<]*%1\$s/)
  }
})
