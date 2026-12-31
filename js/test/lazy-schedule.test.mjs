import assert from 'node:assert/strict'
import { registerHooks } from 'node:module'
import { resolve } from 'node:path'
import { test } from 'node:test'
import { pathToFileURL } from 'node:url'

const root = resolve(process.env.DSH_STAGE_NM ?? 'toolchains/out/engine-build/stage/node_modules', '@deepseek-ai')
const entry = name => pathToFileURL(resolve(root, name, 'lib/index.js'))
const now = Date.parse('2026-03-07T15:00:00Z')

test('simple timers stay light, calendar and weekly rules load on demand', async t => {
  const loaded = new Set()
  const hooks = registerHooks({ resolve(id, context, next) {
    if (id === '@js-temporal/polyfill' || id === 'rrule') loaded.add(id)
    return next(id, context)
  } })
  t.after(() => hooks.deregister())
  const time = await import(entry('dsh-util-time'))
  const schedule = await import(entry('dsh-schedule'))
  assert.equal(time.canonicalClientTimeZone('Asia/Shanghai'), 'Asia/Shanghai')
  const timer = schedule.createAfterScheduleRecord('a', 'test', 120, now, 'check')
  assert.equal(timer.scheduledAt, '2026-03-07T15:02:00.000Z')
  assert.deepEqual([...loaded], [])

  // 02:30 does not exist in New York on March 8.
  const daily = schedule.createDailyScheduleRecord('b', 'test', {
    time: '02:30:00', time_zone: 'America/New_York',
  }, now, 'check')
  assert.equal(daily.scheduledAt, '2026-03-09T06:30:00.000Z')
  assert.equal(schedule.formatScheduleLocalTime(daily, daily.scheduledAt), '2026-03-09T02:30:00-04:00')
  const cron = time.Cron.parse('0 9 * * *', 'Asia/Shanghai').rule
  assert.equal(cron.next(now), '2026-03-08T01:00:00.000Z')
  assert.deepEqual([...loaded], ['@js-temporal/polyfill'])

  const weekly = time.RRule.parse('DTSTART;TZID=America/New_York:20260306T090000\nRRULE:FREQ=WEEKLY;COUNT=3').rule
  assert.equal(weekly.next(now), '2026-03-13T13:00:00.000Z')
  assert.equal(weekly.next(Date.parse('2026-03-20T13:00:00Z')), undefined)
  assert.deepEqual([...loaded], ['@js-temporal/polyfill', 'rrule'])
})
