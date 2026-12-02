import { readFileSync } from 'node:fs'

export const defaults = Object.freeze(JSON.parse(readFileSync(new URL('./data/session-presets.json', import.meta.url), 'utf8')))
