import { pipeline } from 'node:stream/promises'
import { createWriteStream } from 'node:fs'
import { setTimeout as delay } from 'node:timers/promises'
import { randomUUID } from 'node:crypto'
import { realpath, rename, stat, unlink, writeFile } from 'node:fs/promises'
import { isAbsolute, join } from 'node:path'
import { createImageService, ImageError, IMAGE_TIMEOUT, MAX_PROMPT, normalizeConfig } from './image.js'
import { startImageGateway } from './gateway.js'

export const name = 'android-image'
export const inject = ['tools', 'workingDirectory']

async function artifactRoot(directory) {
  try {
    if (typeof directory === 'string' && isAbsolute(directory)) {
      const root = await realpath(directory)
      if (root !== '/' && (await stat(root)).isDirectory()) return root
    }
  } catch {}
  throw new ImageError('当前会话没有可访问的工作目录。', 'image_workspace_unavailable')
}

async function saveImage(root, image, signal) {
  const id = randomUUID()
  const artifact = `image-${id}.${image.extension}`
  const temporary = join(root, `.image-${id}.tmp`)
  try {
    signal?.throwIfAborted()
    await writeFile(temporary, image.bytes, { mode: 0o600, flag: 'wx', signal })
    signal?.throwIfAborted()
    await rename(temporary, join(root, artifact))
    return artifact
  } catch {
    await unlink(temporary).catch(() => {})
    if (signal?.aborted) throw new ImageError('生图请求已取消。', 'image_cancelled', 499)
    throw new ImageError('图片已生成，但无法写入会话工作目录。', 'image_write_failed', 500)
  }
}

function allowIllustration() {
  return process.env.DSH_VISUAL_IMAGES === '1' && process.env.DSH_VISUAL_GENERATE === '1' && process.env.DSH_VISUAL_MODE !== 'Simple'
}

async function lookupIllustration(query, signal) {
  if (!allowIllustration() || typeof query !== 'string' || !/^\p{L}[\p{L}\p{M} -]{1,55}$/u.test(query)) {
    throw new ImageError('未允许自动生图或配图关键词无效。', 'illustration_disabled')
  }
  const url = new URL('https://commons.wikimedia.org/w/api.php')
  url.search = new URLSearchParams({ action: 'query', format: 'json', formatversion: '2', list: 'search',
    srnamespace: '6', srlimit: '5', srsearch: `${query} filetype:bitmap` })
  const timeout = AbortSignal.timeout(12000)
  const response = await fetch(url, { redirect: 'error', signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
    headers: { 'User-Agent': 'SugarDot/4.0 (https://github.com/yan450863-ui/SugarDot)' } })
  const data = response.ok && await response.json()
  const hits = data?.query?.search
  if (data?.error || !Array.isArray(hits)) throw new ImageError('图库暂不可用，未生图。', 'illustration_unavailable')
  if (!hits.length) return null
  const pageId = hits.find(hit => Number.isSafeInteger(hit.pageid) && hit.pageid > 0)?.pageid
  if (!pageId) throw new ImageError('图库结果无效，未生图。', 'illustration_unavailable')
  return { query, pageId }
}

export function imageTool(ctx, current, generate) {
  return {
    name: 'generate_image',
    description: (allowIllustration() ? 'Use illustration_query for optional illustrations to search before generating. ' : '') + 'Generate an image from text when the user asks for an image. Omit model to use the configured default or give an exact configured provider/model ID. Returns a saved workspace file. Link the returned file in the final answer. Do not resubmit failed or timed-out generation without user instruction, since an upstream may already have charged for it.',
    parameters: {
      type: 'object', required: ['prompt'], additionalProperties: false,
      properties: {
        ...(allowIllustration() ? { illustration_query: { type: 'string', description: 'Public topic for optional illustration. Search first, generate only if empty. Omit for explicit image creation.' } } : {}),
        prompt: { type: 'string', maxLength: MAX_PROMPT, description: 'What the user wants the picture to show.' },
        model: { type: 'string', description: 'Optional provider/model route explicitly selected by the user.' },
        size: { type: 'string', description: 'Optional size supported by the selected upstream.' },
        quality: { type: 'string' },
        background: { type: 'string' },
        output_format: { type: 'string' },
      },
    },
    timeoutMs: IMAGE_TIMEOUT + 10_000,
    isConcurrencySafe: () => false,
    output: { schema: {}, render: (_args, value) => [{ type: 'text', text: value.pageId ? `图库已找到图片，请在 photo 块中使用 ${JSON.stringify(value)}` : `已生成图片：[${value.path}](./${value.path})` }] },
    async execute(args, exec) {
      const session = exec.agent?.session
      const directory = session === undefined ? undefined : ctx.workingDirectory.get(session)
      const root = await artifactRoot(directory)
      if (Object.hasOwn(args, 'illustration_query')) {
        const match = await lookupIllustration(args.illustration_query, exec.signal)
        if (match) return match
        exec.signal?.throwIfAborted()
        args = { prompt: args.prompt }
      }
      const image = await generate(current(), args, exec.signal)
      return { path: await saveImage(root, image, exec.signal) }
    },
  }
}

export function apply(ctx, { startGateway = startImageGateway } = {}) {
  let config = normalizeConfig()
  let gateway
  let disposal = false
  let pending = Promise.resolve()
  let unregisterVideo
  const configureVideo = ({ enabled }) => {
    if (!disposal && enabled === true && !unregisterVideo) unregisterVideo = ctx.tools.register(videoTool(ctx))
    if (enabled !== true && unregisterVideo) { unregisterVideo(); unregisterVideo = undefined }
    const registered = Boolean(unregisterVideo) && (typeof ctx.tools.get !== 'function' || ctx.tools.get('generate_video') !== undefined)
    return { enabled: registered }
  }
  configureVideo({ enabled: process.env.DSH_VIDEO_ENABLED === '1' })
  let unregisterTool
  let gatewayError
  const registered = () => Boolean(unregisterTool) && !disposal &&
    (typeof ctx.tools.get !== 'function' || ctx.tools.get('generate_image') !== undefined)
  const status = () => ({ imageRegistered: registered(), gatewayListening: Boolean(gateway), ...(gatewayError ? { gatewayError } : {}) })
  const generate = createImageService()
  const current = () => config
  const configure = (params, lifetime) => {
    const next = normalizeConfig(params)
    const update = async () => {
      if (disposal) return status()
      lifetime?.throwIfAborted()
      const previousKey = config.gatewayKey
      config = next
      if (typeof params?.videoEnabled === 'boolean') configureVideo({ enabled: params.videoEnabled })
      gatewayError = undefined
      if (unregisterTool && !registered()) {
        unregisterTool()
        unregisterTool = undefined
      }
      if (next.routes.size && !unregisterTool) unregisterTool = ctx.tools.register(imageTool(ctx, current, generate))
      else if (!next.routes.size && unregisterTool) {
        unregisterTool()
        unregisterTool = undefined
      }
      if (gateway && (!next.gatewayEnabled || !next.gatewayKey || previousKey !== next.gatewayKey)) {
        await gateway.close()
        gateway = undefined
      }
      if (!disposal && !gateway && next.gatewayEnabled) {
        if (!next.gatewayKey) gatewayError = 'missing_gateway_key'
        else {
          try { gateway = await startGateway(current, generate) }
          catch (error) { gatewayError = error?.code === 'EADDRINUSE' ? 'gateway_port_in_use' : 'gateway_start_failed' }
        }
      }
      // Let the tools/change listener update existing agents before acknowledging.
      await new Promise(resolve => setImmediate(resolve))
      return status()
    }
    const result = pending.then(update)
    pending = result.catch(() => {})
    return result
  }
  ctx.on('sdk-extensions/resolve', method => {
    if (method === 'android/video/configure') return configureVideo
    if (method === 'android/image/configure') return configure
    if (method === 'android/image/status') return status
    return undefined
  })
  ctx.effect(() => () => {
    disposal = true
    unregisterVideo?.()
    if (unregisterTool) unregisterTool()
    pending.then(() => gateway?.close()).catch(() => {})
  }, 'android-image: gateway')
}

export function videoTool(ctx) {
  return {
    name: 'generate_video',
    description: 'Generate a video only on explicit user request. Link the saved MP4. Never resubmit a failed or timed-out job without user approval.',
    parameters: { type: 'object', required: ['prompt'], additionalProperties: false,
      properties: { prompt: { type: 'string', minLength: 1, maxLength: MAX_PROMPT } } },
    timeoutMs: 610000,
    isConcurrencySafe: () => false,
    output: { schema: {}, render: (_, value) => [{ type: 'text', text: `已生成视频：[${value.path}](./${value.path})` }] },
    async execute({ prompt }, exec) {
      const root = await artifactRoot(ctx.workingDirectory.get(exec.agent?.session))
      const transport = globalThis[Symbol.for('dsh.android.privacyFetch')]
      if (!transport) throw new Error('本机视频服务暂不可用。请检查设置中的默认能力和模型服务。')
      if (!prompt?.trim()) throw new Error('视频提示词为空，尚未提交。')
      const signal = AbortSignal.any([AbortSignal.timeout(600000), ...(exec.signal ? [exec.signal] : [])])
      const request = async (path, body) => {
        signal.throwIfAborted()
        const reply = await transport('http://dsh-magpie.internal/v1/videos' + path, {
          method: body ? 'POST' : 'GET', headers: { 'content-type': 'application/json' }, body, signal, redirect: 'error',
        }, { kind: 'video', restoreResponse: false })
        if (!reply.ok) {
          await reply.body?.cancel()
          if (body && (reply.status === 401 || reply.status === 403)) {
            throw new Error(`视频服务拒绝授权 (${reply.status})。请检查所选供应商的登录、API Key 和视频权限。`)
          }
          if (body && (reply.status === 400 || reply.status === 404)) {
            throw new Error(`视频请求被拒绝 (${reply.status})。请检查「设置 → 默认能力 → 视频生成」中启用的模型是否支持视频。`)
          }
          throw new Error(`视频请求失败 (${reply.status})。如已提交，任务可能仍在供应商处运行。请勿自动重提。`)
        }
        return reply
      }
      const { id } = await (await request('', JSON.stringify({ prompt }))).json()
      if (typeof id !== 'string' || !/^video_[\w.-]+$/.test(id)) throw new Error('视频服务返回了无效任务编号，提交结果待确认。请勿自动重提。')
      for (;;) {
        const job = await (await request('/' + id)).json()
        if (job.status === 'completed') break
        if (!['queued', 'in_progress'].includes(job.status)) {
          const status = ['failed', 'cancelled', 'expired'].includes(job.status) ? job.status : 'unknown'
          throw new Error(`视频任务未完成 (${status})。请勿自动重提。`)
        }
        await delay(4000, undefined, { signal })
      }
      const video = await request('/' + id + '/content')
      const name = `video-${randomUUID()}.mp4`
      const temp = join(root, '.' + name + '.tmp')
      let bytes = 0
      try {
        await pipeline(video.body, async function* (chunks) {
          for await (const chunk of chunks) {
            bytes += chunk.length
            if (bytes > 256 * 1024 * 1024) throw new Error('视频超过 256 MB')
            yield chunk
          }
        }, createWriteStream(temp, { flags: 'wx', mode: 0o600 }), { signal })
        if (!bytes) throw new Error('视频内容为空')
        await rename(temp, join(root, name))
        return { path: name }
      } finally { await unlink(temp).catch(() => {}) }
    },
  }
}
